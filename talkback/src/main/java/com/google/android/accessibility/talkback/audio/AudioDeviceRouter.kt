/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.audio

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.preference.ListPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.report.AudioNotes
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.ValueSteps
import com.google.android.accessibility.utils.output.AudioOutputRoute
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Manages audio output routing for Karsa on Android 11+.
 *
 * Primary routing uses [AudioOutputRoute] so Karsa's own audio players call
 * [AudioTrack.setPreferredDevice] directly. That bypasses system Bluetooth A2DP and LE Audio
 * defaults without entering call-mode speakerphone tuning or keeping a silent track alive.
 *
 * On Android 12+, [AudioManager.setCommunicationDevice] and a silent keep-alive track activate
 * automatically as a fallback only when playback runs outside Karsa's tracks (such as Low-latency
 * audio turned off or an engine that cannot synthesize to file) or when direct routing mismatches.
 */
class AudioDeviceRouter @JvmOverloads constructor(
  private val context: Context,
  private val audioManager: AudioManager? =
    context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager,
) {

  sealed class AudioTarget {
    object SystemDefault : AudioTarget()
    object PhoneSpeaker : AudioTarget()
    object AnyExternal : AudioTarget()
    data class SpecificDevice(val type: Int, val name: String) : AudioTarget()

    companion object {
      const val VALUE_DEFAULT = "default"
      const val VALUE_SPEAKER = "speaker"
      const val DEVICE_PREFIX = "device:"

      @JvmStatic fun deviceValue(type: Int, name: String): String = "$DEVICE_PREFIX$type:$name"

      /**
       * Returns the index in [values] of [current]: exact match, connected output with the same
       * name, or first connected output for [AnyExternal]; -1 if not present.
       */
      @JvmStatic
      fun indexOfChoice(values: List<String>, current: String?): Int {
        val exact = values.indexOf(current.orEmpty())
        if (exact >= 0) return exact
        return when (val target = parse(current)) {
          SystemDefault -> values.indexOf(VALUE_DEFAULT)
          PhoneSpeaker -> values.indexOf(VALUE_SPEAKER)
          AnyExternal -> values.indexOfFirst { it.startsWith(DEVICE_PREFIX) }
          is SpecificDevice ->
            values.indexOfFirst {
              val choice = parse(it)
              choice is SpecificDevice && choice.name.equals(target.name, ignoreCase = true)
            }
        }
      }

      /**
       * Returns the index in [values] after or before [current], wrapping via [ValueSteps], or -1
       * when [values] is empty.
       */
      @JvmStatic
      fun adjacentChoice(values: List<String>, current: String?, isNext: Boolean): Int {
        if (values.isEmpty()) return -1
        val index = indexOfChoice(values, current)
        if (index < 0) return if (isNext) 0 else values.lastIndex
        return ValueSteps.step(index, values.size, isNext)
      }

      fun parse(value: String?): AudioTarget {
        if (value.isNullOrEmpty() || value == VALUE_DEFAULT) return SystemDefault
        if (value == VALUE_SPEAKER) return PhoneSpeaker
        if (value == "bluetooth_or_wired") return AnyExternal
        if (value.startsWith(DEVICE_PREFIX)) {
          val parts = value.split(":", limit = 3)
          if (parts.size >= 3) {
            val type = parts[1].toIntOrNull() ?: 0
            val name = parts[2]
            return SpecificDevice(type, name)
          } else if (parts.size == 2) {
            return SpecificDevice(0, parts[1])
          }
        }
        return SystemDefault
      }
    }
  }

  private var chosenTarget: AudioTarget = AudioTarget.SystemDefault
  private val currentTarget: AudioTarget
    get() = if (speakerDeviceConnected) AudioTarget.PhoneSpeaker else chosenTarget
  private var isMonitoring: Boolean = false
  private var audioDeviceCallback: AudioDeviceCallback? = null
  private var communicationDeviceListener: Any? = null
  private var eventReceiver: BroadcastReceiver? = null
  private val mainHandler = Handler(Looper.getMainLooper())
  private var lastEnsureRoutingTimeMs: Long = 0L
  @Volatile private var isRoutingActive: Boolean = false
  @Volatile private var isPhoneCallActive: Boolean = false
  // Voice assistants (such as Gemini) need the communication device to hear the user.
  @Volatile private var isVoiceInputActive: Boolean = false
  @Volatile private var isScreenInteractive: Boolean =
    context.getSystemService(PowerManager::class.java)?.isInteractive ?: true
  private val stepsAside: Boolean
    get() = isPhoneCallActive || isVoiceInputActive
  private var keepAliveTrack: AudioTrack? = null
  private val screenOffStopRunnable = Runnable {
    if (!isScreenInteractive) {
      stopKeepAlive()
      audioManager?.let { clearDeviceRouting(it) }
    }
  }

  @Volatile private var speakerDevices: Set<String> = emptySet()
  @Volatile private var speakerDeviceConnected = false
  // Clearing a communication device we never set still forces Android to re-pick call routing.
  private var communicationDeviceSetByUs = false
  private var otherPlaybackCount = 0
  private val fallbackStateListener =
    AudioOutputRoute.FallbackStateListener {
      mainHandler.post {
        applyRouting()
        if (isScreenInteractive && shouldUseCommunicationFallback(audioManager)) {
          scheduleReassertion()
        }
      }
    }

  private val playbackCallback =
    object : AudioManager.AudioPlaybackCallback() {
      override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
        val am = audioManager ?: return
        AudioNotes.note(am, playing = configs.orEmpty())
        val count =
          configs?.count {
            it.audioAttributes.usage != AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
          } ?: 0
        if (count == otherPlaybackCount) return
        otherPlaybackCount = count
        if (!shouldUseCommunicationFallback(am)) return
        if (!isScreenInteractive && keepAliveTrack == null) return
        Log.i(TAG, "Other playback changed (count=$count), re-asserting fallback routing")
        isRoutingActive = false
        scheduleReassertion()
      }
    }

  private val recordingCallback =
    object : AudioManager.AudioRecordingCallback() {
      override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
        audioManager?.let { AudioNotes.note(it, recording = configs.orEmpty()) }
        val active = isVoiceInput(configs)
        if (active == isVoiceInputActive) return
        isVoiceInputActive = active
        Log.i(TAG, "Voice input ${if (active) "started" else "stopped"} in another app")
        applyRouting()
        if (!active && shouldUseCommunicationFallback(audioManager)) scheduleReassertion()
      }
    }

  private var reassertionStep = 0
  private val reassertionRunnable =
    object : Runnable {
      override fun run() {
        val am = audioManager ?: return
        if (!shouldUseCommunicationFallback(am)) return
        ensureRoutingInternal(force = false)
        if (reassertionStep < REASSERTION_DELAYS_MS.size) {
          mainHandler.postDelayed(this, REASSERTION_DELAYS_MS[reassertionStep++])
        }
      }
    }

  private val prefChangeListener =
    SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
      when (key) {
        context.getString(R.string.pref_audio_output_device_key) -> {
          val newPref =
            SharedPreferencesUtils.getStringPref(
              prefs,
              context.resources,
              R.string.pref_audio_output_device_key,
              R.string.pref_audio_output_device_default,
            )
          Log.i(TAG, "SharedPreference changed for audio output device: $newPref")
          setPreferredDevice(newPref)
        }
        context.getString(R.string.pref_speaker_devices_key) -> {
          speakerDevices = SpeakerDevices.chosen(prefs, context)
          if (updateSpeakerDeviceConnected()) {
            applyRouting()
            if (shouldUseCommunicationFallback(audioManager)) scheduleReassertion()
          }
        }
        FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY -> {
          applyRouting()
          if (shouldUseCommunicationFallback(audioManager)) scheduleReassertion()
        }
      }
    }

  init {
    instance = this
    try {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      val savedPref =
        SharedPreferencesUtils.getStringPref(
          prefs,
          context.resources,
          R.string.pref_audio_output_device_key,
          R.string.pref_audio_output_device_default,
        )
      chosenTarget = AudioTarget.parse(savedPref)
      speakerDevices = SpeakerDevices.chosen(prefs, context)
      updateSpeakerDeviceConnected()
      setRouteForced(false)
      Log.i(TAG, "AudioDeviceRouter initialized with target: $currentTarget (raw pref: '$savedPref')")
      prefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
    } catch (e: Exception) {
      Log.e(TAG, "Error initializing AudioDeviceRouter preferences", e)
    }
  }

  /** Sets the preferred audio output target from the preference string value. */
  fun setPreferredDevice(prefValue: String?) {
    val target = AudioTarget.parse(prefValue)
    if (target != chosenTarget) {
      Log.i(TAG, "Audio output target changed from $chosenTarget to $target")
      LogUtils.d(TAG, "Audio output target changed from %s to %s", chosenTarget, target)
      chosenTarget = target
      if (isSupported()) {
        applyRouting()
        if (shouldUseCommunicationFallback(audioManager)) scheduleReassertion()
      }
    }
  }

  /** Starts listening for audio device connectivity changes and applies initial routing. */
  fun startMonitoring() {
    if (isMonitoring || !isSupported()) return
    val am = audioManager ?: return

    val callback =
      object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
          rememberOutputs(addedDevices?.toList().orEmpty())
          updateSpeakerDeviceConnected()
          Log.i(TAG, "Audio devices added, updating routing for target: $currentTarget")
          applyRouting()
          if (shouldUseCommunicationFallback(am)) scheduleReassertion()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
          updateSpeakerDeviceConnected()
          Log.i(TAG, "Audio devices removed, updating routing for target: $currentTarget")
          applyRouting()
          if (shouldUseCommunicationFallback(am)) scheduleReassertion()
        }
      }
    audioDeviceCallback = callback
    am.registerAudioDeviceCallback(callback, mainHandler)

    registerCommunicationDeviceListener(am)
    registerBroadcastReceiver()
    am.registerAudioPlaybackCallback(playbackCallback, mainHandler)
    // Read active call state now so restarting during a call never overrides its route.
    isPhoneCallActive = phoneCallNow(am)
    isVoiceInputActive = isVoiceInput(am.activeRecordingConfigurations)
    am.registerAudioRecordingCallback(recordingCallback, mainHandler)
    AudioOutputRoute.setFallbackStateListener(fallbackStateListener)
    AudioNotes.note(am)

    isMonitoring = true
    rememberOutputs(am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList())
    updateSpeakerDeviceConnected()
    applyRouting()
    if (shouldUseCommunicationFallback(am)) scheduleReassertion()
  }

  private fun phoneCallNow(am: AudioManager): Boolean {
    val state =
      try {
        @Suppress("DEPRECATION") context.getSystemService(TelephonyManager::class.java)?.callState
      } catch (_: SecurityException) {
        null
      }
    if (state != null) return state != TelephonyManager.CALL_STATE_IDLE
    return am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_RINGTONE
  }

  /** Re-evaluates direct routing and engages the Android 12+ fallback only when needed. */
  fun applyRouting() {
    if (!isSupported()) return
    val am = audioManager ?: return
    if (stepsAside) {
      mainHandler.removeCallbacks(screenOffStopRunnable)
      AudioOutputRoute.setPreferredDevice(null)
      stopKeepAlive()
      clearDeviceRouting(am)
      return
    }

    val directTarget = directTargetDevice(am)
    AudioOutputRoute.setPreferredDevice(directTarget)

    val fallbackDevice = fallbackCommunicationDevice(am)
    if (fallbackDevice == null) {
      mainHandler.removeCallbacks(reassertionRunnable)
      mainHandler.removeCallbacks(screenOffStopRunnable)
      stopKeepAlive()
      clearDeviceRouting(am)
      return
    }
    if (!isScreenInteractive && keepAliveTrack == null) {
      mainHandler.removeCallbacks(reassertionRunnable)
      return
    }

    Log.i(TAG, "Applying fallback communication routing for target: $currentTarget")
    startKeepAlive(fallbackDevice)
    setDeviceRouting(am, fallbackDevice)
  }

  /**
   * Resolves the output sink for direct [AudioTrack.setPreferredDevice] routing, or null to let
   * Android route by default. Supports phone speaker as well as wired, USB, and Bluetooth media
   * outputs without entering call mode.
   */
  private fun directTargetDevice(am: AudioManager): AudioDeviceInfo? =
    when (val target = currentTarget) {
      is AudioTarget.SystemDefault -> null
      is AudioTarget.PhoneSpeaker ->
        if (findExternalDevice(am) != null) findOutputSpeakerDevice(am) else null
      is AudioTarget.AnyExternal -> findExternalOutputDevice(am)
      is AudioTarget.SpecificDevice ->
        findSpecificOutputDevice(am, target) ?: findExternalOutputDevice(am)
    }

  /**
   * Returns the communication device for the Android 12+ fallback when direct track routing cannot
   * cover playback (e.g. Low-latency audio off, cross-process TTS, or HAL mismatch), or null when
   * fallback is unnecessary or unsupported. Never selects Bluetooth to avoid triggering HFP/SCO.
   */
  private fun fallbackCommunicationDevice(am: AudioManager): AudioDeviceInfo? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val commTarget = getTargetAudioDevice()
    val useFallback =
      shouldUseCommunicationFallback(
        sdkInt = Build.VERSION.SDK_INT,
        hasTarget = commTarget != null,
        lowLatencyEnabled = isLowLatencyAudioEnabled(),
        fallbackNeeded = AudioOutputRoute.isFallbackNeeded(),
      )
    return if (useFallback) commTarget else null
  }

  private fun shouldUseCommunicationFallback(am: AudioManager?): Boolean =
    am != null && !stepsAside && fallbackCommunicationDevice(am) != null

  private fun isLowLatencyAudioEnabled(): Boolean {
    return try {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      prefs.getBoolean(
        FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY,
        FailoverTextToSpeech.lowLatencyAudioDefault(context),
      )
    } catch (_: RuntimeException) {
      true
    }
  }

  private fun externalDevice(am: AudioManager, target: AudioTarget): AudioDeviceInfo? =
    when (target) {
      is AudioTarget.AnyExternal -> findExternalDevice(am)
      is AudioTarget.SpecificDevice -> findSpecificDevice(am, target) ?: findExternalDevice(am)
      else -> null
    }

  /**
   * Fast check invoked before speech or auditory feedback so direct routing stays synchronized and
   * any active Android 12+ fallback is restored if Android dropped it.
   */
  fun ensureRouting() {
    if (!isSupported()) return
    if (currentTarget == AudioTarget.SystemDefault || stepsAside) return
    val am = audioManager ?: return
    val now = SystemClock.uptimeMillis()
    if (now - lastEnsureRoutingTimeMs < 500 &&
      (keepAliveTrack != null || !shouldUseCommunicationFallback(am))) {
      return
    }
    lastEnsureRoutingTimeMs = now

    AudioOutputRoute.setPreferredDevice(directTargetDevice(am))

    if (!shouldUseCommunicationFallback(am)) {
      if (keepAliveTrack != null || communicationDeviceSetByUs) {
        stopKeepAlive()
        clearDeviceRouting(am)
      }
      return
    }
    if (!isScreenInteractive) {
      mainHandler.removeCallbacks(screenOffStopRunnable)
      mainHandler.postDelayed(screenOffStopRunnable, SCREEN_OFF_SPEECH_GRACE_MS)
    }
    ensureRoutingInternal(force = false)
  }

  private fun ensureRoutingInternal(force: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    if (currentTarget == AudioTarget.SystemDefault || stepsAside) return
    val am = audioManager ?: return

    val targetDevice = fallbackCommunicationDevice(am)
    if (targetDevice == null) {
      if (isRoutingActive || keepAliveTrack != null || communicationDeviceSetByUs) {
        stopKeepAlive()
        clearDeviceRouting(am)
      }
      return
    }
    if (keepAliveTrack == null || keepAliveTrack?.playState != AudioTrack.PLAYSTATE_PLAYING) {
      startKeepAlive(targetDevice)
    }
    val currentComm = runCatching { am.communicationDevice }.getOrNull()
    if (
      force ||
        currentComm == null ||
        currentComm.id != targetDevice.id ||
        !accessibilityAudioGoesToTarget(am, targetDevice)
    ) {
      Log.i(
        TAG,
        "ensureRoutingInternal: resetting communication device to ${targetDevice.productName} (was: ${currentComm?.productName})",
      )
      setDeviceRouting(am, targetDevice)
    } else {
      isRoutingActive = true
    }
  }

  /**
   * On Android 13+, verifies where Android routes accessibility audio so silent fallback drops are
   * caught. Returns true when the answer cannot be determined.
   */
  private fun accessibilityAudioGoesToTarget(am: AudioManager, targetDevice: AudioDeviceInfo): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return try {
      val attrs =
        AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build()
      val devices = am.getAudioDevicesForAttributes(attrs)
      if (devices.isEmpty()) return true
      val onSpeaker = devices.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
      if (targetDevice.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) onSpeaker else !onSpeaker
    } catch (e: Exception) {
      Log.w(TAG, "getAudioDevicesForAttributes failed", e)
      true
    }
  }

  /**
   * Keeps playback marked active in AudioDeviceBroker during the Android 12+ fallback so the
   * 6-second idle check does not drop the communication route. Uses zero-filled PCM at default
   * volume because setVolume(0f) marks the track muted and inactive in PlaybackActivityMonitor.
   */
  private fun startKeepAlive(device: AudioDeviceInfo? = null) {
    if (keepAliveTrack != null) {
      if (device != null) {
        try {
          keepAliveTrack?.preferredDevice = device
        } catch (e: Exception) {
          Log.w(TAG, "Failed to set preferredDevice on existing keepAliveTrack", e)
        }
      }
      return
    }
    try {
      val sampleRate = 16000
      val channelConfig = AudioFormat.CHANNEL_OUT_MONO
      val audioFormat = AudioFormat.ENCODING_PCM_16BIT
      val minBufferSize =
        AudioTrack.getMinBufferSize(sampleRate, channelConfig, audioFormat).coerceAtLeast(1024)
      val silentBuffer = ByteArray(minBufferSize)

      val audioAttributes =
        AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build()

      val format =
        AudioFormat.Builder()
          .setSampleRate(sampleRate)
          .setChannelMask(channelConfig)
          .setEncoding(audioFormat)
          .build()

      val track =
        AudioTrack.Builder()
          .setAudioAttributes(audioAttributes)
          .setAudioFormat(format)
          .setBufferSizeInBytes(minBufferSize)
          .setTransferMode(AudioTrack.MODE_STATIC)
          .build()

      val written = track.write(silentBuffer, 0, silentBuffer.size)
      if (written > 0) {
        val frameCount = silentBuffer.size / 2
        track.setLoopPoints(0, frameCount, -1)
      }
      if (device != null) {
        track.preferredDevice = device
      }
      track.play()
      keepAliveTrack = track
      setRouteForced(true)
      Log.i(TAG, "Fallback keep-alive audio track started (playState=${track.playState})")
    } catch (e: Exception) {
      Log.e(TAG, "Failed to start keep-alive audio track", e)
    }
  }

  private fun stopKeepAlive() {
    val track = keepAliveTrack ?: return
    keepAliveTrack = null
    setRouteForced(false)
    try {
      if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
        track.stop()
      }
      track.release()
      Log.i(TAG, "Fallback keep-alive audio track stopped")
    } catch (e: Exception) {
      Log.e(TAG, "Error stopping keep-alive audio track", e)
    }
  }

  /**
   * Forces the accessibility audio stream only while the Android 12+ communication fallback runs,
   * because AudioDeviceBroker only aligns STRATEGY_ACCESSIBILITY with the communication device.
   */
  private fun setRouteForced(forced: Boolean) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    if (prefs.getBoolean(FailoverTextToSpeech.PREF_ROUTE_FORCED_KEY, false) != forced) {
      prefs.edit().putBoolean(FailoverTextToSpeech.PREF_ROUTE_FORCED_KEY, forced).apply()
    }
  }

  /** Schedules staggered re-assertion passes while Bluetooth profile handshakes settle. */
  fun scheduleReassertion() {
    if (!shouldUseCommunicationFallback(audioManager)) return
    mainHandler.removeCallbacks(reassertionRunnable)
    mainHandler.post(reassertionRunnable.also { reassertionStep = 0 })
  }

  private fun registerCommunicationDeviceListener(am: AudioManager) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val listener =
        AudioManager.OnCommunicationDeviceChangedListener { device ->
          Log.i(
            TAG,
            "OnCommunicationDeviceChangedListener: ${device?.productName} (type ${device?.type})",
          )
          handleCommunicationDeviceChanged(device)
        }
      communicationDeviceListener = listener
      val executor = ContextCompat.getMainExecutor(context)
      am.addOnCommunicationDeviceChangedListener(executor, listener)
    }
  }

  private fun unregisterCommunicationDeviceListener(am: AudioManager) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      (communicationDeviceListener as? AudioManager.OnCommunicationDeviceChangedListener)?.let {
        am.removeOnCommunicationDeviceChangedListener(it)
      }
      communicationDeviceListener = null
    }
  }

  private fun handleCommunicationDeviceChanged(device: AudioDeviceInfo?) {
    val am = audioManager ?: return
    val targetDevice = fallbackCommunicationDevice(am) ?: return
    if (device == null || device.id != targetDevice.id) {
      Log.i(
        TAG,
        "System altered communication device to ${device?.productName}, re-asserting ${targetDevice.productName}",
      )
      isRoutingActive = false
      setDeviceRouting(am, targetDevice)
      scheduleReassertion()
    } else {
      isRoutingActive = true
    }
  }

  private fun registerBroadcastReceiver() {
    if (eventReceiver != null) return
    val filter =
      IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_SCREEN_OFF)
        addAction(Intent.ACTION_USER_PRESENT)
        addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
        addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        addAction(ACTION_A2DP_CONNECTION_STATE_CHANGED)
        addAction(ACTION_HEADSET_CONNECTION_STATE_CHANGED)
        addAction(ACTION_LE_AUDIO_CONNECTION_STATE_CHANGED)
        addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
      }
    val receiver =
      object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
          val action = intent?.action ?: return
          Log.i(TAG, "Broadcast received: $action for currentTarget: $currentTarget")

          if (action == TelephonyManager.ACTION_PHONE_STATE_CHANGED) {
            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
            isPhoneCallActive =
              (state == TelephonyManager.EXTRA_STATE_RINGING ||
                state == TelephonyManager.EXTRA_STATE_OFFHOOK)
            if (isPhoneCallActive) {
              AudioOutputRoute.setPreferredDevice(null)
              stopKeepAlive()
              audioManager?.let { clearDeviceRouting(it) }
            } else {
              applyRouting()
            }
            return
          }

          if (action == Intent.ACTION_SCREEN_OFF) {
            isScreenInteractive = false
            mainHandler.removeCallbacks(reassertionRunnable)
            mainHandler.removeCallbacks(screenOffStopRunnable)
            if (keepAliveTrack != null || communicationDeviceSetByUs) {
              mainHandler.postDelayed(screenOffStopRunnable, SCREEN_OFF_KEEP_ALIVE_GRACE_MS)
            }
            return
          }
          if (action == Intent.ACTION_SCREEN_ON || action == Intent.ACTION_USER_PRESENT) {
            isScreenInteractive = true
            mainHandler.removeCallbacks(screenOffStopRunnable)
            applyRouting()
            if (shouldUseCommunicationFallback(audioManager)) {
              scheduleReassertion()
            }
            return
          }

          updateSpeakerDeviceConnected()
          applyRouting()
          if (isScreenInteractive && shouldUseCommunicationFallback(audioManager)) {
            scheduleReassertion()
          }
        }
      }
    eventReceiver = receiver
    try {
      ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
      Log.i(TAG, "Registered screen, Bluetooth, and telephony broadcast receiver")
    } catch (e: Exception) {
      Log.e(TAG, "Failed to register broadcast receiver", e)
    }
  }

  private fun unregisterBroadcastReceiver() {
    eventReceiver?.let {
      try {
        context.unregisterReceiver(it)
      } catch (e: Exception) {
        Log.e(TAG, "Failed to unregister broadcast receiver", e)
      }
      eventReceiver = null
    }
  }

  /** Shuts down the router, clearing device overrides and unregistering callbacks. */
  fun shutdown() {
    AudioOutputRoute.setFallbackStateListener(null)
    AudioOutputRoute.setPreferredDevice(null)
    stopKeepAlive()
    val am = audioManager
    if (am != null) {
      audioDeviceCallback?.let { am.unregisterAudioDeviceCallback(it) }
      unregisterCommunicationDeviceListener(am)
      am.unregisterAudioPlaybackCallback(playbackCallback)
      am.unregisterAudioRecordingCallback(recordingCallback)
      clearDeviceRouting(am)
    }
    unregisterBroadcastReceiver()
    try {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      prefs.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
    } catch (e: Exception) {
      Log.e(TAG, "Failed to unregister prefChangeListener", e)
    }
    mainHandler.removeCallbacksAndMessages(null)
    audioDeviceCallback = null
    isMonitoring = false
    isRoutingActive = false
    if (instance == this) {
      instance = null
    }
  }

  /**
   * The output eligible for [AudioManager.setCommunicationDevice] fallback, or null for System
   * default and Bluetooth outputs.
   */
  fun getTargetAudioDevice(): AudioDeviceInfo? {
    val am = audioManager ?: return null
    return when (val target = currentTarget) {
      is AudioTarget.SystemDefault -> null
      is AudioTarget.PhoneSpeaker -> speakerToForce(am)
      is AudioTarget.AnyExternal,
      is AudioTarget.SpecificDevice -> externalDevice(am, target)?.takeUnless { isBluetooth(it.type) }
    }
  }

  private fun setDeviceRouting(am: AudioManager, device: AudioDeviceInfo) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val success =
      try {
        am.setCommunicationDevice(device)
      } catch (e: RuntimeException) {
        Log.w(TAG, "setCommunicationDevice rejected ${device.productName} (type ${device.type})", e)
        false
      }
    isRoutingActive = success
    if (success) communicationDeviceSetByUs = true
    Log.i(TAG, "setCommunicationDevice(${device.productName} - type ${device.type}): $success")
  }

  private fun clearDeviceRouting(am: AudioManager) {
    isRoutingActive = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && communicationDeviceSetByUs) {
      try {
        am.clearCommunicationDevice()
      } catch (e: RuntimeException) {
        Log.w(TAG, "clearCommunicationDevice() failed", e)
      }
      communicationDeviceSetByUs = false
      Log.i(TAG, "clearCommunicationDevice() executed")
    }
  }

  /**
   * The built-in speaker sink for direct [AudioTrack.setPreferredDevice] routing.
   */
  private fun findOutputSpeakerDevice(am: AudioManager): AudioDeviceInfo? =
    am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
      .find { it.isSink && it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

  /**
   * The phone speaker for communication fallback. Never returns the earpiece so audio cannot stick
   * there when the speaker is momentarily absent.
   */
  @VisibleForTesting
  fun findSpeakerDevice(am: AudioManager): AudioDeviceInfo? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val speaker =
        runCatching { am.availableCommunicationDevices }
          .getOrDefault(emptyList())
          .find { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
      if (speaker != null) return speaker
    }
    return findOutputSpeakerDevice(am)
  }

  private fun speakerToForce(am: AudioManager): AudioDeviceInfo? =
    if (findExternalDevice(am) != null) findSpeakerDevice(am) else null

  private fun updateSpeakerDeviceConnected(): Boolean {
    val am = audioManager ?: return false
    val connected =
      speakerDevices.isNotEmpty() &&
        SpeakerDevices.anyChosen(
          am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { isExternalDevice(it) }
            .map { getDeviceDisplayName(it, context) },
          speakerDevices,
        )
    if (connected == speakerDeviceConnected) return false
    speakerDeviceConnected = connected
    Log.i(TAG, "Output chosen for the phone speaker ${if (connected) "connected" else "gone"}")
    return true
  }

  private fun rememberOutputs(devices: List<AudioDeviceInfo>) {
    val names = devices.filter { isExternalDevice(it) }.map { getDeviceDisplayName(it, context) }
    if (names.isEmpty()) return
    try {
      SpeakerDevices.remember(SharedPreferencesUtils.getSharedPreferences(context), context, names)
    } catch (e: RuntimeException) {
      Log.w(TAG, "Could not remember audio outputs", e)
    }
  }

  /** External sink for direct track routing, preferring media profiles (A2DP/LE Audio) over SCO. */
  private fun findExternalOutputDevice(am: AudioManager): AudioDeviceInfo? =
    am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
      .filter { isExternalDevice(it) }
      .minByOrNull { deviceOutputPriority(it.type) }

  /** Specific external sink for direct track routing, preferring media profiles over SCO. */
  private fun findSpecificOutputDevice(
    am: AudioManager,
    target: AudioTarget.SpecificDevice,
  ): AudioDeviceInfo? {
    val outputs =
      am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .filter { isExternalDevice(it) }
        .sortedBy { deviceOutputPriority(it.type) }
    return outputs.find { dev ->
      target.type != 0 &&
        target.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO &&
        dev.type == target.type &&
        getDeviceDisplayName(dev, context).equals(target.name, ignoreCase = true)
    }
      ?: outputs.find { dev ->
        getDeviceDisplayName(dev, context).equals(target.name, ignoreCase = true)
      }
      ?: outputs.find { dev ->
        dev.productName?.toString()?.equals(target.name, ignoreCase = true) == true
      }
  }

  @VisibleForTesting
  fun findExternalDevice(am: AudioManager): AudioDeviceInfo? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val commDevices = runCatching { am.availableCommunicationDevices }.getOrDefault(emptyList())
      val ext = commDevices.find { isExternalDevice(it) }
      if (ext != null) return ext
    }
    return findExternalOutputDevice(am)
  }

  @VisibleForTesting
  fun findSpecificDevice(am: AudioManager, target: AudioTarget.SpecificDevice): AudioDeviceInfo? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val commDevices =
        runCatching { am.availableCommunicationDevices }
          .getOrDefault(emptyList())
          .filter { isExternalDevice(it) }
      val commMatch =
        commDevices.find { dev ->
          (target.type == 0 || dev.type == target.type) &&
            getDeviceDisplayName(dev, context).equals(target.name, ignoreCase = true)
        }
          ?: commDevices.find { dev ->
            getDeviceDisplayName(dev, context).equals(target.name, ignoreCase = true)
          }
          ?: commDevices.find { dev ->
            dev.productName?.toString()?.equals(target.name, ignoreCase = true) == true
          }
      if (commMatch != null) return commMatch
    }

    val allDevices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { isExternalDevice(it) }
    return allDevices.find { dev ->
      (target.type == 0 || dev.type == target.type) &&
        getDeviceDisplayName(dev, context).equals(target.name, ignoreCase = true)
    }
      ?: allDevices.find { dev ->
        getDeviceDisplayName(dev, context).equals(target.name, ignoreCase = true)
      }
      ?: allDevices.find { dev ->
        dev.productName?.toString()?.equals(target.name, ignoreCase = true) == true
      }
  }

  companion object {
    private const val TAG = "AudioDeviceRouter"
    /** Minimum Android API level where Karsa can route speech to a chosen audio output. */
    const val MIN_SDK = Build.VERSION_CODES.R
    private const val SCREEN_OFF_KEEP_ALIVE_GRACE_MS = 4_000L
    private const val SCREEN_OFF_SPEECH_GRACE_MS = 8_000L
    private val REASSERTION_DELAYS_MS = longArrayOf(150L, 300L, 500L, 800L, 1200L, 2000L)
    private const val ACTION_A2DP_CONNECTION_STATE_CHANGED =
      "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED"
    private const val ACTION_HEADSET_CONNECTION_STATE_CHANGED =
      "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED"
    private const val ACTION_LE_AUDIO_CONNECTION_STATE_CHANGED =
      "android.bluetooth.action.LE_AUDIO_CONNECTION_STATE_CHANGED"

    @Volatile
    @JvmStatic
    var instance: AudioDeviceRouter? = null
      private set

    /** Whether this Android version supports choosing a custom audio output for speech. */
    @JvmStatic fun isSupported(): Boolean = isSupported(Build.VERSION.SDK_INT)

    @VisibleForTesting @JvmStatic fun isSupported(sdkInt: Int): Boolean = sdkInt >= MIN_SDK

    /**
     * Whether output routing depends on Low-latency audio because Android's communication-device
     * fallback API is not available on this OS version (Android 11 only).
     */
    @JvmStatic fun needsLowLatencyAudio(): Boolean = needsLowLatencyAudio(Build.VERSION.SDK_INT)

    @VisibleForTesting
    @JvmStatic
    fun needsLowLatencyAudio(sdkInt: Int): Boolean = sdkInt == Build.VERSION_CODES.R

    /**
     * Whether the Android 12+ [AudioManager.setCommunicationDevice] fallback should engage.
     */
    @VisibleForTesting
    @JvmStatic
    fun shouldUseCommunicationFallback(
      sdkInt: Int,
      hasTarget: Boolean,
      lowLatencyEnabled: Boolean,
      fallbackNeeded: Boolean,
    ): Boolean = sdkInt >= Build.VERSION_CODES.S && hasTarget && (!lowLatencyEnabled || fallbackNeeded)

    /** Lower rank is preferred when a Bluetooth headset exposes both A2DP/LE Audio and SCO. */
    @VisibleForTesting
    @JvmStatic
    fun deviceOutputPriority(type: Int): Int =
      when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_HEARING_AID -> 0
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> 1
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 3
        else -> 2
      }

    @VisibleForTesting
    @JvmStatic
    fun isVoiceInput(configs: List<AudioRecordingConfiguration>?): Boolean =
      configs.orEmpty().any {
        it.clientAudioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION ||
          it.clientAudioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION
      }

    /**
     * Whether [type] is a Bluetooth output. Bluetooth devices are routed via
     * [AudioTrack.setPreferredDevice] instead of [AudioManager.setCommunicationDevice] so they stay
     * out of HFP/SCO call mode.
     */
    @VisibleForTesting
    @JvmStatic
    fun isBluetooth(type: Int): Boolean =
      when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> true
        else -> false
      }

    fun isExternalDevice(device: AudioDeviceInfo): Boolean {
      if (!device.isSink) return false
      return when (device.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_HEARING_AID -> true
        else -> false
      }
    }

    fun getDeviceDisplayName(device: AudioDeviceInfo, context: Context): String {
      val productName = device.productName?.toString()?.trim()
      if (
        !productName.isNullOrEmpty() &&
          !productName.equals("null", ignoreCase = true) &&
          !productName.equals("unknown", ignoreCase = true)
      ) {
        return productName
      }
      return when (device.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST ->
          context.getString(R.string.value_audio_output_device_bluetooth_default)
        AudioDeviceInfo.TYPE_WIRED_HEADSET ->
          context.getString(R.string.value_audio_output_device_wired_headset)
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES ->
          context.getString(R.string.value_audio_output_device_wired_headphones)
        AudioDeviceInfo.TYPE_USB_HEADSET ->
          context.getString(R.string.value_audio_output_device_usb_headset)
        AudioDeviceInfo.TYPE_USB_DEVICE ->
          context.getString(R.string.value_audio_output_device_usb_device)
        else -> context.getString(R.string.value_audio_output_device_bluetooth_or_wired)
      }
    }

    @JvmStatic
    fun outputChoices(context: Context): List<Pair<String, String>> {
      val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
      val devices = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: emptyArray()
      return outputChoices(context, devices.filter { isExternalDevice(it) })
    }

    private fun outputChoices(
      context: Context,
      externalDevices: List<AudioDeviceInfo>,
    ): List<Pair<String, String>> {
      val choices = mutableListOf<Pair<String, String>>()
      choices.add(
        AudioTarget.VALUE_DEFAULT to context.getString(R.string.value_audio_output_device_default)
      )
      choices.add(
        AudioTarget.VALUE_SPEAKER to context.getString(R.string.value_audio_output_device_speaker)
      )
      val seenNames = mutableSetOf<String>()
      for (dev in externalDevices.sortedBy { deviceOutputPriority(it.type) }) {
        val displayName = getDeviceDisplayName(dev, context)
        if (seenNames.add(displayName)) {
          choices.add(AudioTarget.deviceValue(dev.type, displayName) to displayName)
        }
      }
      return choices
    }

    @JvmStatic
    fun updatePreference(preference: ListPreference, context: Context) {
      val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
      val connectedDevices =
        audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: emptyArray()
      val externalDevices = connectedDevices.filter { isExternalDevice(it) }

      val choices = outputChoices(context, externalDevices)
      val entries = choices.map { it.second }
      val entryValues = choices.map { it.first }

      preference.entries = entries.toTypedArray<CharSequence>()
      preference.entryValues = entryValues.toTypedArray<CharSequence>()

      val currentValue = preference.value
      val currentTarget = AudioTarget.parse(currentValue)
      val summaryText =
        when (currentTarget) {
          is AudioTarget.SystemDefault ->
            context.getString(R.string.value_audio_output_device_default)
          is AudioTarget.PhoneSpeaker ->
            context.getString(R.string.value_audio_output_device_speaker)
          is AudioTarget.SpecificDevice -> {
            val matchIndex =
              entryValues.indexOfFirst {
                it == currentValue || it.endsWith(":${currentTarget.name}")
              }
            if (matchIndex >= 0) {
              entries[matchIndex]
            } else {
              "${currentTarget.name} (${context.getString(R.string.value_audio_output_device_disconnected)})"
            }
          }
          is AudioTarget.AnyExternal -> {
            if (externalDevices.isNotEmpty()) {
              getDeviceDisplayName(externalDevices.first(), context)
            } else {
              context.getString(R.string.value_audio_output_device_default)
            }
          }
        }
      preference.summary = summaryText
    }
  }
}
