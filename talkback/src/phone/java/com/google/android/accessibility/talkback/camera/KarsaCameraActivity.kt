/*
 * Copyright 2026 Karsa contributors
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

package com.google.android.accessibility.talkback.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.text.InputType
import android.util.Rational
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionSessionConfig
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.recognition.TextBox
import com.google.android.accessibility.utils.mlkit.MlKitHelper
import com.google.android.accessibility.utils.ocr.LanguageTextRecognizer
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Accessible camera activity supporting Selfie & Group, Object & Scene, Document Scan,
 * Pro Manual, and Video modes with iPhone-style adjustable controls and hybrid processing.
 */
class KarsaCameraActivity : ComponentActivity() {
  private val handler = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private val shutterSound = MediaActionSound()
  private val prefs by lazy { KarsaCameraPrefs.prefs(this) }
  private val feedback by lazy { CameraFeedbackController(this) }
  private val sensors by lazy { getSystemService(SensorManager::class.java) }
  private val textRecognizer by lazy { LanguageTextRecognizer(this) }
  private val objectDetector by lazy { OnDeviceObjectDetector(this) }
  private val framingSession = FramingSessionController()

  private var textRecognizerUsed = false
  private var cameraProvider: ProcessCameraProvider? = null
  private var extensionsManager: ExtensionsManager? = null
  private var discovered: DiscoveredCameras? = null
  private var activeCamera: Camera? = null
  private var previewUseCase: Preview? = null
  private var imageCaptureUseCase: ImageCapture? = null
  private var analysisUseCase: ImageAnalysis? = null
  private var videoCaptureUseCase: VideoCapture<Recorder>? = null
  private var activeRecording: Recording? = null
  private var recordingStartedAtMs = 0L
  private var activeExtensionMode: Int = ExtensionMode.NONE

  private var currentMode: CameraMode = CameraMode.SELFIE_GROUP
  private var visibleModes: List<CameraMode> = defaultVisibleModes()
  private var lastZoomStepMode: ZoomStepMode? = null
  private var useFrontCamera: Boolean = false
  private var lensStops: List<CameraLensOption> = emptyList()
  private var selectedStopIndex: Int = 0
  private var availableProcessingModes: List<ProcessingModeOption> = listOf(ProcessingModeOption.NONE)
  private var activeProcessingOption: ProcessingModeOption = ProcessingModeOption.AUTO
  private var activeFlashOption: FlashOption = FlashOption.AUTO
  private var activeTimerOption: TimerOption = TimerOption.OFF
  private var activeAspectRatio: AspectRatioOption = AspectRatioOption.RATIO_4_3
  private var targetObjectLabel: String? = null

  // Pro Manual state.
  private var isoSteps: List<Int?> = listOf(null)
  private var shutterSteps: List<Long?> = listOf(null)
  private var focusSteps: List<Float?> = listOf(null)
  private var evRangeMin = 0
  private var evRangeMax = 0
  private var evStepFloat = 1f / 3f
  private var selectedIsoIndex = 0
  private var selectedShutterIndex = 0
  private var selectedFocusIndex = 0
  private var selectedEvIndex = 0
  private var selectedWbIndex = 0
  private var rawJpegEnabled = false
  private var rawSupported = false

  // Runtime flags and sensor state.
  private var bindingGeneration = 0
  @Volatile private var analysisGeneration = 0
  private val frameBusy = AtomicBoolean(false)
  private var isCapturing = false
  private var isRecording = false
  private var isStartingRecording = false
  private var torchOn = false
  private var lastUltraWideHintMs = 0L
  private var permissionRefused = false
  private var gravityListener: SensorEventListener? = null
  private var gyroListener: SensorEventListener? = null
  private var lightListener: SensorEventListener? = null
  private var orientationListener: OrientationEventListener? = null
  private var deviceRotation: Int = Surface.ROTATION_0
  @Volatile private var currentRollDeg = 0f
  @Volatile private var phoneMoving = false
  @Volatile private var lastGyroAtMs = 0L
  @Volatile private var lastDocTextGuardBox: NormalizedBox? = null
  private var objectModelErrorAnnounced = false
  private var videoGuidanceLimitedAnnounced = false
  private var manualCountdownRunnable: Runnable? = null
  private var manualCountdownLeft = 0
  private var lastCaptureUri: Uri? = null

  // External intent mode.
  private var externalImageCapture = false
  private var externalVideoCapture = false
  private var externalOutputUri: Uri? = null

  // Views.
  private lateinit var viewfinderFrame: FrameLayout
  private lateinit var previewFrameContainer: FrameLayout
  private lateinit var previewView: PreviewView
  private lateinit var overlayView: CameraOverlayView
  private lateinit var statusBanner: TextView
  private lateinit var recordTimerText: TextView
  private lateinit var objectChipRow: LinearLayout
  private lateinit var targetObjectButton: Button
  private lateinit var clearTargetButton: Button
  private lateinit var proStripScroll: HorizontalScrollView
  private lateinit var evControl: AdjustableCameraControl
  private lateinit var isoControl: AdjustableCameraControl
  private lateinit var shutterControl: AdjustableCameraControl
  private lateinit var focusControl: AdjustableCameraControl
  private lateinit var wbControl: AdjustableCameraControl
  private lateinit var rawToggleButton: Button
  private lateinit var flashControl: AdjustableCameraControl
  private lateinit var processingControl: AdjustableCameraControl
  private lateinit var timerControl: AdjustableCameraControl
  private lateinit var ratioControl: AdjustableCameraControl
  private lateinit var lensControl: AdjustableCameraControl
  private lateinit var modeControl: AdjustableCameraControl
  private lateinit var shutterButton: Button
  private lateinit var galleryButton: Button
  private lateinit var switchCameraButton: Button
  private lateinit var externalActionRow: LinearLayout

  private val permissionLauncher =
    registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
      val camGranted = results[Manifest.permission.CAMERA] == true || hasPermission(Manifest.permission.CAMERA)
      if (camGranted) {
        permissionRefused = false
        initCameraAndBind()
      } else {
        permissionRefused = true
        showStatus(getString(R.string.live_recognition_camera_permission))
        feedback.speak(getString(R.string.live_recognition_camera_permission), statusBanner)
      }
    }

  private val dictateTargetLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
      val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return@registerForActivityResult
      applyTargetQuery(spoken)
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    title = getString(R.string.karsa_camera_title)

    readLaunchIntent(intent)
    loadPreferences()
    lastZoomStepMode = KarsaCameraPrefs.zoomStepMode(prefs)
    deviceRotation = currentDisplayRotation()
    buildUi()
    setupOrientationListener()
    updateModeChrome()
    ensurePermissionsAndStart()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    readLaunchIntent(intent)
    updateModeChrome()
    if (cameraProvider != null) bindSession()
  }

  override fun onResume() {
    super.onResume()
    overlayView.setShowGrid(KarsaCameraPrefs.visualGrid(prefs))
    startSensors()
    orientationListener?.takeIf { it.canDetectOrientation() }?.enable()
    val desiredZoomMode = KarsaCameraPrefs.zoomStepMode(prefs)
    refreshRatioControlItems()
    if (!permissionRefused && hasPermission(Manifest.permission.CAMERA)) {
      val provider = cameraProvider
      if (provider == null) {
        initCameraAndBind()
      } else {
        if (desiredZoomMode != lastZoomStepMode) {
          lastZoomStepMode = desiredZoomMode
          discovered = CameraLensCatalog.discover(this, provider, desiredZoomMode)
          refreshLensStops()
        }
        bindSession()
      }
    }
  }

  override fun onPause() {
    cancelManualCountdown()
    stopSensors()
    orientationListener?.disable()
    if (isRecording) {
      runCatching { activeRecording?.stop() }
    }
    feedback.setRecordingState(false, KarsaCameraPrefs.videoRecordingGuidance(prefs))
    ViewCompat.setAccessibilityLiveRegion(statusBanner, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
    if (torchOn) {
      torchOn = false
      activeCamera?.cameraControl?.enableTorch(false)
    }
    analysisGeneration++
    super.onPause()
  }

  override fun onDestroy() {
    handler.removeCallbacksAndMessages(null)
    cancelManualCountdown()
    activeRecording?.close()
    activeRecording = null
    cameraProvider?.unbindAll()
    previewView.setScreenFlashWindow(null)
    if (textRecognizerUsed) textRecognizer.close()
    objectDetector.close()
    ObjectModelManager.cancelDownload()
    feedback.release()
    shutterSound.release()
    worker.shutdown()
    super.onDestroy()
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
    if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
      when (KarsaCameraPrefs.volumeKeyAction(prefs)) {
        VolumeKeyAction.SHUTTER -> {
          if (event?.repeatCount == 0) onShutterPressed()
          return true
        }
        VolumeKeyAction.ZOOM -> {
          val forward = keyCode == KeyEvent.KEYCODE_VOLUME_UP
          lensControl.step(forward = forward, fromUser = true)
          return true
        }
        VolumeKeyAction.SYSTEM -> return super.onKeyDown(keyCode, event)
      }
    }
    return super.onKeyDown(keyCode, event)
  }

  private fun readLaunchIntent(launchIntent: Intent?) {
    val action = launchIntent?.action
    externalImageCapture = action == MediaStore.ACTION_IMAGE_CAPTURE
    externalVideoCapture = action == MediaStore.ACTION_VIDEO_CAPTURE
    @Suppress("DEPRECATION")
    externalOutputUri = launchIntent?.getParcelableExtra(MediaStore.EXTRA_OUTPUT)
    when (action) {
      MediaStore.ACTION_VIDEO_CAPTURE,
      MediaStore.INTENT_ACTION_VIDEO_CAMERA -> currentMode = CameraMode.VIDEO
      MediaStore.ACTION_IMAGE_CAPTURE,
      MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA -> {
        if (currentMode == CameraMode.VIDEO) currentMode = KarsaCameraPrefs.lastMode(prefs)
      }
      else -> currentMode = KarsaCameraPrefs.lastMode(prefs)
    }
  }

  private fun loadPreferences() {
    if (!externalVideoCapture && !externalImageCapture) {
      currentMode = KarsaCameraPrefs.lastMode(prefs)
    }
    useFrontCamera = KarsaCameraPrefs.lastFacingFront(prefs)
    activeFlashOption = KarsaCameraPrefs.flashOption(prefs)
    activeProcessingOption = KarsaCameraPrefs.processingMode(prefs)
    activeTimerOption = KarsaCameraPrefs.timerOption(prefs)
    activeAspectRatio = KarsaCameraPrefs.aspectRatio(prefs)
    rawJpegEnabled = KarsaCameraPrefs.proRawJpeg(prefs)
    targetObjectLabel = KarsaCameraPrefs.objectTarget(prefs)
  }

  private fun buildUi() {
    val root =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.BLACK)
        fitsSystemWindows = true
      }

    // Top quick controls bar.
    val topScroll =
      HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        setPadding(dp(8), dp(8), dp(8), dp(4))
      }
    val topBar =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
    flashControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_ctrl_flash), wrapAround = true)
    flashControl.setOnStepListener { index, label, fromUser ->
      val opts = flashOptionsForFacing()
      opts.getOrNull(index)?.let { opt ->
        activeFlashOption = opt
        KarsaCameraPrefs.setFlashOption(prefs, opt)
        applyFlashMode()
        if (fromUser) feedback.speak(getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_ctrl_flash), label), flashControl)
      }
    }

    processingControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_ctrl_processing), wrapAround = true)
    processingControl.setOnStepListener { index, label, fromUser ->
      availableProcessingModes.getOrNull(index)?.let { opt ->
        activeProcessingOption = opt
        KarsaCameraPrefs.setProcessingMode(prefs, opt)
        if (fromUser) {
          feedback.speak(getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_ctrl_processing), label), processingControl)
          bindSession()
        }
      }
    }

    timerControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_ctrl_timer), wrapAround = true)
    timerControl.setItems(
      TimerOption.entries.map { formatTimer(it) },
      TimerOption.entries.indexOf(activeTimerOption).coerceAtLeast(0),
    )
    timerControl.setOnStepListener { index, label, fromUser ->
      activeTimerOption = TimerOption.entries[index]
      KarsaCameraPrefs.setTimerOption(prefs, activeTimerOption)
      if (fromUser) feedback.speak(getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_ctrl_timer), label), timerControl)
    }

    ratioControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_ctrl_ratio), wrapAround = true)
    refreshRatioControlItems()
    ratioControl.setOnStepListener { index, _, fromUser ->
      val next = AspectRatioOption.entries.getOrNull(index) ?: return@setOnStepListener
      if (isRecording) {
        ratioControl.setSelectedIndex(AspectRatioOption.entries.indexOf(activeAspectRatio).coerceAtLeast(0), notify = false)
        return@setOnStepListener
      }
      activeAspectRatio = next
      KarsaCameraPrefs.setAspectRatio(prefs, activeAspectRatio)
      refreshRatioControlItems()
      updatePreviewContainerLayout()
      if (fromUser) {
        feedback.speak(
          getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_ctrl_ratio), ratioLabel(next)),
          ratioControl,
        )
        bindSession()
      }
    }

    val settingsButton =
      Button(this).apply {
        text = getString(R.string.karsa_camera_settings)
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundColor(COLOR_SURFACE)
        minimumHeight = dp(48)
        setOnClickListener { openCameraSettings() }
      }

    val chipLp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) } }
    topBar.addView(flashControl, chipLp())
    topBar.addView(processingControl, chipLp())
    topBar.addView(timerControl, chipLp())
    topBar.addView(ratioControl, chipLp())
    topBar.addView(settingsButton, chipLp())
    topScroll.addView(topBar)
    root.addView(topScroll)

    // Center viewfinder container with WYSIWYG aspect ratio frame.
    viewfinderFrame =
      FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
      }
    previewFrameContainer = FrameLayout(this)
    previewView =
      PreviewView(this).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setScreenFlashWindow(window)
      }
    overlayView = CameraOverlayView(this).apply { setShowGrid(KarsaCameraPrefs.visualGrid(prefs)) }
    viewfinderFrame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePreviewContainerLayout() }
    statusBanner =
      TextView(this).apply {
        setTextColor(Color.WHITE)
        setBackgroundColor(0xB8000000.toInt())
        setPadding(dp(12), dp(6), dp(12), dp(6))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
        visibility = View.GONE
        ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
      }
    recordTimerText =
      TextView(this).apply {
        setTextColor(Color.WHITE)
        setBackgroundColor(0xD9FF453A.toInt())
        setPadding(dp(14), dp(6), dp(14), dp(6))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        visibility = View.GONE
      }
    objectChipRow =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(4), dp(8), dp(4))
        visibility = View.GONE
      }
    targetObjectButton =
      Button(this).apply {
        isAllCaps = false
        setTextColor(Color.BLACK)
        setBackgroundColor(COLOR_ACCENT)
        minimumHeight = dp(48)
        setOnClickListener { showTargetObjectDialog() }
      }
    clearTargetButton =
      Button(this).apply {
        text = getString(R.string.karsa_camera_target_any)
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundColor(COLOR_SURFACE)
        minimumHeight = dp(48)
        setOnClickListener {
          targetObjectLabel = null
          KarsaCameraPrefs.setObjectTarget(prefs, null)
          updateTargetChip()
          framingSession.reset()
        }
      }
    objectChipRow.addView(targetObjectButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
    objectChipRow.addView(clearTargetButton)

    previewFrameContainer.addView(previewView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    previewFrameContainer.addView(overlayView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    viewfinderFrame.addView(previewFrameContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
    viewfinderFrame.addView(statusBanner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
    viewfinderFrame.addView(recordTimerText, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(40) })
    viewfinderFrame.addView(objectChipRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    root.addView(viewfinderFrame)

    // External intent confirm/retake bar.
    externalActionRow =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(12), dp(8), dp(12), dp(4))
        visibility = View.GONE
      }
    val retakeBtn =
      Button(this).apply {
        text = getString(R.string.picture_description_retake)
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundColor(COLOR_SURFACE)
        minimumHeight = dp(48)
        setOnClickListener {
          externalActionRow.visibility = View.GONE
          lastCaptureUri = null
        }
      }
    val useBtn =
      Button(this).apply {
        text = getString(R.string.karsa_camera_use_capture)
        isAllCaps = false
        setTextColor(Color.BLACK)
        setBackgroundColor(COLOR_ACCENT)
        minimumHeight = dp(48)
        setOnClickListener { finishWithExternalResult() }
      }
    externalActionRow.addView(retakeBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
    externalActionRow.addView(useBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
    root.addView(externalActionRow)

    // Pro Manual adjustable strip.
    proStripScroll =
      HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        setPadding(dp(8), dp(6), dp(8), dp(4))
        visibility = View.GONE
      }
    val proRow =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
    evControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_pro_ev))
    evControl.setOnStepListener { index, label, fromUser ->
      selectedEvIndex = evRangeMin + index
      activeCamera?.cameraControl?.setExposureCompensationIndex(selectedEvIndex)
      if (fromUser) feedback.speak(getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_pro_ev), label), evControl)
    }
    isoControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_pro_iso))
    isoControl.setOnStepListener { index, label, fromUser ->
      selectedIsoIndex = index
      applyProCamera2Settings()
      if (fromUser) feedback.speak(getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_pro_iso), label), isoControl)
    }
    shutterControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_pro_shutter))
    shutterControl.setOnStepListener { index, label, fromUser ->
      selectedShutterIndex = index
      applyProCamera2Settings()
      if (fromUser) feedback.speak(getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_pro_shutter), label), shutterControl)
    }
    focusControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_pro_focus))
    focusControl.setOnStepListener { index, label, fromUser ->
      selectedFocusIndex = index
      applyProCamera2Settings()
      if (fromUser) feedback.speak(getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_pro_focus), label), focusControl)
    }
    wbControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_pro_wb), wrapAround = true)
    wbControl.setItems(WhiteBalanceOption.entries.map { wbLabel(it) }, selectedWbIndex)
    wbControl.setOnStepListener { index, label, fromUser ->
      selectedWbIndex = index
      applyProCamera2Settings()
      if (fromUser) feedback.speak(getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_pro_wb), label), wbControl)
    }
    rawToggleButton =
      Button(this).apply {
        isAllCaps = false
        minimumHeight = dp(48)
        setOnClickListener {
          rawJpegEnabled = !rawJpegEnabled
          KarsaCameraPrefs.setProRawJpeg(prefs, rawJpegEnabled)
          updateRawButton()
          bindSession()
        }
      }
    proRow.addView(evControl, chipLp())
    proRow.addView(isoControl, chipLp())
    proRow.addView(shutterControl, chipLp())
    proRow.addView(focusControl, chipLp())
    proRow.addView(wbControl, chipLp())
    proRow.addView(rawToggleButton, chipLp())
    proStripScroll.addView(proRow)
    root.addView(proStripScroll)

    // Bottom iPhone-style adjustable deck.
    val bottomDeck =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xFF0A0A0C.toInt())
        setPadding(dp(12), dp(8), dp(12), dp(14))
      }

    lensControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_ctrl_lens), wrapAround = false, accentActive = true)
    lensControl.setOnStepListener { index, label, fromUser ->
      applyLensSelection(index, announce = fromUser)
      if (fromUser) feedback.vibrateLight()
    }
    bottomDeck.addView(lensControl, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

    modeControl = AdjustableCameraControl(this, getString(R.string.karsa_camera_ctrl_mode), wrapAround = true, accentActive = true)
    val modeLabels = visibleModes.map { modeLabel(it) }
    modeControl.setItems(modeLabels, visibleModes.indexOf(currentMode).coerceAtLeast(0))
    modeControl.setOnStepListener { index, label, fromUser ->
      val next = visibleModes.getOrNull(index) ?: return@setOnStepListener
      if (next != currentMode) {
        switchMode(next, announce = fromUser, label = label)
      }
    }
    bottomDeck.addView(modeControl, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

    val actionRow =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
    galleryButton =
      Button(this).apply {
        text = getString(R.string.karsa_camera_gallery)
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundColor(COLOR_SURFACE)
        minimumHeight = dp(52)
        setOnClickListener {
          startActivity(Intent(this@KarsaCameraActivity, KarsaCameraViewerActivity::class.java))
        }
      }
    shutterButton =
      Button(this).apply {
        text = getString(R.string.karsa_camera_shutter)
        isAllCaps = false
        setTextColor(Color.BLACK)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        minimumHeight = dp(72)
        minimumWidth = dp(72)
        background = shutterDrawable(recording = false)
        setOnClickListener { onShutterPressed() }
      }
    switchCameraButton =
      Button(this).apply {
        text = getString(R.string.karsa_camera_switch_lens)
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundColor(COLOR_SURFACE)
        minimumHeight = dp(52)
        setOnClickListener { toggleFrontBack() }
      }
    actionRow.addView(galleryButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(12) })
    actionRow.addView(shutterButton, LinearLayout.LayoutParams(dp(96), dp(72)))
    actionRow.addView(switchCameraButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(12) })
    bottomDeck.addView(actionRow)
    root.addView(bottomDeck)

    setContentView(root)
    updateFlashControlItems()
    updateTargetChip()
    updateRawButton()
  }

  private fun ensurePermissionsAndStart() {
    val needed = mutableListOf<String>()
    if (!hasPermission(Manifest.permission.CAMERA)) needed.add(Manifest.permission.CAMERA)
    if (currentMode == CameraMode.VIDEO && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
      needed.add(Manifest.permission.RECORD_AUDIO)
    }
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
      needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }
    if (needed.isEmpty()) {
      initCameraAndBind()
    } else {
      permissionLauncher.launch(needed.toTypedArray())
    }
  }

  private fun hasPermission(permission: String): Boolean =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  private fun initCameraAndBind() {
    val providerFuture = ProcessCameraProvider.getInstance(this)
    providerFuture.addListener(
      {
        if (isFinishing || isDestroyed) return@addListener
        try {
          val provider = providerFuture.get()
          cameraProvider = provider
          discovered = CameraLensCatalog.discover(this, provider, KarsaCameraPrefs.zoomStepMode(prefs))
          val extFuture = ExtensionsManager.getInstanceAsync(this, provider)
          extFuture.addListener(
            {
              extensionsManager = runCatching { extFuture.get() }.getOrNull()
              refreshLensStops()
              bindSession()
            },
            ContextCompat.getMainExecutor(this),
          )
        } catch (e: Exception) {
          LogUtils.w(TAG, "Failed to initialize CameraX: %s", e)
          showStatus(getString(R.string.live_recognition_camera_error))
        }
      },
      ContextCompat.getMainExecutor(this),
    )
  }

  private fun refreshLensStops() {
    val d = discovered ?: return
    val facingStops = if (useFrontCamera) d.frontStops else d.rearStops
    lensStops =
      if (facingStops.isNotEmpty()) facingStops
      else if (useFrontCamera) d.rearStops else d.frontStops
    if (lensStops.isEmpty()) return
    // Prefer 1x Main as initial selection.
    val mainIdx = lensStops.indexOfFirst { it.kind == LensKind.MAIN || it.kind == LensKind.FRONT }
    selectedStopIndex = if (mainIdx >= 0) mainIdx else 0
    lensControl.setItems(lensStops.map { formatLensLabel(it) }, selectedStopIndex)
    refreshProcessingModes()
    refreshVisibleModes(announcePortraitFallback = true)
    updateFlashControlItems()
  }

  private fun refreshVisibleModes(announcePortraitFallback: Boolean) {
    val extMgr = extensionsManager
    val selector = currentSelector()
    val bokehAvailable =
      extMgr != null && selector != null && extMgr.isExtensionAvailable(selector, ExtensionMode.BOKEH)
    val nextModes =
      buildList {
        add(CameraMode.SELFIE_GROUP)
        if (bokehAvailable) add(CameraMode.PORTRAIT)
        add(CameraMode.OBJECT_SCENE)
        add(CameraMode.DOCUMENT_SCAN)
        add(CameraMode.PRO_MANUAL)
        add(CameraMode.VIDEO)
      }
    visibleModes = nextModes
    if (currentMode == CameraMode.PORTRAIT && !bokehAvailable) {
      currentMode = CameraMode.SELFIE_GROUP
      KarsaCameraPrefs.setLastMode(prefs, currentMode)
      if (announcePortraitFallback) {
        val msg = getString(R.string.karsa_camera_portrait_unavailable)
        showStatus(msg)
        feedback.speak(msg, modeControl)
      }
    }
    modeControl.setItems(visibleModes.map { modeLabel(it) }, visibleModes.indexOf(currentMode).coerceAtLeast(0))
    refreshRatioControlItems()
    updateModeChrome()
  }

  private fun refreshProcessingModes() {
    val extMgr = extensionsManager
    val selector = currentSelector()
    val modes = mutableListOf(ProcessingModeOption.AUTO)
    if (extMgr != null && selector != null) {
      if (extMgr.isExtensionAvailable(selector, ExtensionMode.HDR)) modes.add(ProcessingModeOption.HDR)
      if (extMgr.isExtensionAvailable(selector, ExtensionMode.NIGHT)) modes.add(ProcessingModeOption.NIGHT)
      if (extMgr.isExtensionAvailable(selector, ExtensionMode.BOKEH)) modes.add(ProcessingModeOption.BOKEH)
      if (extMgr.isExtensionAvailable(selector, ExtensionMode.FACE_RETOUCH)) modes.add(ProcessingModeOption.FACE_RETOUCH)
    }
    modes.add(ProcessingModeOption.NONE)
    availableProcessingModes = modes
    if (!modes.contains(activeProcessingOption)) activeProcessingOption = modes.first()
    processingControl.setItems(modes.map { processingLabel(it) }, modes.indexOf(activeProcessingOption).coerceAtLeast(0))
  }

  private fun currentSelector(): CameraSelector? {
    val stop = lensStops.getOrNull(selectedStopIndex)
    if (stop?.cameraSelector != null) return stop.cameraSelector
    val d = discovered ?: return null
    val fallbackInfo = if (useFrontCamera) d.frontLogicalInfo ?: d.rearLogicalInfo else d.rearLogicalInfo ?: d.frontLogicalInfo
    return fallbackInfo?.cameraSelector
  }

  private fun bindSession() {
    val provider = cameraProvider ?: return
    val selector = currentSelector() ?: run {
      showStatus(getString(R.string.live_recognition_camera_error))
      return
    }
    if (isRecording) {
      runCatching { activeRecording?.stop() }
      return
    }
    val gen = ++bindingGeneration
    analysisGeneration++
    frameBusy.set(false)
    lastDocTextGuardBox = null
    videoGuidanceLimitedAnnounced = false
    framingSession.reset()
    cancelManualCountdown()
    provider.unbindAll()
    activeCamera = null
    activeExtensionMode = ExtensionMode.NONE

    val aspect = CameraAspectRatioMath.baseCameraXAspectRatio(activeAspectRatio, currentMode)
    val resSelector =
      ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy(aspect, AspectRatioStrategy.FALLBACK_RULE_AUTO))
        .build()
    val (vpNum, vpDen) =
      CameraAspectRatioMath.viewportDimensions(
        option = activeAspectRatio,
        mode = currentMode,
        isLandscape = CameraAspectRatioMath.isLandscapeRotation(deviceRotation),
        screenW = viewfinderFrame.width,
        screenH = viewfinderFrame.height,
      )
    val viewPort =
      ViewPort.Builder(Rational(vpNum, vpDen), deviceRotation)
        .setScaleType(ViewPort.FILL_CENTER)
        .build()
    updatePreviewContainerLayout()

    val preview =
      Preview.Builder()
        .setResolutionSelector(resSelector)
        .build()
        .also { it.setSurfaceProvider(previewView.surfaceProvider) }
    previewUseCase = preview

    try {
      if (currentMode == CameraMode.VIDEO) {
        bindVideoSession(provider, selector, preview, viewPort, aspect, gen)
      } else {
        bindPhotoSession(provider, selector, preview, resSelector, viewPort, gen)
      }
      applyCurrentZoomRatio()
      updateProCapabilities()
      updateFlashControlItems()
      applyFlashMode()
      if (currentMode == CameraMode.PRO_MANUAL) applyProCamera2Settings()
      if (currentMode == CameraMode.OBJECT_SCENE) ensureObjectModelReady()
    } catch (e: Exception) {
      LogUtils.w(TAG, "Bind failed: %s", e)
      showStatus(getString(R.string.live_recognition_camera_error))
    }
  }

  private fun bindVideoSession(
    provider: ProcessCameraProvider,
    selector: CameraSelector,
    preview: Preview,
    viewPort: ViewPort,
    baseAspect: Int,
    gen: Int,
  ) {
    val preferred =
      if (KarsaCameraPrefs.videoQuality(prefs) == VideoQualityOption.UHD_4K) Quality.UHD else Quality.FHD
    val cameraInfo = runCatching { provider.getCameraInfo(selector) }.getOrNull()
    val analysis = createAnalysisUseCase(gen)
    val attempts =
      listOf(
        Triple(preferred, true, true),
        Triple(preferred, false, true),
        Triple(Quality.FHD, false, true),
        Triple(Quality.HD, false, true),
        Triple(preferred, true, false),
        Triple(preferred, false, false),
      )

    var lastError: Exception? = null
    for ((quality, withAspect, withAnalysis) in attempts) {
      val recorderBuilder =
        Recorder.Builder()
          .setQualitySelector(QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
      if (withAspect) recorderBuilder.setAspectRatio(baseAspect)
      val videoCapture =
        VideoCapture.Builder(recorderBuilder.build())
          .setVideoStabilizationEnabled(true)
          .setTargetRotation(deviceRotation)
          .build()
      val useCases = if (withAnalysis) listOf(preview, videoCapture, analysis) else listOf(preview, videoCapture)
      val session =
        SessionConfig.Builder(useCases)
          .setViewPort(viewPort)
          .setAutoRotationEnabled(true)
          .build()
      if (cameraInfo != null && !cameraInfo.isSessionConfigSupported(session)) continue
      try {
        activeCamera = provider.bindToLifecycle(this, selector, session)
        videoCaptureUseCase = videoCapture
        imageCaptureUseCase = null
        analysisUseCase = if (withAnalysis) analysis else null
        if (!withAnalysis && !videoGuidanceLimitedAnnounced) {
          videoGuidanceLimitedAnnounced = true
          val msg = getString(R.string.karsa_camera_video_guidance_limited)
          showStatus(msg)
          feedback.speak(msg, statusBanner)
        }
        return
      } catch (e: Exception) {
        lastError = e
        provider.unbindAll()
      }
    }
    throw lastError ?: IllegalStateException("Video session configuration unsupported")
  }

  private fun bindPhotoSession(
    provider: ProcessCameraProvider,
    selector: CameraSelector,
    preview: Preview,
    resSelector: ResolutionSelector,
    viewPort: ViewPort,
    gen: Int,
  ) {
    val cameraInfo = runCatching { provider.getCameraInfo(selector) }.getOrNull()
    val capabilities = cameraInfo?.let { ImageCapture.getImageCaptureCapabilities(it) }
    val supportsUltraHdr =
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        capabilities?.supportedOutputFormats?.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) == true
    rawSupported = capabilities?.supportedOutputFormats?.contains(ImageCapture.OUTPUT_FORMAT_RAW_JPEG) == true
    updateRawButton()

    val captureBuilder =
      ImageCapture.Builder()
        .setResolutionSelector(resSelector)
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
        .setTargetRotation(deviceRotation)
    if (currentMode == CameraMode.PRO_MANUAL && rawJpegEnabled && rawSupported) {
      captureBuilder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
    } else if (supportsUltraHdr && KarsaCameraPrefs.ultraHdr(prefs)) {
      captureBuilder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
    }
    val imageCapture = captureBuilder.build()
    // Reset screen flash safely when binding rear cameras.
    if (useFrontCamera) {
      previewView.setScreenFlashWindow(window)
      imageCapture.setScreenFlash(previewView.screenFlash)
    } else {
      imageCapture.setScreenFlash(null)
    }
    imageCaptureUseCase = imageCapture
    videoCaptureUseCase = null

    val wantsAnalysis =
      currentMode == CameraMode.SELFIE_GROUP ||
        currentMode == CameraMode.PORTRAIT ||
        currentMode == CameraMode.OBJECT_SCENE ||
        currentMode == CameraMode.DOCUMENT_SCAN
    val analysis = if (wantsAnalysis) createAnalysisUseCase(gen) else null
    analysisUseCase = analysis

    val extMgr = extensionsManager
    val requestedExt = resolveExtensionMode(extMgr, selector)
    if (extMgr != null && requestedExt != ExtensionMode.NONE && cameraInfo != null) {
      val extBuilderWithAnalysis =
        ExtensionSessionConfig.Builder(requestedExt, extMgr)
          .addUseCase(preview)
          .addUseCase(imageCapture)
          .setViewPort(viewPort)
          .setAutoRotationEnabled(true)
      if (analysis != null) extBuilderWithAnalysis.addUseCase(analysis)
      val extConfigWithAnalysis = extBuilderWithAnalysis.build()
      if (cameraInfo.isSessionConfigSupported(extConfigWithAnalysis)) {
        activeCamera = provider.bindToLifecycle(this, selector, extConfigWithAnalysis)
        activeExtensionMode = requestedExt
        return
      }
      if (currentMode == CameraMode.PORTRAIT || analysis == null) {
        val extBasic =
          ExtensionSessionConfig.Builder(requestedExt, extMgr)
            .addUseCase(preview)
            .addUseCase(imageCapture)
            .setViewPort(viewPort)
            .setAutoRotationEnabled(true)
            .build()
        if (cameraInfo.isSessionConfigSupported(extBasic)) {
          analysisUseCase = null
          activeCamera = provider.bindToLifecycle(this, selector, extBasic)
          activeExtensionMode = requestedExt
          return
        }
      }
    }

    val useCases = listOfNotNull(preview, imageCapture, analysis)
    val session =
      SessionConfig.Builder(useCases)
        .setViewPort(viewPort)
        .setAutoRotationEnabled(true)
        .build()
    activeCamera = provider.bindToLifecycle(this, selector, session)
    activeExtensionMode = ExtensionMode.NONE
  }

  private fun shouldSuppressExtensionForStop(stop: CameraLensOption?): Boolean {
    if (stop == null) return false
    return stop.usesPhysicalBinding || abs(stop.zoomRatio - 1.0f) > 0.15f
  }

  private fun resolveExtensionMode(extMgr: ExtensionsManager?, selector: CameraSelector): Int {
    if (extMgr == null || currentMode == CameraMode.PRO_MANUAL) return ExtensionMode.NONE
    if (currentMode == CameraMode.PORTRAIT) {
      return if (extMgr.isExtensionAvailable(selector, ExtensionMode.BOKEH)) ExtensionMode.BOKEH else ExtensionMode.NONE
    }
    // Temporarily bypass OEM Extensions on non-1x lenses so ultra-wide/telephoto are not locked to 1x.
    if (shouldSuppressExtensionForStop(lensStops.getOrNull(selectedStopIndex))) return ExtensionMode.NONE
    val candidate =
      when (activeProcessingOption) {
        ProcessingModeOption.HDR -> ExtensionMode.HDR
        ProcessingModeOption.NIGHT -> ExtensionMode.NIGHT
        ProcessingModeOption.BOKEH -> ExtensionMode.BOKEH
        ProcessingModeOption.FACE_RETOUCH -> ExtensionMode.FACE_RETOUCH
        ProcessingModeOption.AUTO -> ExtensionMode.AUTO
        ProcessingModeOption.NONE -> ExtensionMode.NONE
      }
    if (candidate == ExtensionMode.NONE) return ExtensionMode.NONE
    if (extMgr.isExtensionAvailable(selector, candidate)) return candidate
    if (activeProcessingOption == ProcessingModeOption.AUTO) {
      if (extMgr.isExtensionAvailable(selector, ExtensionMode.HDR)) return ExtensionMode.HDR
    }
    return ExtensionMode.NONE
  }

  private fun createAnalysisUseCase(token: Int): ImageAnalysis {
    val analysis =
      ImageAnalysis.Builder()
        .setResolutionSelector(
          ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
            .build()
        )
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .setTargetRotation(deviceRotation)
        .build()
    var lastFrameMs = 0L
    analysis.setAnalyzer(worker) { frame ->
      var busy = false
      try {
        val recordingGuidanceAllowed =
          currentMode == CameraMode.VIDEO &&
            KarsaCameraPrefs.videoRecordingGuidance(prefs) != VideoRecordingGuidanceMode.OFF
        if (bindingGeneration != token || isCapturing || (isRecording && !recordingGuidanceAllowed)) return@setAnalyzer
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameMs < ANALYSIS_INTERVAL_MS || !frameBusy.compareAndSet(false, true)) return@setAnalyzer
        busy = true
        lastFrameMs = now
        val upright = toUprightBitmap(frame)
        when (currentMode) {
          CameraMode.SELFIE_GROUP, CameraMode.PORTRAIT -> analyzeFacesFrame(upright, token)
          CameraMode.OBJECT_SCENE -> analyzeObjectsFrame(upright, token)
          CameraMode.DOCUMENT_SCAN -> analyzeDocumentFrame(upright, token)
          CameraMode.VIDEO -> analyzeVideoFrame(upright, token)
          else -> {
            upright.recycle()
            frameBusy.set(false)
          }
        }
      } catch (e: Throwable) {
        LogUtils.w(TAG, "Analysis frame error: %s", e.javaClass.simpleName)
        if (busy) frameBusy.set(false)
      } finally {
        frame.close()
      }
    }
    return analysis
  }

  private fun toUprightBitmap(frame: ImageProxy): Bitmap {
    val raw = frame.toBitmap()
    val crop = frame.cropRect
    val left = crop.left.coerceIn(0, raw.width - 1)
    val top = crop.top.coerceIn(0, raw.height - 1)
    val cw = (crop.right.coerceIn(left + 1, raw.width) - left).coerceAtLeast(1)
    val ch = (crop.bottom.coerceIn(top + 1, raw.height) - top).coerceAtLeast(1)
    val scale = minOf(1f, 640f / maxOf(cw, ch))
    val rotation = frame.imageInfo.rotationDegrees
    if (left == 0 && top == 0 && cw == raw.width && ch == raw.height && scale >= 0.99f && rotation == 0) {
      return raw
    }
    val matrix = Matrix().apply {
      postScale(scale, scale)
      postRotate(rotation.toFloat())
    }
    return Bitmap.createBitmap(raw, left, top, cw, ch, matrix, true).also {
      if (it !== raw) raw.recycle()
    }
  }

  private fun analyzeFacesFrame(bitmap: Bitmap, token: Int) {
    val w = bitmap.width
    val h = bitmap.height
    val jpeg = ByteArrayOutputStream().use { out ->
      bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)
      out.toByteArray()
    }
    bitmap.recycle()
    if (jpeg.size > 400_000) {
      frameBusy.set(false)
      return
    }
    MlKitHelper.get(this).detectFaces(jpeg, 0)
      .addOnSuccessListener { faces ->
        if (bindingGeneration != token || (currentMode != CameraMode.SELFIE_GROUP && currentMode != CameraMode.PORTRAIT)) {
          return@addOnSuccessListener
        }
        val hasUw = CameraLensCatalog.findUltraWideStep(lensStops, currentZoomRatio()) != null
        val fb =
          GuidedFramingEngine.evaluateFaces(
            faces = faces,
            width = w,
            height = h,
            isFrontCamera = useFrontCamera,
            hasUltraWide = hasUw,
            checkEyesAndPose = KarsaCameraPrefs.checkEyesAndPose(prefs),
            rollDegrees = currentRollDeg,
          )
        handleFramingFeedback(fb, w, h)
      }
      .addOnCompleteListener { frameBusy.set(false) }
  }

  private fun analyzeVideoFrame(bitmap: Bitmap, token: Int) {
    val w = bitmap.width
    val h = bitmap.height
    val target = targetObjectLabel
    if (target != null) {
      try {
        if (ObjectModelManager.isDownloaded(this) && objectDetector.ensureLoaded()) {
          val detections = objectDetector.detect(bitmap)
          handler.post {
            if (bindingGeneration != token || currentMode != CameraMode.VIDEO) return@post
            val fb = GuidedFramingEngine.evaluateObjects(detections, w, h, target, currentRollDeg, isFrontCamera = useFrontCamera)
            handleFramingFeedback(fb, w, h)
          }
        } else {
          reportObjectModelLoadErrorIfNeeded()
        }
      } finally {
        bitmap.recycle()
        frameBusy.set(false)
      }
      return
    }

    val jpeg = ByteArrayOutputStream().use { out ->
      bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)
      out.toByteArray()
    }
    if (jpeg.size > 400_000) {
      bitmap.recycle()
      frameBusy.set(false)
      return
    }
    try {
      MlKitHelper.get(this).detectFaces(jpeg, 0)
        .addOnSuccessListener { faces ->
          if (bindingGeneration != token || currentMode != CameraMode.VIDEO) {
            bitmap.recycle()
            frameBusy.set(false)
            return@addOnSuccessListener
          }
          if (faces.isNotEmpty()) {
            bitmap.recycle()
            frameBusy.set(false)
            val hasUw = CameraLensCatalog.findUltraWideStep(lensStops, currentZoomRatio()) != null
            val fb =
              GuidedFramingEngine.evaluateFaces(
                faces = faces,
                width = w,
                height = h,
                isFrontCamera = useFrontCamera,
                hasUltraWide = hasUw,
                checkEyesAndPose = KarsaCameraPrefs.checkEyesAndPose(prefs),
                rollDegrees = currentRollDeg,
              )
            handleFramingFeedback(fb, w, h)
          } else if (ObjectModelManager.isDownloaded(this)) {
            worker.execute {
              try {
                if (objectDetector.ensureLoaded()) {
                  val detections = objectDetector.detect(bitmap)
                  handler.post {
                    if (bindingGeneration != token || currentMode != CameraMode.VIDEO) return@post
                    val fb =
                      GuidedFramingEngine.evaluateObjects(
                        objects = detections,
                        width = w,
                        height = h,
                        targetLabel = null,
                        rollDegrees = currentRollDeg,
                        isFrontCamera = useFrontCamera,
                      )
                    handleFramingFeedback(fb, w, h)
                  }
                } else {
                  reportObjectModelLoadErrorIfNeeded()
                }
              } finally {
                bitmap.recycle()
                frameBusy.set(false)
              }
            }
          } else {
            bitmap.recycle()
            frameBusy.set(false)
            handleFramingFeedback(FramingFeedback(GuidedAction.NO_SUBJECT, 0f, false, 0), w, h)
          }
        }
        .addOnFailureListener {
          bitmap.recycle()
          frameBusy.set(false)
        }
    } catch (_: Throwable) {
      bitmap.recycle()
      frameBusy.set(false)
    }
  }

  private fun analyzeObjectsFrame(bitmap: Bitmap, token: Int) {
    val w = bitmap.width
    val h = bitmap.height
    if (!objectDetector.ensureLoaded()) {
      reportObjectModelLoadErrorIfNeeded()
      bitmap.recycle()
      frameBusy.set(false)
      return
    }
    val detections = objectDetector.detect(bitmap)
    bitmap.recycle()
    handler.post {
      frameBusy.set(false)
      if (bindingGeneration != token || currentMode != CameraMode.OBJECT_SCENE) return@post
      val fb =
        GuidedFramingEngine.evaluateObjects(
          objects = detections,
          width = w,
          height = h,
          targetLabel = targetObjectLabel,
          rollDegrees = currentRollDeg,
          isFrontCamera = useFrontCamera,
        )
      handleFramingFeedback(fb, w, h)
    }
  }

  private fun reportObjectModelLoadErrorIfNeeded() {
    if (objectDetector.lastErrorMessage() == null || objectModelErrorAnnounced) return
    objectModelErrorAnnounced = true
    handler.post {
      if (isDestroyed) return@post
      val msg = getString(R.string.karsa_camera_model_load_failed)
      showStatus(msg)
      feedback.speak(msg, statusBanner, interrupt = true)
    }
  }

  private fun analyzeDocumentFrame(bitmap: Bitmap, token: Int) {
    val w = bitmap.width
    val h = bitmap.height
    textRecognizerUsed = true
    textRecognizer.process(bitmap, 0)
      .addOnSuccessListener { result ->
        if (bindingGeneration != token || currentMode != CameraMode.DOCUMENT_SCAN) return@addOnSuccessListener
        val boxes = result.textBlocks.mapNotNull { it.boundingBox?.let { r -> TextBox(r.left, r.top, r.right, r.bottom) } }
        val fb = GuidedFramingEngine.evaluateDocument(boxes, w, h)
        lastDocTextGuardBox =
          fb.unionBox?.let { u ->
            NormalizedBox(
              left = u.left.toFloat() / w.coerceAtLeast(1),
              top = u.top.toFloat() / h.coerceAtLeast(1),
              right = u.right.toFloat() / w.coerceAtLeast(1),
              bottom = u.bottom.toFloat() / h.coerceAtLeast(1),
            )
          }
        handleFramingFeedback(fb, w, h)
      }
      .addOnCompleteListener {
        bitmap.recycle()
        frameBusy.set(false)
      }
  }

  private fun handleFramingFeedback(fb: FramingFeedback, frameWidth: Int, frameHeight: Int) {
    if (isCapturing || manualCountdownRunnable != null) return
    val isVideo = currentMode == CameraMode.VIDEO
    val recGuidance = KarsaCameraPrefs.videoRecordingGuidance(prefs)
    if (isRecording && (!isVideo || recGuidance == VideoRecordingGuidanceMode.OFF)) return

    overlayView.updateSubjectBox(fb.unionBox, frameWidth, frameHeight, fb.readyToCapture)
    val now = SystemClock.elapsedRealtime()
    val autoMode =
      when {
        isRecording -> AutoCaptureMode.OFF
        isVideo -> KarsaCameraPrefs.videoAutoRecord(prefs)
        else -> KarsaCameraPrefs.autoCapture(prefs)
      }
    val decision = framingSession.update(fb, phoneMoving, autoMode, now)
    val audioSuppressed = feedback.isAudioSuppressedForRecording()

    // Prevent TalkBack live-region announcements from leaking into speaker-recorded video audio.
    ViewCompat.setAccessibilityLiveRegion(
      statusBanner,
      if (audioSuppressed) ViewCompat.ACCESSIBILITY_LIVE_REGION_NONE else ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE,
    )

    if (fb.alignmentScore > 0.25f && !fb.readyToCapture) {
      feedback.playAlignmentBeep(fb.alignmentScore, now)
    }
    if (decision.countdownValue != null) {
      val step = decision.countdownValue
      feedback.playCountdownTick(step)
      feedback.vibrateLight()
      val msg =
        if (step == 3) {
          getString(
            if (isVideo) R.string.karsa_camera_video_ready_countdown else R.string.karsa_camera_ready_countdown,
            step,
          )
        } else {
          step.toString()
        }
      showStatus(msg)
      feedback.speak(msg, statusBanner, interrupt = true)
    } else if (decision.triggerCapture) {
      feedback.playLockChord()
      feedback.vibrateConfirm()
      if (isVideo) startVideoRecording() else takePhotoNow()
    } else if (decision.shouldSpeak) {
      val text = formatGuidanceText(fb)
      showStatus(text)
      if (audioSuppressed) {
        feedback.vibrateFramingCue(fb.readyToCapture, now)
      } else {
        feedback.speak(text, statusBanner, interrupt = false)
      }
      if (fb.suggestUltraWide && now - lastUltraWideHintMs > 12_000L) {
        lastUltraWideHintMs = now
      }
    }
  }

  private fun formatGuidanceText(fb: FramingFeedback): String {
    val label = fb.subjectLabel?.let { CocoObjectLabels.displayName(it) }
    val core =
      when (fb.action) {
        GuidedAction.NO_SUBJECT ->
          when (currentMode) {
            CameraMode.SELFIE_GROUP, CameraMode.PORTRAIT -> getString(R.string.karsa_camera_guide_no_face)
            CameraMode.OBJECT_SCENE -> getString(R.string.karsa_camera_guide_no_object)
            CameraMode.VIDEO -> getString(R.string.karsa_camera_guide_no_object)
            else -> getString(R.string.picture_framing_no_text)
          }
        GuidedAction.TARGET_NOT_FOUND ->
          getString(R.string.karsa_camera_guide_target_missing, label ?: "")
        GuidedAction.MOVE_LEFT -> getString(R.string.picture_framing_move_left)
        GuidedAction.MOVE_RIGHT -> getString(R.string.picture_framing_move_right)
        GuidedAction.MOVE_UP -> getString(R.string.picture_framing_move_up)
        GuidedAction.MOVE_DOWN -> getString(R.string.picture_framing_move_down)
        GuidedAction.MOVE_CLOSER -> getString(R.string.picture_framing_move_closer)
        GuidedAction.MOVE_FARTHER -> getString(R.string.picture_framing_move_farther)
        GuidedAction.SWITCH_ULTRAWIDE -> getString(R.string.karsa_camera_guide_use_ultrawide, fb.subjectCount)
        GuidedAction.LEVEL_PHONE -> getString(R.string.karsa_camera_guide_level_phone)
        GuidedAction.FACE_CAMERA -> getString(R.string.karsa_camera_guide_face_camera)
        GuidedAction.OPEN_EYES -> getString(R.string.karsa_camera_guide_open_eyes)
        GuidedAction.HOLD_STILL, GuidedAction.READY -> getString(R.string.picture_framing_hold_still)
      }
    return when {
      (currentMode == CameraMode.SELFIE_GROUP || currentMode == CameraMode.PORTRAIT) &&
        fb.subjectCount >= 1 &&
        fb.action != GuidedAction.SWITCH_ULTRAWIDE ->
        getString(R.string.karsa_camera_guide_people_prefix, fb.subjectCount, core)
      currentMode == CameraMode.OBJECT_SCENE && label != null && fb.action != GuidedAction.TARGET_NOT_FOUND ->
        getString(R.string.karsa_camera_guide_object_prefix, label, core)
      currentMode == CameraMode.VIDEO && label != null && fb.action != GuidedAction.TARGET_NOT_FOUND ->
        getString(R.string.karsa_camera_guide_object_prefix, label, core)
      currentMode == CameraMode.VIDEO && fb.subjectCount >= 1 && fb.action != GuidedAction.SWITCH_ULTRAWIDE ->
        getString(R.string.karsa_camera_guide_people_prefix, fb.subjectCount, core)
      else -> core
    }
  }

  private fun switchMode(next: CameraMode, announce: Boolean, label: String) {
    currentMode = next
    KarsaCameraPrefs.setLastMode(prefs, next)
    refreshRatioControlItems()
    updateModeChrome()
    if (next == CameraMode.OBJECT_SCENE) objectModelErrorAnnounced = false
    if (next == CameraMode.VIDEO && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
      permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
    }
    bindSession()
    if (announce) {
      feedback.vibrateLight()
      feedback.speak(getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_ctrl_mode), label), modeControl)
    }
  }

  private fun updateModeChrome() {
    val isPro = currentMode == CameraMode.PRO_MANUAL
    val isObject = currentMode == CameraMode.OBJECT_SCENE
    val isVideo = currentMode == CameraMode.VIDEO
    val isPortrait = currentMode == CameraMode.PORTRAIT
    proStripScroll.visibility = if (isPro) View.VISIBLE else View.GONE
    objectChipRow.visibility = if (isObject || isVideo) View.VISIBLE else View.GONE
    processingControl.visibility = if (isVideo || isPro || isPortrait) View.GONE else View.VISIBLE
    timerControl.visibility = if (isVideo) View.GONE else View.VISIBLE
    ratioControl.isEnabled = !isRecording
    shutterButton.text =
      when {
        isVideo && isRecording -> getString(R.string.karsa_camera_stop_record)
        isVideo -> getString(R.string.karsa_camera_start_record)
        else -> getString(R.string.karsa_camera_shutter)
      }
    shutterButton.background = shutterDrawable(recording = isVideo && isRecording)
    overlayView.updateSubjectBox(null, 1, 1, false)
    if (!isVideo) recordTimerText.visibility = View.GONE
  }

  private fun onShutterPressed() {
    if (currentMode == CameraMode.VIDEO) {
      if (isRecording) stopVideoRecording() else startVideoRecording()
      return
    }
    if (manualCountdownRunnable != null) {
      cancelManualCountdown()
      return
    }
    val timerSec = activeTimerOption.seconds
    if (timerSec > 0) {
      startManualCountdown(timerSec)
    } else {
      takePhotoNow()
    }
  }

  private fun startManualCountdown(seconds: Int) {
    manualCountdownLeft = seconds
    val tick = object : Runnable {
      override fun run() {
        if (manualCountdownLeft <= 0) {
          manualCountdownRunnable = null
          takePhotoNow()
          return
        }
        feedback.playCountdownTick(manualCountdownLeft)
        feedback.vibrateLight()
        feedback.speak(manualCountdownLeft.toString(), shutterButton, interrupt = true)
        showStatus(manualCountdownLeft.toString())
        manualCountdownLeft--
        handler.postDelayed(this, 1_000L)
      }
    }
    manualCountdownRunnable = tick
    handler.post(tick)
  }

  private fun cancelManualCountdown() {
    manualCountdownRunnable?.let { handler.removeCallbacks(it) }
    manualCountdownRunnable = null
  }

  private fun takePhotoNow() {
    val use = imageCaptureUseCase ?: return
    if (isCapturing) return
    isCapturing = true
    val rollSnapshot = currentRollDeg
    val hadExtension = activeExtensionMode != ExtensionMode.NONE
    val isDocScan = currentMode == CameraMode.DOCUMENT_SCAN
    val docGuard = lastDocTextGuardBox
    val name = CameraMediaStore.timestampName("IMG")
    val tempJpg = File(cacheDir, "$name.jpg")
    val jpgOptions = ImageCapture.OutputFileOptions.Builder(tempJpg).build()

    shutterSound.play(MediaActionSound.SHUTTER_CLICK)
    feedback.vibrateConfirm()

    val callback =
      object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(results: ImageCapture.OutputFileResults) {
          worker.execute {
            val report =
              if (isDocScan) {
                DocumentScanProcessor.processScannedDocument(
                  file = tempJpg,
                  rollDegrees = rollSnapshot,
                  textGuardBox = docGuard,
                )
              } else {
                HybridImageProcessor.postProcessFile(
                  file = tempJpg,
                  rollDegrees = rollSnapshot,
                  enableAutoLevel = KarsaCameraPrefs.autoLevel(prefs),
                  enableSmartEnhance = KarsaCameraPrefs.smartEnhance(prefs),
                  hasOemExtension = hadExtension,
                )
              }
            val savedUri =
              if (externalImageCapture && externalOutputUri != null) {
                writeToExternalUri(tempJpg, externalOutputUri!!)
              } else {
                CameraMediaStore.savePhoto(this@KarsaCameraActivity, tempJpg, name)
              }
            tempJpg.delete()
            handler.post { onPhotoSaved(savedUri, report) }
          }
        }

        override fun onError(exception: ImageCaptureException) {
          tempJpg.delete()
          handler.post {
            isCapturing = false
            showStatus(getString(R.string.live_recognition_camera_error))
            feedback.speak(getString(R.string.live_recognition_camera_error), shutterButton)
          }
        }
      }

    if (currentMode == CameraMode.PRO_MANUAL && rawJpegEnabled && rawSupported) {
      val tempDng = File(cacheDir, "$name.dng")
      val rawOptions = ImageCapture.OutputFileOptions.Builder(tempDng).build()
      use.takePicture(
        rawOptions,
        jpgOptions,
        worker,
        object : ImageCapture.OnImageSavedCallback {
          override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
            val savedUri = outputFileResults.savedUri
            if (savedUri?.toString()?.endsWith(".dng", ignoreCase = true) == true) {
              CameraMediaStore.saveRawDng(this@KarsaCameraActivity, tempDng, name)
              tempDng.delete()
            } else {
              callback.onImageSaved(outputFileResults)
            }
          }

          override fun onError(exception: ImageCaptureException) {
            tempDng.delete()
            callback.onError(exception)
          }
        },
      )
    } else {
      use.takePicture(jpgOptions, worker, callback)
    }
  }

  private fun onPhotoSaved(uri: Uri?, report: PhotoQualityReport) {
    isCapturing = false
    framingSession.reset()
    if (uri == null) {
      showStatus(getString(R.string.karsa_camera_save_failed))
      feedback.speak(getString(R.string.karsa_camera_save_failed), shutterButton)
      return
    }
    lastCaptureUri = uri
    if (externalImageCapture) {
      externalActionRow.visibility = View.VISIBLE
      feedback.speak(getString(R.string.karsa_camera_photo_saved_confirm), externalActionRow)
      return
    }
    val warning =
      when {
        KarsaCameraPrefs.qualityWarnings(prefs) && report.isBlurry ->
          getString(R.string.karsa_camera_warn_blurry)
        KarsaCameraPrefs.qualityWarnings(prefs) && report.isTooDark ->
          getString(R.string.karsa_camera_warn_dark)
        else -> null
      }
    val msg =
      if (warning != null) "${getString(R.string.karsa_camera_photo_saved)}. $warning"
      else getString(R.string.karsa_camera_photo_saved)
    showStatus(msg)
    feedback.speak(msg, shutterButton, interrupt = true)
  }

  @SuppressLint("MissingPermission")
  private fun startVideoRecording() {
    val video = videoCaptureUseCase ?: return
    if (isStartingRecording || isRecording) return
    if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
      permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
      return
    }
    isStartingRecording = true
    // Finish speaking before opening the microphone so TalkBack audio never leaks into the clip.
    feedback.speak(getString(R.string.karsa_camera_recording_starting), shutterButton, interrupt = true, forceWhenMuted = true)
    handler.postDelayed(
      {
        if (isFinishing || isDestroyed || currentMode != CameraMode.VIDEO) {
          isStartingRecording = false
          return@postDelayed
        }
        val guidanceMode = KarsaCameraPrefs.videoRecordingGuidance(prefs)
        feedback.setRecordingState(true, guidanceMode)
        ViewCompat.setAccessibilityLiveRegion(
          statusBanner,
          if (feedback.isAudioSuppressedForRecording()) ViewCompat.ACCESSIBILITY_LIVE_REGION_NONE
          else ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE,
        )
        feedback.vibrateStartStopVideo()
        val name = CameraMediaStore.timestampName("VID")
        val options =
          MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(CameraMediaStore.videoContentValues(name))
            .build()
        activeRecording =
          video.output
            .prepareRecording(this, options)
            .withAudioEnabled()
            .start(ContextCompat.getMainExecutor(this)) { event ->
              when (event) {
                is VideoRecordEvent.Start -> {
                  isStartingRecording = false
                  isRecording = true
                  recordingStartedAtMs = SystemClock.elapsedRealtime()
                  framingSession.reset()
                  updateModeChrome()
                  scheduleVideoTimer()
                }
                is VideoRecordEvent.Finalize -> {
                  val durationSec = ((SystemClock.elapsedRealtime() - recordingStartedAtMs) / 1000L).coerceAtLeast(0L)
                  isRecording = false
                  isStartingRecording = false
                  activeRecording = null
                  feedback.setRecordingState(false, KarsaCameraPrefs.videoRecordingGuidance(prefs))
                  ViewCompat.setAccessibilityLiveRegion(statusBanner, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
                  feedback.vibrateStartStopVideo()
                  updateModeChrome()
                  if (!event.hasError()) {
                    lastCaptureUri = event.outputResults.outputUri
                    if (externalVideoCapture) {
                      externalActionRow.visibility = View.VISIBLE
                    }
                    val msg = getString(R.string.karsa_camera_video_saved, durationSec.toInt())
                    showStatus(msg)
                    feedback.speak(msg, shutterButton, interrupt = true, forceWhenMuted = true)
                  } else {
                    showStatus(getString(R.string.live_recognition_camera_error))
                    feedback.speak(getString(R.string.live_recognition_camera_error), shutterButton, forceWhenMuted = true)
                  }
                }
              }
            }
      },
      VIDEO_SPEECH_GUARD_MS,
    )
  }

  private fun stopVideoRecording() {
    activeRecording?.stop()
  }

  private fun scheduleVideoTimer() {
    if (!isRecording) return
    val elapsed = ((SystemClock.elapsedRealtime() - recordingStartedAtMs) / 1000L).toInt()
    recordTimerText.visibility = View.VISIBLE
    recordTimerText.text = String.format(Locale.US, "%02d:%02d", elapsed / 60, elapsed % 60)
    handler.postDelayed({ scheduleVideoTimer() }, 500L)
  }

  private fun finishWithExternalResult() {
    val uri = lastCaptureUri ?: return
    val data = Intent().apply { this.data = uri; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    setResult(Activity.RESULT_OK, data)
    finish()
  }

  private fun writeToExternalUri(src: File, uri: Uri): Uri? =
    try {
      contentResolver.openOutputStream(uri)?.use { out ->
        src.inputStream().use { input -> input.copyTo(out) }
      }
      uri
    } catch (_: Exception) {
      null
    }

  private fun applyLensSelection(index: Int, announce: Boolean) {
    val stop = lensStops.getOrNull(index) ?: return
    val prevIndex = selectedStopIndex
    val prev = lensStops.getOrNull(prevIndex)
    val extTransition =
      currentMode != CameraMode.VIDEO &&
        currentMode != CameraMode.PORTRAIT &&
        activeProcessingOption != ProcessingModeOption.NONE &&
        shouldSuppressExtensionForStop(prev) != shouldSuppressExtensionForStop(stop)
    val needsRebind =
      prev == null ||
        prev.targetCameraId != stop.targetCameraId ||
        prev.usesPhysicalBinding != stop.usesPhysicalBinding ||
        extTransition
    if (isRecording && needsRebind) {
      lensControl.setSelectedIndex(prevIndex, notify = false)
      if (announce) {
        feedback.speak(getString(R.string.karsa_camera_lens_switch_blocked_recording), lensControl)
      }
      return
    }
    selectedStopIndex = index
    if (needsRebind) {
      bindSession()
    } else {
      applyCurrentZoomRatio()
    }
    if (announce) {
      feedback.speak(
        getString(R.string.karsa_camera_ctrl_announced, getString(R.string.karsa_camera_ctrl_lens), formatLensLabel(stop)),
        lensControl,
      )
    }
  }

  private fun applyCurrentZoomRatio() {
    val stop = lensStops.getOrNull(selectedStopIndex) ?: return
    val cam = activeCamera ?: return
    val ratio = if (stop.usesPhysicalBinding || stop.isStandaloneCamera) 1f else stop.zoomRatio
    val state = cam.cameraInfo.zoomState.value
    val clamped = if (state != null) ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio) else ratio
    cam.cameraControl.setZoomRatio(clamped)
  }

  private fun currentZoomRatio(): Float =
    lensStops.getOrNull(selectedStopIndex)?.zoomRatio ?: 1f

  private fun toggleFrontBack() {
    useFrontCamera = !useFrontCamera
    KarsaCameraPrefs.setLastFacingFront(prefs, useFrontCamera)
    // Reset screen flash when switching away from the front camera.
    if (!useFrontCamera && activeFlashOption == FlashOption.SCREEN_FLASH) {
      activeFlashOption = FlashOption.AUTO
      KarsaCameraPrefs.setFlashOption(prefs, activeFlashOption)
    }
    refreshLensStops()
    bindSession()
    feedback.speak(
      getString(if (useFrontCamera) R.string.karsa_camera_front_active else R.string.karsa_camera_rear_active),
      switchCameraButton,
    )
  }

  private fun flashOptionsForFacing(): List<FlashOption> =
    if (useFrontCamera) {
      listOf(FlashOption.AUTO, FlashOption.SCREEN_FLASH, FlashOption.OFF)
    } else {
      listOf(FlashOption.AUTO, FlashOption.ON, FlashOption.OFF)
    }

  private fun updateFlashControlItems() {
    val opts = flashOptionsForFacing()
    if (!opts.contains(activeFlashOption)) activeFlashOption = opts.first()
    flashControl.setItems(opts.map { flashLabel(it) }, opts.indexOf(activeFlashOption).coerceAtLeast(0))
  }

  private fun applyFlashMode() {
    val cap = imageCaptureUseCase ?: return
    val mode =
      when (activeFlashOption) {
        FlashOption.ON -> ImageCapture.FLASH_MODE_ON
        FlashOption.OFF -> ImageCapture.FLASH_MODE_OFF
        FlashOption.SCREEN_FLASH -> if (useFrontCamera && cap.screenFlash != null) ImageCapture.FLASH_MODE_SCREEN else ImageCapture.FLASH_MODE_OFF
        FlashOption.AUTO -> ImageCapture.FLASH_MODE_AUTO
      }
    runCatching { cap.flashMode = mode }
  }

  private fun updateProCapabilities() {
    val cam = activeCamera ?: return
    val exposure = cam.cameraInfo.exposureState
    evRangeMin = exposure.exposureCompensationRange.lower
    evRangeMax = exposure.exposureCompensationRange.upper
    evStepFloat = exposure.exposureCompensationStep.toFloat()
    val evLabels = (evRangeMin..evRangeMax).map { ProControlsMath.formatEv(it, evStepFloat) }
    val zeroIdx = (-evRangeMin).coerceIn(0, (evLabels.size - 1).coerceAtLeast(0))
    evControl.setItems(evLabels, zeroIdx)
    selectedEvIndex = 0

    val chars = runCatching { Camera2Interop.getCameraCharacteristics(cam.cameraInfo) }.getOrNull()
    val isoRange = chars?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
    isoSteps = if (isoRange != null) ProControlsMath.buildIsoSteps(isoRange.lower, isoRange.upper) else listOf(null)
    isoControl.setItems(isoSteps.map { ProControlsMath.formatIso(it) }, 0)
    isoControl.visibility = if (isoSteps.size > 1) View.VISIBLE else View.GONE

    val expRange = chars?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    shutterSteps = if (expRange != null) ProControlsMath.buildShutterSteps(expRange.lower, expRange.upper) else listOf(null)
    shutterControl.setItems(shutterSteps.map { ProControlsMath.formatShutter(it) }, 0)
    shutterControl.visibility = if (shutterSteps.size > 1) View.VISIBLE else View.GONE

    val minFocus = chars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    focusSteps = ProControlsMath.buildFocusDiopterSteps(minFocus)
    focusControl.setItems(focusSteps.map { ProControlsMath.formatFocusDiopter(it) }, 0)
    focusControl.visibility = if (focusSteps.size > 1) View.VISIBLE else View.GONE
  }

  private fun applyProCamera2Settings() {
    val cam = activeCamera ?: return
    val iso = isoSteps.getOrNull(selectedIsoIndex)
    val shutterNs = shutterSteps.getOrNull(selectedShutterIndex)
    val focusDiopter = focusSteps.getOrNull(selectedFocusIndex)
    val wb = WhiteBalanceOption.entries.getOrNull(selectedWbIndex) ?: WhiteBalanceOption.AUTO

    val configurator =
      Camera2Interop.forCameraControl { interop ->
        if (iso != null || shutterNs != null) {
          interop.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
          iso?.let { interop.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, it) }
          shutterNs?.let { interop.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, it) }
        } else {
          interop.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        }
        if (focusDiopter != null) {
          interop.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
          interop.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, focusDiopter)
        } else {
          interop.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }
        interop.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, wb.camera2Mode)
      }
    cam.cameraControl.applyInteropAsync(configurator)
  }

  private fun ensureObjectModelReady() {
    if (ObjectModelManager.isDownloaded(this)) return
    if (ObjectModelManager.isDownloading()) {
      showStatus(getString(R.string.karsa_camera_model_downloading, 0))
      return
    }
    showStatus(getString(R.string.karsa_camera_model_downloading, 0))
    feedback.speak(getString(R.string.karsa_camera_model_downloading, 0), statusBanner)
    ObjectModelManager.download(
      context = this,
      onProgress = { pct ->
        handler.post { if (!isDestroyed) showStatus(getString(R.string.karsa_camera_model_downloading, pct)) }
      },
      onResult = { result ->
        handler.post {
          if (isDestroyed) return@post
          if (result.isSuccess) {
            objectDetector.resetFailure()
            objectModelErrorAnnounced = false
            showStatus(getString(R.string.karsa_camera_model_ready))
            feedback.speak(getString(R.string.karsa_camera_model_ready), statusBanner)
          } else {
            showStatus(getString(R.string.karsa_camera_model_download_failed))
            feedback.speak(getString(R.string.karsa_camera_model_download_failed), statusBanner)
          }
        }
      },
    )
  }

  private fun showTargetObjectDialog() {
    if (currentMode == CameraMode.VIDEO && !ObjectModelManager.isDownloaded(this)) {
      ensureObjectModelReady()
    }
    val labels = CocoObjectLabels.QUICK_KEYS.map { CocoObjectLabels.displayName(it) }
    val input =
      EditText(this).apply {
        hint = getString(R.string.karsa_camera_target_hint)
        inputType = InputType.TYPE_CLASS_TEXT
      }
    val container =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(8))
        addView(input)
        val dictate =
          Button(this@KarsaCameraActivity).apply {
            text = getString(R.string.karsa_camera_target_dictate)
            isAllCaps = false
            setOnClickListener {
              val intent =
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                  putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                }
              runCatching { dictateTargetLauncher.launch(intent) }
            }
          }
        addView(dictate)
      }
    AlertDialog.Builder(this)
      .setTitle(R.string.karsa_camera_target_picker_title)
      .setView(container)
      .setItems(labels.toTypedArray()) { _, which ->
        targetObjectLabel = CocoObjectLabels.QUICK_KEYS[which]
        KarsaCameraPrefs.setObjectTarget(prefs, targetObjectLabel)
        updateTargetChip()
        framingSession.reset()
      }
      .setPositiveButton(android.R.string.ok) { _, _ ->
        applyTargetQuery(input.text.toString())
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun applyTargetQuery(query: String) {
    val match = CocoObjectLabels.findMatchingCategory(query)
    if (match != null) {
      targetObjectLabel = match
      KarsaCameraPrefs.setObjectTarget(prefs, match)
      updateTargetChip()
      framingSession.reset()
      feedback.speak(getString(R.string.karsa_camera_target_set, CocoObjectLabels.displayName(match)), targetObjectButton)
    } else if (query.isNotBlank()) {
      feedback.speak(getString(R.string.karsa_camera_target_unknown, query), targetObjectButton)
    }
  }

  private fun updateTargetChip() {
    val current = targetObjectLabel
    if (current == null) {
      targetObjectButton.text = getString(R.string.karsa_camera_target_choose)
      clearTargetButton.visibility = View.GONE
    } else {
      targetObjectButton.text = getString(R.string.karsa_camera_target_active, CocoObjectLabels.displayName(current))
      clearTargetButton.visibility = View.VISIBLE
    }
  }

  private fun updateRawButton() {
    rawToggleButton.visibility = if (rawSupported) View.VISIBLE else View.GONE
    rawToggleButton.text = if (rawJpegEnabled) getString(R.string.karsa_camera_pro_raw_on) else getString(R.string.karsa_camera_pro_raw_off)
    rawToggleButton.setTextColor(if (rawJpegEnabled) Color.BLACK else Color.WHITE)
    rawToggleButton.setBackgroundColor(if (rawJpegEnabled) COLOR_ACCENT else COLOR_SURFACE)
  }

  private fun openCameraSettings() {
    startActivity(
      Intent(this, TalkBackPreferencesActivity::class.java)
        .putExtra(TalkBackPreferencesActivity.FRAGMENT_NAME, KarsaCameraSettingsFragment::class.java.name)
    )
  }

  private fun startSensors() {
    val mgr = sensors ?: return
    mgr.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let { gravity ->
      val listener =
        object : SensorEventListener {
          override fun onSensorChanged(event: SensorEvent) {
            if (event.values.size < 2) return
            val roll = Math.toDegrees(atan2(event.values[0].toDouble(), event.values[1].toDouble())).toFloat()
            currentRollDeg = roll
            overlayView.updateHorizon(roll)
          }

          override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
      mgr.registerListener(listener, gravity, SensorManager.SENSOR_DELAY_UI, handler)
      gravityListener = listener
    }
    mgr.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { gyro ->
      val listener =
        object : SensorEventListener {
          override fun onSensorChanged(event: SensorEvent) {
            val v = event.values
            if (v.size < 3) return
            val speed = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            if (speed > 0.16f) {
              phoneMoving = true
              lastGyroAtMs = SystemClock.elapsedRealtime()
            } else if (SystemClock.elapsedRealtime() - lastGyroAtMs > 250L) {
              phoneMoving = false
            }
          }

          override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
      mgr.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_UI, handler)
      gyroListener = listener
    }
    mgr.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { light ->
      val listener =
        object : SensorEventListener {
          override fun onSensorChanged(event: SensorEvent) {
            if (event.values.isEmpty()) return
            val lux = event.values[0]
            if (currentMode == CameraMode.DOCUMENT_SCAN && !torchOn && lux < 10f) {
              activeCamera?.takeIf { it.cameraInfo.hasFlashUnit() }?.let {
                torchOn = true
                it.cameraControl.enableTorch(true)
              }
            }
          }

          override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
      mgr.registerListener(listener, light, SensorManager.SENSOR_DELAY_NORMAL, handler)
      lightListener = listener
    }
  }

  private fun stopSensors() {
    val mgr = sensors ?: return
    gravityListener?.let { mgr.unregisterListener(it) }
    gyroListener?.let { mgr.unregisterListener(it) }
    lightListener?.let { mgr.unregisterListener(it) }
    gravityListener = null
    gyroListener = null
    lightListener = null
  }

  private fun showStatus(text: String) {
    statusBanner.text = text
    statusBanner.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
  }

  private fun shutterDrawable(recording: Boolean): GradientDrawable =
    GradientDrawable().apply {
      shape = if (recording) GradientDrawable.RECTANGLE else GradientDrawable.OVAL
      cornerRadius = if (recording) dp(16).toFloat() else 0f
      setColor(if (recording) 0xFFFF453A.toInt() else Color.WHITE)
      setStroke(dp(3), if (recording) Color.WHITE else COLOR_ACCENT)
    }

  private fun setupOrientationListener() {
    orientationListener =
      object : OrientationEventListener(this) {
        override fun onOrientationChanged(orientation: Int) {
          val snapped = CameraAspectRatioMath.snapOrientationToSurfaceRotation(orientation, deviceRotation)
          if (snapped == deviceRotation) return
          val wasLandscape = CameraAspectRatioMath.isLandscapeRotation(deviceRotation)
          val nowLandscape = CameraAspectRatioMath.isLandscapeRotation(snapped)
          deviceRotation = snapped
          imageCaptureUseCase?.targetRotation = snapped
          videoCaptureUseCase?.targetRotation = snapped
          analysisUseCase?.targetRotation = snapped
          if (wasLandscape != nowLandscape && !isRecording && !isCapturing) {
            refreshRatioControlItems()
            updatePreviewContainerLayout()
            if (cameraProvider != null) bindSession()
          }
        }
      }
  }

  private fun currentDisplayRotation(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      display?.rotation ?: Surface.ROTATION_0
    } else {
      @Suppress("DEPRECATION")
      windowManager.defaultDisplay.rotation
    }

  private fun refreshRatioControlItems() {
    if (!::ratioControl.isInitialized) return
    val labels = AspectRatioOption.entries.map { ratioLabel(it) }
    ratioControl.setItems(labels, AspectRatioOption.entries.indexOf(activeAspectRatio).coerceAtLeast(0))
  }

  private fun ratioLabel(opt: AspectRatioOption): String {
    val landscape = CameraAspectRatioMath.isLandscapeRotation(deviceRotation)
    return when (opt) {
      AspectRatioOption.AUTO -> {
        val eff = CameraAspectRatioMath.effectiveRatio(opt, currentMode)
        getString(R.string.karsa_camera_ratio_auto, CameraAspectRatioMath.shortRatioToken(eff, landscape))
      }
      AspectRatioOption.RATIO_4_3 -> CameraAspectRatioMath.shortRatioToken(opt, landscape)
      AspectRatioOption.RATIO_16_9 -> CameraAspectRatioMath.shortRatioToken(opt, landscape)
      AspectRatioOption.RATIO_4_5 ->
        getString(R.string.karsa_camera_ratio_portrait, CameraAspectRatioMath.shortRatioToken(opt, landscape))
      AspectRatioOption.RATIO_1_1 -> getString(R.string.karsa_camera_ratio_square)
      AspectRatioOption.RATIO_FULL -> getString(R.string.karsa_camera_ratio_full)
    }
  }

  private fun updatePreviewContainerLayout() {
    if (!::viewfinderFrame.isInitialized || !::previewFrameContainer.isInitialized) return
    val parentW = viewfinderFrame.width
    val parentH = viewfinderFrame.height
    if (parentW <= 0 || parentH <= 0) return
    val (num, den) =
      CameraAspectRatioMath.viewportDimensions(
        option = activeAspectRatio,
        mode = currentMode,
        isLandscape = CameraAspectRatioMath.isLandscapeRotation(deviceRotation),
        screenW = parentW,
        screenH = parentH,
      )
    val targetRatio = num.toFloat() / den.coerceAtLeast(1).toFloat()
    val parentRatio = parentW.toFloat() / parentH.toFloat()
    val w: Int
    val h: Int
    if (targetRatio > parentRatio) {
      w = parentW
      h = (parentW / targetRatio).toInt().coerceAtLeast(1)
    } else {
      h = parentH
      w = (parentH * targetRatio).toInt().coerceAtLeast(1)
    }
    val lp = previewFrameContainer.layoutParams as FrameLayout.LayoutParams
    if (lp.width != w || lp.height != h) {
      lp.width = w
      lp.height = h
      lp.gravity = Gravity.CENTER
      previewFrameContainer.layoutParams = lp
    }
  }

  private fun modeLabel(mode: CameraMode): String =
    when (mode) {
      CameraMode.SELFIE_GROUP -> getString(R.string.karsa_camera_mode_selfie_group)
      CameraMode.PORTRAIT -> getString(R.string.karsa_camera_mode_portrait)
      CameraMode.OBJECT_SCENE -> getString(R.string.karsa_camera_mode_object_scene)
      CameraMode.DOCUMENT_SCAN -> getString(R.string.karsa_camera_mode_document)
      CameraMode.PRO_MANUAL -> getString(R.string.karsa_camera_mode_pro)
      CameraMode.VIDEO -> getString(R.string.karsa_camera_mode_video)
    }

  private fun formatLensLabel(stop: CameraLensOption): String {
    val ratio = stop.shortRatioLabel()
    val kindName =
      when (stop.kind) {
        LensKind.MACRO -> getString(R.string.karsa_camera_lens_macro)
        LensKind.ULTRA_WIDE, LensKind.FRONT_WIDE -> getString(R.string.karsa_camera_lens_ultrawide)
        LensKind.MAIN -> getString(R.string.karsa_camera_lens_main)
        LensKind.TELEPHOTO -> getString(R.string.karsa_camera_lens_tele)
        LensKind.DIGITAL_ZOOM -> getString(R.string.karsa_camera_lens_zoom)
        LensKind.FRONT -> getString(R.string.karsa_camera_lens_front)
      }
    return "$ratio $kindName"
  }

  private fun flashLabel(opt: FlashOption): String =
    when (opt) {
      FlashOption.AUTO -> getString(R.string.karsa_camera_flash_auto)
      FlashOption.ON -> getString(R.string.karsa_camera_flash_on)
      FlashOption.OFF -> getString(R.string.karsa_camera_flash_off)
      FlashOption.SCREEN_FLASH -> getString(R.string.karsa_camera_flash_screen)
    }

  private fun processingLabel(opt: ProcessingModeOption): String =
    when (opt) {
      ProcessingModeOption.AUTO -> getString(R.string.karsa_camera_proc_auto)
      ProcessingModeOption.HDR -> getString(R.string.karsa_camera_proc_hdr)
      ProcessingModeOption.NIGHT -> getString(R.string.karsa_camera_proc_night)
      ProcessingModeOption.BOKEH -> getString(R.string.karsa_camera_proc_bokeh)
      ProcessingModeOption.FACE_RETOUCH -> getString(R.string.karsa_camera_proc_retouch)
      ProcessingModeOption.NONE -> getString(R.string.karsa_camera_proc_standard)
    }

  private fun wbLabel(opt: WhiteBalanceOption): String =
    when (opt) {
      WhiteBalanceOption.AUTO -> getString(R.string.karsa_camera_wb_auto)
      WhiteBalanceOption.DAYLIGHT -> getString(R.string.karsa_camera_wb_daylight)
      WhiteBalanceOption.CLOUDY -> getString(R.string.karsa_camera_wb_cloudy)
      WhiteBalanceOption.INCANDESCENT -> getString(R.string.karsa_camera_wb_incandescent)
      WhiteBalanceOption.FLUORESCENT -> getString(R.string.karsa_camera_wb_fluorescent)
      WhiteBalanceOption.SHADE -> getString(R.string.karsa_camera_wb_shade)
    }

  private fun formatTimer(opt: TimerOption): String =
    if (opt == TimerOption.OFF) getString(R.string.karsa_camera_timer_off) else "${opt.seconds}s"

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

  private companion object {
    const val TAG = "KarsaCamera"
    const val ANALYSIS_INTERVAL_MS = 380L
    const val VIDEO_SPEECH_GUARD_MS = 900L
    const val COLOR_SURFACE = 0xFF1C1C1E.toInt()
    const val COLOR_ACCENT = 0xFFFFD60A.toInt()

    fun defaultVisibleModes(): List<CameraMode> =
      listOf(
        CameraMode.SELFIE_GROUP,
        CameraMode.OBJECT_SCENE,
        CameraMode.DOCUMENT_SCAN,
        CameraMode.PRO_MANUAL,
        CameraMode.VIDEO,
      )
  }
}
