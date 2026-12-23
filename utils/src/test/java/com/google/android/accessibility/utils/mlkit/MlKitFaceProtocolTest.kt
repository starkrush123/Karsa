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

package com.google.android.accessibility.utils.mlkit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class MlKitFaceProtocolTest {
  @Test
  fun encodeDecodeRoundTrip() {
    val faces =
      listOf(
        DetectedFace(10, 20, 110, 140, trackingId = 7, headEulerAngleX = 1.5f, headEulerAngleY = -4.0f, headEulerAngleZ = 2.0f, leftEyeOpenProbability = 0.92f, rightEyeOpenProbability = 0.88f, smilingProbability = 0.65f),
        DetectedFace(200, 30, 300, 150),
      )
    val bytes = MlKitProtocol.encodeFaces(faces)
    val decoded = MlKitProtocol.decodeFaces(bytes)
    assertEquals(faces, decoded)
  }

  @Test
  fun encodeCapsAtMaxFaces() {
    val many = List(MlKitProtocol.MAX_FACES + 20) { i -> DetectedFace(i, 0, i + 10, 10) }
    val decoded = MlKitProtocol.decodeFaces(MlKitProtocol.encodeFaces(many))
    assertEquals(MlKitProtocol.MAX_FACES, decoded.size)
  }

  @Test(expected = IOException::class)
  fun decodeRejectsNegativeCount() {
    MlKitProtocol.decodeFaces(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
  }

  @Test
  fun decodeEmptyList() {
    val decoded = MlKitProtocol.decodeFaces(MlKitProtocol.encodeFaces(emptyList()))
    assertTrue(decoded.isEmpty())
  }
}
