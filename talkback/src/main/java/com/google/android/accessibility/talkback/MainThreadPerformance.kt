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

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.view.Display
import androidx.annotation.RequiresApi
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Coordinates main-thread scheduling priority and ADPF performance hints so gestures and speech stay
 * responsive under heavy foreground apps while preferring efficiency when idle or screen off.
 */
internal class MainThreadPerformance(context: Context) {
  private var hintBridge: Any? = null
  private var lastEfficiencyPreferred: Boolean? = null
  private var lastThreadPriority = Int.MIN_VALUE
  private var lastHintReportNanos = 0L
  private var activeForLatency = true

  init {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      hintBridge = createHintBridge(context)
    }
  }

  fun updateMode(interactive: Boolean, paused: Boolean, powerSaveMode: Boolean) {
    val active = interactive && !paused
    activeForLatency = active
    val targetPriority =
      if (active && !powerSaveMode) Process.THREAD_PRIORITY_DISPLAY else Process.THREAD_PRIORITY_DEFAULT
    if (targetPriority != lastThreadPriority) {
      try {
        Process.setThreadPriority(targetPriority)
        lastThreadPriority = targetPriority
      } catch (e: RuntimeException) {
        LogUtils.w(TAG, "Cannot update main thread priority: %s", e)
      }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
      val preferEfficiency = !active || powerSaveMode
      if (lastEfficiencyPreferred != preferEfficiency) {
        (hintBridge as? HintSessionBridge)?.setPreferPowerEfficiency(preferEfficiency)
        lastEfficiencyPreferred = preferEfficiency
      }
    }
  }

  fun recordWorkDuration(startNanoTime: Long) {
    val nowNanos = System.nanoTime()
    val elapsedNanos = nowNanos - startNanoTime
    PerformanceProfile.recordMainThreadWorkMs(elapsedNanos / 1_000_000L)
    if (!activeForLatency || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
      return
    }
    val bridge = (hintBridge as? HintSessionBridge) ?: return
    if (elapsedNanos < MIN_WORK_REPORT_NANOS || nowNanos - lastHintReportNanos < HINT_COOLDOWN_NANOS) {
      return
    }
    lastHintReportNanos = nowNanos
    bridge.reportActualWorkDuration(elapsedNanos)
  }

  fun close() {
    if (lastThreadPriority != Int.MIN_VALUE && lastThreadPriority != Process.THREAD_PRIORITY_DEFAULT) {
      try {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
      } catch (_: RuntimeException) {}
      lastThreadPriority = Process.THREAD_PRIORITY_DEFAULT
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      (hintBridge as? HintSessionBridge)?.close()
    }
    hintBridge = null
  }

  @RequiresApi(Build.VERSION_CODES.S)
  private fun createHintBridge(context: Context): HintSessionBridge? {
    val manager = context.getSystemService(PerformanceHintManager::class.java) ?: return null
    val targetNanos = resolveTargetDurationNanos(context)
    return try {
      val session = manager.createHintSession(intArrayOf(Process.myTid()), targetNanos) ?: return null
      HintSessionBridge(session)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Cannot create performance hint session: %s", e)
      null
    }
  }

  private fun resolveTargetDurationNanos(context: Context): Long {
    val refreshHz =
      context.getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY)
        ?.refreshRate
        ?.takeIf { it >= 30f && it <= 240f } ?: 60f
    return (1_000_000_000L / refreshHz.toLong()).coerceIn(MIN_TARGET_NANOS, MAX_TARGET_NANOS)
  }

  @RequiresApi(Build.VERSION_CODES.S)
  private class HintSessionBridge(private val session: PerformanceHintManager.Session) {
    fun reportActualWorkDuration(elapsedNanos: Long) {
      try {
        session.reportActualWorkDuration(elapsedNanos)
      } catch (e: RuntimeException) {
        LogUtils.w(TAG, "Cannot report work duration hint: %s", e)
      }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    fun setPreferPowerEfficiency(enabled: Boolean) {
      try {
        session.setPreferPowerEfficiency(enabled)
      } catch (e: RuntimeException) {
        LogUtils.w(TAG, "Cannot update power efficiency hint: %s", e)
      }
    }

    fun close() {
      try {
        session.close()
      } catch (_: RuntimeException) {}
    }
  }

  private companion object {
    const val TAG = "MainThreadPerformance"
    const val MIN_TARGET_NANOS = 8_333_333L
    const val MAX_TARGET_NANOS = 16_666_666L
    const val MIN_WORK_REPORT_NANOS = 2_000_000L
    const val HINT_COOLDOWN_NANOS = 50_000_000L
  }
}
