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
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraAspectRatioMathTest {
  @Test
  fun autoResolvesByMode() {
    assertEquals(AspectRatioOption.RATIO_4_3, CameraAspectRatioMath.effectiveRatio(AspectRatioOption.AUTO, CameraMode.SELFIE_GROUP))
    assertEquals(AspectRatioOption.RATIO_4_3, CameraAspectRatioMath.effectiveRatio(AspectRatioOption.AUTO, CameraMode.PORTRAIT))
    assertEquals(AspectRatioOption.RATIO_16_9, CameraAspectRatioMath.effectiveRatio(AspectRatioOption.AUTO, CameraMode.VIDEO))
  }

  @Test
  fun viewportDimensionsFollowOrientationAndMode() {
    assertEquals(3 to 4, CameraAspectRatioMath.viewportDimensions(AspectRatioOption.AUTO, CameraMode.SELFIE_GROUP, isLandscape = false, 1080, 2400))
    assertEquals(4 to 3, CameraAspectRatioMath.viewportDimensions(AspectRatioOption.AUTO, CameraMode.SELFIE_GROUP, isLandscape = true, 1080, 2400))
    assertEquals(9 to 16, CameraAspectRatioMath.viewportDimensions(AspectRatioOption.AUTO, CameraMode.VIDEO, isLandscape = false, 1080, 2400))
    assertEquals(16 to 9, CameraAspectRatioMath.viewportDimensions(AspectRatioOption.AUTO, CameraMode.VIDEO, isLandscape = true, 1080, 2400))
    assertEquals(4 to 5, CameraAspectRatioMath.viewportDimensions(AspectRatioOption.RATIO_4_5, CameraMode.SELFIE_GROUP, isLandscape = false, 1080, 2400))
    assertEquals(5 to 4, CameraAspectRatioMath.viewportDimensions(AspectRatioOption.RATIO_4_5, CameraMode.SELFIE_GROUP, isLandscape = true, 1080, 2400))
    assertEquals(1 to 1, CameraAspectRatioMath.viewportDimensions(AspectRatioOption.RATIO_1_1, CameraMode.VIDEO, isLandscape = false, 1080, 2400))
    assertEquals(1080 to 2400, CameraAspectRatioMath.viewportDimensions(AspectRatioOption.RATIO_FULL, CameraMode.SELFIE_GROUP, isLandscape = false, 1080, 2400))
    assertEquals(2400 to 1080, CameraAspectRatioMath.viewportDimensions(AspectRatioOption.RATIO_FULL, CameraMode.SELFIE_GROUP, isLandscape = true, 1080, 2400))
  }

  @Test
  fun baseCameraXRatioPreventsDoubleCrop() {
    assertEquals(AspectRatio.RATIO_4_3, CameraAspectRatioMath.baseCameraXAspectRatio(AspectRatioOption.RATIO_4_5, CameraMode.SELFIE_GROUP))
    assertEquals(AspectRatio.RATIO_4_3, CameraAspectRatioMath.baseCameraXAspectRatio(AspectRatioOption.RATIO_1_1, CameraMode.SELFIE_GROUP))
    assertEquals(AspectRatio.RATIO_16_9, CameraAspectRatioMath.baseCameraXAspectRatio(AspectRatioOption.RATIO_FULL, CameraMode.SELFIE_GROUP))
    assertEquals(AspectRatio.RATIO_16_9, CameraAspectRatioMath.baseCameraXAspectRatio(AspectRatioOption.AUTO, CameraMode.VIDEO))
  }

  @Test
  fun shortRatioTokensMatchOrientation() {
    assertEquals("3:4", CameraAspectRatioMath.shortRatioToken(AspectRatioOption.RATIO_4_3, isLandscape = false))
    assertEquals("4:3", CameraAspectRatioMath.shortRatioToken(AspectRatioOption.RATIO_4_3, isLandscape = true))
    assertEquals("9:16", CameraAspectRatioMath.shortRatioToken(AspectRatioOption.RATIO_16_9, isLandscape = false))
    assertEquals("16:9", CameraAspectRatioMath.shortRatioToken(AspectRatioOption.RATIO_16_9, isLandscape = true))
    assertEquals("4:5", CameraAspectRatioMath.shortRatioToken(AspectRatioOption.RATIO_4_5, isLandscape = false))
    assertEquals("1:1", CameraAspectRatioMath.shortRatioToken(AspectRatioOption.RATIO_1_1, isLandscape = true))
  }

  @Test
  fun orientationSnapAppliesHysteresis() {
    // Near 45 degrees boundary while portrait should stay portrait.
    assertEquals(Surface.ROTATION_0, CameraAspectRatioMath.snapOrientationToSurfaceRotation(50, Surface.ROTATION_0))
    // Clearly landscape switches cleanly.
    assertEquals(Surface.ROTATION_270, CameraAspectRatioMath.snapOrientationToSurfaceRotation(90, Surface.ROTATION_0))
    assertEquals(Surface.ROTATION_90, CameraAspectRatioMath.snapOrientationToSurfaceRotation(270, Surface.ROTATION_0))
    // Unknown (-1) keeps current rotation.
    assertEquals(Surface.ROTATION_90, CameraAspectRatioMath.snapOrientationToSurfaceRotation(-1, Surface.ROTATION_90))
  }
}
