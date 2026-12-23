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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentScanProcessorTest {
  @Test
  fun ordersQuadCornersClockwiseFromTopLeft() {
    val shuffled = listOf(PointF2(90f, 80f), PointF2(10f, 90f), PointF2(85f, 15f), PointF2(15f, 10f))
    val ordered = DocumentScanProcessor.orderQuadCorners(shuffled)
    assertEquals(PointF2(15f, 10f), ordered[0])
    assertEquals(PointF2(85f, 15f), ordered[1])
    assertEquals(PointF2(90f, 80f), ordered[2])
    assertEquals(PointF2(10f, 90f), ordered[3])
  }

  @Test
  fun rejectsQuadThatClipsOcrTextGuardBox() {
    val quad = listOf(PointF2(100f, 100f), PointF2(900f, 100f), PointF2(900f, 900f), PointF2(100f, 900f))
    assertTrue(DocumentScanProcessor.isQuadValid(quad, 1000, 1000, textGuardBox = NormalizedBox(0.2f, 0.2f, 0.8f, 0.8f)))
    assertFalse(DocumentScanProcessor.isQuadValid(quad, 1000, 1000, textGuardBox = NormalizedBox(0.02f, 0.2f, 0.8f, 0.8f)))
  }

  @Test
  fun rejectsTinyOrSkewedQuads() {
    val tiny = listOf(PointF2(400f, 400f), PointF2(600f, 400f), PointF2(600f, 600f), PointF2(400f, 600f))
    assertFalse(DocumentScanProcessor.isQuadValid(tiny, 1000, 1000))
    val skewed = listOf(PointF2(10f, 10f), PointF2(900f, 400f), PointF2(990f, 990f), PointF2(100f, 600f))
    assertFalse(DocumentScanProcessor.isQuadValid(skewed, 1000, 1000))
  }

  @Test
  fun cleanDocumentPixelsWhitenShadowedPaperAndKeepInkAndColor() {
    val lut = DocumentScanProcessor.buildDocumentToneLut()
    // Shaded gray paper (130) over estimated shaded background (135) -> bright white.
    val paperSrc = (0xFF shl 24) or (130 shl 16) or (128 shl 8) or 124
    val paperBg = (0xFF shl 24) or (135 shl 16) or (133 shl 8) or 130
    // Dark ink (25) on same shaded paper (135) -> stays dark.
    val inkSrc = (0xFF shl 24) or (25 shl 16) or (25 shl 8) or 25
    // Red stamp (125, 25, 25) on same shaded paper -> stays red.
    val stampSrc = (0xFF shl 24) or (125 shl 16) or (25 shl 8) or 25

    val cleaned = DocumentScanProcessor.cleanDocumentPixels(intArrayOf(paperSrc, inkSrc, stampSrc), intArrayOf(paperBg, paperBg, paperBg), lut)
    val pr = (cleaned[0] shr 16) and 0xFF
    val pg = (cleaned[0] shr 8) and 0xFF
    val pb = cleaned[0] and 0xFF
    assertTrue("Expected white paper, got ($pr,$pg,$pb)", pr >= 240 && pg >= 240 && pb >= 240)

    val ir = (cleaned[1] shr 16) and 0xFF
    assertTrue("Expected dark ink, got $ir", ir < 40)

    val sr = (cleaned[2] shr 16) and 0xFF
    val sg = (cleaned[2] shr 8) and 0xFF
    assertTrue("Expected vivid red stamp, got R=$sr G=$sg", sr > 200 && sg < 50)
  }
}
