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

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.google.android.accessibility.talkback.R
import com.google.android.libraries.accessibility.utils.log.LogUtils
import kotlin.math.roundToInt

/**
 * Transparent accessibility overlay that exposes recognized visual elements through
 * [ExploreByTouchHelper] so Explore by Touch, swipe navigation, focus rings, and sliders work.
 */
class ScreenRecognitionOverlay(
  private val context: Context,
  private val callbacks: Callbacks,
) {
  interface Callbacks {
    fun onElementClick(element: VisualElement)

    fun onElementLongClick(element: VisualElement)

    fun onSliderAdjust(element: VisualElement, deltaPercent: Float)

    fun onSliderSetProgress(element: VisualElement, targetPercent: Float)

    fun onCycleSliderStep(element: VisualElement)

    fun onDirectDragRequest(element: VisualElement)

    fun onRefreshRequested()

    fun currentSliderStepLabel(): String

    fun currentSliderStepPercent(): Float
  }

  private val windowManager = context.getSystemService(WindowManager::class.java)
  private var hostView: OverlayHostView? = null
  private var params: WindowManager.LayoutParams? = null
  private var overlayBounds = Rect()
  private var elements: List<VisualElement> = emptyList()
  private var showDebugOutlines = false
  private var touchable = true

  val isShowing: Boolean
    get() = hostView != null

  val windowTitle: String = context.getString(R.string.screen_recognition_overlay_title)

  fun show(bounds: Rect, debugOutlines: Boolean) {
    if (bounds.isEmpty || windowManager == null) return
    showDebugOutlines = debugOutlines
    if (hostView != null) {
      updateBounds(bounds)
      hostView?.invalidate()
      return
    }
    overlayBounds = Rect(bounds)
    val view = OverlayHostView(context)
    val layoutParams =
      WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags =
          WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        gravity = Gravity.TOP or Gravity.START
        x = bounds.left
        y = bounds.top
        width = bounds.width()
        height = bounds.height()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
          fitInsetsTypes = 0
        }
        title = windowTitle
      }
    try {
      windowManager.addView(view, layoutParams)
      hostView = view
      params = layoutParams
      touchable = false
    } catch (e: RuntimeException) {
      LogUtils.e(TAG, "Failed to attach Screen Recognition overlay: %s", e)
    }
  }

  fun updateBounds(bounds: Rect) {
    if (bounds.isEmpty) return
    val view = hostView ?: return
    val lp = params ?: return
    if (overlayBounds == bounds) return
    overlayBounds = Rect(bounds)
    lp.x = bounds.left
    lp.y = bounds.top
    lp.width = bounds.width()
    lp.height = bounds.height()
    try {
      windowManager?.updateViewLayout(view, lp)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Could not update Screen Recognition overlay bounds: %s", e)
    }
  }

  fun setTouchable(enabled: Boolean) {
    val view = hostView ?: return
    val lp = params ?: return
    if (touchable == enabled || (enabled && elements.isEmpty())) return
    touchable = enabled
    lp.flags =
      if (enabled) {
        lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
      } else {
        lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
      }
    try {
      windowManager?.updateViewLayout(view, lp)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Could not update Screen Recognition overlay touchable state: %s", e)
    }
  }

  fun setDebugOutlines(enabled: Boolean) {
    showDebugOutlines = enabled
    hostView?.invalidate()
  }

  fun setElements(newElements: List<VisualElement>) {
    if (elements == newElements) return
    val wasEmpty = elements.isEmpty()
    elements = newElements
    if (wasEmpty || elements.isEmpty()) setTouchable(elements.isNotEmpty())
    hostView?.onElementsUpdated()
  }

  fun getElementById(id: Int): VisualElement? = elements.firstOrNull { it.id == id }

  fun updateSingleElement(updated: VisualElement) {
    elements = elements.map { if (it.id == updated.id) updated else it }
    hostView?.invalidateVirtualNode(updated.id)
  }

  fun hide() {
    val view = hostView ?: return
    hostView = null
    params = null
    elements = emptyList()
    touchable = true
    try {
      windowManager?.removeViewImmediate(view)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Screen Recognition overlay already detached: %s", e)
    }
  }

  private inner class OverlayHostView(context: Context) : View(context) {
    private val helper = VirtualTreeHelper(this)
    private val buttonPaint = strokePaint(Color.argb(180, 33, 150, 243))
    private val sliderPaint = strokePaint(Color.argb(210, 255, 152, 0))
    private val textPaint = strokePaint(Color.argb(150, 76, 175, 80))
    private val thumbPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(200, 255, 152, 0)
      }

    init {
      importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
      ViewCompat.setAccessibilityDelegate(this, helper)
      setWillNotDraw(false)
    }

    private fun strokePaint(color: Int): Paint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        this.color = color
      }

    fun onElementsUpdated() {
      helper.invalidateRoot()
      if (showDebugOutlines) invalidate()
    }

    fun invalidateVirtualNode(virtualId: Int) {
      helper.invalidateVirtualView(virtualId)
      if (showDebugOutlines) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
      if (!showDebugOutlines) return
      val ox = overlayBounds.left.toFloat()
      val oy = overlayBounds.top.toFloat()
      for (el in elements) {
        val left = el.bounds.left - ox
        val top = el.bounds.top - oy
        val right = el.bounds.right - ox
        val bottom = el.bounds.bottom - oy
        val paint =
          when {
            el.isSlider -> sliderPaint
            el.clickable || el.checkable -> buttonPaint
            else -> textPaint
          }
        canvas.drawRect(left, top, right, bottom, paint)
        if (el.isSlider && el.thumbX != null && el.thumbY != null) {
          canvas.drawCircle(el.thumbX - ox, el.thumbY - oy, 10f, thumbPaint)
        }
      }
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
      helper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
      helper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    @SuppressLint("MissingSuperCall")
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
      super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
      helper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }
  }

  private inner class VirtualTreeHelper(host: View) : ExploreByTouchHelper(host) {
    override fun getVirtualViewAt(x: Float, y: Float): Int {
      val sx = overlayBounds.left + x.roundToInt()
      val sy = overlayBounds.top + y.roundToInt()
      return findVirtualViewAtScreen(elements, sx, sy)
    }

    override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
      for (el in elements) {
        virtualViewIds.add(el.id)
      }
    }

    override fun onPopulateNodeForVirtualView(
      virtualViewId: Int,
      node: AccessibilityNodeInfoCompat,
    ) {
      val el = getElementById(virtualViewId)
      if (el == null) {
        node.contentDescription = ""
        node.setBoundsInParent(Rect(0, 0, 1, 1))
        return
      }
      populateNode(context, el, overlayBounds, callbacks.currentSliderStepLabel(), node)
    }

    override fun onPopulateEventForVirtualView(virtualViewId: Int, event: AccessibilityEvent) {
      val el = getElementById(virtualViewId) ?: return
      event.contentDescription = el.label
    }

    override fun onPerformActionForVirtualView(
      virtualViewId: Int,
      action: Int,
      arguments: Bundle?,
    ): Boolean {
      val el = getElementById(virtualViewId) ?: return false
      return when (action) {
        AccessibilityNodeInfoCompat.ACTION_CLICK -> {
          if (el.isSlider) {
            callbacks.onDirectDragRequest(el)
          } else {
            callbacks.onElementClick(el)
          }
          true
        }
        AccessibilityNodeInfoCompat.ACTION_LONG_CLICK -> {
          if (el.isSlider) return false
          callbacks.onElementLongClick(el)
          true
        }
        AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> {
          if (!el.isSlider) return false
          callbacks.onSliderAdjust(el, callbacks.currentSliderStepPercent())
          true
        }
        AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> {
          if (!el.isSlider) return false
          callbacks.onSliderAdjust(el, -callbacks.currentSliderStepPercent())
          true
        }
        AccessibilityActionCompat.ACTION_SET_PROGRESS.id -> {
          if (!el.isSlider) return false
          val target =
            arguments?.getFloat(
              AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE,
              el.valuePercent ?: 50f,
            ) ?: return false
          callbacks.onSliderSetProgress(el, target.coerceIn(0f, 100f))
          true
        }
        ACTION_CYCLE_STEP -> {
          callbacks.onCycleSliderStep(el)
          true
        }
        ACTION_DIRECT_DRAG -> {
          callbacks.onDirectDragRequest(el)
          true
        }
        ACTION_REFRESH -> {
          callbacks.onRefreshRequested()
          true
        }
        else -> false
      }
    }
  }

  companion object {
    private const val TAG = "ScreenRecOverlay"
    const val ACTION_CYCLE_STEP = 0x5101
    const val ACTION_DIRECT_DRAG = 0x5102
    const val ACTION_REFRESH = 0x5103

    /** Picks the smallest-area virtual element containing screen point ([sx], [sy]). */
    fun findVirtualViewAtScreen(elements: List<VisualElement>, sx: Int, sy: Int): Int {
      var bestId = ExploreByTouchHelper.INVALID_ID
      var bestArea = Long.MAX_VALUE
      for (el in elements) {
        if (!el.bounds.contains(sx, sy)) continue
        val area = el.bounds.width().toLong() * el.bounds.height().toLong()
        if (area < bestArea) {
          bestArea = area
          bestId = el.id
        }
      }
      return bestId
    }

    /** Populates role, state, range, bounds, and custom actions for a recognized element. */
    fun populateNode(
      context: Context,
      el: VisualElement,
      overlayBounds: Rect,
      stepLabel: String,
      node: AccessibilityNodeInfoCompat,
    ) {
      val local = Rect(el.bounds)
      local.offset(-overlayBounds.left, -overlayBounds.top)
      if (local.right <= local.left) local.right = local.left + 1
      if (local.bottom <= local.top) local.bottom = local.top + 1
      node.setBoundsInParent(local)
      node.setBoundsInScreen(Rect(el.bounds))

      val className = el.classNameOverride ?: androidClassName(el.role)
      node.className = className
      node.packageName = context.packageName
      node.isEnabled = true
      node.isVisibleToUser = true
      node.isFocusable = true

      if (el.role == VisualRole.TEXT) {
        node.text = el.label
      } else {
        node.contentDescription = el.label
      }

      if (el.isSlider) {
        val pct = (el.valuePercent ?: 50f).coerceIn(0f, 100f)
        node.rangeInfo =
          RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_PERCENT, 0f, 100f, pct)
        node.isScrollable = true
        node.stateDescription = formatSliderState(context, pct, el.valueText)
        node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
        node.addAction(AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD)
        node.addAction(AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD)
        node.addAction(AccessibilityActionCompat.ACTION_SET_PROGRESS)
        node.addAction(
          AccessibilityActionCompat(
            ACTION_CYCLE_STEP,
            context.getString(R.string.screen_recognition_action_cycle_step, stepLabel),
          )
        )
        node.addAction(
          AccessibilityActionCompat(
            ACTION_DIRECT_DRAG,
            context.getString(R.string.screen_recognition_action_direct_drag),
          )
        )
      } else {
        node.isClickable = el.clickable
        // Expose click/long-click actions on every item so TalkBack delegates taps underneath the overlay.
        node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
        node.addAction(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK)
        node.isCheckable = el.checkable
        if (el.checkable) {
          node.isChecked = el.checked
        }
        if (el.selectable) {
          node.isSelected = el.selected
        }
        node.isEditable = el.editable
        if (!el.valueText.isNullOrEmpty()) {
          node.stateDescription = el.valueText
        }
      }

      node.addAction(
        AccessibilityActionCompat(
          ACTION_REFRESH,
          context.getString(R.string.screen_recognition_action_refresh),
        )
      )
    }

    fun formatSliderState(context: Context, percent: Float, valueText: String?): String {
      val pctText = context.getString(R.string.screen_recognition_percent_value, percent.roundToInt())
      return if (valueText.isNullOrBlank()) pctText else "$pctText, $valueText"
    }

    fun androidClassName(role: VisualRole): String =
      when (role) {
        VisualRole.SLIDER_VERTICAL,
        VisualRole.SLIDER_HORIZONTAL,
        VisualRole.SLIDER_ROTARY -> "android.widget.SeekBar"
        VisualRole.SWITCH -> "android.widget.Switch"
        VisualRole.CHECKBOX -> "android.widget.CheckBox"
        VisualRole.SEARCH_FIELD,
        VisualRole.TEXT_FIELD -> "android.widget.EditText"
        VisualRole.IMAGE -> "android.widget.ImageView"
        VisualRole.TEXT -> "android.widget.TextView"
        else -> "android.widget.Button"
      }
  }
}
