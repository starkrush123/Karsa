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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import java.io.Closeable
import java.io.File
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONArray

/** Optional offline icon labeler wrapping Dekho UI Classify Small (96x96 RGB MobileNetV4 ONNX). */
class DekhoIconClassifier(
  private val session: OnnxModelSession,
  private val labels: List<String>,
  private val threshold: Float = ScreenRecognitionModel.DEKHO_SMALL.defaultConfidence,
) : Closeable {

  private val cache = LruCache<Long, String>(CACHE_SIZE)

  fun classifyCrop(bitmap: Bitmap, bounds: Rect): String? {
    if (labels.isEmpty()) return null
    val pad = 4
    val left = (bounds.left - pad).coerceIn(0, bitmap.width - 1)
    val top = (bounds.top - pad).coerceIn(0, bitmap.height - 1)
    val right = (bounds.right + pad).coerceIn(left + 1, bitmap.width)
    val bottom = (bounds.bottom + pad).coerceIn(top + 1, bitmap.height)
    val crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
    try {
      val hash = computeQuickHash(crop)
      cache.get(hash)?.let { cached ->
        return cached.ifEmpty { null }
      }
      val input = preprocess(crop)
      val outputs =
        session.runSingleInput(INPUT_NAME, input, longArrayOf(1L, 3L, INPUT_SIZE.toLong(), INPUT_SIZE.toLong()))
      val logits = outputs[OUTPUT_LOGITS]?.values ?: outputs.values.firstOrNull()?.values ?: return null
      val label = pickBestLabel(logits, labels, threshold)
      cache.put(hash, label.orEmpty())
      return label
    } finally {
      crop.recycle()
    }
  }

  private fun preprocess(crop: Bitmap): FloatArray {
    val corners =
      intArrayOf(
        crop.getPixel(0, 0),
        crop.getPixel(crop.width - 1, 0),
        crop.getPixel(0, crop.height - 1),
        crop.getPixel(crop.width - 1, crop.height - 1),
      )
    val fillR = median4(corners.map { (it ushr 16) and 0xFF })
    val fillG = median4(corners.map { (it ushr 8) and 0xFF })
    val fillB = median4(corners.map { it and 0xFF })

    val scale = INPUT_SIZE.toFloat() / max(crop.width, crop.height).toFloat()
    val w = max(1, (crop.width * scale).roundToInt()).coerceAtMost(INPUT_SIZE)
    val h = max(1, (crop.height * scale).roundToInt()).coerceAtMost(INPUT_SIZE)
    val ox = (INPUT_SIZE - w) / 2
    val oy = (INPUT_SIZE - h) / 2

    val square = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
    try {
      val canvas = Canvas(square)
      canvas.drawColor(Color.rgb(fillR, fillG, fillB))
      canvas.drawBitmap(crop, null, Rect(ox, oy, ox + w, oy + h), Paint(Paint.FILTER_BITMAP_FLAG))

      val planeSize = INPUT_SIZE * INPUT_SIZE
      val pixels = IntArray(planeSize)
      square.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)

      val tensor = FloatArray(3 * planeSize)
      for (i in 0 until planeSize) {
        val c = pixels[i]
        tensor[i] = (((c ushr 16) and 0xFF) / 255f - MEAN_R) / STD_R
        tensor[planeSize + i] = (((c ushr 8) and 0xFF) / 255f - MEAN_G) / STD_G
        tensor[planeSize * 2 + i] = ((c and 0xFF) / 255f - MEAN_B) / STD_B
      }
      return tensor
    } finally {
      square.recycle()
    }
  }

  /** Fast 8x8 grayscale average hash for caching identical repeated icons across scans. */
  private fun computeQuickHash(crop: Bitmap): Long {
    val thumb = Bitmap.createScaledBitmap(crop, 8, 8, true)
    return try {
      val pixels = IntArray(64)
      thumb.getPixels(pixels, 0, 8, 0, 0, 8, 8)
      val luma = IntArray(64)
      var sum = 0
      for (i in 0 until 64) {
        val c = pixels[i]
        val y = ((c ushr 16) and 0xFF) * 299 + ((c ushr 8) and 0xFF) * 587 + (c and 0xFF) * 114
        luma[i] = y
        sum += y
      }
      val mean = sum / 64
      var bits = 0L
      for (i in 0 until 64) {
        if (luma[i] >= mean) {
          bits = bits or (1L shl i)
        }
      }
      bits
    } finally {
      thumb.recycle()
    }
  }

  override fun close() {
    cache.evictAll()
    session.close()
  }

  companion object {
    const val INPUT_NAME = "pixels"
    const val OUTPUT_LOGITS = "logits"
    private const val INPUT_SIZE = 96
    private const val CACHE_SIZE = 64
    private const val MEAN_R = 0.485f
    private const val MEAN_G = 0.456f
    private const val MEAN_B = 0.406f
    private const val STD_R = 0.229f
    private const val STD_G = 0.224f
    private const val STD_B = 0.225f

    private val NOISE_PREFIXES = listOf("abstract ", "geometric ", "solid ", "blank ")

    fun loadLabels(file: File): List<String> {
      if (!file.isFile) return emptyList()
      return try {
        val json = JSONArray(file.readText())
        List(json.length()) { i -> json.optString(i, "") }
      } catch (_: Throwable) {
        emptyList()
      }
    }

    internal fun pickBestLabel(
      logits: FloatArray,
      labels: List<String>,
      threshold: Float,
    ): String? {
      val count = min(logits.size, labels.size)
      var bestIdx = -1
      var bestScore = threshold
      for (i in 0 until count) {
        val label = labels[i]
        if (label.length < 2) continue
        val lower = label.lowercase()
        if (NOISE_PREFIXES.any { lower.startsWith(it) }) continue
        val raw = logits[i]
        val score =
          when {
            raw >= 15f -> 1f
            raw <= -15f -> 0f
            else -> (1.0 / (1.0 + exp(-raw.toDouble()))).toFloat()
          }
        if (score > bestScore) {
          bestScore = score
          bestIdx = i
        }
      }
      if (bestIdx < 0) return null
      return labels[bestIdx].replaceFirstChar { it.uppercaseChar() }
    }

    private fun median4(values: List<Int>): Int {
      val sorted = values.sorted()
      return (sorted[1] + sorted[2]) / 2
    }
  }
}
