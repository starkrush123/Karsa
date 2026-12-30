/*
 * Copyright 2026 SandFly contributors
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

package com.google.android.accessibility.talkback.recognition

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.gemini.AiService
import com.google.android.accessibility.talkback.actor.gemini.AiUse
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.actor.gemini.ImageQuestions
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.gestures.GestureManifold
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import java.lang.ref.WeakReference

/** Connects the Live recognition reading control and commands to windowed or headless execution. Main thread only. */
object LiveRecognition {
  private const val COMMAND_PREFIX = "LIVE_RECOGNITION_"

  /** The value of the command that stops recognition. */
  const val STOP_COMMAND = COMMAND_PREFIX + "STOP"

  /** Runs Live recognition without opening a window, camera preview, or controls. */
  const val HEADLESS_PREF = "pref_live_recognition_headless"

  /** Whether Point and Speak reads above or below the fingertip. */
  const val POINT_DIRECTION_PREF = "pref_live_recognition_point_direction"
  const val POINT_ABOVE = "above"
  const val POINT_BELOW = "below"

  /** Question sent with each frame when Ask mode is enabled. */
  const val QUESTION_PREF = "pref_live_recognition_question"

  /** Whether the user agreed to camera images being sent to Gemini. */
  const val CLOUD_CONSENT_PREF = "pref_live_recognition_cloud_consent"

  /** Prefix of the key recording consent to send camera images to a custom AI service host. */
  const val SERVICE_CONSENT_PREF = "pref_live_recognition_consent_"

  private val mainHandler = Handler(Looper.getMainLooper())
  private var activity = WeakReference<LiveRecognitionActivity>(null)
  private var selected = RecognitionMode.SCENES
  private var questions: ImageQuestions? = null
  private var headlessLifecycle: HeadlessLifecycleOwner? = null
  private var headlessEngine: LiveRecognitionEngine? = null

  private class HeadlessLifecycleOwner : LifecycleOwner {
    private val registry = LifecycleRegistry(this).apply {
      currentState = Lifecycle.State.CREATED
    }
    override val lifecycle: Lifecycle get() = registry

    fun setActive(active: Boolean) {
      if (registry.currentState == Lifecycle.State.DESTROYED) return
      registry.currentState = if (active) Lifecycle.State.RESUMED else Lifecycle.State.CREATED
    }

    fun destroy() {
      registry.currentState = Lifecycle.State.DESTROYED
    }
  }

  /** Asks the on-device model or the AI service in use. One for the process, as it has threads. */
  internal fun imageQuestions(context: Context): ImageQuestions =
    questions ?: ImageQuestions(context) { speak(it, interrupt = true) }.also { questions = it }

  /**
   * Speaks [text] even while other audio plays, as the user turned recognition on. Without
   * [interrupt], it waits for speech that is going on, and can be stopped with the other results.
   */
  internal fun speak(text: String, interrupt: Boolean) {
    TalkBackService.getInstance()?.speechController?.speak(
      text,
      Performance.EVENT_ID_UNTRACKED,
      SpeechController.SpeakOptions.create()
        .setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)
        .setUtteranceGroup(
          if (interrupt) SpeechController.UTTERANCE_GROUP_DEFAULT
          else SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION
        )
        .setQueueMode(
          if (interrupt) SpeechController.QUEUE_MODE_INTERRUPT else SpeechController.QUEUE_MODE_QUEUE
        ),
    )
  }

  /** Plays a Live recognition cue through the active sound theme pipeline. */
  internal fun playSound(resId: Int) {
    TalkBackService.getInstance()?.feedbackController?.playAuditory(resId, Performance.EVENT_ID_UNTRACKED)
  }

  @JvmStatic
  fun isHeadless(prefs: SharedPreferences): Boolean = prefs.getBoolean(HEADLESS_PREF, false)

  /** Returns whether [mode] needs a one-time camera permission or AI consent dialog before running headlessly. */
  internal fun needsSetup(context: Context, prefs: SharedPreferences, mode: RecognitionMode): Boolean {
    if (
      mode.usesCamera &&
        context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
    ) {
      return true
    }
    if (mode.usesAi) {
      val backend = AiBackend.of(context, prefs)
      if (
        backend == AiBackend.GEMINI &&
          GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY).isNotBlank() &&
          !prefs.getBoolean(CLOUD_CONSENT_PREF, false)
      ) {
        return true
      }
      if (backend == AiBackend.SERVICE) {
        val host = AiService.host(prefs, AiUse.DESCRIPTIONS)
        if (!prefs.getBoolean(SERVICE_CONSENT_PREF + host, false)) {
          return true
        }
      }
    }
    return false
  }

  // Uses the rear camera only.
  @SuppressLint("UnsupportedChromeOsCameraSystemFeature")
  @JvmStatic fun isSupported(context: Context): Boolean =
    !FormFactorUtils.isAndroidWear() &&
      !FormFactorUtils.isAndroidTv() &&
      context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)

  internal fun isModeEnabled(mode: RecognitionMode): Boolean =
    activity.get()?.isEnabled(mode) == true || headlessEngine?.isEnabled(mode) == true

  @JvmStatic fun selection(context: Context): String = context.getString(
    R.string.live_recognition_mode_state,
    context.getString(selected.label),
    context.getString(if (isModeEnabled(selected)) R.string.value_on else R.string.value_off),
  )

  @JvmStatic fun step(context: Context, forward: Boolean): String {
    selected = selected.step(forward)
    return selection(context)
  }

  @JvmStatic fun toggle(context: Context) = toggle(context, selected)

  private fun toggle(context: Context, mode: RecognitionMode) {
    val current = activity.get()
    if (current != null) {
      if (current.canUseRotor()) current.toggle(mode)
      return
    }
    val appContext = context.applicationContext
    val prefs = SharedPreferencesUtils.getSharedPreferences(appContext)
    if (isHeadless(prefs)) {
      val engine = headlessEngine
      if (engine != null && engine.isEnabled(mode)) {
        engine.toggle(mode)
        if (!engine.isActive()) headlessLifecycle?.setActive(false)
        return
      }
      if (needsSetup(appContext, prefs, mode)) {
        appContext.startActivity(
          Intent(appContext, LiveRecognitionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(LiveRecognitionActivity.EXTRA_MODE, mode.name)
            .putExtra(LiveRecognitionActivity.EXTRA_SETUP_ONLY, true)
        )
        return
      }
      ensureHeadlessEngine(appContext).toggle(mode)
      if (headlessEngine?.isActive() == true) {
        headlessLifecycle?.setActive(true)
      } else {
        headlessLifecycle?.setActive(false)
      }
      return
    }
    appContext.startActivity(
      Intent(appContext, LiveRecognitionActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(LiveRecognitionActivity.EXTRA_MODE, mode.name)
    )
  }

  internal fun startHeadlessAfterSetup(context: Context, mode: RecognitionMode) {
    val appContext = context.applicationContext
    mainHandler.post {
      if (activity.get() != null) return@post
      val prefs = SharedPreferencesUtils.getSharedPreferences(appContext)
      if (!isHeadless(prefs) || needsSetup(appContext, prefs, mode)) return@post
      val engine = ensureHeadlessEngine(appContext)
      if (!engine.isEnabled(mode)) {
        engine.toggle(mode)
      }
      headlessLifecycle?.setActive(engine.isActive())
    }
  }

  private fun ensureHeadlessEngine(context: Context): LiveRecognitionEngine {
    headlessEngine?.let { return it }
    val owner = HeadlessLifecycleOwner().also { headlessLifecycle = it }
    return LiveRecognitionEngine(
        context = context,
        lifecycleOwner = owner,
        surfaceProvider = null,
        callbacks =
          object : LiveRecognitionEngine.Callbacks {
            override fun isRunningAllowed(): Boolean = TalkBackService.isServiceActive()

            override fun onActiveTransition(active: Boolean) {
              owner.setActive(active)
            }
          },
      )
      .also { headlessEngine = it }
  }

  internal fun stopHeadless(): Boolean {
    val engine = headlessEngine ?: return false
    val wasActive = engine.isActive()
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { stopHeadless() }
      return wasActive
    }
    engine.close()
    headlessEngine = null
    headlessLifecycle?.destroy()
    headlessLifecycle = null
    return wasActive
  }

  /** Stops recognition and closes its screen if open. Returns false when nothing was running. */
  @JvmStatic fun stop(): Boolean {
    val current = activity.get()
    if (current != null) {
      current.stopAndFinish()
      return true
    }
    return stopHeadless()
  }

  /** Returns the value of the command that turns [mode] on or off. */
  fun commandOf(mode: RecognitionMode): String = COMMAND_PREFIX + mode.name

  internal fun modeOfCommand(value: String): RecognitionMode? =
    RecognitionMode.entries.firstOrNull { commandOf(it) == value }

  /** Whether [value] is the value of a Live recognition command. */
  @JvmStatic fun isCommand(value: String): Boolean =
    value == STOP_COMMAND || modeOfCommand(value) != null

  /** Runs the Live recognition command [value]. Returns false when it did nothing. */
  @JvmStatic fun runCommand(context: Context, value: String): Boolean {
    if (value == STOP_COMMAND) return stop()
    toggle(context, modeOfCommand(value) ?: return false)
    return true
  }

  @JvmStatic fun onGesture(gestureId: Int): Boolean {
    val current = activity.get()
    if (current != null) {
      if (!current.canUseRotor()) return false
      return when (gestureId) {
        AccessibilityService.GESTURE_2_FINGER_SINGLE_TAP -> {
          current.skipResult()
          true
        }
        GestureManifold.GESTURE_2_FINGER_SCRUB -> {
          current.stopAndFinish()
          true
        }
        else -> false
      }
    }
    val engine = headlessEngine ?: return false
    if (!engine.isActive()) return false
    return when (gestureId) {
      AccessibilityService.GESTURE_2_FINGER_SINGLE_TAP -> {
        engine.skipResult()
        true
      }
      GestureManifold.GESTURE_2_FINGER_SCRUB -> {
        stopHeadless()
        true
      }
      else -> false
    }
  }

  internal fun attach(value: LiveRecognitionActivity) {
    // Release any headless camera session before the activity binds its own.
    stopHeadless()
    activity = WeakReference(value)
  }

  internal fun detach(value: LiveRecognitionActivity) {
    if (activity.get() === value) activity.clear()
  }
}
