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
import android.graphics.Matrix
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal data class PhotoQualityReport(
  val isBlurry: Boolean,
  val isTooDark: Boolean,
  val sharpnessScore: Double,
  val meanLuma: Double,
)

/**
 * Tier-3 on-device post-processing: horizon auto-leveling, blur/exposure analysis, and gentle
 * luminance-preserving shadow/contrast enhancement when OEM camera extensions are unavailable.
 */
internal object HybridImageProcessor {
  const val MIN_AUTO_LEVEL_DEG = 1.5f
  const val MAX_AUTO_LEVEL_DEG = 15f
  const val BLUR_LAPLACIAN_THRESHOLD = 42.0
  const val DARK_LUMA_THRESHOLD = 38.0

  /** Returns the roll correction angle in degrees, or 0f if level or tilted too far. */
  fun computeAutoLevelAngle(rollDegrees: Float): Float {
    val absRoll = abs(rollDegrees)
    if (absRoll < MIN_AUTO_LEVEL_DEG || absRoll > MAX_AUTO_LEVEL_DEG) return 0f
    return -rollDegrees
  }

  /** Computes the inscribed crop scale so rotating by [angleDeg] leaves no black corners. */
  fun inscribedScale(width: Int, height: Int, angleDeg: Float): Float {
    if (width <= 0 || height <= 0 || abs(angleDeg) < 0.01f) return 1f
    val rad = Math.toRadians(abs(angleDeg).toDouble())
    val s = sin(rad)
    val c = cos(rad)
    val w = width.toDouble()
    val h = height.toDouble()
    val neededW = w * c + h * s
    val neededH = w * s + h * c
    return maxOf(neededW / w, neededH / h).toFloat()
  }

  /** Pure luminance-based blur and exposure analyzer operating on grayscale samples (0..255). */
  fun analyzeLumaGrid(luma: IntArray, width: Int, height: Int): PhotoQualityReport {
    if (width < 3 || height < 3 || luma.size < width * height) {
      return PhotoQualityReport(false, false, 999.0, 128.0)
    }
    var sumLuma = 0.0
    for (i in 0 until width * height) sumLuma += luma[i]
    val meanLuma = sumLuma / (width * height)

    var sumLap = 0.0
    var sumLapSq = 0.0
    var count = 0
    for (y in 1 until height - 1) {
      val row = y * width
      for (x in 1 until width - 1) {
        val center = luma[row + x]
        val lap = luma[row - width + x] + luma[row + width + x] + luma[row + x - 1] + luma[row + x + 1] - 4 * center
        sumLap += lap
        sumLapSq += lap.toDouble() * lap.toDouble()
        count++
      }
    }
    val meanLap = if (count > 0) sumLap / count else 0.0
    val variance = if (count > 0) (sumLapSq / count) - meanLap * meanLap else 0.0
    return PhotoQualityReport(
      isBlurry = variance < BLUR_LAPLACIAN_THRESHOLD,
      isTooDark = meanLuma < DARK_LUMA_THRESHOLD,
      sharpnessScore = variance,
      meanLuma = meanLuma,
    )
  }

  /** Downsamples [bitmap] to assess sharpness and brightness without excessive allocations. */
  fun analyzeBitmapQuality(bitmap: Bitmap): PhotoQualityReport {
    val maxSide = 256
    val scale = minOf(1f, maxSide.toFloat() / maxOf(bitmap.width, bitmap.height))
    val w = (bitmap.width * scale).toInt().coerceAtLeast(3)
    val h = (bitmap.height * scale).toInt().coerceAtLeast(3)
    val small = if (w == bitmap.width && h == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
    val pixels = IntArray(w * h)
    small.getPixels(pixels, 0, w, 0, 0, w, h)
    if (small !== bitmap) small.recycle()
    val luma =
      IntArray(w * h) { i ->
        val p = pixels[i]
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        (r * 77 + g * 150 + b * 29) shr 8
      }
    return analyzeLumaGrid(luma, w, h)
  }

  /**
   * Builds a gentle shadow-lift LUT when mean scene luma is low-to-mid, keeping highlights safe.
   * Returns null if no enhancement is warranted.
   */
  fun buildShadowLiftLut(meanLuma: Double): IntArray? {
    if (meanLuma > 108.0 || meanLuma < 8.0) return null
    val strength = ((112.0 - meanLuma) / 112.0).coerceIn(0.08, 0.35)
    return IntArray(256) { v ->
      val x = v / 255.0
      // Smooth shadow lift that tapers to zero at white to prevent clipping.
      val boosted = x + strength * x * (1.0 - x) * (1.0 - x) * 2.2
      (boosted * 255.0).toInt().coerceIn(0, 255)
    }
  }

  /** Applies shadow lift and optional horizon leveling to a captured JPEG file, preserving EXIF. */
  fun postProcessFile(
    file: File,
    rollDegrees: Float,
    enableAutoLevel: Boolean,
    enableSmartEnhance: Boolean,
    hasOemExtension: Boolean,
  ): PhotoQualityReport {
    val exif = runCatching { ExifInterface(file.absolutePath) }.getOrNull()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, 2048)

    val analysisOpts = BitmapFactory.Options().apply { inSampleSize = sample }
    val previewBitmap = BitmapFactory.decodeFile(file.absolutePath, analysisOpts)
      ?: return PhotoQualityReport(false, false, 999.0, 128.0)
    val report = analyzeBitmapQuality(previewBitmap)
    // Preserve Ultra HDR gainmap files intact whenever Android reports one.
    val hasGainmap =
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && previewBitmap.hasGainmap()
    previewBitmap.recycle()

    val levelAngle = if (enableAutoLevel && !hasGainmap) computeAutoLevelAngle(rollDegrees) else 0f
    val lut =
      if (enableSmartEnhance && !hasOemExtension && !hasGainmap) buildShadowLiftLut(report.meanLuma)
      else null

    if (levelAngle == 0f && lut == null) return report

    val fullBitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return report
    var processed = fullBitmap
    try {
      if (levelAngle != 0f) {
        val orientationDeg = exifRotationDegrees(exif)
        val matrix = Matrix()
        if (orientationDeg != 0) matrix.postRotate(orientationDeg.toFloat())
        val scale = inscribedScale(fullBitmap.width, fullBitmap.height, levelAngle)
        matrix.postRotate(levelAngle)
        matrix.postScale(scale, scale)
        val rotated = Bitmap.createBitmap(fullBitmap, 0, 0, fullBitmap.width, fullBitmap.height, matrix, true)
        val cropW = fullBitmap.width.coerceAtMost(rotated.width)
        val cropH = fullBitmap.height.coerceAtMost(rotated.height)
        val x = ((rotated.width - cropW) / 2).coerceAtLeast(0)
        val y = ((rotated.height - cropH) / 2).coerceAtLeast(0)
        processed = Bitmap.createBitmap(rotated, x, y, cropW, cropH)
        if (processed !== rotated) rotated.recycle()
      }
      if (lut != null) {
        processed = applyLut(processed, lut)
      }
      val bytes = ByteArrayOutputStream()
      processed.compress(Bitmap.CompressFormat.JPEG, 94, bytes)
      FileOutputStream(file).use { it.write(bytes.toByteArray()) }
      exif?.let { copyBasicExif(it, ExifInterface(file.absolutePath), resetOrientation = levelAngle != 0f) }
    } catch (_: Throwable) {
      // Leave the original camera JPEG untouched if post-processing fails or runs low on memory.
    } finally {
      if (processed !== fullBitmap) processed.recycle()
      fullBitmap.recycle()
    }
    return report
  }

  private fun applyLut(source: Bitmap, lut: IntArray): Bitmap {
    val w = source.width
    val h = source.height
    val out = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
    val row = IntArray(w)
    for (y in 0 until h) {
      out.getPixels(row, 0, w, 0, y, w, 1)
      for (x in 0 until w) {
        val p = row[x]
        val a = p and 0xFF000000.toInt()
        val r = lut[(p shr 16) and 0xFF]
        val g = lut[(p shr 8) and 0xFF]
        val b = lut[p and 0xFF]
        row[x] = a or (r shl 16) or (g shl 8) or b
      }
      out.setPixels(row, 0, w, 0, y, w, 1)
    }
    return out
  }

  private fun computeInSampleSize(width: Int, height: Int, maxSide: Int): Int {
    var sample = 1
    var longest = maxOf(width, height)
    while (longest / sample > maxSide) sample *= 2
    return sample
  }

  private fun exifRotationDegrees(exif: ExifInterface?): Int =
    when (exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
      ExifInterface.ORIENTATION_ROTATE_90 -> 90
      ExifInterface.ORIENTATION_ROTATE_180 -> 180
      ExifInterface.ORIENTATION_ROTATE_270 -> 270
      else -> 0
    }

  private fun copyBasicExif(src: ExifInterface, dst: ExifInterface, resetOrientation: Boolean) {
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
    if (resetOrientation) {
      dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
    } else {
      src.getAttribute(ExifInterface.TAG_ORIENTATION)?.let { dst.setAttribute(ExifInterface.TAG_ORIENTATION, it) }
    }
    runCatching { dst.saveAttributes() }
  }
}
