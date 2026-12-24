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
    if (SyntheticTouches.isAvailable()) {
      val path = Path().apply { moveTo(point.x, point.y) }
      val gesture =
        GestureDescription.Builder()
          .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
          .build()
      val sent = SyntheticTouches.dispatch(service, gesture, duration) { onDone(true) }
      if (sent) return
    }
    val segment = TouchSegment(point.x, point.y, point.x, point.y, duration, false)
    if (!PassThroughTouch.perform(service, listOf(segment), stopped = { false }, done = onDone)) {
      onDone(false)
    }
  }

  fun drag(
    service: TalkBackService,
    vector: DragVector,
    durationMs: Long = DRAG_DURATION_MS,
    onDone: (Boolean) -> Unit,
  ) {
    if (SyntheticTouches.isAvailable()) {
      val path =
        Path().apply {
          moveTo(vector.startX, vector.startY)
          lineTo(vector.endX, vector.endY)
        }
      val gesture =
        GestureDescription.Builder()
          .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
          .build()
      val sent = SyntheticTouches.dispatch(service, gesture, durationMs) { onDone(true) }
      if (sent) return
    }
    val segment =
      TouchSegment(vector.startX, vector.startY, vector.endX, vector.endY, durationMs, false)
    if (!PassThroughTouch.perform(service, listOf(segment), stopped = { false }, done = onDone)) {
      onDone(false)
    }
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
