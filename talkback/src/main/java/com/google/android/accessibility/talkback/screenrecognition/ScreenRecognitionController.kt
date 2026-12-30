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

package com.google.android.accessibility.talkback.screenrecognition

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.gesture.AppGestures
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.monitor.ScreenMonitor
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.libraries.accessibility.utils.device.ScreenUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Coordinates Screen Recognition capture, on-device analysis, transparent overlay lifecycle,
 * slider adjustment gestures, and per-app auto-resume. Owned by [TalkBackService] with no static
 * service or context references.
 */
class ScreenRecognitionController(private val service: TalkBackService) :
  ScreenRecognitionOverlay.Callbacks {

  private val prefs: SharedPreferences = SharedPreferencesUtils.getSharedPreferences(service)
  private val modelManager = ScreenRecognitionModelManager.get(service)
  private val pipeline = ScreenRecognitionPipeline(service, modelManager.store)
  private val overlay = ScreenRecognitionOverlay(service, this)
  private val main = Handler(Looper.getMainLooper())
  private val gestures = Handler(Looper.getMainLooper())
  private val worker =
    ThreadPoolExecutor(
      1,
      1,
      30L,
      TimeUnit.SECONDS,
      ArrayBlockingQueue(2),
      { runnable -> Thread(runnable, "screen-rec-worker").apply { isDaemon = true } },
      ThreadPoolExecutor.DiscardOldestPolicy(),
    )

  private val prefsListener =
    SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key != null && key.startsWith("pref_screen_recognition")) {
        main.post { onSettingsChanged(key) }
      }
    }

  private var scanRunning = false
  private var activeAppPackage: String? = null
  private var activeAppWindowId: Int = -1
  private var activeBounds = Rect()
  private var currentElements: List<VisualElement> = emptyList()
  private var screenInteractive = true
  private var suspended = false
  private var directDragActive = false
  private var touchPassActive = false
  private var destroyed = false

  private val contentDebouncedScan = Runnable { scheduleScan(skipIfUnchanged = true) }

  init {
    prefs.registerOnSharedPreferenceChangeListener(prefsListener)
  }

  val isShowing: Boolean
    get() = overlay.isShowing

  fun replacesWindow(id: Int): Boolean =
    overlay.isShowing && currentElements.isNotEmpty() && activeAppWindowId == id

  fun navigationTarget(currentWindow: Int?, forward: Boolean): AccessibilityNodeInfo? {
    if (!overlay.isShowing || currentElements.isEmpty()) return null
    if (currentWindow != null && currentWindow != activeAppWindowId) return null
    val root = service.windows.firstOrNull { isOwnWindow(service, it) }?.root ?: return null
    if (root.childCount == 0) return null
    return root.getChild(if (forward) 0 else root.childCount - 1)
  }

  fun isOwnWindow(context: Context, window: AccessibilityWindowInfo): Boolean =
    overlay.isShowing &&
      window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
      TextUtils.equals(window.title, context.getString(R.string.screen_recognition_overlay_title))

  fun isActiveForCurrentApp(): Boolean {
    val pkg = currentForegroundPackage() ?: return false
    return ScreenRecognitionSettings.isEnabledForApp(prefs, pkg)
  }

  /** Toggles Screen Recognition for the current foreground app and speaks the new state. */
  fun toggleForCurrentApp(): Boolean {
    if (!isSupported()) return false
    val pkg = currentForegroundPackage()
    if (pkg == null) {
      speak(service.getString(R.string.screen_recognition_no_app))
      return false
    }
    val enabled = ScreenRecognitionSettings.toggleForApp(prefs, pkg)
    if (enabled) {
      failureReported = false
      maybeShowModelHint()
      evaluateState(forceScan = true)
      if (overlay.isShowing) speak(service.getString(R.string.screen_recognition_turned_on))
      else reportFailure()
    } else {
      deactivate()
      speak(service.getString(R.string.screen_recognition_turned_off))
    }
    return true
  }

  fun refreshNow(): Boolean {
    if (!isSupported() || !isActiveForCurrentApp()) return false
    failureReported = false
    if (!overlay.isShowing) {
      evaluateState(forceScan = true)
      if (!overlay.isShowing) reportFailure()
      return overlay.isShowing
    }
    pipeline.clearFrameCache()
    scheduleScan(skipIfUnchanged = false)
    speak(service.getString(R.string.screen_recognition_refreshing))
    return true
  }

  /** Forwards a scroll gesture to the underlying app and re-scans after the list settles. */
  fun forwardScroll(forward: Boolean): Boolean {
    if (currentElements.isEmpty() || !overlay.isShowing || activeBounds.isEmpty || directDragActive || touchPassActive) {
      return false
    }
    val token = generation
    touchPassActive = true
    overlay.setTouchable(false)
    gestures.postDelayed(
      {
        if (destroyed || token != generation || !overlay.isShowing) {
          touchPassActive = false
          return@postDelayed
        }
        ScreenRecognitionTouchBridge.scroll(service, activeBounds, forward) {
          if (token != generation || destroyed) return@scroll
          touchPassActive = false
          if (overlay.isShowing) {
            overlay.setTouchable(true)
            gestures.postDelayed({ scheduleScan(skipIfUnchanged = false) }, POST_SCROLL_SCAN_DELAY_MS)
          }
        }
      },
      TOUCH_PASS_SETTLE_MS,
    )
    return true
  }

  fun onAppWindowShown(packageName: CharSequence?) {
    if (destroyed) return
    val previous = generation
    evaluateState(forceScan = false)
    if (previous == generation) onWindowContentChanged(packageName)
  }

  fun onWindowsChanged() {
    if (destroyed || touchPassActive) return
    evaluateState(forceScan = false)
  }

  fun onWindowContentChanged(packageName: CharSequence?) {
    if (destroyed || !overlay.isShowing || directDragActive || touchPassActive) return
    if (packageName != null && activeAppPackage != null && !TextUtils.equals(packageName, activeAppPackage)) {
      return
    }
    main.removeCallbacks(contentDebouncedScan)
    main.postDelayed(contentDebouncedScan, CONTENT_DEBOUNCE_MS)
  }

  fun onConfigurationChanged(@Suppress("UNUSED_PARAMETER") newConfig: Configuration) {
    if (destroyed || !overlay.isShowing) return
    evaluateState(forceScan = true)
  }

  fun onScreenChanged(interactive: Boolean) {
    screenInteractive = interactive
    if (!interactive) {
      deactivate()
    } else {
      evaluateState(forceScan = false)
    }
  }

  fun setSuspended(isSuspended: Boolean) {
    suspended = isSuspended
    if (isSuspended) deactivate() else evaluateState(forceScan = false)
  }

  fun onCallStarted() {
    deactivate()
  }

  fun destroy() {
    destroyed = true
    prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
    deactivate()
    worker.shutdownNow()
    pipeline.close()
  }

  private fun onSettingsChanged(key: String) {
    if (key == ScreenRecognitionSettings.PREF_DEBUG_OUTLINES) {
      overlay.setDebugOutlines(ScreenRecognitionSettings.debugOutlines(prefs))
    } else if (key == ScreenRecognitionSettings.PREF_MODE || key == ScreenRecognitionSettings.PREF_MODEL_ID || key == ScreenRecognitionSettings.PREF_ICON_CLASSIFIER) {
      pipeline.clearFrameCache()
      if (overlay.isShowing) scheduleScan(skipIfUnchanged = false)
    } else if (key == ScreenRecognitionSettings.PREF_ENABLED_APPS) {
      evaluateState(forceScan = false)
    }
  }

  private fun evaluateState(forceScan: Boolean) {
    if (!isSupported() || destroyed || suspended || !screenInteractive || ScreenMonitor.isDeviceLocked(service)) {
      deactivate()
      return
    }
    val pkg = currentForegroundPackage()
    if (pkg == null || !ScreenRecognitionSettings.isEnabledForApp(prefs, pkg)) {
      deactivate()
      return
    }
    if (shouldPauseForSystemUi()) {
      deactivate()
      return
    }
    val window = service.windows.firstOrNull {
      it.type == AccessibilityWindowInfo.TYPE_APPLICATION && TextUtils.equals(it.root?.packageName, pkg)
    }
    val bounds = computeAppOverlayBounds()
    if (window != null) {
      val appBounds = Rect()
      window.getBoundsInScreen(appBounds)
      if (!bounds.intersect(appBounds)) bounds.setEmpty()
    }
    if (bounds.isEmpty) {
      deactivate()
      return
    }
    val windowId = window?.id ?: -1
    val changed = pkg != activeAppPackage || windowId != activeAppWindowId || bounds != activeBounds
    if (changed) {
      failureReported = false
      deactivate()
      activeAppPackage = pkg
      activeAppWindowId = windowId
      activeBounds = bounds
    }
    val attaching = !overlay.isShowing
    overlay.show(bounds, ScreenRecognitionSettings.debugOutlines(prefs))
    if (!overlay.isShowing) {
      reportFailure()
    } else if (attaching || changed || forceScan) {
      scheduleScan(skipIfUnchanged = false)
    }
  }

  private fun deactivate() {
    gestures.removeCallbacksAndMessages(null)
    generation++
    pendingScan = false
    pipeline.clearFrameCache()
    main.removeCallbacks(contentDebouncedScan)
    directDragActive = false
    touchPassActive = false
    activeAppPackage = null
    activeAppWindowId = -1
    currentElements = emptyList()
    overlay.hide()
  }

  private var generation = 0L
  private var pendingScan = false
  private var failureReported = false

  private fun reportFailure() {
    if (!failureReported) speak(service.getString(R.string.screen_recognition_failed))
    failureReported = true
  }

  private fun finishScan(token: Long, elements: List<VisualElement>?) {
    scanRunning = false
    if (token == generation && !destroyed && overlay.isShowing && !directDragActive && !touchPassActive) {
      currentElements = elements.orEmpty()
      overlay.setElements(currentElements)
      if (currentElements.isEmpty()) {
        pipeline.clearFrameCache()
        if (!pendingScan) reportFailure()
      } else {
        failureReported = false
      }
    }
    if (pendingScan && !touchPassActive) {
      pendingScan = false
      scheduleScan(skipIfUnchanged = false)
    }
  }

  private fun scheduleScan(skipIfUnchanged: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || destroyed || !overlay.isShowing || directDragActive || touchPassActive) {
      return
    }
    main.removeCallbacks(contentDebouncedScan)
    if (scanRunning) {
      pendingScan = true
      return
    }
    scanRunning = true
    val token = generation
    val targetWindowId = activeAppWindowId
    val bounds = Rect(activeBounds)
    val hideOutlinesForCapture =
      Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        ScreenRecognitionSettings.debugOutlines(prefs)
    if (hideOutlinesForCapture) {
      overlay.setDebugOutlines(false)
    }
    captureBitmap(targetWindowId, bounds) { bitmap ->
      if (hideOutlinesForCapture) {
        overlay.setDebugOutlines(ScreenRecognitionSettings.debugOutlines(prefs))
      }
      if (bitmap == null || destroyed || token != generation || !overlay.isShowing) {
        bitmap?.recycle()
        finishScan(token, null)
        return@captureBitmap
      }
      val hybrid = ScreenRecognitionSettings.isHybrid(prefs)
      val nativeNodes = if (hybrid) collectLabeledNativeNodes(targetWindowId) else emptyList()
      val prev = currentElements
      val modelId = ScreenRecognitionSettings.modelId(prefs)
      val useIcons = ScreenRecognitionSettings.useIconClassifier(prefs)

      if (destroyed || worker.isShutdown) {
        bitmap.recycle()
        finishScan(token, null)
        return@captureBitmap
      }
      try {
        worker.execute {
          try {
            val result =
              pipeline.analyze(
                bitmap = bitmap,
                windowOffsetX = bounds.left,
                windowOffsetY = bounds.top,
                preferredModelId = modelId,
                useIconClassifier = useIcons,
                hybridMode = hybrid,
                nativeNodes = nativeNodes,
                previousElements = prev,
                skipIfUnchanged = skipIfUnchanged,
              )
            main.post { finishScan(token, result.elements) }
          } catch (e: Throwable) {
            LogUtils.e(TAG, "Screen recognition scan failed: %s", e)
            main.post { finishScan(token, null) }
          } finally {
            bitmap.recycle()
          }
        }
      } catch (_: RejectedExecutionException) {
        bitmap.recycle()
        finishScan(token, null)
      }
    }
  }

  @RequiresApi(Build.VERSION_CODES.R)
  private fun captureBitmap(
    windowId: Int,
    cropBounds: Rect,
    onCaptured: (Bitmap?) -> Unit,
  ) {
    val windowCapture = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && windowId != -1
    val windowBounds = Rect()
    if (windowCapture) {
      service.windows.firstOrNull { it.id == windowId }?.getBoundsInScreen(windowBounds)
    }
    val callback =
      object : TakeScreenshotCallback {
        override fun onSuccess(screenshot: ScreenshotResult) {
          val converted =
            try {
              screenshot.hardwareBuffer.use { buffer ->
                val wrapped = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                val copy = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                wrapped?.recycle()
                copy
              }
            } catch (e: RuntimeException) {
              LogUtils.w(TAG, "Could not wrap screenshot buffer: %s", e)
              null
            }
          if (converted == null) {
            onCaptured(null)
            return
          }
          val local = Rect(cropBounds)
          if (windowCapture && converted.width == windowBounds.width() && converted.height == windowBounds.height()) {
            local.offset(-windowBounds.left, -windowBounds.top)
          }
          val cropped = cropToBounds(converted, local)
          if (cropped !== converted) converted.recycle()
          onCaptured(cropped)
        }

        override fun onFailure(errorCode: Int) {
          LogUtils.w(TAG, "Screen recognition screenshot failed: code=%d", errorCode)
          onCaptured(null)
        }
      }
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && windowCapture) {
        service.takeScreenshotOfWindow(windowId, service.mainExecutor, callback)
      } else {
        service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback)
      }
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "takeScreenshot threw: %s", e)
      onCaptured(null)
    }
  }

  private fun cropToBounds(source: Bitmap, bounds: Rect): Bitmap {
    if (bounds.isEmpty) return source
    val left = bounds.left.coerceIn(0, source.width - 1)
    val top = bounds.top.coerceIn(0, source.height - 1)
    val right = bounds.right.coerceIn(left + 1, source.width)
    val bottom = bounds.bottom.coerceIn(top + 1, source.height)
    if (left == 0 && top == 0 && right == source.width && bottom == source.height) return source
    return Bitmap.createBitmap(source, left, top, right - left, bottom - top)
  }

  override fun onElementClick(element: VisualElement) = performTapOrLongPress(element, longPress = false)

  override fun onElementLongClick(element: VisualElement) = performTapOrLongPress(element, longPress = true)

  private fun performTapOrLongPress(element: VisualElement, longPress: Boolean) {
    if (!overlay.isShowing || touchPassActive) return
    val center = PointF(element.bounds.exactCenterX(), element.bounds.exactCenterY())
    val token = generation
    touchPassActive = true
    overlay.setTouchable(false)
    gestures.postDelayed(
      {
        if (destroyed || token != generation || !overlay.isShowing) {
          touchPassActive = false
          return@postDelayed
        }
        val onDone: (Boolean) -> Unit = {
          if (token == generation && !destroyed) {
            gestures.postDelayed(
              {
                if (token != generation || destroyed) return@postDelayed
                touchPassActive = false
                if (overlay.isShowing) {
                  overlay.setTouchable(true)
                  evaluateState(forceScan = false)
                  if (overlay.isShowing) {
                    gestures.postDelayed({ scheduleScan(skipIfUnchanged = false) }, POST_CLICK_SCAN_DELAY_MS)
                  }
                }
              },
              POST_TAP_REENABLE_MS,
            )
          }
        }
        if (longPress) {
          ScreenRecognitionTouchBridge.longPress(service, center, onDone)
        } else {
          ScreenRecognitionTouchBridge.tap(service, center, onDone)
        }
      },
      TOUCH_PASS_SETTLE_MS,
    )
  }

  override fun onSliderAdjust(element: VisualElement, deltaPercent: Float) {
    val value = element.valuePercent
    if (value != null && ((deltaPercent > 0 && value >= 100f) || (deltaPercent < 0 && value <= 0f))) {
      service.feedbackReturner?.returnFeedback(EVENT_ID_UNTRACKED, Feedback.sound(R.raw.complete))
      speak(ScreenRecognitionOverlay.formatSliderState(service, value, element.valueText))
      return
    }
    val vector = ScreenRecognitionTouchBridge.computeSliderDrag(element, deltaPercent)
    val targetEstimate = ((element.valuePercent ?: 50f) + deltaPercent).coerceIn(0f, 100f)
    performSliderDrag(element, vector, targetEstimate)
  }

  override fun onSliderSetProgress(element: VisualElement, targetPercent: Float) {
    val current = element.valuePercent ?: 50f
    if (current == targetPercent) return
    onSliderAdjust(element, targetPercent - current)
  }

  private fun performSliderDrag(
    element: VisualElement,
    vector: ScreenRecognitionTouchBridge.DragVector,
    fallbackPercent: Float,
  ) {
    if (!overlay.isShowing || touchPassActive) return
    val token = generation
    touchPassActive = true
    overlay.setTouchable(false)
    gestures.postDelayed(
      {
        if (destroyed || token != generation || !overlay.isShowing) {
          touchPassActive = false
          return@postDelayed
        }
        ScreenRecognitionTouchBridge.drag(service, vector) {
          if (token != generation || destroyed) return@drag
          touchPassActive = false
          if (overlay.isShowing) {
            overlay.setTouchable(true)
            gestures.postDelayed(
              { remeasureAndAnnounceSlider(element, fallbackPercent) },
              POST_DRAG_MEASURE_DELAY_MS,
            )
          }
        }
      },
      TOUCH_PASS_SETTLE_MS,
    )
  }

  private fun remeasureAndAnnounceSlider(element: VisualElement, fallbackPercent: Float) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val bounds = Rect(activeBounds)
    val token = generation
    captureBitmap(activeAppWindowId, bounds) { bitmap ->
      if (token != generation) {
        bitmap?.recycle()
        return@captureBitmap
      }
      if (bitmap == null || destroyed || !overlay.isShowing || worker.isShutdown) {
        bitmap?.recycle()
        val updated = element.copy(valuePercent = fallbackPercent)
        overlay.updateSingleElement(updated)
        currentElements = currentElements.map { if (it.id == updated.id) updated else it }
        speak(ScreenRecognitionOverlay.formatSliderState(service, fallbackPercent, updated.valueText))
        return@captureBitmap
      }
      try {
        worker.execute {
          val measured =
            try {
              pipeline.remeasureSlider(bitmap, bounds.left, bounds.top, element)
            } catch (_: Throwable) {
              null
            } finally {
              bitmap.recycle()
            }
          val pct = measured?.valuePercent ?: fallbackPercent
          val updated =
            element.copy(
              valuePercent = pct,
              thumbX = measured?.thumbX ?: element.thumbX,
              thumbY = measured?.thumbY ?: element.thumbY,
            )
          main.post {
            if (token == generation && !destroyed && overlay.isShowing) {
              overlay.updateSingleElement(updated)
              currentElements = currentElements.map { if (it.id == updated.id) updated else it }
              speak(ScreenRecognitionOverlay.formatSliderState(service, pct, updated.valueText))
              gestures.postDelayed({ scheduleScan(skipIfUnchanged = false) }, FULL_RESCAN_AFTER_SLIDER_MS)
            }
          }
        }
      } catch (_: RejectedExecutionException) {
        bitmap.recycle()
      }
    }
  }

  override fun onCycleSliderStep(element: VisualElement) {
    val next = ScreenRecognitionSettings.nextSliderStep(ScreenRecognitionSettings.sliderStep(prefs))
    ScreenRecognitionSettings.setSliderStep(prefs, next)
    overlay.updateSingleElement(element)
    speak(
      service.getString(
        R.string.screen_recognition_step_changed,
        stepDisplayLabel(next),
      )
    )
  }

  override fun onDirectDragRequest(element: VisualElement) {
    if (!overlay.isShowing) return
    directDragActive = true
    overlay.setTouchable(false)
    speak(service.getString(R.string.screen_recognition_direct_drag_hint, element.label))
    gestures.postDelayed(
      {
        directDragActive = false
        if (!destroyed && overlay.isShowing) {
          overlay.setTouchable(true)
          scheduleScan(skipIfUnchanged = false)
        }
      },
      DIRECT_DRAG_WINDOW_MS,
    )
  }

  override fun onRefreshRequested() {
    refreshNow()
  }

  override fun currentSliderStepLabel(): String =
    stepDisplayLabel(ScreenRecognitionSettings.sliderStep(prefs))

  override fun currentSliderStepPercent(): Float =
    ScreenRecognitionSettings.sliderStepPercent(ScreenRecognitionSettings.sliderStep(prefs))

  private fun stepDisplayLabel(step: String): String =
    when (step) {
      ScreenRecognitionSettings.STEP_FINE ->
        service.getString(R.string.screen_recognition_step_fine)
      ScreenRecognitionSettings.STEP_COARSE ->
        service.getString(R.string.screen_recognition_step_coarse)
      else -> service.getString(R.string.screen_recognition_step_normal)
    }

  private fun shouldPauseForSystemUi(): Boolean {
    if (AccessibilityServiceCompatUtils.isInputWindowOnScreen(service)) return true
    val windows = service.windows ?: return false
    for (window in windows) {
      val type = window.type
      if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && !isOwnWindow(service, window)) {
        val title = window.title?.toString().orEmpty()
        if (title.isNotEmpty()) return true
      }
      if (type == AccessibilityWindowInfo.TYPE_SYSTEM) {
        val rootPkg = window.root?.packageName?.toString()
        if (rootPkg == SYSTEM_UI_PACKAGE) {
          val rect = Rect()
          window.getBoundsInScreen(rect)
          val screenSize = ScreenUtils.getRealScreenSize(service)
          if (screenSize.y > 0 && rect.height() > screenSize.y / 2) {
            return true
          }
        }
      }
    }
    return false
  }

  private fun computeAppOverlayBounds(): Rect {
    val screen = ScreenUtils.getRealScreenSize(service)
    if (screen.x <= 0 || screen.y <= 0) return Rect()
    val bounds = Rect(0, 0, screen.x, screen.y)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val wm = service.getSystemService(WindowManager::class.java)
      val insets = wm?.currentWindowMetrics?.windowInsets?.getInsetsIgnoringVisibility(
        WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
      )
      if (insets != null) {
        bounds.left += insets.left
        bounds.top += insets.top
        bounds.right -= insets.right
        bounds.bottom -= insets.bottom
      }
    }
    return if (bounds.width() > 0 && bounds.height() > 0) bounds else Rect()
  }

  private fun currentForegroundPackage(): String? {
    val fromGestures = AppGestures.appShown().takeIf { it.isNotEmpty() }
    val windows = service.windows ?: return null
    val active = windows
      .firstOrNull {
        it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
          (it.isActive || it.isFocused) &&
          it.root?.packageName != null
      }
      ?.root
      ?.packageName
      ?.toString()
    return (active ?: fromGestures)?.takeIf { it != service.packageName && it != SYSTEM_UI_PACKAGE }
  }

  private fun collectLabeledNativeNodes(windowId: Int): List<NativeNodeSnapshot> {
    val windows = service.windows ?: return emptyList()
    val root = windows.firstOrNull { it.id == windowId }?.root ?: return emptyList()
    val collected = ArrayList<NativeNodeSnapshot>()
    val stack = ArrayDeque<AccessibilityNodeInfo>()
    stack.add(root)
    var visited = 0
    while (stack.isNotEmpty() && visited < MAX_NATIVE_NODES_VISITED) {
      val node = stack.removeFirst()
      visited++
      val label =
        when {
          !node.contentDescription.isNullOrBlank() -> node.contentDescription.toString().trim()
          !node.text.isNullOrBlank() -> node.text.toString().trim()
          else -> ""
        }
      val bounds = Rect()
      node.getBoundsInScreen(bounds)
      val isInteractiveType =
        node.isEditable || node.isCheckable || node.rangeInfo != null
      if (node.isVisibleToUser && !bounds.isEmpty && (label.isNotEmpty() || isInteractiveType)) {
        val className = node.className?.toString().orEmpty()
        val isHugeContainer =
          bounds.width() > activeBounds.width() * 0.9f && bounds.height() > activeBounds.height() * 0.6f
        if (!isHugeContainer) {
          val range = node.rangeInfo
          val pct =
            if (range != null && range.max > range.min) {
              ((range.current - range.min) / (range.max - range.min) * 100f).coerceIn(0f, 100f)
            } else {
              null
            }
          collected.add(
            NativeNodeSnapshot(
              bounds = bounds,
              label = label,
              className = className,
              clickable = node.isClickable,
              checkable = node.isCheckable,
              checked = node.isChecked,
              selected = node.isSelected,
              editable = node.isEditable,
              scrollable = node.isScrollable,
              valuePercent = pct,
              stateDescription = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) node.stateDescription?.toString() else null,
            )
          )
        }
      }
      for (i in 0 until node.childCount) {
        node.getChild(i)?.let { stack.addLast(it) }
      }
    }
    return collected
  }

  private fun maybeShowModelHint() {
    if (prefs.getBoolean(ScreenRecognitionSettings.PREF_HINT_SHOWN, false)) return
    if (modelManager.store.installedDetector(ScreenRecognitionSettings.modelId(prefs)) != null) return
    prefs.edit().putBoolean(ScreenRecognitionSettings.PREF_HINT_SHOWN, true).apply()
    speak(service.getString(R.string.screen_recognition_model_hint))
  }

  private fun speak(text: String) {
    val options =
      SpeechController.SpeakOptions.create()
        .setFlags(FeedbackItem.FLAG_NO_HISTORY or FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)
    service.feedbackReturner?.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text, options))
  }

  companion object {
    private const val TAG = "ScreenRecController"
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    private const val CONTENT_DEBOUNCE_MS = 1_000L
    // Allow WindowManager/InputFlinger to apply FLAG_NOT_TOUCHABLE and TouchInteractionMonitor to settle.
    private const val TOUCH_PASS_SETTLE_MS = 150L
    private const val POST_TAP_REENABLE_MS = 100L
    private const val POST_CLICK_SCAN_DELAY_MS = 350L
    private const val POST_SCROLL_SCAN_DELAY_MS = 400L
    private const val POST_DRAG_MEASURE_DELAY_MS = 200L
    private const val FULL_RESCAN_AFTER_SLIDER_MS = 600L
    private const val DIRECT_DRAG_WINDOW_MS = 4_000L
    private const val MAX_NATIVE_NODES_VISITED = 250

    @JvmStatic
    fun isSupported(): Boolean =
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        !FormFactorUtils.isAndroidWear() &&
        !FormFactorUtils.isAndroidTv()
  }
}
