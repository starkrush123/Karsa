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

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.acos
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal data class PointF2(val x: Float, val y: Float)

/** Upright normalized rectangle in [0..1] coordinates representing detected OCR text bounds. */
internal data class NormalizedBox(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
)

/**
 * On-device Clean Color document scanner: text-safe perspective warp, illumination/shadow
 * flattening via paper-aware background division, tone curve cleanup, and text sharpening.
 */
internal object DocumentScanProcessor {
  private const val MAX_OUTPUT_SIDE = 2400
  private const val DETECT_MAX_SIDE = 320
  private const val BG_MAX_SIDE = 256
  private const val MIN_QUAD_AREA_FRAC = 0.35f
  private const val MAX_QUAD_AREA_FRAC = 0.96f
  private const val MIN_ANGLE_DEG = 60.0
  private const val MAX_ANGLE_DEG = 120.0
  private const val BG_FLOOR = 48
  private const val PAPER_TARGET = 250

  /** Cleans a captured document JPEG in place while preserving EXIF metadata on success. */
  fun processScannedDocument(
    file: File,
    rollDegrees: Float,
    textGuardBox: NormalizedBox? = null,
  ): PhotoQualityReport {
    val exif = runCatching { ExifInterface(file.absolutePath) }.getOrNull()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
      return PhotoQualityReport(false, false, 999.0, 128.0)
    }

    val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_OUTPUT_SIDE)
    val decoded = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
      ?: return PhotoQualityReport(false, false, 999.0, 128.0)
    val upright = rotateAndCap(decoded, exifRotationDegrees(exif), MAX_OUTPUT_SIDE)
    val report = HybridImageProcessor.analyzeBitmapQuality(upright)

    var warped: Bitmap? = null
    var cleaned: Bitmap? = null
    var sharpened: Bitmap? = null
    try {
      val quad = detectPageQuad(upright, textGuardBox)
      warped =
        if (quad != null) {
          warpPerspective(upright, quad)
        } else {
          deskewFallback(upright, HybridImageProcessor.computeAutoLevelAngle(rollDegrees))
        }
      cleaned = cleanDocumentColors(warped)
      sharpened = applyTextSharpen(cleaned)
      val outBytes = ByteArrayOutputStream()
      sharpened.compress(Bitmap.CompressFormat.JPEG, 94, outBytes)
      FileOutputStream(file).use { it.write(outBytes.toByteArray()) }
      exif?.let { copyBasicExifResetOrientation(it, ExifInterface(file.absolutePath)) }
    } catch (_: Throwable) {
      // Leave the original camera JPEG intact if enhancement fails or memory is tight.
    } finally {
      if (sharpened != null && sharpened !== cleaned && sharpened !== warped && sharpened !== upright) {
        sharpened.recycle()
      }
      if (cleaned != null && cleaned !== warped && cleaned !== upright) cleaned.recycle()
      if (warped != null && warped !== upright) warped.recycle()
      upright.recycle()
    }
    return report
  }

  /** Orders four points clockwise starting from top-left: TL, TR, BR, BL. */
  fun orderQuadCorners(points: List<PointF2>): List<PointF2> {
    if (points.size != 4) return points
    val tl = points.minBy { it.x + it.y }
    val br = points.maxBy { it.x + it.y }
    val tr = points.minBy { it.y - it.x }
    val bl = points.maxBy { it.y - it.x }
    return listOf(tl, tr, br, bl)
  }

  /** Returns true when [p] lies on or inside a clockwise/counter-clockwise convex quadrilateral. */
  fun isPointInConvexQuad(p: PointF2, quad: List<PointF2>, tolerance: Float = 0.0f): Boolean {
    if (quad.size != 4) return false
    var positive = 0
    var negative = 0
    for (i in 0 until 4) {
      val a = quad[i]
      val b = quad[(i + 1) % 4]
      val cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
      if (cross > tolerance) positive++
      if (cross < -tolerance) negative++
    }
    return positive == 0 || negative == 0
  }

  /** Validates quad area, convexity, near-rectangular angles, and text-safe containment. */
  fun isQuadValid(
    quad: List<PointF2>,
    width: Int,
    height: Int,
    textGuardBox: NormalizedBox? = null,
  ): Boolean {
    if (quad.size != 4 || width <= 0 || height <= 0) return false
    val area = abs(polygonArea(quad))
    val areaFrac = area / (width.toFloat() * height.toFloat())
    if (areaFrac < MIN_QUAD_AREA_FRAC || areaFrac > MAX_QUAD_AREA_FRAC) return false

    // Require consistent winding (strictly convex) and reasonable corner angles.
    var sign = 0
    for (i in 0 until 4) {
      val prev = quad[(i + 3) % 4]
      val curr = quad[i]
      val next = quad[(i + 1) % 4]
      val v1x = prev.x - curr.x
      val v1y = prev.y - curr.y
      val v2x = next.x - curr.x
      val v2y = next.y - curr.y
      val len1 = hypot(v1x.toDouble(), v1y.toDouble())
      val len2 = hypot(v2x.toDouble(), v2y.toDouble())
      if (len1 < 8.0 || len2 < 8.0) return false
      val cross = v1x * v2y - v1y * v2x
      if (abs(cross) < 1e-3f) return false
      val s = if (cross > 0) 1 else -1
      if (sign == 0) sign = s else if (sign != s) return false
      val dot = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1.0, 1.0)
      val angleDeg = Math.toDegrees(acos(dot))
      if (angleDeg < MIN_ANGLE_DEG || angleDeg > MAX_ANGLE_DEG) return false
    }

    if (textGuardBox != null) {
      val pad = 0.02f
      val l = ((textGuardBox.left - pad).coerceIn(0f, 1f)) * width
      val t = ((textGuardBox.top - pad).coerceIn(0f, 1f)) * height
      val r = ((textGuardBox.right + pad).coerceIn(0f, 1f)) * width
      val b = ((textGuardBox.bottom + pad).coerceIn(0f, 1f)) * height
      val corners = listOf(PointF2(l, t), PointF2(r, t), PointF2(r, b), PointF2(l, b))
      if (corners.any { !isPointInConvexQuad(it, quad, tolerance = -1f) }) return false
    }
    return true
  }

  /** Clean Color document tone curve: crisp dark ink and pure white paper. */
  fun buildDocumentToneLut(): IntArray =
    IntArray(256) { v ->
      when {
        v >= 224 -> {
          val t = (v - 224) / 31.0
          (224 + t * (255 - 224) + (1.0 - t) * 29.0 * t.coerceAtLeast(0.0) + 18.0 * (1.0 - t)).toInt().coerceIn(224, 255)
        }
        v <= 115 -> {
          val t = v / 115.0
          (t * t * 110.0).toInt().coerceIn(0, 115)
        }
        else -> {
          val t = (v - 115) / (224.0 - 115.0)
          (110.0 + t * (242.0 - 110.0)).toInt().coerceIn(0, 255)
        }
      }
    }

  /** Pure pixel cleaner dividing out estimated background shading and neutralizing paper tint. */
  fun cleanDocumentPixels(srcPixels: IntArray, bgPixels: IntArray, toneLut: IntArray): IntArray {
    val out = IntArray(srcPixels.size)
    for (i in srcPixels.indices) {
      val s = srcPixels[i]
      val bg = bgPixels[i]
      val a = s and 0xFF000000.toInt()
      val sr = (s shr 16) and 0xFF
      val sg = (s shr 8) and 0xFF
      val sb = s and 0xFF
      val br = ((bg shr 16) and 0xFF).coerceAtLeast(BG_FLOOR)
      val bgG = ((bg shr 8) and 0xFF).coerceAtLeast(BG_FLOOR)
      val bb = (bg and 0xFF).coerceAtLeast(BG_FLOOR)

      var r = toneLut[((sr * PAPER_TARGET) / br).coerceIn(0, 255)]
      var g = toneLut[((sg * PAPER_TARGET) / bgG).coerceIn(0, 255)]
      var b = toneLut[((sb * PAPER_TARGET) / bb).coerceIn(0, 255)]

      val minC = minOf(r, g, b)
      val maxC = maxOf(r, g, b)
      if (minC > 215 && maxC - minC < 28) {
        val neutral = ((r + g + b) / 3).coerceIn(244, 255)
        r = neutral
        g = neutral
        b = neutral
      }
      out[i] = a or (r shl 16) or (g shl 8) or b
    }
    return out
  }

  private fun detectPageQuad(bitmap: Bitmap, textGuardBox: NormalizedBox?): List<PointF2>? {
    val scale = min(1f, DETECT_MAX_SIDE.toFloat() / max(bitmap.width, bitmap.height))
    val w = (bitmap.width * scale).toInt().coerceAtLeast(16)
    val h = (bitmap.height * scale).toInt().coerceAtLeast(16)
    val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
    val pixels = IntArray(w * h)
    small.getPixels(pixels, 0, w, 0, 0, w, h)
    if (small !== bitmap) small.recycle()

    val luma = IntArray(w * h)
    val sat = IntArray(w * h)
    for (i in pixels.indices) {
      val p = pixels[i]
      val r = (p shr 16) and 0xFF
      val g = (p shr 8) and 0xFF
      val b = p and 0xFF
      luma[i] = (r * 77 + g * 150 + b * 29) shr 8
      val maxC = maxOf(r, g, b)
      val minC = minOf(r, g, b)
      sat[i] = if (maxC > 0) ((maxC - minC) * 255) / maxC else 0
    }

    val threshold = max(125, computeOtsuThreshold(luma))
    val borderSum = estimateBorderLuma(luma, w, h)
    // Skip perspective warp if the table/border is almost as bright as the paper.
    if (borderSum > threshold - 12) return null

    val paper = BooleanArray(w * h) { i -> luma[i] >= threshold && sat[i] <= 65 }
    val largest = findLargestComponentPoints(paper, w, h) ?: return null
    if (largest.size < 16) return null
    val hull = convexHull(largest)
    val quadSmall = approximateQuadFromHull(hull) ?: return null
    val orderedSmall = orderQuadCorners(quadSmall)
    val invScaleX = bitmap.width.toFloat() / w.toFloat()
    val invScaleY = bitmap.height.toFloat() / h.toFloat()
    val fullQuad = orderedSmall.map { PointF2(it.x * invScaleX, it.y * invScaleY) }
    return if (isQuadValid(fullQuad, bitmap.width, bitmap.height, textGuardBox)) fullQuad else null
  }

  private fun warpPerspective(source: Bitmap, quad: List<PointF2>): Bitmap {
    val tl = quad[0]
    val tr = quad[1]
    val br = quad[2]
    val bl = quad[3]
    val topW = hypot((tr.x - tl.x).toDouble(), (tr.y - tl.y).toDouble())
    val bottomW = hypot((br.x - bl.x).toDouble(), (br.y - bl.y).toDouble())
    val leftH = hypot((bl.x - tl.x).toDouble(), (bl.y - tl.y).toDouble())
    val rightH = hypot((br.x - tr.x).toDouble(), (br.y - tr.y).toDouble())
    var dstW = max(topW, bottomW).toInt().coerceAtLeast(32)
    var dstH = max(leftH, rightH).toInt().coerceAtLeast(32)
    val capScale = min(1f, MAX_OUTPUT_SIDE.toFloat() / max(dstW, dstH))
    dstW = (dstW * capScale).toInt().coerceAtLeast(32)
    dstH = (dstH * capScale).toInt().coerceAtLeast(32)

    val srcPts = floatArrayOf(tl.x, tl.y, tr.x, tr.y, br.x, br.y, bl.x, bl.y)
    val dstPts = floatArrayOf(0f, 0f, dstW.toFloat(), 0f, dstW.toFloat(), dstH.toFloat(), 0f, dstH.toFloat())
    val matrix = Matrix()
    if (!matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)) return source
    val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(source, matrix, paint)
    return out
  }

  private fun deskewFallback(source: Bitmap, angleDeg: Float): Bitmap {
    if (abs(angleDeg) < 0.1f) return source
    val scale = HybridImageProcessor.inscribedScale(source.width, source.height, angleDeg)
    val matrix = Matrix().apply {
      postRotate(angleDeg)
      postScale(scale, scale)
    }
    val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    val cropW = source.width.coerceAtMost(rotated.width)
    val cropH = source.height.coerceAtMost(rotated.height)
    val x = ((rotated.width - cropW) / 2).coerceAtLeast(0)
    val y = ((rotated.height - cropH) / 2).coerceAtLeast(0)
    return Bitmap.createBitmap(rotated, x, y, cropW, cropH).also {
      if (it !== rotated) rotated.recycle()
    }
  }

  private fun cleanDocumentColors(source: Bitmap): Bitmap {
    val w = source.width
    val h = source.height
    val bgScale = min(1f, BG_MAX_SIDE.toFloat() / max(w, h))
    val bw = (w * bgScale).toInt().coerceAtLeast(8)
    val bh = (h * bgScale).toInt().coerceAtLeast(8)
    val small = Bitmap.createScaledBitmap(source, bw, bh, true)
    val smallPixels = IntArray(bw * bh)
    small.getPixels(smallPixels, 0, bw, 0, 0, bw, bh)
    if (small !== source) small.recycle()

    val r = IntArray(bw * bh) { (smallPixels[it] shr 16) and 0xFF }
    val g = IntArray(bw * bh) { (smallPixels[it] shr 8) and 0xFF }
    val b = IntArray(bw * bh) { smallPixels[it] and 0xFF }

    val closeRadius = max(5, max(bw, bh) / 42)
    val blurRadius = max(4, max(bw, bh) / 48)
    val rBg = estimateChannelBackground(r, bw, bh, closeRadius, blurRadius)
    val gBg = estimateChannelBackground(g, bw, bh, closeRadius, blurRadius)
    val bBg = estimateChannelBackground(b, bw, bh, closeRadius, blurRadius)

    val bgSmallPixels = IntArray(bw * bh) { i ->
      (0xFF shl 24) or (rBg[i] shl 16) or (gBg[i] shl 8) or bBg[i]
    }
    val bgSmallBitmap = Bitmap.createBitmap(bgSmallPixels, bw, bh, Bitmap.Config.ARGB_8888)
    val bgFullBitmap = Bitmap.createScaledBitmap(bgSmallBitmap, w, h, true)
    if (bgFullBitmap !== bgSmallBitmap) bgSmallBitmap.recycle()

    val toneLut = buildDocumentToneLut()
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val srcRow = IntArray(w)
    val bgRow = IntArray(w)
    // Process in rows to avoid allocating two full-resolution ARGB arrays at once.
    for (y in 0 until h) {
      source.getPixels(srcRow, 0, w, 0, y, w, 1)
      bgFullBitmap.getPixels(bgRow, 0, w, 0, y, w, 1)
      val cleanRow = cleanDocumentPixels(srcRow, bgRow, toneLut)
      out.setPixels(cleanRow, 0, w, 0, y, w, 1)
    }
    bgFullBitmap.recycle()
    return out
  }

  private fun estimateChannelBackground(
    channel: IntArray,
    w: Int,
    h: Int,
    closeRadius: Int,
    blurRadius: Int,
  ): IntArray {
    // Morphological closing (dilate then erode) erases thin dark text strokes.
    val dilated = morph1d(morph1d(channel, w, h, closeRadius, horizontal = true, isMax = true), w, h, closeRadius, horizontal = false, isMax = true)
    val closed = morph1d(morph1d(dilated, w, h, closeRadius, horizontal = true, isMax = false), w, h, closeRadius, horizontal = false, isMax = false)
    val pass1 = boxBlur1d(boxBlur1d(closed, w, h, blurRadius, horizontal = true), w, h, blurRadius, horizontal = false)
    return boxBlur1d(boxBlur1d(pass1, w, h, blurRadius, horizontal = true), w, h, blurRadius, horizontal = false)
  }

  private fun morph1d(src: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean, isMax: Boolean): IntArray {
    val dst = IntArray(src.size)
    if (horizontal) {
      for (y in 0 until h) {
        val row = y * w
        for (x in 0 until w) {
          var best = if (isMax) 0 else 255
          val start = max(0, x - radius)
          val end = min(w - 1, x + radius)
          for (k in start..end) {
            val v = src[row + k]
            best = if (isMax) max(best, v) else min(best, v)
          }
          dst[row + x] = best
        }
      }
    } else {
      for (x in 0 until w) {
        for (y in 0 until h) {
          var best = if (isMax) 0 else 255
          val start = max(0, y - radius)
          val end = min(h - 1, y + radius)
          for (k in start..end) {
            val v = src[k * w + x]
            best = if (isMax) max(best, v) else min(best, v)
          }
          dst[y * w + x] = best
        }
      }
    }
    return dst
  }

  private fun boxBlur1d(src: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean): IntArray {
    val dst = IntArray(src.size)
    if (horizontal) {
      for (y in 0 until h) {
        val row = y * w
        var sum = 0
        var count = 0
        val initEnd = min(w - 1, radius)
        for (x in 0..initEnd) {
          sum += src[row + x]
          count++
        }
        for (x in 0 until w) {
          dst[row + x] = sum / count
          val remove = x - radius
          if (remove >= 0) {
            sum -= src[row + remove]
            count--
          }
          val add = x + radius + 1
          if (add < w) {
            sum += src[row + add]
            count++
          }
        }
      }
    } else {
      for (x in 0 until w) {
        var sum = 0
        var count = 0
        val initEnd = min(h - 1, radius)
        for (y in 0..initEnd) {
          sum += src[y * w + x]
          count++
        }
        for (y in 0 until h) {
          dst[y * w + x] = sum / count
          val remove = y - radius
          if (remove >= 0) {
            sum -= src[remove * w + x]
            count--
          }
          val add = y + radius + 1
          if (add < h) {
            sum += src[add * w + x]
            count++
          }
        }
      }
    }
    return dst
  }

  private fun applyTextSharpen(source: Bitmap): Bitmap {
    val w = source.width
    val h = source.height
    if (w < 3 || h < 3) return source
    val out = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
    val amount = 0.45f
    val noiseThreshold = 6
    val prev = IntArray(w)
    val curr = IntArray(w)
    val next = IntArray(w)
    val outRow = IntArray(w)

    source.getPixels(prev, 0, w, 0, 0, w, 1)
    source.getPixels(curr, 0, w, 0, 1, w, 1)
    for (y in 1 until h - 1) {
      source.getPixels(next, 0, w, 0, y + 1, w, 1)
      outRow[0] = curr[0]
      outRow[w - 1] = curr[w - 1]
      for (x in 1 until w - 1) {
        val p = curr[x]
        val lumaC = ((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29
        val lumaAvg =
          (((prev[x] shr 16) and 0xFF) * 77 + ((prev[x] shr 8) and 0xFF) * 150 + (prev[x] and 0xFF) * 29 +
            ((next[x] shr 16) and 0xFF) * 77 + ((next[x] shr 8) and 0xFF) * 150 + (next[x] and 0xFF) * 29 +
            ((curr[x - 1] shr 16) and 0xFF) * 77 + ((curr[x - 1] shr 8) and 0xFF) * 150 + (curr[x - 1] and 0xFF) * 29 +
            ((curr[x + 1] shr 16) and 0xFF) * 77 + ((curr[x + 1] shr 8) and 0xFF) * 150 + (curr[x + 1] and 0xFF) * 29) / 4
        val diff = (lumaC - lumaAvg) shr 8
        if (abs(diff) <= noiseThreshold) {
          outRow[x] = p
        } else {
          val delta = (diff * amount).toInt()
          val r = (((p shr 16) and 0xFF) + delta).coerceIn(0, 255)
          val g = (((p shr 8) and 0xFF) + delta).coerceIn(0, 255)
          val b = ((p and 0xFF) + delta).coerceIn(0, 255)
          outRow[x] = (p and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
      }
      out.setPixels(outRow, 0, w, 0, y, w, 1)
      System.arraycopy(curr, 0, prev, 0, w)
      System.arraycopy(next, 0, curr, 0, w)
    }
    return out
  }

  private fun computeOtsuThreshold(luma: IntArray): Int {
    val hist = IntArray(256)
    for (v in luma) hist[v.coerceIn(0, 255)]++
    val total = luma.size.toDouble()
    var sumAll = 0.0
    for (i in 0..255) sumAll += i * hist[i]
    var sumBg = 0.0
    var weightBg = 0.0
    var maxVar = -1.0
    var best = 128
    for (t in 0..255) {
      weightBg += hist[t]
      if (weightBg == 0.0) continue
      val weightFg = total - weightBg
      if (weightFg == 0.0) break
      sumBg += t * hist[t]
      val meanBg = sumBg / weightBg
      val meanFg = (sumAll - sumBg) / weightFg
      val between = weightBg * weightFg * (meanBg - meanFg) * (meanBg - meanFg)
      if (between > maxVar) {
        maxVar = between
        best = t
      }
    }
    return best
  }

  private fun estimateBorderLuma(luma: IntArray, w: Int, h: Int): Int {
    var sum = 0L
    var count = 0L
    for (x in 0 until w) {
      sum += luma[x]
      sum += luma[(h - 1) * w + x]
      count += 2
    }
    for (y in 1 until h - 1) {
      sum += luma[y * w]
      sum += luma[y * w + w - 1]
      count += 2
    }
    return if (count > 0) (sum / count).toInt() else 0
  }

  private fun findLargestComponentPoints(mask: BooleanArray, w: Int, h: Int): List<PointF2>? {
    val visited = BooleanArray(mask.size)
    val queue = IntArray(mask.size)
    var bestPoints: List<PointF2>? = null
    var bestSize = 0
    for (start in mask.indices) {
      if (!mask[start] || visited[start]) continue
      var head = 0
      var tail = 0
      queue[tail++] = start
      visited[start] = true
      var count = 0
      val boundary = ArrayList<PointF2>()
      while (head < tail) {
        val idx = queue[head++]
        val x = idx % w
        val y = idx / w
        count++
        val isEdge =
          x == 0 || x == w - 1 || y == 0 || y == h - 1 ||
            !mask[idx - 1] || !mask[idx + 1] || !mask[idx - w] || !mask[idx + w]
        if (isEdge) boundary.add(PointF2(x.toFloat(), y.toFloat()))
        if (x > 0 && mask[idx - 1] && !visited[idx - 1]) {
          visited[idx - 1] = true; queue[tail++] = idx - 1
        }
        if (x < w - 1 && mask[idx + 1] && !visited[idx + 1]) {
          visited[idx + 1] = true; queue[tail++] = idx + 1
        }
        if (y > 0 && mask[idx - w] && !visited[idx - w]) {
          visited[idx - w] = true; queue[tail++] = idx - w
        }
        if (y < h - 1 && mask[idx + w] && !visited[idx + w]) {
          visited[idx + w] = true; queue[tail++] = idx + w
        }
      }
      if (count > bestSize) {
        bestSize = count
        bestPoints = boundary
      }
    }
    return if (bestSize >= (w * h) / 4) bestPoints else null
  }

  private fun convexHull(points: List<PointF2>): List<PointF2> {
    val sorted = points.sortedWith(compareBy<PointF2> { it.x }.thenBy { it.y })
    if (sorted.size <= 3) return sorted
    fun cross(o: PointF2, a: PointF2, b: PointF2): Float =
      (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
    val lower = ArrayList<PointF2>()
    for (p in sorted) {
      while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) {
        lower.removeAt(lower.lastIndex)
      }
      lower.add(p)
    }
    val upper = ArrayList<PointF2>()
    for (i in sorted.lastIndex downTo 0) {
      val p = sorted[i]
      while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) {
        upper.removeAt(upper.lastIndex)
      }
      upper.add(p)
    }
    lower.removeAt(lower.lastIndex)
    upper.removeAt(upper.lastIndex)
    return lower + upper
  }

  private fun approximateQuadFromHull(hull: List<PointF2>): List<PointF2>? {
    if (hull.size < 4) return null
    val tl = hull.minBy { it.x + it.y }
    val br = hull.maxBy { it.x + it.y }
    val tr = hull.minBy { it.y - it.x }
    val bl = hull.maxBy { it.y - it.x }
    val candidates = listOf(tl, tr, br, bl).distinct()
    return if (candidates.size == 4) candidates else null
  }

  private fun polygonArea(pts: List<PointF2>): Float {
    var sum = 0f
    for (i in pts.indices) {
      val a = pts[i]
      val b = pts[(i + 1) % pts.size]
      sum += a.x * b.y - b.x * a.y
    }
    return sum * 0.5f
  }

  private fun computeInSampleSize(width: Int, height: Int, maxSide: Int): Int {
    var sample = 1
    var longest = max(width, height)
    while (longest / sample > maxSide) sample *= 2
    return sample
  }

  private fun rotateAndCap(src: Bitmap, rotationDeg: Int, maxSide: Int): Bitmap {
    val scale = min(1f, maxSide.toFloat() / max(src.width, src.height))
    if (rotationDeg == 0 && scale >= 0.99f) return src
    val matrix = Matrix().apply {
      if (scale < 0.99f) postScale(scale, scale)
      if (rotationDeg != 0) postRotate(rotationDeg.toFloat())
    }
    return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true).also {
      if (it !== src) src.recycle()
    }
  }

  private fun exifRotationDegrees(exif: ExifInterface?): Int =
    when (exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
      ExifInterface.ORIENTATION_ROTATE_90 -> 90
      ExifInterface.ORIENTATION_ROTATE_180 -> 180
      ExifInterface.ORIENTATION_ROTATE_270 -> 270
      else -> 0
    }

  private fun copyBasicExifResetOrientation(src: ExifInterface, dst: ExifInterface) {
    val tags =
      arrayOf(
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_WHITE_BALANCE,
      )
    for (tag in tags) {
      src.getAttribute(tag)?.let { dst.setAttribute(tag, it) }
    }
    dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
    runCatching { dst.saveAttributes() }
  }
}
