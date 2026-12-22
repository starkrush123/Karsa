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

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.preference.ListPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.report.AudioNotes
import com.google.android.accessibility.talkback.shizuku.ShizukuCommand
import com.google.android.accessibility.talkback.shizuku.ShizukuGrants
import com.google.android.accessibility.talkback.shizuku.ShizukuShell
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.ValueSteps
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Routes Karsa's accessibility audio to a chosen output on Android 13+ through Shizuku.
 *
 * Applies Android's preferred device for `STRATEGY_ACCESSIBILITY` via
 * [ShizukuCommand.SET_ACCESSIBILITY_AUDIO_OUTPUT], which covers both Low-latency audio and
 * standard TTS playback without entering call mode. Forces Karsa speech and sounds onto the
 * accessibility audio usage while a custom output is active so they follow the chosen strategy.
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
  private val mainHandler = Handler(Looper.getMainLooper())
  private var appliedArgument: String? = null
  private var applyGeneration: Int = 0
  private var lastRetryMs: Long = 0L

  @Volatile private var speakerDevices: Set<String> = emptySet()
  @Volatile private var speakerDeviceConnected = false

  private val shizukuStateListener: () -> Unit = {
    if (isMonitoring) {
      applyRouting()
    }
  }

  private val playbackCallback =
    object : AudioManager.AudioPlaybackCallback() {
      override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
        audioManager?.let { AudioNotes.note(it, playing = configs.orEmpty()) }
      }
    }

  private val recordingCallback =
    object : AudioManager.AudioRecordingCallback() {
      override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
        audioManager?.let { AudioNotes.note(it, recording = configs.orEmpty()) }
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
          }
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
      applyRouting()
    }
  }

  /** Starts listening for audio device and Shizuku state changes and applies initial routing. */
  fun startMonitoring() {
    if (isMonitoring) return
    val am = audioManager ?: return

    try {
      am.registerAudioPlaybackCallback(playbackCallback, mainHandler)
      am.registerAudioRecordingCallback(recordingCallback, mainHandler)
      AudioNotes.note(am)
    } catch (e: RuntimeException) {
      Log.w(TAG, "Could not register audio playback/recording callbacks", e)
    }

    val callback =
      object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
          rememberOutputs(addedDevices?.toList().orEmpty())
          updateSpeakerDeviceConnected()
          applyRouting()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
          updateSpeakerDeviceConnected()
          applyRouting()
        }
      }
    audioDeviceCallback = callback
    try {
      am.registerAudioDeviceCallback(callback, mainHandler)
    } catch (e: RuntimeException) {
      Log.w(TAG, "Could not register audio device callback", e)
      audioDeviceCallback = null
    }

    isMonitoring = true
    runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }
      .onSuccess(::rememberOutputs)
    updateSpeakerDeviceConnected()

    if (isSupported(context)) {
      ShizukuGrants.addStateListener(context, shizukuStateListener)
      applyRouting()
    }
  }

  /** Applies the current target to Android's accessibility audio strategy via Shizuku. */
  fun applyRouting(force: Boolean = false) {
    if (!isSupported(context)) {
      setRouteForced(false)
      return
    }
    val desiredArg = desiredStrategyArgument()
    if (!ShizukuShell.isAllowed()) {
      appliedArgument = null
      setRouteForced(false)
      return
    }
    if (!force && desiredArg.isEmpty() && appliedArgument.isNullOrEmpty()) {
      setRouteForced(false)
      return
    }
    if (!force && desiredArg == appliedArgument) {
      setRouteForced(desiredArg.isNotEmpty())
      return
    }

    val requestGen = ++applyGeneration
    val targetArg = desiredArg
    setRouteForced(targetArg.isNotEmpty())
    ShizukuShell.run(context, ShizukuCommand.SET_ACCESSIBILITY_AUDIO_OUTPUT, targetArg) { worked ->
      if (requestGen != applyGeneration) return@run
      if (worked) {
        appliedArgument = targetArg
        Log.i(TAG, "Applied accessibility audio output: '${targetArg.ifEmpty { "default" }}'")
      } else {
        appliedArgument = null
        if (targetArg.isNotEmpty()) {
          setRouteForced(false)
        }
        Log.w(TAG, "Failed to apply accessibility audio output: '${targetArg.ifEmpty { "default" }}'")
      }
    }
  }

  /** Retries applying a pending custom route once Shizuku is allowed. */
  fun ensureRouting() {
    if (!isSupported(context) || appliedArgument != null) return
    if (desiredStrategyArgument().isEmpty() || !ShizukuShell.isAllowed()) return
    val now = SystemClock.uptimeMillis()
    if (now - lastRetryMs < RETRY_COOLDOWN_MS) return
    lastRetryMs = now
    applyRouting()
  }

  /** Shuts down the router, clearing any active strategy override and unregistering callbacks. */
  fun shutdown() {
    ShizukuGrants.removeStateListener(shizukuStateListener)
    val am = audioManager
    if (am != null) {
      audioDeviceCallback?.let { runCatching { am.unregisterAudioDeviceCallback(it) } }
      runCatching { am.unregisterAudioPlaybackCallback(playbackCallback) }
      runCatching { am.unregisterAudioRecordingCallback(recordingCallback) }
    }
    try {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      prefs.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
    } catch (e: Exception) {
      Log.e(TAG, "Failed to unregister prefChangeListener", e)
    }
    applyGeneration++
    setRouteForced(false)
    val hadOverride = !appliedArgument.isNullOrEmpty()
    appliedArgument = null
    if (hadOverride && isSupported(context) && ShizukuShell.isAllowed()) {
      ShizukuShell.run(context, ShizukuCommand.SET_ACCESSIBILITY_AUDIO_OUTPUT, "") {}
    }
    mainHandler.removeCallbacksAndMessages(null)
    audioDeviceCallback = null
    isMonitoring = false
    if (instance == this) {
      instance = null
    }
  }

  private fun desiredStrategyArgument(): String {
    val target = currentTarget
    val connectedExternal =
      when (target) {
        AudioTarget.SystemDefault,
        AudioTarget.PhoneSpeaker -> null
        AudioTarget.AnyExternal -> audioManager?.let(::findExternalOutputDevice)?.let(::deviceSpecPair)
        is AudioTarget.SpecificDevice ->
          audioManager?.let { findSpecificOutputDevice(it, target) }?.let(::deviceSpecPair)
      }
    return strategyArgument(target, connectedExternal)
  }

  private fun deviceSpecPair(device: AudioDeviceInfo): Pair<Int, String> {
    val rawName = device.productName?.toString()?.trim().takeUnless { it.isNullOrEmpty() }
    return device.type to (rawName ?: getDeviceDisplayName(device, context))
  }

  /**
   * Forces speech and feedback onto `USAGE_ASSISTANCE_ACCESSIBILITY` while a custom output is
   * active so they follow `STRATEGY_ACCESSIBILITY` even if Speech volume is set to Media.
   */
  private fun setRouteForced(forced: Boolean) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    if (prefs.getBoolean(FailoverTextToSpeech.PREF_ROUTE_FORCED_KEY, false) != forced) {
      prefs.edit().putBoolean(FailoverTextToSpeech.PREF_ROUTE_FORCED_KEY, forced).apply()
    }
  }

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

  private fun findExternalOutputDevice(am: AudioManager): AudioDeviceInfo? =
    am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
      .filter { isExternalDevice(it) }
      .minByOrNull { deviceOutputPriority(it.type) }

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

  companion object {
    private const val TAG = "AudioDeviceRouter"
    /** Minimum Android API level where Karsa routes accessibility audio via Shizuku. */
    const val MIN_SDK = Build.VERSION_CODES.TIRAMISU
    private const val RETRY_COOLDOWN_MS = 5_000L

    @Volatile
    @JvmStatic
    var instance: AudioDeviceRouter? = null
      private set

    /** Whether this device and build can route accessibility audio through Shizuku. */
    @JvmStatic
    fun isSupported(context: Context): Boolean =
      isSupported(Build.VERSION.SDK_INT, ShizukuShell.isAvailable(context))

    @VisibleForTesting
    @JvmStatic
    fun isSupported(sdkInt: Int, shizukuAvailable: Boolean): Boolean =
      sdkInt >= MIN_SDK && shizukuAvailable

    /** Maps [target] and any resolved [connectedExternal] device to the Shizuku strategy argument. */
    @VisibleForTesting
    @JvmStatic
    fun strategyArgument(target: AudioTarget, connectedExternal: Pair<Int, String>?): String =
      when (target) {
        AudioTarget.SystemDefault -> ""
        AudioTarget.PhoneSpeaker -> AudioTarget.VALUE_SPEAKER
        AudioTarget.AnyExternal,
        is AudioTarget.SpecificDevice ->
          connectedExternal?.let { AudioTarget.deviceValue(it.first, it.second) } ?: ""
      }

    /** Lower rank is preferred when a Bluetooth headset exposes both A2DP/LE Audio and SCO. */
    @SuppressLint("InlinedApi")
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

    @SuppressLint("InlinedApi")
    @JvmStatic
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

    @SuppressLint("InlinedApi")
    @JvmStatic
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
