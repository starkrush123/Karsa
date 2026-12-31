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

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.annotation.VisibleForTesting

/**
 * Coordinates hardware detection, adaptive heavy-app throttling, and manual lightweight mode so
 * Karsa stays responsive on low-end devices and busy apps without dropping core focus speech.
 */
object PerformanceProfile {
  private const val LOW_RAM_THRESHOLD_BYTES = 4L * 1024L * 1024L * 1024L
  private const val LOW_CPU_CORE_COUNT = 4
  private const val RAPID_SWIPE_MS = 250L
  private const val SLOW_WORK_MS = 24L
  private const val HEAVY_WINDOW_MS = 3_000L
  private const val HEAVY_STALL_THRESHOLD = 3
  private const val HEAVY_HOLD_MS = 10_000L

  private const val DEFAULT_CONTENT_CHANGE_LIMIT = 64
  private const val CONSTRAINED_CONTENT_CHANGE_LIMIT = 24
  private const val LIGHTWEIGHT_CONTENT_CHANGE_LIMIT = 12

  @Volatile private var userLightweightMode = false
  @Volatile private var lowEndDevice = false
  @Volatile private var powerSaveMode = false
  @Volatile private var cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)

  @Volatile private var heavyAppUntilMs = 0L
  private var stallWindowStartMs = 0L
  private var stallCount = 0
  private var lastSwipeMs = -RAPID_SWIPE_MS
  private var primaryOnlyUntilMs = 0L

  @VisibleForTesting internal var clock: () -> Long = SystemClock::uptimeMillis

  @JvmStatic
  fun initialize(context: Context) {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val isLowRam = am?.isLowRamDevice == true
    val totalMem =
      if (am != null) {
        val memInfo = ActivityManager.MemoryInfo()
        try {
          am.getMemoryInfo(memInfo)
          memInfo.totalMem
        } catch (_: RuntimeException) {
          0L
        }
      } else {
        0L
      }
    val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
    cpuCores = cores
    lowEndDevice = isLowRam || (totalMem in 1L..LOW_RAM_THRESHOLD_BYTES) || cores <= LOW_CPU_CORE_COUNT
  }

  @JvmStatic
  fun setUserLightweightMode(enabled: Boolean) {
    userLightweightMode = enabled
  }

  @JvmStatic
  fun isUserLightweightMode(): Boolean = userLightweightMode

  @JvmStatic
  fun setPowerSaveMode(enabled: Boolean) {
    powerSaveMode = enabled
  }

  @JvmStatic
  fun isLowEndDevice(): Boolean = lowEndDevice

  @JvmStatic
  fun isHeavyAppActive(): Boolean = clock() < heavyAppUntilMs

  @JvmStatic
  fun isLightweightActive(): Boolean = userLightweightMode || lowEndDevice || powerSaveMode

  @JvmStatic
  fun isConstrained(): Boolean = isLightweightActive() || isHeavyAppActive()

  /** Tracks main-thread accessibility stalls to engage temporary heavy-app throttling. */
  @JvmStatic
  fun recordMainThreadWorkMs(elapsedMs: Long) {
    if (elapsedMs < SLOW_WORK_MS) {
      return
    }
    val now = clock()
    if (now - stallWindowStartMs > HEAVY_WINDOW_MS) {
      stallWindowStartMs = now
      stallCount = 1
    } else {
      stallCount++
    }
    if (stallCount >= HEAVY_STALL_THRESHOLD || elapsedMs >= SLOW_WORK_MS * 3) {
      heavyAppUntilMs = now + HEAVY_HOLD_MS
    }
  }

  /** Resets transient heavy-app tracking when moving to a different top-level window. */
  @JvmStatic
  fun onWindowChanged() {
    lastSwipeMs = -RAPID_SWIPE_MS
    primaryOnlyUntilMs = 0L
    stallWindowStartMs = 0L
    stallCount = 0
    heavyAppUntilMs = 0L
  }

  @JvmStatic
  fun prefetchDisabled(): Boolean = userLightweightMode

  @JvmStatic
  fun prefetchWaitMs(): Long =
    when {
      userLightweightMode -> 0L
      lowEndDevice || isHeavyAppActive() -> 80L
      powerSaveMode -> 120L
      else -> 160L
    }

  @JvmStatic
  fun prefetchMaxNodes(): Int = if (isConstrained()) 1000 else 3000

  @JvmStatic
  fun prefetchConcurrency(): Int =
    if (isConstrained()) cpuCores.coerceIn(2, 4) else cpuCores.coerceIn(2, 6)

  /** Drops FLAG_PREFETCH_UNINTERRUPTIBLE under load so interactive focus requests preempt prefetch. */
  @JvmStatic
  fun useUninterruptiblePrefetch(): Boolean = !isConstrained()

  @JvmStatic
  fun allowSpeculativeTargetPrep(): Boolean = !userLightweightMode

  @JvmStatic
  fun recordItemSwipe() {
    val now = clock()
    if (now - lastSwipeMs < RAPID_SWIPE_MS) primaryOnlyUntilMs = now + RAPID_SWIPE_MS
    lastSwipeMs = now
  }

  @JvmStatic
  fun allowSecondaryTargetPrep(): Boolean = !isConstrained() && clock() >= primaryOnlyUntilMs

  @JvmStatic
  fun allowScrollAhead(): Boolean = !userLightweightMode

  @JvmStatic
  fun maxWindowContentChangedEvents(): Int =
    when {
      userLightweightMode -> LIGHTWEIGHT_CONTENT_CHANGE_LIMIT
      isConstrained() -> CONSTRAINED_CONTENT_CHANGE_LIMIT
      else -> DEFAULT_CONTENT_CHANGE_LIMIT
    }

  @JvmStatic
  fun prioritizeInteractiveEvents(): Boolean = isConstrained()

  @JvmStatic
  fun eventSliceMs(): Long = if (isConstrained()) 8L else 16L

  @JvmStatic
  fun slowIpcYieldMs(): Long = if (isConstrained()) 4L else 8L

  @JvmStatic
  fun scrollPositionDelayMs(isPager: Boolean): Long =
    when {
      userLightweightMode -> if (isPager) 60L else 80L
      isConstrained() -> if (isPager) 100L else 150L
      else -> if (isPager) 180L else 250L
    }

  @JvmStatic
  fun interruptSpeechOnScrollPosition(): Boolean = isConstrained()

  @JvmStatic
  fun manualScrollSettleMs(): Long =
    when {
      userLightweightMode -> 50L
      isConstrained() -> 80L
      else -> 110L
    }

  @JvmStatic
  fun autoScrollSettleMs(): Long =
    when {
      userLightweightMode -> 40L
      isConstrained() -> 70L
      else -> 110L
    }

  @JvmStatic
  fun maxAudioClipSamples(): Long = if (isConstrained()) 1_000_000L else 4_000_000L

  @VisibleForTesting
  @JvmStatic
  fun setLowEndDeviceForTesting(lowEnd: Boolean, cores: Int = 4) {
    lowEndDevice = lowEnd
    cpuCores = cores.coerceAtLeast(2)
  }

  @VisibleForTesting
  @JvmStatic
  fun resetForTesting() {
    userLightweightMode = false
    lowEndDevice = false
    powerSaveMode = false
    cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
    onWindowChanged()
    clock = SystemClock::uptimeMillis
  }
}
