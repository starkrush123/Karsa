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
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Preprocessing and postprocessing matching the AetherUI v6 dynamic ONNX contract. */
object AetherPostProcessor {
  const val INPUT_NAME = "pixel_values"
  const val OUTPUT_LOGITS = "logits"
  const val OUTPUT_BOXES = "pred_boxes"
  private const val PAD_GRAY = 114
  private const val PAD_FLOAT = PAD_GRAY / 255f
  private const val MAX_DETECTIONS = 120
  private const val NMS_IOU_THRESHOLD = 0.45f

  data class CanvasGeometry(
    val srcWidth: Int,
    val srcHeight: Int,
    val canvasWidth: Int,
    val canvasHeight: Int,
    val scaledWidth: Int,
    val scaledHeight: Int,
    val padX: Int,
    val padY: Int,
    val scale: Float,
  )

  data class PreparedInput(
    val tensor: FloatArray,
    val shape: LongArray,
    val geometry: CanvasGeometry,
  )

  private val OMEGA_ROLE_MAP =
    arrayOf(
      VisualRole.BUTTON, // 0: button
      VisualRole.ICON_BUTTON, // 1: icon_button
      VisualRole.NAV_BACK_CLOSE, // 2: nav_back_close
      VisualRole.SEARCH_FIELD, // 3: search_field
      VisualRole.SWITCH, // 4: switch
      VisualRole.TAB, // 5: tab
      VisualRole.LIST_ROW, // 6: list_row
      VisualRole.KEYBOARD_KEY, // 7: keyboard_key
      VisualRole.MEDIA_CONTROL, // 8: media_map_control
      VisualRole.CHIP_LINK, // 9: chip_or_link
    )

  /** Fits the long side to [maxSide] and rounds the short side up to a multiple of [stride]. */
  fun computeDynamicCanvas(
    srcWidth: Int,
    srcHeight: Int,
    maxSide: Int,
    stride: Int = 32,
    minSide: Int = 160,
  ): CanvasGeometry {
    val safeW = max(1, srcWidth)
    val safeH = max(1, srcHeight)
    val longSide = max(safeW, safeH).toFloat()
    val scale = maxSide.toFloat() / longSide
    val scaledW = max(1, (safeW * scale).roundToInt())
    val scaledH = max(1, (safeH * scale).roundToInt())

    val canvasW = roundUpToStride(scaledW, stride).coerceIn(minSide, maxSide)
    val canvasH = roundUpToStride(scaledH, stride).coerceIn(minSide, maxSide)
    val fitScale = min(canvasW.toFloat() / safeW, canvasH.toFloat() / safeH)
    val finalW = max(1, (safeW * fitScale).roundToInt()).coerceAtMost(canvasW)
    val finalH = max(1, (safeH * fitScale).roundToInt()).coerceAtMost(canvasH)
    val padX = (canvasW - finalW) / 2
    val padY = (canvasH - finalH) / 2
    return CanvasGeometry(
      srcWidth = safeW,
      srcHeight = safeH,
      canvasWidth = canvasW,
      canvasHeight = canvasH,
      scaledWidth = finalW,
      scaledHeight = finalH,
      padX = padX,
      padY = padY,
      scale = fitScale,
    )
  }

  /** Smooth gamma ramp boosting dark-mode UI contrast as specified by AetherUI v6. */
  fun darkModeGamma(meanLuma: Float): Float =
    when {
      meanLuma <= 70f -> 0.60f
      meanLuma >= 100f -> 1.00f
      else -> 0.60f + (meanLuma - 70f) / 30f * 0.40f
    }

  fun prepareInput(bitmap: Bitmap, model: ScreenRecognitionModel): PreparedInput {
    val geom = computeDynamicCanvas(bitmap.width, bitmap.height, model.maxSide, model.stride, model.minSide)
    val canvasBitmap = Bitmap.createBitmap(geom.canvasWidth, geom.canvasHeight, Bitmap.Config.ARGB_8888)
    try {
      val canvas = Canvas(canvasBitmap)
      canvas.drawColor(Color.rgb(PAD_GRAY, PAD_GRAY, PAD_GRAY))
      val dst =
        Rect(geom.padX, geom.padY, geom.padX + geom.scaledWidth, geom.padY + geom.scaledHeight)
      val paint = Paint(Paint.FILTER_BITMAP_FLAG)
      canvas.drawBitmap(bitmap, null, dst, paint)

      val cw = geom.canvasWidth
      val ch = geom.canvasHeight
      val planeSize = cw * ch
      val pixels = IntArray(planeSize)
      canvasBitmap.getPixels(pixels, 0, cw, 0, 0, cw, ch)

      // Estimate mean luma from the unpadded image region using a sparse stride.
      var lumaSum = 0.0
      var lumaCount = 0
      val step = max(1, min(geom.scaledWidth, geom.scaledHeight) / 40)
      var y = geom.padY
      while (y < geom.padY + geom.scaledHeight) {
        val rowOffset = y * cw
        var x = geom.padX
        while (x < geom.padX + geom.scaledWidth) {
          val c = pixels[rowOffset + x]
          val r = (c ushr 16) and 0xFF
          val g = (c ushr 8) and 0xFF
          val b = c and 0xFF
          lumaSum += 0.299 * r + 0.587 * g + 0.114 * b
          lumaCount++
          x += step
        }
        y += step
      }
      val meanLuma = if (lumaCount > 0) (lumaSum / lumaCount).toFloat() else 128f
      val gamma = darkModeGamma(meanLuma)
      val lut = FloatArray(256) { i ->
        val norm = i / 255f
        if (gamma == 1.0f) norm else norm.pow(gamma)
      }

      val tensor = FloatArray(3 * planeSize)
      val gOffset = planeSize
      val bOffset = planeSize * 2
      for (i in 0 until planeSize) {
        val c = pixels[i]
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        if (r == PAD_GRAY && g == PAD_GRAY && b == PAD_GRAY) {
          tensor[i] = PAD_FLOAT
          tensor[gOffset + i] = PAD_FLOAT
          tensor[bOffset + i] = PAD_FLOAT
        } else {
          tensor[i] = lut[r]
          tensor[gOffset + i] = lut[g]
          tensor[bOffset + i] = lut[b]
        }
      }

      return PreparedInput(tensor, longArrayOf(1L, 3L, ch.toLong(), cw.toLong()), geom)
    } finally {
      canvasBitmap.recycle()
    }
  }

  /** Decodes AetherUI logits + normalized cxcywh boxes into screen-space detections after NMS. */
  fun decodeOutputs(
    logits: FloatArray,
    logitsShape: LongArray,
    boxes: FloatArray,
    boxesShape: LongArray,
    geometry: CanvasGeometry,
    confidenceThreshold: Float,
    numClasses: Int,
  ): List<RawDetection> {
    if (logitsShape.size < 3 || boxesShape.size < 3) return emptyList()
    val queries = logitsShape[1].toInt()
    val classes = logitsShape[2].toInt().coerceAtLeast(1)
    if (boxes.size < queries * 4 || logits.size < queries * classes) return emptyList()

    val candidates = ArrayList<RawDetection>(min(queries, 64))
    val cw = geometry.canvasWidth.toFloat()
    val ch = geometry.canvasHeight.toFloat()
    val invScale = 1f / geometry.scale

    for (q in 0 until queries) {
      val logitBase = q * classes
      var bestClass = 0
      var bestLogit = logits[logitBase]
      for (c in 1 until classes) {
        val v = logits[logitBase + c]
        if (v > bestLogit) {
          bestLogit = v
          bestClass = c
        }
      }
      val score = sigmoid(bestLogit)
      if (score < confidenceThreshold) continue

      val boxBase = q * 4
      val cx = boxes[boxBase] * cw
      val cy = boxes[boxBase + 1] * ch
      val bw = boxes[boxBase + 2] * cw
      val bh = boxes[boxBase + 3] * ch

      val x1 = ((cx - bw * 0.5f - geometry.padX) * invScale).roundToInt().coerceIn(0, geometry.srcWidth)
      val y1 = ((cy - bh * 0.5f - geometry.padY) * invScale).roundToInt().coerceIn(0, geometry.srcHeight)
      val x2 = ((cx + bw * 0.5f - geometry.padX) * invScale).roundToInt().coerceIn(0, geometry.srcWidth)
      val y2 = ((cy + bh * 0.5f - geometry.padY) * invScale).roundToInt().coerceIn(0, geometry.srcHeight)
      if (x2 - x1 < 6 || y2 - y1 < 6) continue

      val role =
        if (numClasses >= 10 && bestClass in OMEGA_ROLE_MAP.indices) OMEGA_ROLE_MAP[bestClass]
        else VisualRole.BUTTON
      candidates.add(RawDetection(Rect(x1, y1, x2, y2), role, score))
    }

    return nms(candidates, NMS_IOU_THRESHOLD, MAX_DETECTIONS)
  }

  fun nms(candidates: List<RawDetection>, iouThreshold: Float, maxKeep: Int): List<RawDetection> {
    if (candidates.isEmpty()) return emptyList()
    val sorted = candidates.sortedByDescending { it.score }
    val kept = ArrayList<RawDetection>(min(sorted.size, maxKeep))
    for (candidate in sorted) {
      var suppressed = false
      for (existing in kept) {
        if (iou(candidate.rect, existing.rect) > iouThreshold) {
          suppressed = true
          break
        }
      }
      if (!suppressed) {
        kept.add(candidate)
        if (kept.size >= maxKeep) break
      }
    }
    return kept
  }

  fun iou(a: Rect, b: Rect): Float {
    val left = max(a.left, b.left)
    val top = max(a.top, b.top)
    val right = min(a.right, b.right)
    val bottom = min(a.bottom, b.bottom)
    if (right <= left || bottom <= top) return 0f
    val inter = (right - left).toLong() * (bottom - top).toLong()
    val areaA = a.width().toLong() * a.height().toLong()
    val areaB = b.width().toLong() * b.height().toLong()
    val union = areaA + areaB - inter
    return if (union <= 0L) 0f else inter.toFloat() / union.toFloat()
  }

  private fun roundUpToStride(value: Int, stride: Int): Int =
    if (stride <= 1) value else ceil(value.toFloat() / stride).toInt() * stride

  private fun sigmoid(x: Float): Float =
    when {
      x >= 15f -> 1f
      x <= -15f -> 0f
      else -> (1.0 / (1.0 + exp(-x.toDouble()))).toFloat()
    }
}
