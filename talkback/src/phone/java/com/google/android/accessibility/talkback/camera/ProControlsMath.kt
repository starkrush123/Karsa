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

import android.hardware.camera2.CaptureRequest
import kotlin.math.abs
import kotlin.math.roundToInt

/** White balance modes exposed in Pro Manual mode. */
internal enum class WhiteBalanceOption(val camera2Mode: Int) {
  AUTO(CaptureRequest.CONTROL_AWB_MODE_AUTO),
  DAYLIGHT(CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
  CLOUDY(CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
  INCANDESCENT(CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT),
  FLUORESCENT(CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT),
  SHADE(CaptureRequest.CONTROL_AWB_MODE_SHADE),
}

/** Pure math and formatting ladders for Pro Manual camera controls. */
internal object ProControlsMath {
  /** Standard ISO values filtered to the active sensor sensitivity range. Null represents Auto. */
  private val ISO_CANDIDATES = listOf(50, 100, 160, 200, 400, 800, 1600, 3200, 6400)

  /** Standard shutter durations in nanoseconds filtered to sensor range. Null represents Auto. */
  private val SHUTTER_NS_CANDIDATES =
    listOf(
      250_000L, // 1/4000s
      500_000L, // 1/2000s
      1_000_000L, // 1/1000s
      2_000_000L, // 1/500s
      4_000_000L, // 1/250s
      8_000_000L, // 1/125s
      16_666_667L, // 1/60s
      33_333_333L, // 1/30s
      66_666_667L, // 1/15s
      125_000_000L, // 1/8s
      250_000_000L, // 1/4s
      500_000_000L, // 1/2s
      1_000_000_000L, // 1s
      2_000_000_000L, // 2s
    )

  /** Focus distances in meters (0f means infinity). Null represents Auto focus. */
  private val FOCUS_METERS_CANDIDATES = listOf(0.10f, 0.25f, 0.50f, 1.0f, 2.0f, 5.0f, 0f)

  fun buildIsoSteps(minIso: Int, maxIso: Int): List<Int?> {
    if (minIso <= 0 || maxIso <= minIso) return listOf(null)
    val valid = ISO_CANDIDATES.filter { it in minIso..maxIso }
    return listOf(null) + valid.ifEmpty { listOf(minIso, maxIso).distinct() }
  }

  fun buildShutterSteps(minExposureNs: Long, maxExposureNs: Long): List<Long?> {
    if (minExposureNs <= 0L || maxExposureNs <= minExposureNs) return listOf(null)
    val valid = SHUTTER_NS_CANDIDATES.filter { it in minExposureNs..maxExposureNs }
    return listOf(null) + valid
  }

  /** Converts minimum focus distance in diopters to selectable manual focus stops in diopters. */
  fun buildFocusDiopterSteps(minFocusDiopters: Float): List<Float?> {
    if (minFocusDiopters <= 0.1f) return listOf(null)
    val stops =
      FOCUS_METERS_CANDIDATES.mapNotNull { meters ->
        if (meters == 0f) {
          0f
        } else {
          val diopter = 1f / meters
          if (diopter <= minFocusDiopters + 0.01f) diopter.coerceAtMost(minFocusDiopters) else null
        }
      }.distinct()
    return listOf(null) + stops
  }

  fun formatShutter(ns: Long?): String {
    if (ns == null) return "Auto"
    if (ns >= 1_000_000_000L) {
      val seconds = ns / 1_000_000_000.0
      return if (abs(seconds - seconds.roundToInt()) < 0.05) "${seconds.roundToInt()}s" else "${"%.1f".format(seconds)}s"
    }
    val denom = (1_000_000_000.0 / ns).roundToInt().coerceAtLeast(1)
    return "1/${denom}s"
  }

  fun formatIso(iso: Int?): String = if (iso == null) "Auto" else "ISO $iso"

  fun formatFocusDiopter(diopter: Float?): String {
    if (diopter == null) return "Auto"
    if (diopter <= 0.05f) return "Infinity"
    val meters = 1f / diopter
    return if (meters < 1f) {
      "${(meters * 100f).roundToInt()} cm"
    } else {
      val rounded = (meters * 10f).roundToInt() / 10f
      if (abs(rounded - rounded.roundToInt()) < 0.05f) "${rounded.roundToInt()} m" else "$rounded m"
    }
  }

  fun formatEv(evIndex: Int, stepRational: Float): String {
    val ev = evIndex * stepRational
    if (abs(ev) < 0.05f) return "0.0 EV"
    val sign = if (ev > 0) "+" else ""
    return "$sign${"%.1f".format(ev)} EV"
  }
}
