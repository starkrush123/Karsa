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

package com.google.android.accessibility.brailleime.input

import android.graphics.PointF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import java.util.Optional
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Taps are decided as the last finger lifts, timed by the touch events. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MultitouchHandlerTest {
  private val results = mutableListOf<MultitouchResult>()
  private val handler =
    MultitouchHandler(RuntimeEnvironment.getApplication().resources, /* holdRecognizer= */ null) {
      result: Optional<MultitouchResult> ->
      result.ifPresent { results.add(it) }
      true
    }

  private fun event(downTime: Long, time: Long, action: Int, vararg points: Pair<Int, Float>) =
    MotionEvent.obtain(
      downTime,
      time,
      action,
      points.size,
      points
        .map { (id, _) -> PointerProperties().apply { this.id = id } }
        .toTypedArray(),
      points
        .map { (_, x) ->
          PointerCoords().apply {
            this.x = x
            this.y = 100f
          }
        }
        .toTypedArray(),
      /* metaState= */ 0,
      /* buttonState= */ 0,
      /* xPrecision= */ 1f,
      /* yPrecision= */ 1f,
      /* deviceId= */ 0,
      /* edgeFlags= */ 0,
      /* source= */ 0,
      /* flags= */ 0,
    )

  private fun pointerAction(action: Int, index: Int) =
    action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

  @Test
  fun tapIsDecidedAtTheLift() {
    val down = SystemClock.uptimeMillis()
    handler.onTouchEvent(event(down, down, MotionEvent.ACTION_DOWN, 0 to 100f))
    handler.onTouchEvent(event(down, down + 50, MotionEvent.ACTION_UP, 0 to 100f))
    // No main-thread task runs in between: the result is already there.
    assertEquals(1, results.size)
    assertEquals(MultitouchResult.TYPE_TAP, results[0].type)
    assertEquals(1, results[0].releasedPoints!!.size)
  }

  @Test
  fun fingersLiftedJustBeforeCountHoweverLateTheLiftIsHandled() {
    // The events are handled long after they happened, as when the main thread was busy.
    val down = SystemClock.uptimeMillis() - 5_000
    handler.onTouchEvent(event(down, down, MotionEvent.ACTION_DOWN, 0 to 100f))
    handler.onTouchEvent(
      event(
        down,
        down + 10,
        pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1),
        0 to 100f,
        1 to 300f,
      )
    )
    handler.onTouchEvent(
      event(
        down,
        down + 60,
        pointerAction(MotionEvent.ACTION_POINTER_UP, 1),
        0 to 100f,
        1 to 300f,
      )
    )
    handler.onTouchEvent(event(down, down + 100, MotionEvent.ACTION_UP, 0 to 100f))
    assertEquals(1, results.size)
    assertEquals(MultitouchResult.TYPE_TAP, results[0].type)
    assertEquals(2, results[0].releasedPoints!!.size)
  }

  @Test
  fun reusedPointerKeepsEarlierDotWhileAnotherFingerStaysDown() {
    handler.setAccumulationMode(true)
    val down = SystemClock.uptimeMillis()
    handler.onTouchEvent(event(down, down, MotionEvent.ACTION_DOWN, 0 to 100f))
    val press = pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1)
    val lift = pointerAction(MotionEvent.ACTION_POINTER_UP, 1)
    for ((i, x) in listOf(300f, 301f, 500f).withIndex()) {
      val time = down + 10 + i * 40
      handler.onTouchEvent(event(down, time, press, 0 to 100f, 1 to x))
      handler.onTouchEvent(event(down, time + 20, lift, 0 to 100f, 1 to x))
    }
    handler.onTouchEvent(event(down, down + 400, MotionEvent.ACTION_UP, 0 to 100f))
    assertEquals(listOf(100f, 301f, 500f), results.single().releasedPoints!!.map { it.x }.sorted())
  }

  @Test
  fun cancelDiscardsPreviousCell() {
    val down = SystemClock.uptimeMillis()
    handler.onTouchEvent(event(down, down, MotionEvent.ACTION_DOWN, 0 to 100f))
    handler.onTouchEvent(event(down, down + 10, MotionEvent.ACTION_CANCEL, 0 to 100f))
    handler.onTouchEvent(event(down + 20, down + 20, MotionEvent.ACTION_DOWN, 0 to 300f))
    handler.onTouchEvent(event(down + 20, down + 40, MotionEvent.ACTION_UP, 0 to 300f))
    assertEquals(300f, results.single().releasedPoints!!.single().x)
  }

  @Test
  fun competingTouchesChooseTheClosestWholeCellRegardlessOfOrder() {
    val centers = listOf(0f, 10f, 30f).map { PointF(it, 0f) }
    val touches = listOf(PointF(8f, 0f), PointF(16f, 0f))
    assertEquals(3, BrailleInputPlane.matchCell(touches, centers))
    assertEquals(3, BrailleInputPlane.matchCell(touches.reversed(), centers))
  }

  @Test
  fun eightFingerCellSurvivesStaggeredReleaseAndPointerReordering() {
    handler.setAccumulationMode(true)
    val down = SystemClock.uptimeMillis()
    val fingers = (0..7).map { it to (100f + it * 80f) }
    handler.onTouchEvent(event(down, down, MotionEvent.ACTION_DOWN, fingers.first()))
    for (index in 1..7) {
      val press = pointerAction(MotionEvent.ACTION_POINTER_DOWN, index)
      handler.onTouchEvent(event(down, down + index, press, *fingers.take(index + 1).toTypedArray()))
    }
    for (index in 7 downTo 1) {
      val lift = pointerAction(MotionEvent.ACTION_POINTER_UP, 0)
      val remaining = fingers.take(index + 1).reversed().toTypedArray()
      handler.onTouchEvent(event(down, down + (8 - index) * 50L, lift, *remaining))
    }
    handler.onTouchEvent(event(down, down + 400, MotionEvent.ACTION_UP, fingers.first()))
    assertEquals(fingers.map { it.second }, results.single().releasedPoints!!.map { it.x }.sorted())
  }
}
