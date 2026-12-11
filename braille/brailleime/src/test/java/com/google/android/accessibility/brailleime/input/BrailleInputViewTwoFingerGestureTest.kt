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

package com.google.android.accessibility.brailleime.input

import android.util.Size
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import android.view.ViewConfiguration
import com.google.android.accessibility.braille.interfaces.BrailleCharacter
import com.google.android.accessibility.brailleime.BrailleInputOptions
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Verifies two-finger scrub and rotor handling in [BrailleInputView] without disrupting typing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrailleInputViewTwoFingerGestureTest {

  private var scrubEnabled = true
  private var rotorEnabled = true
  private var scrubs = 0
  private val rotations = mutableListOf<Boolean>()
  private val swipes = mutableListOf<Swipe>()
  private val dotHoldSwipes = mutableListOf<DotHoldSwipe>()
  private val brailleChars = mutableListOf<BrailleCharacter>()

  private fun createView(): BrailleInputView {
    val context = RuntimeEnvironment.getApplication()
    val callback =
      object : BrailleInputView.Callback {
        override fun onSwipeProduced(swipe: Swipe): Boolean {
          swipes.add(swipe)
          return true
        }

        override fun onDotHoldAndDotSwipe(dotHoldSwipe: DotHoldSwipe): Boolean {
          dotHoldSwipes.add(dotHoldSwipe)
          return true
        }

        override fun onHoldProduced(pointersHeldCount: Int): Boolean = true

        override fun onBrailleProduced(brailleCharacter: BrailleCharacter): String {
          brailleChars.add(brailleCharacter)
          return ""
        }

        override fun isTwoFingerScrubEnabled(): Boolean = scrubEnabled

        override fun isTwoFingerRotorEnabled(): Boolean = rotorEnabled

        override fun onTwoFingerScrub() {
          scrubs++
        }

        override fun onTwoFingerRotate(clockwise: Boolean) {
          rotations.add(clockwise)
        }
      }
    return BrailleInputView(
      context,
      callback,
      Size(1080, 1920),
      BrailleInputOptions.builder().build(),
      /* tabletopMode= */ false,
    )
  }

  private fun motionEvent(
    downTime: Long,
    eventTime: Long,
    action: Int,
    vararg points: Triple<Int, Float, Float>,
  ): MotionEvent =
    MotionEvent.obtain(
      downTime,
      eventTime,
      action,
      points.size,
      points.map { (id, _, _) -> PointerProperties().apply { this.id = id } }.toTypedArray(),
      points
        .map { (_, x, y) ->
          PointerCoords().apply {
            this.x = x
            this.y = y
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

  private fun pointerAction(action: Int, index: Int): Int =
    action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

  @Test
  fun twoFingerScrubFiresCallbackAndCancelsBrailleInput() {
    val view = createView()
    val t0 = 1000L
    view.onTouchEvent(motionEvent(t0, t0, MotionEvent.ACTION_DOWN, Triple(0, 400f, 500f)))
    view.onTouchEvent(
      motionEvent(
        t0,
        t0 + 10,
        pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1),
        Triple(0, 400f, 500f),
        Triple(1, 500f, 500f),
      )
    )
    // Stroke right by 200 px, then back left by 200 px.
    view.onTouchEvent(
      motionEvent(t0, t0 + 40, MotionEvent.ACTION_MOVE, Triple(0, 600f, 500f), Triple(1, 700f, 500f))
    )
    view.onTouchEvent(
      motionEvent(t0, t0 + 80, MotionEvent.ACTION_MOVE, Triple(0, 400f, 500f), Triple(1, 500f, 500f))
    )
    view.onTouchEvent(
      motionEvent(
        t0,
        t0 + 100,
        pointerAction(MotionEvent.ACTION_POINTER_UP, 1),
        Triple(0, 400f, 500f),
        Triple(1, 500f, 500f),
      )
    )
    view.onTouchEvent(motionEvent(t0, t0 + 110, MotionEvent.ACTION_UP, Triple(0, 400f, 500f)))

    assertEquals(1, scrubs)
    assertTrue(rotations.isEmpty())
    assertTrue(swipes.isEmpty())
    assertTrue(brailleChars.isEmpty())
  }

  @Test
  fun twoFingerRotationFiresStepsAndCancelsBrailleInput() {
    val view = createView()
    val t0 = 2000L
    val cx = 540f
    val cy = 960f
    val r = 180f
    fun pairAt(angleDeg: Double): Pair<Triple<Int, Float, Float>, Triple<Int, Float, Float>> {
      val rad = Math.toRadians(angleDeg)
      val dx = (r * cos(rad)).toFloat()
      val dy = (r * sin(rad)).toFloat()
      return Triple(0, cx - dx, cy - dy) to Triple(1, cx + dx, cy + dy)
    }

    val (p0Start, p1Start) = pairAt(0.0)
    view.onTouchEvent(motionEvent(t0, t0, MotionEvent.ACTION_DOWN, p0Start))
    view.onTouchEvent(
      motionEvent(t0, t0 + 10, pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), p0Start, p1Start)
    )
    for (step in 1..4) {
      val (a, b) = pairAt(step * 10.0)
      view.onTouchEvent(motionEvent(t0, t0 + 10 + step * 25L, MotionEvent.ACTION_MOVE, a, b))
    }
    val (p0End, p1End) = pairAt(40.0)
    view.onTouchEvent(
      motionEvent(t0, t0 + 150, pointerAction(MotionEvent.ACTION_POINTER_UP, 1), p0End, p1End)
    )
    view.onTouchEvent(motionEvent(t0, t0 + 160, MotionEvent.ACTION_UP, p0End))

    assertEquals(listOf(true), rotations)
    assertEquals(0, scrubs)
    assertTrue(swipes.isEmpty())
    assertTrue(brailleChars.isEmpty())
  }

  @Test
  fun disabledTrackersIgnoreScrubAndRotation() {
    scrubEnabled = false
    rotorEnabled = false
    val view = createView()
    val t0 = 3000L
    view.onTouchEvent(motionEvent(t0, t0, MotionEvent.ACTION_DOWN, Triple(0, 400f, 500f)))
    view.onTouchEvent(
      motionEvent(
        t0,
        t0 + 10,
        pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1),
        Triple(0, 400f, 500f),
        Triple(1, 500f, 500f),
      )
    )
    view.onTouchEvent(
      motionEvent(t0, t0 + 40, MotionEvent.ACTION_MOVE, Triple(0, 600f, 500f), Triple(1, 700f, 500f))
    )
    view.onTouchEvent(
      motionEvent(t0, t0 + 80, MotionEvent.ACTION_MOVE, Triple(0, 400f, 500f), Triple(1, 500f, 500f))
    )
    view.onTouchEvent(
      motionEvent(
        t0,
        t0 + 100,
        pointerAction(MotionEvent.ACTION_POINTER_UP, 1),
        Triple(0, 400f, 500f),
        Triple(1, 500f, 500f),
      )
    )
    view.onTouchEvent(motionEvent(t0, t0 + 110, MotionEvent.ACTION_UP, Triple(0, 400f, 500f)))

    assertEquals(0, scrubs)
    assertTrue(rotations.isEmpty())
  }

  @Test
  fun straightTwoFingerSwipeStillWorksWhenScrubAndRotorAreEnabled() {
    val view = createView()
    val t0 = 4000L
    view.onTouchEvent(motionEvent(t0, t0, MotionEvent.ACTION_DOWN, Triple(0, 400f, 400f)))
    view.onTouchEvent(
      motionEvent(
        t0,
        t0 + 10,
        pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1),
        Triple(0, 400f, 400f),
        Triple(1, 550f, 400f),
      )
    )
    view.onTouchEvent(
      motionEvent(t0, t0 + 60, MotionEvent.ACTION_MOVE, Triple(0, 400f, 800f), Triple(1, 550f, 800f))
    )
    view.onTouchEvent(
      motionEvent(
        t0,
        t0 + 80,
        pointerAction(MotionEvent.ACTION_POINTER_UP, 1),
        Triple(0, 400f, 800f),
        Triple(1, 550f, 800f),
      )
    )
    view.onTouchEvent(motionEvent(t0, t0 + 90, MotionEvent.ACTION_UP, Triple(0, 400f, 800f)))

    assertEquals(0, scrubs)
    assertTrue(rotations.isEmpty())
    assertEquals(1, swipes.size)
    assertEquals(2, swipes[0].touchCount)
  }

  @Test
  fun twoDotTapStillProducesBrailleWhenScrubAndRotorAreEnabled() {
    val view = createView()
    val t0 = 5000L
    view.onTouchEvent(motionEvent(t0, t0, MotionEvent.ACTION_DOWN, Triple(0, 200f, 400f)))
    view.onTouchEvent(
      motionEvent(
        t0,
        t0 + 10,
        pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1),
        Triple(0, 200f, 400f),
        Triple(1, 800f, 400f),
      )
    )
    view.onTouchEvent(
      motionEvent(
        t0,
        t0 + 40,
        pointerAction(MotionEvent.ACTION_POINTER_UP, 1),
        Triple(0, 200f, 400f),
        Triple(1, 800f, 400f),
      )
    )
    view.onTouchEvent(motionEvent(t0, t0 + 50, MotionEvent.ACTION_UP, Triple(0, 200f, 400f)))

    assertEquals(0, scrubs)
    assertTrue(rotations.isEmpty())
    assertEquals(1, brailleChars.size)
  }

  @Test
  fun dotHoldAndSwipeIsNotHijackedByRotorOrScrub() {
    val view = createView()
    val t0 = 6000L
    view.onTouchEvent(motionEvent(t0, t0, MotionEvent.ACTION_DOWN, Triple(0, 300f, 700f)))
    val holdDelay = ViewConfiguration.getLongPressTimeout().toLong() + 50L
    shadowOf(view.handler?.looper ?: RuntimeEnvironment.getApplication().mainLooper)
      .idleFor(Duration.ofMillis(holdDelay))

    val t1 = t0 + holdDelay
    view.onTouchEvent(
      motionEvent(
        t0,
        t1,
        pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1),
        Triple(0, 300f, 700f),
        Triple(1, 500f, 700f),
      )
    )
    // Swipe the second finger straight down while holding the first finger still.
    view.onTouchEvent(
      motionEvent(t0, t1 + 50, MotionEvent.ACTION_MOVE, Triple(0, 300f, 700f), Triple(1, 500f, 1100f))
    )
    view.onTouchEvent(
      motionEvent(
        t0,
        t1 + 80,
        pointerAction(MotionEvent.ACTION_POINTER_UP, 1),
        Triple(0, 300f, 700f),
        Triple(1, 500f, 1100f),
      )
    )
    view.onTouchEvent(motionEvent(t0, t1 + 120, MotionEvent.ACTION_UP, Triple(0, 300f, 700f)))

    assertEquals(0, scrubs)
    assertTrue(rotations.isEmpty())
    assertEquals(1, dotHoldSwipes.size)
  }
}
