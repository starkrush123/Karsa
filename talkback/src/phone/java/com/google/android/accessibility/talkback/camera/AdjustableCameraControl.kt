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

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import kotlin.math.abs

/**
 * Reusable iPhone-style adjustable control for camera modes, lenses/zoom, and Pro sliders.
 * TalkBack users focus once and swipe up/down to step values; touch users can tap sides or drag.
 */
internal class AdjustableCameraControl(
  context: Context,
  private var controlLabel: String,
  private var wrapAround: Boolean = false,
  private var accentActive: Boolean = false,
) : LinearLayout(context) {
  private val labelView: TextView
  private val valueView: TextView
  private val trackView: View
  private val thumbView: View
  private val indicatorContainer: android.widget.FrameLayout
  private var items: List<String> = emptyList()
  private var selectedIndex: Int = 0
  private var dragStartX = 0f
  private var dragStartIndex = 0
  private var listener: ((index: Int, label: String, fromUser: Boolean) -> Unit)? = null

  init {
    orientation = VERTICAL
    gravity = Gravity.CENTER
    isFocusable = true
    isClickable = true
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    val padH = dp(12)
    val padV = dp(8)
    setPadding(padH, padV, padH, padV)
    minimumHeight = dp(48)
    minimumWidth = dp(64)
    applyBackground(focused = false)

    labelView =
      TextView(context).apply {
        text = controlLabel
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(COLOR_LABEL)
        gravity = Gravity.CENTER
        maxLines = 1
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    valueView =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(if (accentActive) COLOR_ACCENT else Color.WHITE)
        gravity = Gravity.CENTER
        maxLines = 1
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    indicatorContainer =
      android.widget.FrameLayout(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(4) }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    trackView =
      View(context).apply {
        background =
          GradientDrawable().apply {
            setColor(COLOR_TRACK)
            cornerRadius = dp(3).toFloat()
          }
      }
    thumbView =
      View(context).apply {
        background =
          GradientDrawable().apply {
            setColor(if (accentActive) COLOR_ACCENT else Color.WHITE)
            cornerRadius = dp(3).toFloat()
          }
      }
    indicatorContainer.addView(trackView, LayoutParams(LayoutParams.MATCH_PARENT, dp(3)).apply { gravity = Gravity.CENTER_VERTICAL })
    indicatorContainer.addView(thumbView, LayoutParams(dp(18), dp(6)))

    addView(labelView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    addView(valueView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    addView(indicatorContainer)

    setOnFocusChangeListener { _, hasFocus -> applyBackground(hasFocus) }
    setOnTouchListener { v, event -> handleTouch(v, event) }
    ViewCompat.setAccessibilityDelegate(this, Delegate())
    updateVisuals()
  }

  fun setLabel(label: String) {
    controlLabel = label
    labelView.text = label
    contentDescription = label
  }

  fun setAccent(active: Boolean) {
    accentActive = active
    valueView.setTextColor(if (active) COLOR_ACCENT else Color.WHITE)
    (thumbView.background as? GradientDrawable)?.setColor(if (active) COLOR_ACCENT else Color.WHITE)
  }

  fun setItems(newItems: List<String>, newIndex: Int = 0) {
    items = newItems
    selectedIndex = if (items.isEmpty()) 0 else newIndex.coerceIn(0, items.lastIndex)
    isEnabled = items.size > 1
    updateVisuals()
  }

  fun setSelectedIndex(index: Int, notify: Boolean = false) {
    if (items.isEmpty()) return
    val bounded = index.coerceIn(0, items.lastIndex)
    if (bounded == selectedIndex && !notify) return
    selectedIndex = bounded
    updateVisuals()
    if (notify) {
      sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
      listener?.invoke(selectedIndex, items[selectedIndex], false)
    }
  }

  fun currentIndex(): Int = selectedIndex

  fun currentLabel(): String = items.getOrNull(selectedIndex).orEmpty()

  fun setOnStepListener(onStep: (index: Int, label: String, fromUser: Boolean) -> Unit) {
    listener = onStep
  }

  fun step(forward: Boolean, fromUser: Boolean = true): Boolean {
    if (items.size <= 1) return false
    val next =
      when {
        forward && selectedIndex < items.lastIndex -> selectedIndex + 1
        forward && wrapAround -> 0
        !forward && selectedIndex > 0 -> selectedIndex - 1
        !forward && wrapAround -> items.lastIndex
        else -> return false
      }
    selectedIndex = next
    updateVisuals()
    ViewCompat.setStateDescription(this, items[selectedIndex])
    sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
    listener?.invoke(selectedIndex, items[selectedIndex], fromUser)
    return true
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
    when (keyCode) {
      KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP -> step(forward = true)
      KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN -> step(forward = false)
      KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
        if (items.size > 1) {
          showPickerDialog()
          true
        } else {
          super.onKeyDown(keyCode, event)
        }
      }
      else -> super.onKeyDown(keyCode, event)
    }

  /** Opens a single-choice dialog so TalkBack double-tap or Enter can jump straight to any option. */
  fun showPickerDialog() {
    if (items.size <= 1) return
    AlertDialog.Builder(context)
      .setTitle(controlLabel)
      .setSingleChoiceItems(items.toTypedArray(), selectedIndex) { dialog, which ->
        if (which in items.indices) {
          selectedIndex = which
          updateVisuals()
          ViewCompat.setStateDescription(this, items[selectedIndex])
          sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
          listener?.invoke(selectedIndex, items[selectedIndex], true)
        }
        dialog.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    updateThumbPosition()
  }

  private fun handleTouch(v: View, event: MotionEvent): Boolean {
    if (items.size <= 1) return false
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        dragStartX = event.x
        dragStartIndex = selectedIndex
        return true
      }
      MotionEvent.ACTION_MOVE -> {
        val width = v.width.coerceAtLeast(1)
        val deltaX = event.x - dragStartX
        if (abs(deltaX) > dp(20)) {
          val stepWidth = (width / items.size.coerceAtLeast(3)).coerceAtLeast(dp(36))
          val stepsDelta = (deltaX / stepWidth).toInt()
          val target = (dragStartIndex + stepsDelta).coerceIn(0, items.lastIndex)
          if (target != selectedIndex) {
            selectedIndex = target
            updateVisuals()
            listener?.invoke(selectedIndex, items[selectedIndex], true)
          }
        }
        return true
      }
      MotionEvent.ACTION_UP -> {
        val deltaX = event.x - dragStartX
        if (abs(deltaX) <= dp(12)) {
          // Tap on left half goes back, right half advances.
          val forward = event.x >= v.width / 2f
          if (!step(forward = forward, fromUser = true) && wrapAround.not()) {
            step(forward = !forward, fromUser = true)
          }
          v.performClick()
        }
        return true
      }
    }
    return false
  }

  override fun performClick(): Boolean {
    super.performClick()
    return true
  }

  private fun updateVisuals() {
    val value = items.getOrNull(selectedIndex).orEmpty()
    valueView.text = value
    contentDescription = controlLabel
    ViewCompat.setStateDescription(this, value)
    indicatorContainer.visibility = if (items.size > 1) View.VISIBLE else View.GONE
    updateThumbPosition()
  }

  private fun updateThumbPosition() {
    if (items.size <= 1) return
    val available = (indicatorContainer.width - thumbView.layoutParams.width).coerceAtLeast(0)
    val frac = selectedIndex.toFloat() / items.lastIndex.toFloat()
    thumbView.translationX = available * frac
  }

  private fun applyBackground(focused: Boolean) {
    background =
      GradientDrawable().apply {
        setColor(COLOR_SURFACE)
        cornerRadius = dp(10).toFloat()
        setStroke(dp(if (focused) 2 else 1), if (focused) COLOR_ACCENT else COLOR_BORDER)
      }
  }

  private inner class Delegate : AccessibilityDelegateCompat() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
      super.onInitializeAccessibilityNodeInfo(host, info)
      // SeekBar class exposes iPhone-style swipe up/down adjustment to TalkBack.
      info.className = SeekBar::class.java.name
      info.contentDescription = controlLabel
      info.stateDescription = items.getOrNull(selectedIndex).orEmpty()
      if (items.size > 1) {
        // Omit rangeInfo for wrap-around controls so TalkBack does not block stepping at the ends.
        if (!wrapAround) {
          info.rangeInfo =
            AccessibilityNodeInfoCompat.RangeInfoCompat.obtain(
              AccessibilityNodeInfoCompat.RangeInfoCompat.RANGE_TYPE_INT,
              0f,
              items.lastIndex.toFloat(),
              selectedIndex.toFloat(),
            )
        }
        info.addAction(
          AccessibilityNodeInfoCompat.AccessibilityActionCompat(
            AccessibilityNodeInfoCompat.ACTION_CLICK,
            context.getString(R.string.karsa_camera_choose_option),
          )
        )
        if (selectedIndex < items.lastIndex || wrapAround) {
          info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
        }
        if (selectedIndex > 0 || wrapAround) {
          info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
        }
      }
    }

    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
      when (action) {
        AccessibilityNodeInfo.ACTION_CLICK -> {
          if (items.size > 1) {
            showPickerDialog()
            true
          } else {
            super.performAccessibilityAction(host, action, args)
          }
        }
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> step(forward = true, fromUser = true)
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> step(forward = false, fromUser = true)
        else -> super.performAccessibilityAction(host, action, args)
      }
  }

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

  private companion object {
    const val COLOR_SURFACE = 0xD9161618.toInt()
    const val COLOR_BORDER = 0xFF3A3A3C.toInt()
    const val COLOR_TRACK = 0xFF48484A.toInt()
    const val COLOR_LABEL = 0xFFE5E5EA.toInt()
    const val COLOR_ACCENT = 0xFFFFD60A.toInt()
  }
}
