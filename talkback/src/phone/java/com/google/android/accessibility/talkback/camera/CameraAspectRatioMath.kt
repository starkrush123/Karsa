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

import android.view.Surface
import androidx.camera.core.AspectRatio
import kotlin.math.abs

/** Pure aspect ratio and orientation helpers for WYSIWYG preview, ViewPort, and output sizing. */
internal object CameraAspectRatioMath {
  private const val HYSTERESIS_DEG = 15

  /** Resolves AUTO to the native sensor ratio (4:3) for photos and 16:9 for video. */
  fun effectiveRatio(option: AspectRatioOption, mode: CameraMode): AspectRatioOption =
    if (option == AspectRatioOption.AUTO) {
      if (mode == CameraMode.VIDEO) AspectRatioOption.RATIO_16_9 else AspectRatioOption.RATIO_4_3
    } else {
      option
    }

  fun isLandscapeRotation(surfaceRotation: Int): Boolean =
    surfaceRotation == Surface.ROTATION_90 || surfaceRotation == Surface.ROTATION_270

  /**
   * Converts OrientationEventListener degrees into a Surface rotation with hysteresis
   * so slight hand tilt near 45 degrees does not thrash camera rebinding.
   */
  fun snapOrientationToSurfaceRotation(orientationDegrees: Int, currentRotation: Int): Int {
    if (orientationDegrees < 0) return currentRotation
    val deg = orientationDegrees % 360
    val enterMargin = HYSTERESIS_DEG
    return when (currentRotation) {
      Surface.ROTATION_0 ->
        when {
          deg in (45 + enterMargin)..(135 - enterMargin) -> Surface.ROTATION_270
          deg in (135 + enterMargin)..(225 - enterMargin) -> Surface.ROTATION_180
          deg in (225 + enterMargin)..(315 - enterMargin) -> Surface.ROTATION_90
          else -> Surface.ROTATION_0
        }
      Surface.ROTATION_90 ->
        when {
          deg in (315 + enterMargin)..359 || deg in 0..(45 - enterMargin) -> Surface.ROTATION_0
          deg in (135 + enterMargin)..(225 - enterMargin) -> Surface.ROTATION_180
          deg in (45 + enterMargin)..(135 - enterMargin) -> Surface.ROTATION_270
          else -> Surface.ROTATION_90
        }
      Surface.ROTATION_180 ->
        when {
          deg in (45 + enterMargin)..(135 - enterMargin) -> Surface.ROTATION_270
          deg in (225 + enterMargin)..(315 - enterMargin) -> Surface.ROTATION_90
          deg in (315 + enterMargin)..359 || deg in 0..(45 - enterMargin) -> Surface.ROTATION_0
          else -> Surface.ROTATION_180
        }
      Surface.ROTATION_270 ->
        when {
          deg in (315 + enterMargin)..359 || deg in 0..(45 - enterMargin) -> Surface.ROTATION_0
          deg in (135 + enterMargin)..(225 - enterMargin) -> Surface.ROTATION_180
          deg in (225 + enterMargin)..(315 - enterMargin) -> Surface.ROTATION_90
          else -> Surface.ROTATION_270
        }
      else -> {
        val dist0 = minOf(deg, abs(360 - deg))
        when {
          dist0 <= 45 -> Surface.ROTATION_0
          deg in 46..135 -> Surface.ROTATION_270
          deg in 136..225 -> Surface.ROTATION_180
          else -> Surface.ROTATION_90
        }
      }
    }
  }

  /** Picks the base CameraX stream ratio that minimizes double-cropping with the ViewPort. */
  fun baseCameraXAspectRatio(option: AspectRatioOption, mode: CameraMode): Int =
    when (effectiveRatio(option, mode)) {
      AspectRatioOption.RATIO_16_9, AspectRatioOption.RATIO_FULL -> AspectRatio.RATIO_16_9
      else -> AspectRatio.RATIO_4_3
    }

  /** Returns oriented (numerator, denominator) dimensions for ViewPort and viewfinder layout. */
  fun viewportDimensions(
    option: AspectRatioOption,
    mode: CameraMode,
    isLandscape: Boolean,
    screenW: Int,
    screenH: Int,
  ): Pair<Int, Int> =
    when (effectiveRatio(option, mode)) {
      AspectRatioOption.RATIO_4_3 -> if (isLandscape) 4 to 3 else 3 to 4
      AspectRatioOption.RATIO_16_9 -> if (isLandscape) 16 to 9 else 9 to 16
      AspectRatioOption.RATIO_4_5 -> if (isLandscape) 5 to 4 else 4 to 5
      AspectRatioOption.RATIO_1_1 -> 1 to 1
      AspectRatioOption.RATIO_FULL -> {
        val longSide = maxOf(screenW, screenH)
        val shortSide = minOf(screenW, screenH)
        if (longSide > 0 && shortSide > 0) {
          if (isLandscape) longSide to shortSide else shortSide to longSide
        } else {
          if (isLandscape) 16 to 9 else 9 to 16
        }
      }
      AspectRatioOption.AUTO -> if (isLandscape) 4 to 3 else 3 to 4
    }

  fun shortRatioToken(effective: AspectRatioOption, isLandscape: Boolean): String =
    when (effective) {
      AspectRatioOption.RATIO_4_3, AspectRatioOption.AUTO -> if (isLandscape) "4:3" else "3:4"
      AspectRatioOption.RATIO_16_9 -> if (isLandscape) "16:9" else "9:16"
      AspectRatioOption.RATIO_4_5 -> if (isLandscape) "5:4" else "4:5"
      AspectRatioOption.RATIO_1_1 -> "1:1"
      AspectRatioOption.RATIO_FULL -> "FULL"
    }
}
