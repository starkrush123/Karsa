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
import android.graphics.Rect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin visual analyzer for vertical faders (including Graphic EQ banks), horizontal
 * sliders, and rotary knobs rendered on custom canvases or OpenGL surfaces.
 */
object VisualSliderDetector {
  private const val MAX_ANALYSIS_SIDE = 540
  private const val MAX_SLIDERS = 40

  /** Detects vertical EQ faders, horizontal sliders, and rotary knobs on [bitmap]. */
  fun detect(bitmap: Bitmap): List<SliderDetection> {
    if (bitmap.width < 40 || bitmap.height < 40) return emptyList()
    val scale = min(1f, MAX_ANALYSIS_SIDE.toFloat() / max(bitmap.width, bitmap.height).toFloat())
    val w = max(1, (bitmap.width * scale).roundToInt())
    val h = max(1, (bitmap.height * scale).roundToInt())
    val work =
      if (scale < 0.99f) Bitmap.createScaledBitmap(bitmap, w, h, true) else bitmap
    try {
      val pixels = IntArray(w * h)
      work.getPixels(pixels, 0, w, 0, 0, w, h)
      val luma = FloatArray(w * h)
      val sat = FloatArray(w * h)
      extractLumaAndSaturation(pixels, luma, sat)

      val results = ArrayList<SliderDetection>()
      val invScale = 1f / scale

      val vertical = detectVerticalFaders(luma, sat, w, h, invScale)
      results.addAll(vertical)

      val horizontal = detectHorizontalSliders(luma, sat, w, h, invScale, vertical)
      results.addAll(horizontal)

      val rotary = detectRotaryKnobs(luma, sat, w, h, invScale, results)
      results.addAll(rotary)

      return deduplicate(results).take(MAX_SLIDERS)
    } finally {
      if (work !== bitmap) {
        work.recycle()
      }
    }
  }

  /** Fast re-measurement of a single known slider after a drag gesture. */
  fun measureSliderRegion(
    bitmap: Bitmap,
    trackRect: Rect,
    role: VisualRole,
  ): SliderDetection? {
    val clamped =
      Rect(
        trackRect.left.coerceIn(0, bitmap.width - 1),
        trackRect.top.coerceIn(0, bitmap.height - 1),
        trackRect.right.coerceIn(1, bitmap.width),
        trackRect.bottom.coerceIn(1, bitmap.height),
      )
    if (clamped.width() < 6 || clamped.height() < 6) return null

    // Expand slightly perpendicular to the drag axis so protruding thumbs are included.
    val padX = if (role == VisualRole.SLIDER_VERTICAL) max(10, clamped.width() / 2) else 6
    val padY = if (role == VisualRole.SLIDER_HORIZONTAL) max(10, clamped.height() / 2) else 6
    val cropRect =
      Rect(
        (clamped.left - padX).coerceIn(0, bitmap.width - 1),
        (clamped.top - padY).coerceIn(0, bitmap.height - 1),
        (clamped.right + padX).coerceIn(1, bitmap.width),
        (clamped.bottom + padY).coerceIn(1, bitmap.height),
      )
    val cw = cropRect.width()
    val ch = cropRect.height()
    if (cw < 6 || ch < 6) return null

    val pixels = IntArray(cw * ch)
    bitmap.getPixels(pixels, 0, cw, cropRect.left, cropRect.top, cw, ch)
    val luma = FloatArray(cw * ch)
    val sat = FloatArray(cw * ch)
    extractLumaAndSaturation(pixels, luma, sat)

    return when (role) {
      VisualRole.SLIDER_VERTICAL -> {
        val localTop = clamped.top - cropRect.top
        val localBottom = clamped.bottom - cropRect.top
        val localCenterX = (clamped.centerX() - cropRect.left).coerceIn(0, cw - 1)
        val thumbYLocal =
          locateVerticalThumbY(luma, sat, cw, ch, localCenterX, localTop, localBottom)
        val span = max(1, localBottom - localTop)
        val pct = ((localBottom - thumbYLocal).toFloat() / span.toFloat() * 100f).coerceIn(0f, 100f)
        SliderDetection(
          trackRect = clamped,
          role = role,
          thumbX = clamped.centerX(),
          thumbY = cropRect.top + thumbYLocal,
          valuePercent = pct,
          score = 0.9f,
        )
      }
      VisualRole.SLIDER_HORIZONTAL -> {
        val localLeft = clamped.left - cropRect.left
        val localRight = clamped.right - cropRect.left
        val localCenterY = (clamped.centerY() - cropRect.top).coerceIn(0, ch - 1)
        val thumbXLocal =
          locateHorizontalThumbX(luma, sat, cw, ch, localCenterY, localLeft, localRight)
        val span = max(1, localRight - localLeft)
        val pct = ((thumbXLocal - localLeft).toFloat() / span.toFloat() * 100f).coerceIn(0f, 100f)
        SliderDetection(
          trackRect = clamped,
          role = role,
          thumbX = cropRect.left + thumbXLocal,
          thumbY = clamped.centerY(),
          valuePercent = pct,
          score = 0.9f,
        )
      }
      VisualRole.SLIDER_ROTARY -> {
        val cx = cw / 2
        val cy = ch / 2
        val radius = min(cw, ch) * 0.4f
        val pct = estimateRotaryPercent(luma, sat, cw, ch, cx, cy, radius)
        SliderDetection(
          trackRect = clamped,
          role = role,
          thumbX = clamped.centerX(),
          thumbY = clamped.centerY(),
          valuePercent = pct,
          score = 0.85f,
        )
      }
      else -> null
    }
  }

  private fun extractLumaAndSaturation(pixels: IntArray, luma: FloatArray, sat: FloatArray) {
    for (i in pixels.indices) {
      val c = pixels[i]
      val r = ((c ushr 16) and 0xFF).toFloat()
      val g = ((c ushr 8) and 0xFF).toFloat()
      val b = (c and 0xFF).toFloat()
      luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
      val mx = max(r, max(g, b))
      val mn = min(r, min(g, b))
      sat[i] = if (mx <= 1f) 0f else (mx - mn) / mx
    }
  }

  /** Finds parallel vertical track rails/bars (such as Graphic EQ faders). */
  private fun detectVerticalFaders(
    luma: FloatArray,
    sat: FloatArray,
    w: Int,
    h: Int,
    invScale: Float,
  ): List<SliderDetection> {
    val minTrackLen = max(48, (h * 0.14f).roundToInt())
    val maxTrackLen = (h * 0.78f).roundToInt()
    val maxRailHalfWidth = max(4, (w * 0.025f).roundToInt())
    val bgStep = max(6, (w * 0.045f).roundToInt())

    // Find vertical column segments where pixel luminance or saturation differs cleanly from side neighbors.
    data class ColRun(val x: Int, val top: Int, val bottom: Int, val strength: Float)

    val runs = ArrayList<ColRun>()
    for (x in 2 until w - 2) {
      var inRun = false
      var startY = 0
      var strengthSum = 0f
      var gap = 0
      for (y in 0 until h) {
        val idx = y * w + x
        val leftX = (x - bgStep).coerceAtLeast(0)
        val rightX = (x + bgStep).coerceAtMost(w - 1)
        val leftIdx = y * w + leftX
        val rightIdx = y * w + rightX
        val leftL = luma[leftIdx]
        val rightL = luma[rightIdx]
        val leftS = sat[leftIdx]
        val rightS = sat[rightIdx]
        // Require both flanking background samples to agree so rails do not spawn ghost copies.
        val sidesAgree = abs(leftL - rightL) < 18f && abs(leftS - rightS) < 0.15f
        val sideBg = 0.5f * (leftL + rightL)
        val sideSat = 0.5f * (leftS + rightS)
        val contrast = abs(luma[idx] - sideBg) + 45f * abs(sat[idx] - sideSat)
        val active = sidesAgree && contrast >= 22f
        if (active) {
          if (!inRun) {
            inRun = true
            startY = y
            strengthSum = 0f
          }
          strengthSum += contrast
          gap = 0
        } else if (inRun) {
          gap++
          // Allow small gap when a circular thumb or notch interrupts the rail slightly.
          if (gap > 6) {
            val endY = y - gap
            val len = endY - startY
            if (len in minTrackLen..maxTrackLen) {
              runs.add(ColRun(x, startY, endY, strengthSum / max(1, len)))
            }
            inRun = false
            gap = 0
          }
        }
      }
      if (inRun) {
        val endY = h - 1 - gap
        val len = endY - startY
        if (len in minTrackLen..maxTrackLen) {
          runs.add(ColRun(x, startY, endY, strengthSum / max(1, len)))
        }
      }
    }

    if (runs.isEmpty()) return emptyList()

    // Merge adjacent columns belonging to the same rail into vertical track candidates.
    val sorted = runs.sortedBy { it.x }
    data class Track(val x1: Int, val x2: Int, val top: Int, val bottom: Int, val strength: Float)

    val tracks = ArrayList<Track>()
    var cur = Track(sorted[0].x, sorted[0].x, sorted[0].top, sorted[0].bottom, sorted[0].strength)
    for (i in 1 until sorted.size) {
      val r = sorted[i]
      val closeX = r.x - cur.x2 <= 3
      val overlapY = min(cur.bottom, r.bottom) - max(cur.top, r.top)
      val minLen = min(cur.bottom - cur.top, r.bottom - r.top)
      if (closeX && overlapY >= minLen * 0.65f && (r.x - cur.x1) <= maxRailHalfWidth * 2) {
        cur =
          Track(
            cur.x1,
            r.x,
            min(cur.top, r.top),
            max(cur.bottom, r.bottom),
            max(cur.strength, r.strength),
          )
      } else {
        tracks.add(cur)
        cur = Track(r.x, r.x, r.top, r.bottom, r.strength)
      }
    }
    tracks.add(cur)

    // Filter out full-height window borders and very wide blocks.
    val candidates =
      tracks.filter { t ->
        val tw = t.x2 - t.x1 + 1
        val th = t.bottom - t.top
        tw <= max(14, (w * 0.055f).roundToInt()) &&
          th >= tw * 3 &&
          t.x1 > (w * 0.02f).roundToInt() &&
          t.x2 < (w * 0.98f).roundToInt()
      }

    // Group tracks sharing similar vertical span into horizontal banks (Graphic EQ rows).
    val groupedBanks = ArrayList<MutableList<Track>>()
    for (t in candidates) {
      val bank =
        groupedBanks.firstOrNull { existing ->
          val ref = existing[0]
          abs(t.top - ref.top) <= max(16, (ref.bottom - ref.top) / 4) &&
            abs(t.bottom - ref.bottom) <= max(16, (ref.bottom - ref.top) / 4)
        }
      if (bank != null) bank.add(t) else groupedBanks.add(mutableListOf(t))
    }

    val detections = ArrayList<SliderDetection>()
    for (bank in groupedBanks) {
      // Accept single tall faders only if they show a clear protruding thumb; accept banks of >= 3 directly.
      val isEqBank = bank.size >= 3
      val avgSpacing =
        if (bank.size >= 2) {
          val ordered = bank.sortedBy { it.x1 }
          val gaps = (1 until ordered.size).map { ordered[it].x1 - ordered[it - 1].x2 }.filter { it > 0 }
          if (gaps.isEmpty()) 24 else gaps.sorted()[gaps.size / 2]
        } else {
          24
        }
      for (t in bank) {
        val cx = (t.x1 + t.x2) / 2
        val thumbInfo = findVerticalThumb(luma, sat, w, h, cx, t.top, t.bottom)
        if (!isEqBank && !thumbInfo.strong) continue
        val halfTouch = max(10, min(26, avgSpacing / 2)).coerceAtMost(max(12, (w * 0.08f).roundToInt()))
        val trackLeft = ((cx - halfTouch).coerceAtLeast(0) * invScale).roundToInt()
        val trackRight = ((cx + halfTouch).coerceAtMost(w - 1) * invScale).roundToInt()
        val trackTop = (t.top * invScale).roundToInt()
        val trackBottom = (t.bottom * invScale).roundToInt()
        val span = max(1, t.bottom - t.top)
        val pct = ((t.bottom - thumbInfo.y).toFloat() / span.toFloat() * 100f).coerceIn(0f, 100f)
        detections.add(
          SliderDetection(
            trackRect = Rect(trackLeft, trackTop, trackRight, trackBottom),
            role = VisualRole.SLIDER_VERTICAL,
            thumbX = (cx * invScale).roundToInt(),
            thumbY = (thumbInfo.y * invScale).roundToInt(),
            valuePercent = pct,
            score = if (isEqBank) 0.90f else 0.72f,
          )
        )
      }
    }
    return detections
  }

  /** Finds horizontal sliders with a thin rail/fill and contrasting thumb or fill boundary. */
  private fun detectHorizontalSliders(
    luma: FloatArray,
    sat: FloatArray,
    w: Int,
    h: Int,
    invScale: Float,
    existingVertical: List<SliderDetection>,
  ): List<SliderDetection> {
    val minLen = max(60, (w * 0.28f).roundToInt())
    val maxLen = (w * 0.94f).roundToInt()
    val bgStep = max(6, (h * 0.028f).roundToInt())

    data class RowRun(val y: Int, val left: Int, val right: Int, val strength: Float)

    val runs = ArrayList<RowRun>()
    for (y in 4 until h - 4) {
      var inRun = false
      var startX = 0
      var strengthSum = 0f
      var gap = 0
      val topY = (y - bgStep).coerceAtLeast(0)
      val botY = (y + bgStep).coerceAtMost(h - 1)
      for (x in 0 until w) {
        val idx = y * w + x
        val topIdx = topY * w + x
        val botIdx = botY * w + x
        val topL = luma[topIdx]
        val botL = luma[botIdx]
        val topS = sat[topIdx]
        val botS = sat[botIdx]
        val sidesAgree = abs(topL - botL) < 18f && abs(topS - botS) < 0.15f
        val bgL = 0.5f * (topL + botL)
        val bgS = 0.5f * (topS + botS)
        val contrast = abs(luma[idx] - bgL) + 45f * abs(sat[idx] - bgS)
        if (sidesAgree && contrast >= 24f) {
          if (!inRun) {
            inRun = true
            startX = x
            strengthSum = 0f
          }
          strengthSum += contrast
          gap = 0
        } else if (inRun) {
          gap++
          if (gap > 6) {
            val endX = x - gap
            val len = endX - startX
            if (len in minLen..maxLen) {
              runs.add(RowRun(y, startX, endX, strengthSum / max(1, len)))
            }
            inRun = false
            gap = 0
          }
        }
      }
      if (inRun) {
        val endX = w - 1 - gap
        val len = endX - startX
        if (len in minLen..maxLen) {
          runs.add(RowRun(y, startX, endX, strengthSum / max(1, len)))
        }
      }
    }

    if (runs.isEmpty()) return emptyList()

    val sorted = runs.sortedBy { it.y }
    data class HTrack(val y1: Int, val y2: Int, val left: Int, val right: Int)

    val tracks = ArrayList<HTrack>()
    var cur = HTrack(sorted[0].y, sorted[0].y, sorted[0].left, sorted[0].right)
    for (i in 1 until sorted.size) {
      val r = sorted[i]
      val closeY = r.y - cur.y2 <= 2
      val overlapX = min(cur.right, r.right) - max(cur.left, r.left)
      val minW = min(cur.right - cur.left, r.right - r.left)
      if (closeY && overlapX >= minW * 0.7f && (r.y - cur.y1) <= 12) {
        cur = HTrack(cur.y1, r.y, min(cur.left, r.left), max(cur.right, r.right))
      } else {
        tracks.add(cur)
        cur = HTrack(r.y, r.y, r.left, r.right)
      }
    }
    tracks.add(cur)

    val detections = ArrayList<SliderDetection>()
    for (t in tracks) {
      val tw = t.right - t.left
      val th = t.y2 - t.y1 + 1
      if (th > max(12, (h * 0.025f).roundToInt())) continue
      if (tw.toFloat() / max(1, th) < 6f) continue
      // Skip window edges and status/navigation dividers.
      val cy = (t.y1 + t.y2) / 2
      if (cy < (h * 0.06f).roundToInt() || cy > (h * 0.96f).roundToInt()) continue

      val thumbInfo = findHorizontalThumb(luma, sat, w, h, cy, t.left, t.right)
      if (!thumbInfo.strong) continue

      val halfTouch = max(12, (h * 0.028f).roundToInt())
      val screenRect =
        Rect(
          (t.left * invScale).roundToInt(),
          ((cy - halfTouch).coerceAtLeast(0) * invScale).roundToInt(),
          (t.right * invScale).roundToInt(),
          ((cy + halfTouch).coerceAtMost(h - 1) * invScale).roundToInt(),
        )
      if (existingVertical.any { rectsOverlapEnough(it.trackRect, screenRect) }) continue

      val span = max(1, t.right - t.left)
      val pct = ((thumbInfo.x - t.left).toFloat() / span.toFloat() * 100f).coerceIn(0f, 100f)
      detections.add(
        SliderDetection(
          trackRect = screenRect,
          role = VisualRole.SLIDER_HORIZONTAL,
          thumbX = (thumbInfo.x * invScale).roundToInt(),
          thumbY = (cy * invScale).roundToInt(),
          valuePercent = pct,
          score = 0.78f,
        )
      )
    }
    return detections
  }

  /** Lightweight circular dial detector for rotary audio knobs. */
  private fun detectRotaryKnobs(
    luma: FloatArray,
    sat: FloatArray,
    w: Int,
    h: Int,
    invScale: Float,
    existing: List<SliderDetection>,
  ): List<SliderDetection> {
    val radii = intArrayOf(max(14, (w * 0.055f).roundToInt()), max(22, (w * 0.085f).roundToInt()))
    val step = max(8, w / 24)
    val detections = ArrayList<SliderDetection>()
    val samples = 16
    val cosT = FloatArray(samples) { cos(2.0 * PI * it / samples).toFloat() }
    val sinT = FloatArray(samples) { sin(2.0 * PI * it / samples).toFloat() }

    for (r in radii) {
      var cy = r + 6
      while (cy < h - r - 6) {
        var cx = r + 6
        while (cx < w - r - 6) {
          var edgeHits = 0
          var innerLuma = 0f
          var outerLuma = 0f
          for (s in 0 until samples) {
            val ix = (cx + cosT[s] * (r * 0.72f)).roundToInt().coerceIn(0, w - 1)
            val iy = (cy + sinT[s] * (r * 0.72f)).roundToInt().coerceIn(0, h - 1)
            val ox = (cx + cosT[s] * (r * 1.18f)).roundToInt().coerceIn(0, w - 1)
            val oy = (cy + sinT[s] * (r * 1.18f)).roundToInt().coerceIn(0, h - 1)
            val il = luma[iy * w + ix]
            val ol = luma[oy * w + ox]
            innerLuma += il
            outerLuma += ol
            if (abs(il - ol) >= 24f) edgeHits++
          }
          val avgInner = innerLuma / samples
          val avgOuter = outerLuma / samples
          if (edgeHits >= 13 && abs(avgInner - avgOuter) >= 18f) {
            val pct = estimateRotaryPercent(luma, sat, w, h, cx, cy, r.toFloat())
            val screenRect =
              Rect(
                ((cx - r) * invScale).roundToInt(),
                ((cy - r) * invScale).roundToInt(),
                ((cx + r) * invScale).roundToInt(),
                ((cy + r) * invScale).roundToInt(),
              )
            if (existing.none { rectsOverlapEnough(it.trackRect, screenRect) } &&
              detections.none { rectsOverlapEnough(it.trackRect, screenRect) }
            ) {
              // Require an asymmetric radial notch/indicator so plain solid buttons aren't misread as knobs.
              if (hasRotaryIndicator(luma, sat, w, h, cx, cy, r.toFloat())) {
                detections.add(
                  SliderDetection(
                    trackRect = screenRect,
                    role = VisualRole.SLIDER_ROTARY,
                    thumbX = (cx * invScale).roundToInt(),
                    thumbY = (cy * invScale).roundToInt(),
                    valuePercent = pct,
                    score = 0.65f,
                  )
                )
              }
            }
          }
          cx += step
        }
        cy += step
      }
    }
    return detections
  }

  private data class ThumbResult(val pos: Int, val strong: Boolean) {
    val x: Int
      get() = pos
    val y: Int
      get() = pos
  }

  private fun locateVerticalThumbY(
    luma: FloatArray,
    sat: FloatArray,
    w: Int,
    h: Int,
    cx: Int,
    top: Int,
    bottom: Int,
  ): Int = findVerticalThumb(luma, sat, w, h, cx, top, bottom).y

  private fun locateHorizontalThumbX(
    luma: FloatArray,
    sat: FloatArray,
    w: Int,
    h: Int,
    cy: Int,
    left: Int,
    right: Int,
  ): Int = findHorizontalThumb(luma, sat, w, h, cy, left, right).x

  /** Finds a protruding handle or filled-to-unfilled split along a vertical track. */
  private fun findVerticalThumb(
    luma: FloatArray,
    sat: FloatArray,
    w: Int,
    h: Int,
    cx: Int,
    top: Int,
    bottom: Int,
  ): ThumbResult {
    val safeTop = top.coerceIn(0, h - 1)
    val safeBottom = bottom.coerceIn(safeTop + 1, h - 1)
    val span = safeBottom - safeTop
    val wing = max(5, min(14, span / 8))
    val bgX1 = (cx - wing - 4).coerceAtLeast(0)
    val bgX2 = (cx + wing + 4).coerceAtMost(w - 1)

    var bestThumbY = -1
    var bestThumbScore = 0f
    var bestSplitY = -1
    var bestSplitScore = 0f

    val rowEnergy = FloatArray(span + 1)
    val rowCenterLuma = FloatArray(span + 1)
    val rowCenterSat = FloatArray(span + 1)
    for (i in 0..span) {
      val y = safeTop + i
      val bgL = 0.5f * (luma[y * w + bgX1] + luma[y * w + bgX2])
      val bgS = 0.5f * (sat[y * w + bgX1] + sat[y * w + bgX2])
      var energy = 0f
      val xStart = (cx - wing).coerceAtLeast(0)
      val xEnd = (cx + wing).coerceAtMost(w - 1)
      for (x in xStart..xEnd) {
        if (abs(x - cx) <= 2) continue
        val idx = y * w + x
        energy += abs(luma[idx] - bgL) + 40f * abs(sat[idx] - bgS)
      }
      rowEnergy[i] = energy / max(1, (xEnd - xStart - 3))
      val cIdx = y * w + cx.coerceIn(0, w - 1)
      rowCenterLuma[i] = luma[cIdx]
      rowCenterSat[i] = sat[cIdx]
    }

    val medianEnergy = rowEnergy.copyOf().also { it.sort() }[rowEnergy.size / 2]
    for (i in 2 until rowEnergy.size - 2) {
      val smooth = (rowEnergy[i - 1] + rowEnergy[i] + rowEnergy[i + 1]) / 3f
      val prominence = smooth - medianEnergy
      if (prominence > bestThumbScore) {
        bestThumbScore = prominence
        bestThumbY = safeTop + i
      }
    }

    // Look for a step-change transition from unfilled (top) to filled (bottom) along the track.
    val win = max(3, min(10, span / 10))
    for (i in win until rowCenterLuma.size - win) {
      var aboveL = 0f
      var belowL = 0f
      var aboveS = 0f
      var belowS = 0f
      for (k in 1..win) {
        aboveL += rowCenterLuma[i - k]
        belowL += rowCenterLuma[i + k]
        aboveS += rowCenterSat[i - k]
        belowS += rowCenterSat[i + k]
      }
      val diff = (abs(belowL - aboveL) + 80f * abs(belowS - aboveS)) / win
      if (diff > bestSplitScore) {
        bestSplitScore = diff
        bestSplitY = safeTop + i
      }
    }

    return when {
      bestThumbScore >= 18f && bestThumbY >= 0 -> ThumbResult(bestThumbY, strong = true)
      bestSplitScore >= 26f && bestSplitY >= 0 -> ThumbResult(bestSplitY, strong = true)
      bestThumbY >= 0 -> ThumbResult(bestThumbY, strong = false)
      else -> ThumbResult((safeTop + safeBottom) / 2, strong = false)
    }
  }

  /** Finds a protruding handle or filled-to-unfilled split along a horizontal track. */
  private fun findHorizontalThumb(
    luma: FloatArray,
    sat: FloatArray,
    w: Int,
    h: Int,
    cy: Int,
    left: Int,
    right: Int,
  ): ThumbResult {
    val safeLeft = left.coerceIn(0, w - 1)
    val safeRight = right.coerceIn(safeLeft + 1, w - 1)
    val span = safeRight - safeLeft
    val wing = max(5, min(14, span / 12))
    val bgY1 = (cy - wing - 4).coerceAtLeast(0)
    val bgY2 = (cy + wing + 4).coerceAtMost(h - 1)

    val colEnergy = FloatArray(span + 1)
    val colCenterLuma = FloatArray(span + 1)
    val colCenterSat = FloatArray(span + 1)
    for (i in 0..span) {
      val x = safeLeft + i
      val bgL = 0.5f * (luma[bgY1 * w + x] + luma[bgY2 * w + x])
      val bgS = 0.5f * (sat[bgY1 * w + x] + sat[bgY2 * w + x])
      var energy = 0f
      val yStart = (cy - wing).coerceAtLeast(0)
      val yEnd = (cy + wing).coerceAtMost(h - 1)
      for (y in yStart..yEnd) {
        if (abs(y - cy) <= 2) continue
        val idx = y * w + x
        energy += abs(luma[idx] - bgL) + 40f * abs(sat[idx] - bgS)
      }
      colEnergy[i] = energy / max(1, (yEnd - yStart - 3))
      val cIdx = cy.coerceIn(0, h - 1) * w + x
      colCenterLuma[i] = luma[cIdx]
      colCenterSat[i] = sat[cIdx]
    }

    val medianEnergy = colEnergy.copyOf().also { it.sort() }[colEnergy.size / 2]
    var bestThumbX = -1
    var bestThumbScore = 0f
    for (i in 2 until colEnergy.size - 2) {
      val smooth = (colEnergy[i - 1] + colEnergy[i] + colEnergy[i + 1]) / 3f
      val prominence = smooth - medianEnergy
      if (prominence > bestThumbScore) {
        bestThumbScore = prominence
        bestThumbX = safeLeft + i
      }
    }

    var bestSplitX = -1
    var bestSplitScore = 0f
    val win = max(3, min(10, span / 12))
    for (i in win until colCenterLuma.size - win) {
      var leftL = 0f
      var rightL = 0f
      var leftS = 0f
      var rightS = 0f
      for (k in 1..win) {
        leftL += colCenterLuma[i - k]
        rightL += colCenterLuma[i + k]
        leftS += colCenterSat[i - k]
        rightS += colCenterSat[i + k]
      }
      val diff = (abs(leftL - rightL) + 80f * abs(leftS - rightS)) / win
      if (diff > bestSplitScore) {
        bestSplitScore = diff
        bestSplitX = safeLeft + i
      }
    }

    return when {
      bestThumbScore >= 18f && bestThumbX >= 0 -> ThumbResult(bestThumbX, strong = true)
      bestSplitScore >= 26f && bestSplitX >= 0 -> ThumbResult(bestSplitX, strong = true)
      bestThumbX >= 0 -> ThumbResult(bestThumbX, strong = false)
      else -> ThumbResult((safeLeft + safeRight) / 2, strong = false)
    }
  }

  private fun hasRotaryIndicator(
    luma: FloatArray,
    sat: FloatArray,
    w: Int,
    h: Int,
    cx: Int,
    cy: Int,
    radius: Float,
  ): Boolean {
    val samples = 18
    val vals = FloatArray(samples)
    for (i in 0 until samples) {
      // Sweep 270 degrees from 135 deg (bottom-left) clockwise to 405 deg (bottom-right).
      val deg = 135.0 + (270.0 * i / (samples - 1))
      val rad = Math.toRadians(deg)
      val x = (cx + cos(rad) * radius * 0.65).roundToInt().coerceIn(0, w - 1)
      val y = (cy + sin(rad) * radius * 0.65).roundToInt().coerceIn(0, h - 1)
      val idx = y * w + x
      vals[i] = luma[idx] + 60f * sat[idx]
    }
    val maxV = vals.maxOrNull() ?: 0f
    val minV = vals.minOrNull() ?: 0f
    return (maxV - minV) >= 42f
  }

  private fun estimateRotaryPercent(
    luma: FloatArray,
    sat: FloatArray,
    w: Int,
    h: Int,
    cx: Int,
    cy: Int,
    radius: Float,
  ): Float {
    val samples = 27
    val scores = FloatArray(samples)
    for (i in 0 until samples) {
      val deg = 135.0 + (270.0 * i / (samples - 1))
      val rad = Math.toRadians(deg)
      val x = (cx + cos(rad) * radius * 0.65).roundToInt().coerceIn(0, w - 1)
      val y = (cy + sin(rad) * radius * 0.65).roundToInt().coerceIn(0, h - 1)
      val idx = y * w + x
      scores[i] = luma[idx] + 60f * sat[idx]
    }
    val mean = scores.average().toFloat()
    var bestIdx = samples / 2
    var bestDev = 0f
    for (i in 0 until samples) {
      val dev = abs(scores[i] - mean)
      if (dev > bestDev) {
        bestDev = dev
        bestIdx = i
      }
    }
    return ((bestIdx.toFloat() / (samples - 1).toFloat()) * 100f).coerceIn(0f, 100f)
  }

  private fun rectsOverlapEnough(a: Rect, b: Rect): Boolean {
    val ix = min(a.right, b.right) - max(a.left, b.left)
    val iy = min(a.bottom, b.bottom) - max(a.top, b.top)
    if (ix <= 0 || iy <= 0) return false
    val inter = ix.toLong() * iy.toLong()
    val minArea = min(a.width().toLong() * a.height(), b.width().toLong() * b.height())
    return minArea > 0L && inter.toFloat() / minArea.toFloat() >= 0.45f
  }

  private fun deduplicate(list: List<SliderDetection>): List<SliderDetection> {
    val sorted = list.sortedByDescending { it.score }
    val kept = ArrayList<SliderDetection>(sorted.size)
    for (item in sorted) {
      if (kept.none { rectsOverlapEnough(it.trackRect, item.trackRect) }) {
        kept.add(item)
      }
    }
    return kept
  }
}
