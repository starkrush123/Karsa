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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AetherPostProcessorTest {

  @Test
  fun computeDynamicCanvas_matchesStride32ForCommonAspectRatios() {
    val android = AetherPostProcessor.computeDynamicCanvas(1080, 2400, 768)
    assertEquals(768, android.canvasHeight)
    assertEquals(0, android.canvasWidth % 32)
    assertTrue(android.canvasWidth in 160..768)
    assertEquals(352, android.canvasWidth)

    val desktop = AetherPostProcessor.computeDynamicCanvas(1920, 1080, 768)
    assertEquals(768, desktop.canvasWidth)
    assertEquals(448, desktop.canvasHeight)

    val tablet = AetherPostProcessor.computeDynamicCanvas(2048, 1536, 768)
    assertEquals(768, tablet.canvasWidth)
    assertEquals(576, tablet.canvasHeight)
  }

  @Test
  fun darkModeGamma_rampsSmoothlyBetween70And100() {
    assertEquals(0.60f, AetherPostProcessor.darkModeGamma(30f), 0.001f)
    assertEquals(0.60f, AetherPostProcessor.darkModeGamma(70f), 0.001f)
    assertEquals(0.80f, AetherPostProcessor.darkModeGamma(85f), 0.001f)
    assertEquals(1.00f, AetherPostProcessor.darkModeGamma(100f), 0.001f)
    assertEquals(1.00f, AetherPostProcessor.darkModeGamma(210f), 0.001f)
  }

  @Test
  fun decodeOutputs_maps10RolesInvertsLetterboxAndAppliesNms() {
    val geom = AetherPostProcessor.computeDynamicCanvas(1080, 2400, 768)
    // Two overlapping switch detections (class 4) and one distinct tab detection (class 5).
    val logits = FloatArray(3 * 10) { -6f }
    logits[0 * 10 + 4] = 3.0f // high confidence switch
    logits[1 * 10 + 4] = 2.0f // lower duplicate switch
    logits[2 * 10 + 5] = 2.5f // tab

    val boxes =
      floatArrayOf(
        0.50f, 0.25f, 0.20f, 0.05f,
        0.50f, 0.25f, 0.21f, 0.05f,
        0.20f, 0.92f, 0.18f, 0.06f,
      )
    val result =
      AetherPostProcessor.decodeOutputs(
        logits = logits,
        logitsShape = longArrayOf(1, 3, 10),
        boxes = boxes,
        boxesShape = longArrayOf(1, 3, 4),
        geometry = geom,
        confidenceThreshold = 0.45f,
        numClasses = 10,
      )

    assertEquals(2, result.size)
    assertEquals(VisualRole.SWITCH, result[0].role)
    assertEquals(VisualRole.TAB, result[1].role)
    assertTrue(result[0].rect.centerX() in 450..630)
    assertTrue(result[0].rect.centerY() in 500..700)
    assertTrue(result[1].rect.bottom <= 2400)
  }
}
