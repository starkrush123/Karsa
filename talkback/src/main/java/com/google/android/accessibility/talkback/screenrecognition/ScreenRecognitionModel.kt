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

/** Downloadable ONNX models used by Screen Recognition. */
enum class ScreenRecognitionModelKind {
  UI_DETECTOR,
  ICON_CLASSIFIER,
}

data class ScreenRecognitionModel(
  val id: String,
  val kind: ScreenRecognitionModelKind,
  val fileName: String,
  val url: String,
  /** Exact size in bytes when known, or null when only [minSizeBytes] and [sha256] are verified. */
  val exactSizeBytes: Long?,
  val minSizeBytes: Long,
  val sha256: String,
  val maxSide: Int,
  val stride: Int = 32,
  val minSide: Int = 160,
  val numClasses: Int,
  val defaultConfidence: Float,
  /** Optional companion file downloaded beside the model (for example Dekho labels.json). */
  val companionFileName: String? = null,
  val companionUrl: String? = null,
) {
  val displaySizeBytes: Long
    get() = exactSizeBytes ?: minSizeBytes

  companion object {
    const val ID_AETHER_OMEGA = "aether-v6-omega-s"
    const val ID_AETHER_FAST = "aether-v6-fast"
    const val ID_DEKHO_SMALL = "dekho-ui-classify-small"

    val AETHER_OMEGA =
      ScreenRecognitionModel(
        id = ID_AETHER_OMEGA,
        kind = ScreenRecognitionModelKind.UI_DETECTOR,
        fileName = "aether-v6-omega-s.onnx",
        url = "https://huggingface.co/minpeter/aether/resolve/main/aether-v6-omega-s.onnx",
        exactSizeBytes = 40_233_514L,
        minSizeBytes = 40_233_514L,
        sha256 = "3e8f4c053cbd2120400ebf6464afe25fb92ba1a5bae743791ff0fd41eac39295",
        maxSide = 768,
        numClasses = 10,
        defaultConfidence = 0.45f,
      )

    val AETHER_FAST =
      ScreenRecognitionModel(
        id = ID_AETHER_FAST,
        kind = ScreenRecognitionModelKind.UI_DETECTOR,
        fileName = "aether-v6-fast.onnx",
        url = "https://huggingface.co/minpeter/aether/resolve/main/aether-v6-fast.onnx",
        exactSizeBytes = 21_196_566L,
        minSizeBytes = 21_196_566L,
        sha256 = "9e97006d19d5ca2a931c754ba24adda4b148e546c83dfff556fabbeed23479fb",
        maxSide = 640,
        numClasses = 1,
        defaultConfidence = 0.45f,
      )

    val DEKHO_SMALL =
      ScreenRecognitionModel(
        id = ID_DEKHO_SMALL,
        kind = ScreenRecognitionModelKind.ICON_CLASSIFIER,
        fileName = "dekho-ui-classify-small.onnx",
        url =
          "https://huggingface.co/shikhar-cs-eng/dekho-ui-classify-small/resolve/main/onnx/dekho-ui-classify-small.onnx",
        exactSizeBytes = null,
        minSizeBytes = 80_000_000L,
        sha256 = "3b7ce439c219379da4645af564836ab534ad93be1a719bc858b183d9b6bddb9a",
        maxSide = 96,
        stride = 1,
        minSide = 96,
        numClasses = 14_502,
        defaultConfidence = 0.35f,
        companionFileName = "dekho-labels.json",
        companionUrl =
          "https://huggingface.co/shikhar-cs-eng/dekho-ui-classify-small/resolve/main/labels.json",
      )

    val detectors: List<ScreenRecognitionModel> = listOf(AETHER_OMEGA, AETHER_FAST)
    val all: List<ScreenRecognitionModel> = listOf(AETHER_OMEGA, AETHER_FAST, DEKHO_SMALL)

    fun byId(id: String?): ScreenRecognitionModel? = all.firstOrNull { it.id == id }
  }
}
