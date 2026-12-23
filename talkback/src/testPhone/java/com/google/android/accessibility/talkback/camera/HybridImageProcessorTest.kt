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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridImageProcessorTest {
  @Test
  fun autoLevelIgnoresTinyAndHugeTilts() {
    assertEquals(0f, HybridImageProcessor.computeAutoLevelAngle(0.5f), 0.001f)
    assertEquals(-5.2f, HybridImageProcessor.computeAutoLevelAngle(5.2f), 0.001f)
    assertEquals(0f, HybridImageProcessor.computeAutoLevelAngle(25f), 0.001f)
  }

  @Test
  fun inscribedScaleExpandsForRotation() {
    assertEquals(1f, HybridImageProcessor.inscribedScale(1000, 750, 0f), 0.001f)
    assertTrue(HybridImageProcessor.inscribedScale(1000, 750, 5f) > 1.05f)
  }

  @Test
  fun flatImageDetectedAsBlurryAndDark() {
    val flatDark = IntArray(32 * 32) { 12 }
    val report = HybridImageProcessor.analyzeLumaGrid(flatDark, 32, 32)
    assertTrue(report.isBlurry)
    assertTrue(report.isTooDark)
  }

  @Test
  fun checkerboardIsSharpAndNotDark() {
    val checker = IntArray(32 * 32) { idx ->
      val x = idx % 32
      val y = idx / 32
      if ((x + y) % 2 == 0) 200 else 60
    }
    val report = HybridImageProcessor.analyzeLumaGrid(checker, 32, 32)
    assertFalse(report.isBlurry)
    assertFalse(report.isTooDark)
  }

  @Test
  fun shadowLiftLutOnlyCreatedForDarkerScenes() {
    assertNull(HybridImageProcessor.buildShadowLiftLut(140.0))
    val lut = HybridImageProcessor.buildShadowLiftLut(60.0)
    assertNotNull(lut)
    assertTrue(lut!![40] > 40)
    assertEquals(255, lut[255])
  }
}
