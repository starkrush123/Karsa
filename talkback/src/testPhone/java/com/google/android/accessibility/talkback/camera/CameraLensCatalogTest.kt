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

import androidx.camera.core.CameraSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraLensCatalogTest {
  @Test
  fun classifiesPhysicalRearLenses() {
    assertEquals(LensKind.ULTRA_WIDE, CameraLensCatalog.classifyLens(CameraSelector.LENS_FACING_BACK, 0.5f, 0f))
    assertEquals(LensKind.MAIN, CameraLensCatalog.classifyLens(CameraSelector.LENS_FACING_BACK, 1.0f, 5f))
    assertEquals(LensKind.TELEPHOTO, CameraLensCatalog.classifyLens(CameraSelector.LENS_FACING_BACK, 3.0f, 1f))
    assertEquals(LensKind.MACRO, CameraLensCatalog.classifyLens(CameraSelector.LENS_FACING_BACK, 1.0f, 20f))
  }

  @Test
  fun smartStopsDeduplicatePhysicalTelephoto() {
    val physical = listOf(
      CameraLensOption("uw", 0.5f, LensKind.ULTRA_WIDE, CameraSelector.LENS_FACING_BACK),
      CameraLensOption("main", 1.0f, LensKind.MAIN, CameraSelector.LENS_FACING_BACK),
      CameraLensOption("tele", 3.0f, LensKind.TELEPHOTO, CameraSelector.LENS_FACING_BACK),
    )
    val stops = CameraLensCatalog.buildZoomSteps(CameraSelector.LENS_FACING_BACK, 0.5f, 10f, physical, emptyList(), ZoomStepMode.SMART_LENSES)
    val threeX = stops.filter { kotlin.math.abs(it.zoomRatio - 3f) < 0.05f }
    assertEquals(1, threeX.size)
    assertEquals(LensKind.TELEPHOTO, threeX.first().kind)
    assertTrue(stops.any { kotlin.math.abs(it.zoomRatio - 2f) < 0.05f })
    assertTrue(stops.any { kotlin.math.abs(it.zoomRatio - 5f) < 0.05f })
    val uw = CameraLensCatalog.findUltraWideStep(stops, 1.0f)
    assertNotNull(uw)
    assertEquals(0.5f, uw!!.zoomRatio, 0.01f)
  }

  @Test
  fun physicalOnlyOmitsDigitalStops() {
    val physical = listOf(
      CameraLensOption("main", 1.0f, LensKind.MAIN, CameraSelector.LENS_FACING_BACK),
    )
    val stops = CameraLensCatalog.buildZoomSteps(CameraSelector.LENS_FACING_BACK, 1f, 8f, physical, emptyList(), ZoomStepMode.PHYSICAL_ONLY)
    assertEquals(1, stops.size)
  }

  @Test
  fun physicalBindingUsedOutsideLogicalZoomOrForMacro() {
    assertTrue(CameraLensCatalog.shouldUsePhysicalBinding(0.5f, LensKind.ULTRA_WIDE, logicalMinZoom = 1.0f, logicalMaxZoom = 10.0f))
    assertTrue(CameraLensCatalog.shouldUsePhysicalBinding(5.0f, LensKind.TELEPHOTO, logicalMinZoom = 1.0f, logicalMaxZoom = 3.0f))
    assertTrue(CameraLensCatalog.shouldUsePhysicalBinding(1.0f, LensKind.MACRO, logicalMinZoom = 0.5f, logicalMaxZoom = 10.0f))
    assertFalse(CameraLensCatalog.shouldUsePhysicalBinding(0.6f, LensKind.ULTRA_WIDE, logicalMinZoom = 0.5f, logicalMaxZoom = 10.0f))
    assertFalse(CameraLensCatalog.shouldUsePhysicalBinding(3.0f, LensKind.TELEPHOTO, logicalMinZoom = 0.5f, logicalMaxZoom = 10.0f))
  }

  @Test
  fun keepsDistinctPhysicalStopAtSameZoomRatio() {
    val physical = listOf(
      CameraLensOption("logical-main", 1.0f, LensKind.MAIN, CameraSelector.LENS_FACING_BACK, usesPhysicalBinding = false),
      CameraLensOption("phys-main", 1.0f, LensKind.MAIN, CameraSelector.LENS_FACING_BACK, isStandaloneCamera = true, usesPhysicalBinding = true),
    )
    val stops = CameraLensCatalog.buildZoomSteps(CameraSelector.LENS_FACING_BACK, 1f, 4f, physical, emptyList(), ZoomStepMode.PHYSICAL_ONLY)
    assertEquals(2, stops.size)
  }
}
