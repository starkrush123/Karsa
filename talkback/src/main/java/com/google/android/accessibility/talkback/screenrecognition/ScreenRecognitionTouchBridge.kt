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

import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.view.ViewConfiguration
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.gesture.SyntheticTouches
import com.google.android.accessibility.talkback.macros.PassThroughTouch
import com.google.android.accessibility.talkback.macros.TouchSegment
import com.google.android.libraries.accessibility.utils.device.ScreenUtils

/** Computes drag vectors and dispatches synthetic taps/drags underneath the overlay. */
object ScreenRecognitionTouchBridge {
  private const val DRAG_DURATION_MS = 180L
  private const val SCROLL_DURATION_MS = 280L

  data class DragVector(val startX: Float, val startY: Float, val endX: Float, val endY: Float)

  /**
   * Computes a drag vector along a slider's active axis starting from its detected thumb point.
   * For vertical EQ faders and rotary knobs, increasing drags upward; for horizontal sliders, right.
   */
  fun computeSliderDrag(
    element: VisualElement,
    deltaPercent: Float,
  ): DragVector {
    val b = element.bounds
    val fraction = (deltaPercent / 100f).coerceIn(-1f, 1f)
    return when (element.role) {
      VisualRole.SLIDER_VERTICAL -> {
        val sx = (element.thumbX ?: b.centerX()).toFloat().coerceIn(b.left.toFloat(), b.right.toFloat())
        val sy = (element.thumbY ?: b.centerY()).toFloat().coerceIn(b.top.toFloat(), b.bottom.toFloat())
        val ey = (sy - fraction * b.height()).coerceIn(b.top.toFloat(), b.bottom.toFloat())
        DragVector(sx, sy, sx, ey)
      }
      VisualRole.SLIDER_ROTARY -> {
        val sx = b.exactCenterX()
        val sy = b.exactCenterY()
        val span = (b.height() * 2f).coerceAtLeast(160f)
        DragVector(sx, sy, sx, sy - fraction * span)
      }
      else -> {
        val sx = (element.thumbX ?: b.centerX()).toFloat().coerceIn(b.left.toFloat(), b.right.toFloat())
        val sy = (element.thumbY ?: b.centerY()).toFloat().coerceIn(b.top.toFloat(), b.bottom.toFloat())
        val ex = (sx + fraction * b.width()).coerceIn(b.left.toFloat(), b.right.toFloat())
        DragVector(sx, sy, ex, sy)
      }
    }
  }

  /** Computes a vertical scroll stroke spanning 60% of [area] for forwarding scroll gestures. */
  fun computeScrollDrag(area: Rect, forward: Boolean): DragVector {
    val cx = area.exactCenterX()
    val top = area.top + area.height() * 0.2f
    val bottom = area.bottom - area.height() * 0.2f
    return if (forward) DragVector(cx, bottom, cx, top) else DragVector(cx, top, cx, bottom)
  }

  fun tap(service: TalkBackService, point: PointF, onDone: (Boolean) -> Unit) {
    val duration = ViewConfiguration.getTapTimeout().toLong().coerceAtLeast(40L)
    dispatchSinglePoint(service, clampPoint(service, point), duration, onDone)
  }

  fun longPress(service: TalkBackService, point: PointF, onDone: (Boolean) -> Unit) {
    val duration = (ViewConfiguration.getLongPressTimeout().toLong() * 2L).coerceAtLeast(600L)
    dispatchSinglePoint(service, clampPoint(service, point), duration, onDone)
  }

  fun drag(
    service: TalkBackService,
    vector: DragVector,
    durationMs: Long = DRAG_DURATION_MS,
    onDone: (Boolean) -> Unit,
  ) {
    val start = clampPoint(service, PointF(vector.startX, vector.startY))
    val end = clampPoint(service, PointF(vector.endX, vector.endY))
    val segment = TouchSegment(start.x, start.y, end.x, end.y, durationMs, false)
    if (SyntheticTouches.isAvailable()) {
      val path =
        Path().apply {
          moveTo(start.x, start.y)
          lineTo(end.x, end.y)
        }
      val gesture =
        GestureDescription.Builder()
          .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
          .build()
      val sent =
        SyntheticTouches.dispatchWithResult(service, gesture, durationMs) { completed ->
          if (completed) onDone(true)
          else if (!PassThroughTouch.perform(service, listOf(segment), stopped = { false }, done = onDone)) {
            onDone(false)
          }
        }
      if (sent) return
    }
    if (!PassThroughTouch.perform(service, listOf(segment), stopped = { false }, done = onDone)) {
      onDone(false)
    }
  }

  private fun dispatchSinglePoint(
    service: TalkBackService,
    point: PointF,
    durationMs: Long,
    onDone: (Boolean) -> Unit,
  ) {
    val segment = TouchSegment(point.x, point.y, point.x, point.y, durationMs, false)
    if (SyntheticTouches.isAvailable()) {
      val path = Path().apply { moveTo(point.x, point.y) }
      val gesture =
        GestureDescription.Builder()
          .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
          .build()
      val sent =
        SyntheticTouches.dispatchWithResult(service, gesture, durationMs) { completed ->
          if (completed) onDone(true)
          else if (!PassThroughTouch.perform(service, listOf(segment), stopped = { false }, done = onDone)) {
            onDone(false)
          }
        }
      if (sent) return
    }
    if (!PassThroughTouch.perform(service, listOf(segment), stopped = { false }, done = onDone)) {
      onDone(false)
    }
  }

  private fun clampPoint(service: TalkBackService, point: PointF): PointF {
    val size = ScreenUtils.getRealScreenSize(service)
    if (size.x <= 0 || size.y <= 0) return point
    return PointF(
      point.x.coerceIn(0f, (size.x - 1).toFloat()),
      point.y.coerceIn(0f, (size.y - 1).toFloat()),
    )
  }

  fun scroll(
    service: TalkBackService,
    area: Rect,
    forward: Boolean,
    onDone: (Boolean) -> Unit,
  ) {
    drag(service, computeScrollDrag(area, forward), SCROLL_DURATION_MS, onDone)
  }
}
