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

import android.os.Looper
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.compositor.EventFilter
import com.google.android.accessibility.utils.monitor.TouchMonitor
import com.google.android.accessibility.utils.traversal.TraversalStrategy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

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
  fun afterScroll_predictsOnlyCurrentDirectionDuringRapidSwipesAndStopsOnTouch() {
    val filter = EventFilter(RuntimeEnvironment.getApplication(), null, TouchMonitor(), null, null)
    ReflectionHelpers.setField(filter, "lastFocusedNode", AccessibilityNodeInfoCompat.obtain())
    val directions = mutableListOf<Int>()
    filter.setTargetPredictor { _, direction ->
      directions.add(direction)
      null
    }
    val main = shadowOf(Looper.getMainLooper())
    filter.prepareSwipeTargetsNow()
    main.idle()
    assertEquals(listOf(TraversalStrategy.SEARCH_FOCUS_FORWARD, TraversalStrategy.SEARCH_FOCUS_BACKWARD), directions)
    directions.clear()
    PerformanceProfile.recordItemSwipe()
    nowMs += 100
    PerformanceProfile.recordItemSwipe()
    filter.setLastDirection { TraversalStrategy.SEARCH_FOCUS_BACKWARD }
    filter.prepareSwipeTargetsNow()
    main.idle()
    assertEquals(listOf(TraversalStrategy.SEARCH_FOCUS_BACKWARD), directions)
    directions.clear()
    filter.prepareSwipeTargetsNow()
    filter.cancelTargetPreparation()
    main.idle()
    assertTrue(directions.isEmpty())
    filter.setFingerDownSupplier { true }
    filter.prepareSwipeTargetsNow()
    main.idle()
    assertTrue(directions.isEmpty())
  }

  @Test
  fun rapidSwipes_keepOnlyPrimaryPredictionUntilPauseOrWindowChange() {
    PerformanceProfile.recordItemSwipe()
    assertTrue(PerformanceProfile.allowSecondaryTargetPrep())
    repeat(5) {
      nowMs += 150
      PerformanceProfile.recordItemSwipe()
      assertTrue(PerformanceProfile.allowSpeculativeTargetPrep())
      assertFalse(PerformanceProfile.allowSecondaryTargetPrep())
    }
    nowMs += 250
    assertTrue(PerformanceProfile.allowSecondaryTargetPrep())
    PerformanceProfile.recordItemSwipe()
    nowMs += 100
    PerformanceProfile.recordItemSwipe()
    assertFalse(PerformanceProfile.allowSecondaryTargetPrep())
    PerformanceProfile.onWindowChanged()
    PerformanceProfile.recordItemSwipe()
    assertTrue(PerformanceProfile.allowSecondaryTargetPrep())
    PerformanceProfile.setPowerSaveMode(true)
    assertFalse(PerformanceProfile.allowSecondaryTargetPrep())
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
