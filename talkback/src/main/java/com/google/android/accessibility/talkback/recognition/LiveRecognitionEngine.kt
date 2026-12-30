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

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.actor.gemini.SentenceStreamBuffer
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager
import com.google.android.accessibility.talkback.actor.gemini.local.ModelStage
import com.google.android.accessibility.talkback.actor.gemini.local.ModelTranslation
import com.google.android.accessibility.talkback.actor.gemini.local.OnDeviceAiSettings
import com.google.android.accessibility.talkback.actor.gemini.progress.DefaultProgressToneProvider
import com.google.android.accessibility.talkback.actor.gemini.progress.ProgressTonePlayer
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.monitor.RecentUserInput
import com.google.android.accessibility.utils.ocr.LanguageTextRecognizer
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * Shared Live recognition engine used by both [LiveRecognitionActivity] (with camera preview) and
 * headless mode in [LiveRecognition] (without a window or preview).
 */
internal class LiveRecognitionEngine(
  context: Context,
  private val lifecycleOwner: LifecycleOwner,
  private val surfaceProvider: (() -> Preview.SurfaceProvider?)?,
  private val callbacks: Callbacks,
) {
  interface Callbacks {
    fun isRunningAllowed(): Boolean = true
    fun isDictating(): Boolean = false
    fun onStateChanged(enabled: Set<RecognitionMode>) {}
    fun onStatus(textRes: Int) {}
    fun onStatusText(text: String) {}
    fun onTorchChanged(available: Boolean, lit: Boolean) {}
    fun onActiveTransition(active: Boolean) {}
    fun onPlaySound(resId: Int) = LiveRecognition.playSound(resId)
    fun onSpeak(text: String, interrupt: Boolean) = LiveRecognition.speak(text, interrupt)
  }

  private val app: Application = context.applicationContext as Application
  private val prefs = SharedPreferencesUtils.getSharedPreferences(app)
  private val enabled = mutableSetOf<RecognitionMode>()
  private val handler = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private val processing = AtomicBoolean(false)
  private val announcements = RecognitionAnnouncements()
  private val pendingResults = linkedMapOf<String, Pair<String, Long>>()
  private val recognizer by lazy { LanguageTextRecognizer(app) }
  private var recognizerUsed = false
  @Volatile private var describer: FrameDescriber? = null
  private var cameraProvider: ProcessCameraProvider? = null
  private var analysis: ImageAnalysis? = null
  private var preview: Preview? = null
  private var cameraState: LiveData<CameraState>? = null
  private var question = prefs.getString(LiveRecognition.QUESTION_PREF, null).orEmpty()
  @Volatile private var modelQuestion = ""
  private var bridge: ModelTranslation.Bridge? = null
  private var bridgeReady = false
  @Volatile private var requestModes = emptySet<RecognitionMode>()
  @Volatile private var generation = 0
  private var wasRunning = false
  private val hasFlash =
    app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)
  private val sensors by lazy { app.getSystemService(SensorManager::class.java) }
  private var lightListener: SensorEventListener? = null
  private val lightTone = LightTonePlayer()
  private val exposure = CameraExposure()
  private var torchCamera: Camera? = null
  private var manualTorch: Boolean? = null
  private var dark = false
  private var torchLit = false
  private var lightModes = false
  private var torchListener: SensorEventListener? = null
  private var spokenLight: Int? = null
  private var pendingLight: Int? = null
  private val speakLight = Runnable {
    pendingLight?.let {
      spokenLight = it
      pendingLight = null
      speak(app.getString(LightLevels.LABELS[it]), false)
    }
  }

  private val runningCheck = object : Runnable {
    override fun run() {
      if (!callbacks.isRunningAllowed() || enabled.isEmpty()) return
      if (!TalkBackService.isServiceActive() || PauseController.isPaused()) {
        stopRecognition()
        return
      }
      speakPendingResult()
      handler.postDelayed(this, CHECK_INTERVAL_MS)
    }
  }

  fun isEnabled(mode: RecognitionMode): Boolean = mode in enabled

  fun enabledModes(): Set<RecognitionMode> = enabled.toSet()

  fun isActive(): Boolean = enabled.isNotEmpty()

  fun currentQuestion(): String = question

  fun hasCameraOpen(): Boolean = torchCamera != null

  fun isTorchLit(): Boolean = torchLit

  fun usesCamera(): Boolean = enabled.any { it.usesCamera }

  fun isPointAbove(): Boolean =
    prefs.getString(LiveRecognition.POINT_DIRECTION_PREF, LiveRecognition.POINT_ABOVE) !=
      LiveRecognition.POINT_BELOW

  fun setPointAbove(above: Boolean) {
    prefs.edit {
      putString(
        LiveRecognition.POINT_DIRECTION_PREF,
        if (above) LiveRecognition.POINT_ABOVE else LiveRecognition.POINT_BELOW,
      )
    }
  }

  fun setQuestion(text: String): String {
    val value = text.trim()
    val changed = value != question
    question = value
    prefs.edit {
      if (value.isEmpty()) remove(LiveRecognition.QUESTION_PREF)
      else putString(LiveRecognition.QUESTION_PREF, value)
    }
    if (changed) {
      announcements.forget(SOURCE_AI)
      pendingResults.remove(SOURCE_AI)
      TalkBackService.getInstance()
        ?.speechController
        ?.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION)
      updateModelQuestion()
    }
    LogUtils.d(TAG, "Question, %d characters", value.length)
    return value
  }

  fun questionState(): String =
    if (question.isEmpty()) app.getString(R.string.live_recognition_ask_none)
    else app.getString(R.string.live_recognition_ask_question, question)

  /** Turns [mode] on or off without prompting for permissions or consent. */
  fun toggle(mode: RecognitionMode) {
    if (mode in enabled) {
      enabled.remove(mode)
      reconcile()
      speakMode(mode)
      return
    }
    if (mode == RecognitionMode.LIGHT && sensors?.getDefaultSensor(Sensor.TYPE_LIGHT) == null) {
      callbacks.onStateChanged(enabledModes())
      report(R.string.live_recognition_no_light_sensor)
      return
    }
    if (mode == RecognitionMode.ASK) {
      question = prefs.getString(LiveRecognition.QUESTION_PREF, null).orEmpty()
    }
    if (mode.usesAi) {
      val backend = AiBackend.of(app, prefs)
      if (backend == AiBackend.NONE) {
        callbacks.onStateChanged(enabledModes())
        report(R.string.ai_service_not_set_up)
        return
      }
      if (
        backend == AiBackend.GEMINI &&
          GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY).isBlank()
      ) {
        callbacks.onStateChanged(enabledModes())
        report(R.string.gemini_model_needs_key)
        return
      }
    }
    enabled.add(mode)
    reconcile()
    speakMode(mode)
    if (mode == RecognitionMode.ASK) speak(questionState(), false)
  }

  /** Turns [modes] back on (for example after returning from a permission prompt). */
  fun restore(modes: Set<RecognitionMode>) {
    if (!enabled.containsAll(modes)) {
      enabled.addAll(modes)
      reconcile()
    }
  }

  fun skipResult() {
    TalkBackService.getInstance()?.speechController?.interrupt(false)
    speakPendingResult(ignoreRecentInput = true)
  }

  fun stopRecognition() {
    enabled.clear()
    reconcile()
  }

  fun toggleTorch() {
    if (torchCamera == null) {
      callbacks.onTorchChanged(available = false, lit = false)
      return
    }
    manualTorch = !torchLit
    updateTorchSensor()
    applyTorch()
    speakTorch(true)
  }

  fun onAutoTorchChanged(checked: Boolean) {
    prefs.edit { putBoolean(LiveTorch.AUTO_PREF, checked) }
    if (!checked) dark = false
    updateTorchSensor()
    applyTorch()
  }

  fun close() {
    stopRecognition()
    stopTorchSensor()
    lightTone.stop()
    describer?.close()
    if (recognizerUsed) recognizer.close()
    worker.shutdown()
  }

  /** Invalidates old OCR/network callbacks before replacing the enabled modes or camera. */
  private fun reconcile() {
    val token = ++generation
    LogUtils.i(TAG, "Modes: %s", enabled)
    stopLight()
    stopTorchSensor()
    if (torchLit) torchCamera?.cameraControl?.enableTorch(false)
    torchLit = false
    torchCamera = null
    val light = !LiveTorch.allowsAuto(enabled)
    if (light && !lightModes) manualTorch = null
    lightModes = light
    lightTone.stop()
    TalkBackService.getInstance()
      ?.speechController
      ?.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION)
    describer?.close()
    describer = null
    bridge = null
    bridgeReady = false
    modelQuestion = ""
    requestModes = emptySet()
    cameraState?.removeObservers(lifecycleOwner)
    cameraState = null
    analysis?.clearAnalyzer()
    val bound = listOfNotNull(preview, analysis).toTypedArray()
    if (bound.isNotEmpty()) cameraProvider?.unbind(*bound)
    analysis = null
    preview = null
    announcements.clear()
    pendingResults.clear()
    callbacks.onStateChanged(enabledModes())
    handler.removeCallbacks(runningCheck)
    val running = callbacks.isRunningAllowed() && enabled.isNotEmpty()
    if (!running || enabled.none { it.usesCamera }) {
      manualTorch = null
      dark = false
    }
    callbacks.onTorchChanged(available = torchCamera != null, lit = torchLit)
    if (running != wasRunning) {
      wasRunning = running
      callbacks.onActiveTransition(running)
      callbacks.onPlaySound(
        if (running) R.raw.live_recognition_started else R.raw.live_recognition_stopped
      )
    }
    if (!running) {
      callbacks.onStatus(R.string.live_recognition_camera_off)
      return
    }
    handler.post(runningCheck)
    if (RecognitionMode.LIGHT in enabled) startLight()
    if (RecognitionMode.LIGHT_TONE in enabled) lightTone.start()
    if (enabled.none { it.usesCamera }) {
      callbacks.onStatus(R.string.live_recognition_camera_off)
      return
    }
    callbacks.onStatus(R.string.live_recognition_camera_on)
    if (enabled.any { it.usesAi }) {
      describer = createDescriber(token)
      updateModelQuestion()
    }
    startCamera(token)
  }

  private fun updateModelQuestion() {
    val value = question
    val translation = bridge
    modelQuestion = if (bridgeReady && translation == null) value else ""
    applyQuestion()
    if (!bridgeReady || translation == null || value.isEmpty()) return
    val token = generation
    translation.toEnglish(value) { english ->
      if (generation != token || question != value) return@toEnglish
      modelQuestion = english
      applyQuestion()
    }
  }

  private fun applyQuestion() {
    requestModes =
      if (describer == null) emptySet() else RecognitionMode.aiRequests(enabled, modelQuestion)
    if (RecognitionMode.ASK in enabled) describer?.restart()
  }

  private fun startLight() {
    val manager = sensors ?: return
    val sensor = manager.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
    val listener =
      object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
          val spoken = spokenLight
          val level = LightLevels.level(event.values[0], spoken)
          if (spoken == null) {
            spokenLight = level
            speak(app.getString(LightLevels.LABELS[level]), false)
          } else if (level == spoken) {
            pendingLight = null
            handler.removeCallbacks(speakLight)
          } else if (level != pendingLight) {
            pendingLight = level
            handler.removeCallbacks(speakLight)
            handler.postDelayed(speakLight, LIGHT_SETTLE_MS)
          }
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
      }
    if (manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)) {
      lightListener = listener
    }
  }

  private fun stopLight() {
    lightListener?.let { sensors?.unregisterListener(it) }
    lightListener = null
    handler.removeCallbacks(speakLight)
    spokenLight = null
    pendingLight = null
  }

  private fun applyTorch() {
    val target = torchCamera ?: return
    val auto = prefs.getBoolean(LiveTorch.AUTO_PREF, false) && LiveTorch.allowsAuto(enabled)
    val lit = LiveTorch.isLit(manualTorch, auto, dark)
    if (lit == torchLit) return
    torchLit = lit
    target.cameraControl.enableTorch(lit)
    callbacks.onTorchChanged(available = true, lit = torchLit)
  }

  private fun updateTorchSensor() {
    val follows =
      torchCamera != null &&
        manualTorch == null &&
        LiveTorch.allowsAuto(enabled) &&
        prefs.getBoolean(LiveTorch.AUTO_PREF, false)
    if (!follows) {
      stopTorchSensor()
      return
    }
    if (torchListener != null) return
    val manager = sensors ?: return
    val sensor = manager.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
    val listener =
      object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
          if (torchListener !== this || event.values.isEmpty()) return
          val now = LiveTorch.isDark(event.values[0], dark)
          if (now == dark) return
          dark = now
          val wasLit = torchLit
          applyTorch()
          if (torchLit != wasLit) speakTorch(false)
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
      }
    if (manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)) {
      torchListener = listener
    }
  }

  private fun stopTorchSensor() {
    torchListener?.let { sensors?.unregisterListener(it) }
    torchListener = null
  }

  private fun createDescriber(token: Int): FrameDescriber? {
    val language = Locale.getDefault().toLanguageTag()
    val onResult = { text: String -> if (generation == token) announceResult(SOURCE_AI, text) }
    fun stopAi(message: String?) {
      if (generation != token) return
      enabled.removeAll { it.usesAi }
      reconcile()
      if (message != null) report(message)
    }
    val backend = AiBackend.of(app, prefs)
    bridgeReady = backend != AiBackend.ON_DEVICE
    return when (backend) {
      AiBackend.GEMINI -> {
        callbacks.onStatus(R.string.live_recognition_connecting)
        GeminiLiveSession(
          GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY),
          language,
          onReady = {
            if (generation == token) callbacks.onStatus(R.string.live_recognition_camera_on)
          },
          onResult = onResult,
          onFailure = { stopAi(app.getString(it)) },
        )
      }
      AiBackend.ON_DEVICE, AiBackend.SERVICE -> {
        val questions = LiveRecognition.imageQuestions(app)
        val onDevice = backend == AiBackend.ON_DEVICE
        val plain = onDevice && AiBackend.usesPlainPrompts(app)
        val tones = recognitionTones(onDevice)
        val stageListener = Consumer<ModelStage> { tones.onStage(it) }
        questions.setStageListener(stageListener)
        if (onDevice) {
          ModelTranslation.prepare(app) {
            if (generation == token) {
              bridge = it
              bridgeReady = true
              updateModelQuestion()
            }
          }
        }
        var skipNextAiResult = false
        val requests =
          RequestDescriber(
            prompt = { modes, above, asked ->
              val answerLanguage = if (bridge != null) ModelTranslation.ENGLISH else language
              if (plain) GeminiLiveProtocol.plainPrompt(modes, above, answerLanguage, asked)
              else GeminiLiveProtocol.imagePrompt(modes, above, answerLanguage, asked)
            },
            ask = { prompt, jpeg, done ->
              val translation = bridge
              val streamBuffer =
                if (!onDevice && translation == null) SentenceStreamBuffer() else null
              var streamedAny = false
              tones.onRequest()
              questions.ask(
                prompt,
                jpeg,
                onChunk = { delta ->
                  if (
                    streamBuffer == null ||
                      generation != token ||
                      !callbacks.isRunningAllowed() ||
                      callbacks.isDictating() ||
                      PauseController.isPaused()
                  ) {
                    return@ask
                  }
                  val sentences = streamBuffer.append(delta)
                  for (sentence in sentences) {
                    if (RecognitionAnnouncements.isNone(sentence)) continue
                    if (!streamedAny) {
                      val speech = TalkBackService.getInstance()?.speechController
                      val canSpeakNow =
                        speech != null && !speech.isSpeaking && !RecentUserInput.isRecent()
                      if (
                        canSpeakNow &&
                          announcements.shouldSpeak(
                            SOURCE_AI,
                            sentence,
                            SystemClock.elapsedRealtime(),
                          )
                      ) {
                        streamedAny = true
                        tones.onRequestEnd(true)
                        callbacks.onStatusText(streamBuffer.fullText())
                        speak(sentence, false)
                      }
                    } else {
                      callbacks.onStatusText(streamBuffer.fullText())
                      speak(sentence, false)
                    }
                  }
                },
              ) { answer, failure ->
                if (!streamedAny) tones.onRequestEnd(answer != null)
                if (streamedAny) {
                  val tail = streamBuffer?.flush()
                  if (
                    !tail.isNullOrEmpty() &&
                      !RecognitionAnnouncements.isNone(tail) &&
                      generation == token &&
                      callbacks.isRunningAllowed() &&
                      !callbacks.isDictating() &&
                      !PauseController.isPaused()
                  ) {
                    callbacks.onStatusText(streamBuffer?.fullText().orEmpty())
                    speak(tail, false)
                  }
                  skipNextAiResult = true
                  done(answer, failure)
                  return@ask
                }
                if (answer == null || translation == null || RecognitionAnnouncements.isNone(answer)) {
                  done(answer, failure)
                } else {
                  translation.fromEnglish(answer) { done(it, null) }
                }
              }
            },
            cancel = questions::cancel,
            minIntervalMs = if (onDevice) 0 else GeminiLiveSession.REQUEST_INTERVAL_MS,
            maxResultAgeMs = REQUEST_MAX_RESULT_AGE_MS,
            onResult = { text ->
              if (skipNextAiResult) {
                skipNextAiResult = false
              } else {
                onResult(text)
              }
            },
            onFailure = { stopAi(it?.userMessage(app)) },
          )
        object : FrameDescriber by requests {
          override fun close() {
            requests.close()
            tones.close()
            questions.setStageListener(null)
          }
        }
      }
      AiBackend.NONE -> {
        enabled.removeAll { it.usesAi }
        callbacks.onStateChanged(enabledModes())
        report(R.string.ai_service_not_set_up)
        null
      }
    }
  }

  private fun recognitionTones(onDevice: Boolean): RecognitionTones {
    val models = LocalModelManager.get(app)
    val player =
      ProgressTonePlayer(
        DefaultProgressToneProvider(),
        { tone ->
          TalkBackService.getInstance()
            ?.feedbackReturner
            ?.returnFeedback(Performance.EVENT_ID_UNTRACKED, tone.tone)
        },
        {
          if (onDevice) TimeUnit.SECONDS.toMillis(OnDeviceAiSettings.timeoutSeconds(prefs).toLong())
          else SERVICE_TONES_MS
        },
        {},
      )
    return RecognitionTones(RecognitionTones.PlayerTones(player)) {
      !onDevice || models.isModelLoaded()
    }
  }

  private fun startCamera(token: Int) {
    val future = ProcessCameraProvider.getInstance(app)
    future.addListener(
      {
        if (generation != token || !callbacks.isRunningAllowed()) return@addListener
        try {
          val provider = future.get()
          cameraProvider = provider
          val resolvedSurface = surfaceProvider?.invoke()
          val newPreview =
            if (resolvedSurface != null) {
              Preview.Builder().build().also { it.setSurfaceProvider(resolvedSurface) }
            } else {
              null
            }
          val light = RecognitionMode.LIGHT_TONE in enabled
          val newAnalysis =
            ImageAnalysis.Builder()
              .setResolutionSelector(
                ResolutionSelector.Builder()
                  .setResolutionStrategy(
                    ResolutionStrategy(
                      Size(1280, 720),
                      ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    )
                  )
                  .build()
              )
              .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
              .also { if (light) readExposure(it) }
              .build()
          val text = RecognitionMode.TEXT in enabled
          val colors = if (RecognitionMode.COLORS in enabled) ColorSampler() else null
          val colorAnnouncer = ColorAnnouncer()
          var lastFrame = -FRAME_INTERVAL_MS
          var lastLight = -LIGHT_TONE_INTERVAL_MS
          var lastColors = -COLOR_INTERVAL_MS
          newAnalysis.setAnalyzer(worker) { frame ->
            var took = false
            try {
              if (generation != token) return@setAnalyzer
              val now = SystemClock.elapsedRealtime()
              if (light && now - lastLight >= LIGHT_TONE_INTERVAL_MS) {
                lastLight = now
                measureLight(frame)
              }
              if (colors != null && now - lastColors >= COLOR_INTERVAL_MS) {
                lastColors = now
                measureColors(frame, colors, colorAnnouncer, token, now)
              }
              val ai = requestModes.isNotEmpty() && describer?.canRequest() == true
              val textReady = text && now - lastFrame >= FRAME_INTERVAL_MS
              if (!(textReady || ai) || !processing.compareAndSet(false, true)) {
                return@setAnalyzer
              }
              took = true
              if (textReady) lastFrame = now
              val raw = frame.toBitmap()
              val rotation = frame.imageInfo.rotationDegrees
              val bitmap =
                if (rotation == 0) raw
                else
                  Bitmap.createBitmap(
                      raw,
                      0,
                      0,
                      raw.width,
                      raw.height,
                      Matrix().apply { postRotate(rotation.toFloat()) },
                      true,
                    )
                    .also { raw.recycle() }
              val jpeg =
                if (!ai) null
                else
                  ByteArrayOutputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)
                    Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP)
                  }
              handler.post { processFrame(bitmap, jpeg, textReady, token, now) }
            } catch (e: Throwable) {
              LogUtils.e(TAG, "Frame failed: %s", e.javaClass.simpleName)
              if (took) processing.set(false)
              handler.post { if (generation == token) cameraFailed() }
            } finally {
              frame.close()
            }
          }
          preview = newPreview
          analysis = newAnalysis
          val camera =
            if (newPreview != null) {
              provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                newPreview,
                newAnalysis,
              )
            } else {
              provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                newAnalysis,
              )
            }
          if (hasFlash && camera.cameraInfo.hasFlashUnit()) {
            torchCamera = camera
            applyTorch()
            updateTorchSensor()
            callbacks.onTorchChanged(available = true, lit = torchLit)
          }
          cameraState = camera.cameraInfo.cameraState
          cameraState?.observe(lifecycleOwner) { state ->
            if (generation != token) return@observe
            if (state.error != null) {
              LogUtils.e(TAG, "Camera error %d", state.error!!.code)
              cameraFailed()
            } else if (state.type == CameraState.Type.OPEN && torchLit) {
              camera.cameraControl.enableTorch(true)
            }
          }
        } catch (e: Exception) {
          LogUtils.e(TAG, "Camera not started: %s", e.javaClass.simpleName)
          if (generation == token) cameraFailed()
        }
      },
      ContextCompat.getMainExecutor(app),
    )
  }

  @OptIn(markerClass = [ExperimentalCamera2Interop::class])
  private fun readExposure(builder: ImageAnalysis.Builder) {
    Camera2Interop.Extender(builder).setSessionCaptureCallback(exposure)
  }

  private fun measureLight(frame: ImageProxy) {
    if (frame.format != ImageFormat.YUV_420_888) return
    val plane = frame.planes.firstOrNull() ?: return
    val mean =
      LightToneLevel.meanLinear(
        plane.buffer,
        frame.width,
        frame.height,
        plane.rowStride,
        plane.pixelStride,
      )
    if (mean < 0f) return
    lightTone.setLevel(
      LightToneLevel.level(mean, exposure.exposureNs, exposure.iso, exposure.aperture)
    )
  }

  private fun measureColors(
    frame: ImageProxy,
    sampler: ColorSampler,
    announcer: ColorAnnouncer,
    token: Int,
    now: Long,
  ) {
    if (frame.format != ImageFormat.YUV_420_888) return
    val planes = frame.planes
    if (planes.size < 3) return
    val result =
      sampler.measure(
        planes[0].buffer,
        planes[0].rowStride,
        planes[0].pixelStride,
        planes[1].buffer,
        planes[2].buffer,
        planes[1].rowStride,
        planes[1].pixelStride,
        frame.width,
        frame.height,
      )
    val spoken = announcer.update(result, now)
    if (spoken == ColorAnnouncer.NOTHING) return
    handler.post {
      if (generation == token) announceResult(SOURCE_COLORS, ColorNames.describe(app, spoken))
    }
  }

  private fun cameraFailed() {
    stopRecognition()
    report(R.string.live_recognition_camera_error)
  }

  private fun processFrame(
    bitmap: Bitmap,
    jpeg: String?,
    runText: Boolean,
    token: Int,
    capturedAt: Long,
  ) {
    fun release() {
      bitmap.recycle()
      processing.set(false)
    }
    if (generation != token || !callbacks.isRunningAllowed()) {
      release()
      return
    }
    val modes = requestModes
    if (jpeg != null && modes.isNotEmpty()) {
      describer?.describe(jpeg, modes, isPointAbove(), modelQuestion)
    }
    if (!runText || RecognitionMode.TEXT !in enabled) {
      release()
      return
    }
    try {
      recognizerUsed = true
      recognizer
        .process(bitmap, 0)
        .addOnSuccessListener { result ->
          LogUtils.v(
            TAG,
            "Text, %d characters, %d ms after the frame",
            result.text.length,
            SystemClock.elapsedRealtime() - capturedAt,
          )
          if (
            generation == token &&
              SystemClock.elapsedRealtime() - capturedAt <= GeminiLiveSession.MAX_RESULT_AGE_MS
          ) {
            announceResult(SOURCE_TEXT, result.text.take(MAX_TEXT_LENGTH))
          }
        }
        .addOnFailureListener { e ->
          LogUtils.e(TAG, "Text recognition failed: %s", e.javaClass.simpleName)
          if (generation == token) {
            enabled.remove(RecognitionMode.TEXT)
            reconcile()
            report(R.string.live_recognition_ocr_error)
          }
        }
        .addOnCompleteListener { release() }
    } catch (_: Exception) {
      release()
      enabled.remove(RecognitionMode.TEXT)
      reconcile()
      report(R.string.live_recognition_ocr_error)
    }
  }

  private fun announceResult(source: String, text: String) {
    if (!callbacks.isRunningAllowed() || enabled.isEmpty() || PauseController.isPaused()) return
    pendingResults[source] = text to SystemClock.elapsedRealtime()
    speakPendingResult()
  }

  private fun speakPendingResult(ignoreRecentInput: Boolean = false) {
    if (
      !callbacks.isRunningAllowed() ||
        enabled.isEmpty() ||
        PauseController.isPaused() ||
        pendingResults.isEmpty()
    ) {
      return
    }
    if (callbacks.isDictating()) return
    val speech = TalkBackService.getInstance()?.speechController ?: return
    if (speech.isSpeaking || (!ignoreRecentInput && RecentUserInput.isRecent())) {
      LogUtils.v(TAG, "Result waits: speaking=%s", speech.isSpeaking)
      return
    }
    val now = SystemClock.elapsedRealtime()
    val iterator = pendingResults.iterator()
    while (iterator.hasNext()) {
      val (source, result) = iterator.next()
      iterator.remove()
      val age = now - result.second
      if (
        age <= GeminiLiveSession.MAX_RESULT_AGE_MS &&
          (source == SOURCE_COLORS || announcements.shouldSpeak(source, result.first, now))
      ) {
        LogUtils.d(TAG, "Speaking %s result, %d ms after it came", source, age)
        callbacks.onStatusText(result.first)
        speak(result.first, false)
        return
      }
      LogUtils.d(TAG, "Dropped %s result, %d characters, %d ms old", source, result.first.length, age)
    }
  }

  private fun speakMode(mode: RecognitionMode) =
    speak(
      app.getString(
        R.string.live_recognition_mode_state,
        app.getString(mode.label),
        app.getString(if (mode in enabled) R.string.value_on else R.string.value_off),
      ),
      true,
    )

  private fun speakTorch(interrupt: Boolean) =
    speak(
      app.getString(
        R.string.live_recognition_mode_state,
        app.getString(R.string.live_recognition_torch),
        app.getString(if (torchLit) R.string.value_on else R.string.value_off),
      ),
      interrupt,
    )

  private fun report(message: Int) = report(app.getString(message))
  private fun report(message: String) {
    callbacks.onStatusText(message)
    speak(message, true)
  }

  private fun speak(text: String, interrupt: Boolean) = callbacks.onSpeak(text, interrupt)

  companion object {
    private const val SOURCE_TEXT = "text"
    private const val SOURCE_AI = "ai"
    private const val SOURCE_COLORS = "colors"
    private const val REQUEST_MAX_RESULT_AGE_MS = 30_000L
    private const val SERVICE_TONES_MS = 35_000L
    private const val FRAME_INTERVAL_MS = 1_000L
    private const val CHECK_INTERVAL_MS = 150L
    private const val LIGHT_SETTLE_MS = 1000L
    private const val LIGHT_TONE_INTERVAL_MS = 50L
    private const val COLOR_INTERVAL_MS = 200L
    private const val JPEG_QUALITY = 70
    private const val MAX_TEXT_LENGTH = 1_200
    private const val TAG = "LiveRecognition"
  }
}
