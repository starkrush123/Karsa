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

package com.google.android.accessibility.talkback.screenrecognition

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VisualElementGrouperTest {

  @Test
  fun groupsMultilineTextAndTabBarAndBindsEqLabels() {
    val sliders =
      listOf(
        SliderDetection(Rect(80, 200, 140, 500), VisualRole.SLIDER_VERTICAL, 110, 350, 50f, 0.9f),
        SliderDetection(Rect(200, 200, 260, 500), VisualRole.SLIDER_VERTICAL, 230, 260, 80f, 0.9f),
      )
    val ocr =
      listOf(
        OcrLine("60 Hz", Rect(75, 515, 145, 545)),
        OcrLine("+0 dB", Rect(75, 160, 145, 190)),
        OcrLine("1 kHz", Rect(195, 515, 265, 545)),
        OcrLine("+6 dB", Rect(195, 160, 265, 190)),
        // Multi-line text paragraph.
        OcrLine("First line of", Rect(40, 620, 320, 650)),
        OcrLine("description text", Rect(40, 658, 300, 688)),
        // Bottom tab label.
        OcrLine("Library", Rect(60, 930, 160, 960)),
      )
    val detections =
      listOf(
        RawDetection(Rect(70, 870, 150, 928), VisualRole.ICON_BUTTON, 0.9f),
      )

    val elements =
      VisualElementGrouper.buildElements(
        screenWidth = 500,
        screenHeight = 1000,
        rawDetections = detections,
        ocrLines = ocr,
        sliders = sliders,
        iconLabels = emptyMap(),
        bitmap = null,
        nativeNodes = emptyList(),
        hybridMode = false,
        previousElements = emptyList(),
        fallbackSliderLabel = { "Slider $it" },
        fallbackBackLabel = "Back",
        fallbackCloseLabel = "Close",
        fallbackControlLabel = "Unlabeled control",
      )

    val band1 = elements.firstOrNull { it.label == "60 Hz" }
    val band2 = elements.firstOrNull { it.label == "1 kHz" }
    val tab = elements.firstOrNull { it.role == VisualRole.TAB }
    val paragraph = elements.firstOrNull { it.role == VisualRole.TEXT }

    assertEquals("+0 dB", band1?.valueText)
    assertEquals("+6 dB", band2?.valueText)
    assertEquals("Library", tab?.label)
    assertEquals("First line of description text", paragraph?.label)
  }

  @Test
  fun hybridMode_keepsLabeledNativeNodesAndPreservesVisualSliders() {
    val nativeNodes =
      listOf(
        NativeNodeSnapshot(
          bounds = Rect(20, 20, 200, 90),
          label = "Play",
          className = "android.widget.Button",
          clickable = true,
          checkable = false,
          checked = false,
          selected = false,
          editable = false,
          scrollable = false,
        )
      )
    val visual =
      listOf(
        VisualElement(1, Rect(24, 24, 196, 86), VisualRole.BUTTON, "Unlabeled control"),
        VisualElement(2, Rect(100, 200, 160, 500), VisualRole.SLIDER_VERTICAL, "60 Hz", valuePercent = 50f),
        VisualElement(3, Rect(300, 20, 420, 90), VisualRole.ICON_BUTTON, "Equalizer"),
      )

    val merged = VisualElementGrouper.mergeHybrid(visual, nativeNodes, startId = 10)
    assertEquals(3, merged.size)
    assertTrue(merged.any { it.isNativeHybrid && it.label == "Play" })
    assertTrue(merged.any { it.role == VisualRole.SLIDER_VERTICAL && it.label == "60 Hz" })
    assertTrue(merged.any { it.label == "Equalizer" })
  }

  @Test
  fun assignStableIds_keepsFocusedSliderIdAcrossScans() {
    val prev =
      listOf(
        VisualElement(7, Rect(80, 200, 140, 500), VisualRole.SLIDER_VERTICAL, "60 Hz", valuePercent = 40f),
        VisualElement(8, Rect(200, 200, 260, 500), VisualRole.SLIDER_VERTICAL, "1 kHz", valuePercent = 70f),
      )
    val curr =
      listOf(
        VisualElement(1, Rect(82, 202, 142, 502), VisualRole.SLIDER_VERTICAL, "60 Hz", valuePercent = 48f),
        VisualElement(2, Rect(200, 200, 260, 500), VisualRole.SLIDER_VERTICAL, "1 kHz", valuePercent = 70f),
      )

    val matched = VisualElementGrouper.assignStableIds(curr, prev)
    assertEquals(7, matched[0].id)
    assertEquals(8, matched[1].id)
  }
}
