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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VisualSliderDetectorTest {

  @Test
  fun detects5BandGraphicEqAndEstimatesThumbPercentages() {
    val bmp = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(Color.rgb(20, 20, 24))

    val trackTop = 150
    val trackBottom = 450
    val expectedPcts = floatArrayOf(20f, 50f, 80f, 35f, 65f)
    val xs = intArrayOf(60, 130, 200, 270, 340)

    val railPaint = Paint().apply { color = Color.rgb(75, 75, 85) }
    val fillPaint = Paint().apply { color = Color.rgb(0, 180, 255) }
    val thumbPaint = Paint().apply { color = Color.WHITE }

    for (i in xs.indices) {
      val cx = xs[i]
      val thumbY = (trackBottom - (expectedPcts[i] / 100f) * (trackBottom - trackTop)).toInt()
      canvas.drawRect((cx - 4).toFloat(), trackTop.toFloat(), (cx + 4).toFloat(), trackBottom.toFloat(), railPaint)
      canvas.drawRect((cx - 4).toFloat(), thumbY.toFloat(), (cx + 4).toFloat(), trackBottom.toFloat(), fillPaint)
      canvas.drawCircle(cx.toFloat(), thumbY.toFloat(), 12f, thumbPaint)
    }

    val detected =
      VisualSliderDetector.detect(bmp)
        .filter { it.role == VisualRole.SLIDER_VERTICAL }
        .sortedBy { it.trackRect.left }

    assertEquals("Expected 5 vertical EQ faders, got ${detected.size}", 5, detected.size)
    for (i in expectedPcts.indices) {
      assertEquals("Band $i percent", expectedPcts[i], detected[i].valuePercent, 14f)
    }

    // Re-measure one fader after moving its thumb to 85%.
    val band0 = detected[0]
    val cx0 = xs[0]
    val movedY = (trackBottom - 0.85f * (trackBottom - trackTop)).toInt()
    canvas.drawRect((cx0 - 18).toFloat(), (trackTop - 16).toFloat(), (cx0 + 18).toFloat(), (trackBottom + 16).toFloat(), Paint().apply { color = Color.rgb(20, 20, 24) })
    canvas.drawRect((cx0 - 4).toFloat(), trackTop.toFloat(), (cx0 + 4).toFloat(), trackBottom.toFloat(), railPaint)
    canvas.drawRect((cx0 - 4).toFloat(), movedY.toFloat(), (cx0 + 4).toFloat(), trackBottom.toFloat(), fillPaint)
    canvas.drawCircle(cx0.toFloat(), movedY.toFloat(), 12f, thumbPaint)

    val remeasured =
      VisualSliderDetector.measureSliderRegion(bmp, band0.trackRect, VisualRole.SLIDER_VERTICAL)
    assertNotNull(remeasured)
    assertEquals(85f, remeasured!!.valuePercent, 14f)
    bmp.recycle()
  }

  @Test
  fun detectsHorizontalSliderAndMeasuresThumbAt75Percent() {
    val bmp = Bitmap.createBitmap(480, 400, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(Color.rgb(28, 28, 32))

    val left = 60
    val right = 420
    val cy = 200
    val thumbX = (left + 0.75f * (right - left)).toInt()
    canvas.drawRect(left.toFloat(), (cy - 4).toFloat(), right.toFloat(), (cy + 4).toFloat(), Paint().apply { color = Color.rgb(80, 80, 90) })
    canvas.drawRect(left.toFloat(), (cy - 4).toFloat(), thumbX.toFloat(), (cy + 4).toFloat(), Paint().apply { color = Color.rgb(33, 150, 243) })
    canvas.drawCircle(thumbX.toFloat(), cy.toFloat(), 14f, Paint().apply { color = Color.WHITE })

    val detected =
      VisualSliderDetector.detect(bmp).filter { it.role == VisualRole.SLIDER_HORIZONTAL }
    assertTrue("Expected horizontal slider", detected.isNotEmpty())
    assertEquals(75f, detected[0].valuePercent, 12f)
    bmp.recycle()
  }

  @Test
  fun detectsRotaryKnobWithRadialIndicator() {
    val bmp = Bitmap.createBitmap(360, 360, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(Color.rgb(18, 18, 22))
    val cx = 180f
    val cy = 180f
    canvas.drawCircle(cx, cy, 42f, Paint().apply { color = Color.rgb(110, 110, 125) })
    // Indicator dot at 12 o'clock (50%).
    canvas.drawCircle(cx, cy - 26f, 6f, Paint().apply { color = Color.WHITE })

    val remeasured =
      VisualSliderDetector.measureSliderRegion(
        bmp,
        Rect(138, 138, 222, 222),
        VisualRole.SLIDER_ROTARY,
      )
    assertNotNull(remeasured)
    assertEquals(50f, remeasured!!.valuePercent, 12f)
    bmp.recycle()
  }
}
