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
import org.junit.Assert.assertTrue
import org.junit.Test

class ProControlsMathTest {
  @Test
  fun isoStepsFilteredToSensorRange() {
    val steps = ProControlsMath.buildIsoSteps(100, 1600)
    assertEquals(null, steps.first())
    assertTrue(steps.contains(100))
    assertTrue(steps.contains(1600))
    assertTrue(!steps.contains(50))
    assertTrue(!steps.contains(3200))
  }

  @Test
  fun shutterFormattingCoversFractionsAndSeconds() {
    assertEquals("Auto", ProControlsMath.formatShutter(null))
    assertEquals("1/1000s", ProControlsMath.formatShutter(1_000_000L))
    assertEquals("2s", ProControlsMath.formatShutter(2_000_000_000L))
  }

  @Test
  fun focusFormattingMatchesHumanDistances() {
    assertEquals("Auto", ProControlsMath.formatFocusDiopter(null))
    assertEquals("Infinity", ProControlsMath.formatFocusDiopter(0f))
    assertEquals("50 cm", ProControlsMath.formatFocusDiopter(2f))
    assertEquals("2 m", ProControlsMath.formatFocusDiopter(0.5f))
  }

  @Test
  fun evFormattingShowsSign() {
    assertEquals("0.0 EV", ProControlsMath.formatEv(0, 1f / 3f))
    assertEquals("+1.0 EV", ProControlsMath.formatEv(3, 1f / 3f))
    assertEquals("-1.0 EV", ProControlsMath.formatEv(-3, 1f / 3f))
  }
}
