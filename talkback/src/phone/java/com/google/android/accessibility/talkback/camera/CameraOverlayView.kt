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

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.google.android.accessibility.talkback.recognition.TextBox
import kotlin.math.abs

/**
 * Non-interactive visual overlay showing an optional 3x3 rule-of-thirds grid, a horizon level
 * indicator bar, and the active subject framing rectangle for low-vision users and companions.
 */
internal class CameraOverlayView(context: Context) : View(context) {
  private val gridPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = 0x66FFFFFF
      strokeWidth = dp(1f)
      style = Paint.Style.STROKE
    }
  private val horizonPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = 0xCCFFFFFF.toInt()
      strokeWidth = dp(2.5f)
      style = Paint.Style.STROKE
    }
  private val boxPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = 0xFFFFD60A.toInt()
      strokeWidth = dp(2.5f)
      style = Paint.Style.STROKE
    }

  private var showGrid = true
  private var rollDegrees = 0f
  private var normalizedBox: RectF? = null
  private var ready = false

  init {
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    isFocusable = false
    isClickable = false
  }

  fun setShowGrid(show: Boolean) {
    if (showGrid == show) return
    showGrid = show
    invalidate()
  }

  fun updateHorizon(rollDeg: Float) {
    rollDegrees = rollDeg
    if (showGrid) invalidate()
  }

  fun updateSubjectBox(box: TextBox?, frameWidth: Int, frameHeight: Int, isReady: Boolean) {
    normalizedBox =
      if (box != null && frameWidth > 0 && frameHeight > 0) {
        RectF(
          box.left.toFloat() / frameWidth,
          box.top.toFloat() / frameHeight,
          box.right.toFloat() / frameWidth,
          box.bottom.toFloat() / frameHeight,
        )
      } else {
        null
      }
    ready = isReady
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 0f || h <= 0f) return

    if (showGrid) {
      canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
      canvas.drawLine(w * 2f / 3f, 0f, w * 2f / 3f, h, gridPaint)
      canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
      canvas.drawLine(0f, h * 2f / 3f, w, h * 2f / 3f, gridPaint)

      // Horizon level indicator centered across the viewfinder.
      val cx = w / 2f
      val cy = h / 2f
      val halfLen = minOf(w, h) * 0.18f
      val isLevel = abs(rollDegrees) <= 2f
      horizonPaint.color = if (isLevel) 0xFFFFD60A.toInt() else 0xAAFFFFFF.toInt()
      canvas.save()
      canvas.rotate(-rollDegrees.coerceIn(-35f, 35f), cx, cy)
      canvas.drawLine(cx - halfLen, cy, cx + halfLen, cy, horizonPaint)
      canvas.restore()
      canvas.drawCircle(cx, cy, dp(3f), horizonPaint)
    }

    normalizedBox?.let { rect ->
      boxPaint.color = if (ready) 0xFFFFD60A.toInt() else 0xFFFFFFFF.toInt()
      canvas.drawRoundRect(
        rect.left * w,
        rect.top * h,
        rect.right * w,
        rect.bottom * h,
        dp(8f),
        dp(8f),
        boxPaint,
      )
    }
  }

  private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
