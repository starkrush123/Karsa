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

package com.google.android.accessibility.talkback

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerformanceProfileTest {

  private var nowMs = 1_000L

  @Before
  fun setUp() {
    PerformanceProfile.resetForTesting()
    PerformanceProfile.clock = { nowMs }
  }

  @After
  fun tearDown() {
    PerformanceProfile.resetForTesting()
  }

  @Test
  fun defaults_keepStandardBehavior() {
    assertFalse(PerformanceProfile.isUserLightweightMode())
    assertFalse(PerformanceProfile.isConstrained())
    assertFalse(PerformanceProfile.prefetchDisabled())
    assertTrue(PerformanceProfile.allowSpeculativeTargetPrep())
    assertTrue(PerformanceProfile.allowSecondaryTargetPrep())
    assertTrue(PerformanceProfile.allowScrollAhead())
    assertEquals(64, PerformanceProfile.maxWindowContentChangedEvents())
    assertEquals(16L, PerformanceProfile.eventSliceMs())
  }

  @Test
  fun userLightweightMode_disablesBackgroundWorkAndSpeedsScrollReading() {
    PerformanceProfile.setUserLightweightMode(true)

    assertTrue(PerformanceProfile.isLightweightActive())
    assertTrue(PerformanceProfile.isConstrained())
    assertTrue(PerformanceProfile.prefetchDisabled())
    assertEquals(0L, PerformanceProfile.prefetchWaitMs())
    assertFalse(PerformanceProfile.allowSpeculativeTargetPrep())
    assertFalse(PerformanceProfile.allowSecondaryTargetPrep())
    assertFalse(PerformanceProfile.allowScrollAhead())
    assertEquals(12, PerformanceProfile.maxWindowContentChangedEvents())
    assertTrue(PerformanceProfile.prioritizeInteractiveEvents())
    assertTrue(PerformanceProfile.interruptSpeechOnScrollPosition())
    assertEquals(80L, PerformanceProfile.scrollPositionDelayMs(isPager = false))
    assertEquals(60L, PerformanceProfile.scrollPositionDelayMs(isPager = true))
    assertEquals(50L, PerformanceProfile.manualScrollSettleMs())
    assertEquals(40L, PerformanceProfile.autoScrollSettleMs())
    assertEquals(1_000_000L, PerformanceProfile.maxAudioClipSamples())
  }

  @Test
  fun repeatedMainThreadStalls_engageHeavyAppThrottlingUntilWindowChange() {
    assertFalse(PerformanceProfile.isHeavyAppActive())

    PerformanceProfile.recordMainThreadWorkMs(30L)
    nowMs += 200L
    PerformanceProfile.recordMainThreadWorkMs(30L)
    assertFalse(PerformanceProfile.isHeavyAppActive())

    nowMs += 200L
    PerformanceProfile.recordMainThreadWorkMs(30L)
    assertTrue(PerformanceProfile.isHeavyAppActive())
    assertTrue(PerformanceProfile.isConstrained())
    assertFalse(PerformanceProfile.useUninterruptiblePrefetch())
    assertEquals(80L, PerformanceProfile.prefetchWaitMs())
    assertEquals(24, PerformanceProfile.maxWindowContentChangedEvents())

    PerformanceProfile.onWindowChanged()
    assertFalse(PerformanceProfile.isHeavyAppActive())
  }
}
