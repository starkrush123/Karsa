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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fuses ONNX detections, OCR lines, CV sliders, optional icon labels, and (in Hybrid mode)
 * labeled native nodes using Apple CHI 2021 grouping heuristics and stable virtual ID matching.
 */
object VisualElementGrouper {
  private val VALUE_REGEX = Regex("""^[+-]?\d+(?:[.,]\d+)?\s*(?:%|dB|db|Hz|kHz|ms|s)?$""")
  private val FREQ_OR_LABEL_REGEX = Regex("""^(?:\d+(?:\.\d+)?\s*[kKmM]?[hH][zZ]|sub|bass|mid|treble|gain|preamp|vol|pan)$""", RegexOption.IGNORE_CASE)

  fun buildElements(
    screenWidth: Int,
    screenHeight: Int,
    rawDetections: List<RawDetection>,
    ocrLines: List<OcrLine>,
    sliders: List<SliderDetection>,
    iconLabels: Map<Rect, String>,
    bitmap: Bitmap?,
    nativeNodes: List<NativeNodeSnapshot>,
    hybridMode: Boolean,
    previousElements: List<VisualElement>,
    fallbackSliderLabel: (Int) -> String,
    fallbackBackLabel: String,
    fallbackCloseLabel: String,
    fallbackControlLabel: String,
  ): List<VisualElement> {
    val consumedOcr = BooleanArray(ocrLines.size)
    val elements = ArrayList<VisualElement>()
    var nextTempId = 1

    // 1. Sliders / Graphic EQ faders / rotary knobs take precedence over generic control boxes.
    val orderedSliders = sortSliders(sliders)
    for ((index, slider) in orderedSliders.withIndex()) {
      val (label, valueText) =
        bindSliderText(slider, ocrLines, consumedOcr, fallbackSliderLabel(index + 1))
      elements.add(
        VisualElement(
          id = nextTempId++,
          bounds = Rect(slider.trackRect),
          role = slider.role,
          label = label,
          valueText = valueText,
          valuePercent = slider.valuePercent,
          thumbX = slider.thumbX,
          thumbY = slider.thumbY,
          clickable = false,
          score = slider.score,
        )
      )
    }

    // 2. Group bottom tab bar candidates (Apple heuristic: bottom 20%, icon + text with X-overlap).
    val tabBarTop = (screenHeight * 0.80f).roundToInt()
    val usedDetections = BooleanArray(rawDetections.size)
    val tabCandidates = ArrayList<Pair<Int, RawDetection>>()
    for ((idx, det) in rawDetections.withIndex()) {
      if (sliders.any { overlapsMajor(it.trackRect, det.rect) }) {
        usedDetections[idx] = true
        continue
      }
      if (det.rect.top >= tabBarTop && (det.role == VisualRole.TAB || det.role == VisualRole.ICON_BUTTON)) {
        tabCandidates.add(idx to det)
      }
    }
    val tabItems = ArrayList<VisualElement>()
    for ((idx, det) in tabCandidates) {
      val mergedRect = Rect(det.rect)
      val texts = ArrayList<String>()
      for ((oi, ocr) in ocrLines.withIndex()) {
        if (consumedOcr[oi]) continue
        if (ocr.rect.top >= tabBarTop &&
          hasXOverlap(det.rect, ocr.rect) &&
          ocr.rect.top >= det.rect.top - 10 &&
          ocr.rect.top - det.rect.bottom <= (screenHeight * 0.05f).roundToInt()
        ) {
          texts.add(ocr.text)
          mergedRect.union(ocr.rect)
          consumedOcr[oi] = true
        }
      }
      if (det.role == VisualRole.TAB || texts.isNotEmpty()) {
        usedDetections[idx] = true
        val label =
          texts.joinToString(", ").ifEmpty { iconLabels[det.rect].orEmpty().ifEmpty { fallbackControlLabel } }
        tabItems.add(
          VisualElement(
            id = nextTempId++,
            bounds = mergedRect,
            role = VisualRole.TAB,
            label = label,
            selected = false,
            score = det.score,
          )
        )
      }
    }
    elements.addAll(inferTabSelection(tabItems, bitmap))

    // 3. Remaining ONNX detections fused with overlapping OCR and optional icon labels.
    for ((idx, det) in rawDetections.withIndex()) {
      if (usedDetections[idx]) continue
      if (det.role == VisualRole.LIST_ROW && rawDetections.count { it !== det && det.rect.contains(it.rect.centerX(), it.rect.centerY()) } >= 2) {
        continue
      }
      val texts = ArrayList<String>()
      for ((oi, ocr) in ocrLines.withIndex()) {
        if (consumedOcr[oi]) continue
        if (rectOverlapRatio(ocr.rect, det.rect) >= 0.45f) {
          texts.add(ocr.text)
          consumedOcr[oi] = true
        }
      }
      val ocrLabel = texts.joinToString(" ").trim()
      val iconLabel = iconLabels[det.rect]?.trim().orEmpty()
      val label =
        when {
          ocrLabel.isNotEmpty() -> ocrLabel
          iconLabel.isNotEmpty() -> iconLabel
          det.role == VisualRole.NAV_BACK_CLOSE ->
            if (det.rect.centerX() < screenWidth / 2) fallbackBackLabel else fallbackCloseLabel
          else -> fallbackControlLabel
        }
      val checked =
        if (det.role.isCheckable && bitmap != null) inferCheckedState(bitmap, det.rect, det.role)
        else false
      elements.add(
        VisualElement(
          id = nextTempId++,
          bounds = Rect(det.rect),
          role = det.role,
          label = label,
          checked = checked,
          score = det.score,
        )
      )
    }

    // 4. Multi-line text grouping (Apple CHI 2021 heuristic) for remaining unconsumed OCR blocks.
    val remainingOcr = ocrLines.indices.filter { !consumedOcr[it] }.map { ocrLines[it] }
    elements.addAll(groupMultilineText(remainingOcr, nextTempId).also { nextTempId += it.size })

    // 5. Hybrid mode: keep meaningful native nodes and filter duplicate visual items behind them.
    val merged =
      if (hybridMode && nativeNodes.isNotEmpty()) {
        mergeHybrid(elements, nativeNodes, nextTempId)
      } else {
        elements
      }

    // 6. Sort into natural top-to-bottom row-band, left-to-right reading order.
    val ordered = sortReadingOrder(merged, screenHeight)

    // 7. Match previous scan IDs so focus stays pinned on the same item/slider across refreshes.
    return assignStableIds(ordered, previousElements)
  }

  /** Apple CHI 2021 multi-line text merging: X-overlap and gap < min(h1, h2). */
  internal fun groupMultilineText(lines: List<OcrLine>, startId: Int): List<VisualElement> {
    if (lines.isEmpty()) return emptyList()
    val sorted = lines.sortedWith(compareBy({ it.rect.top }, { it.rect.left }))
    val used = BooleanArray(sorted.size)
    val groups = ArrayList<VisualElement>()
    var id = startId

    for (i in sorted.indices) {
      if (used[i]) continue
      used[i] = true
      val groupRect = Rect(sorted[i].rect)
      val texts = mutableListOf(sorted[i].text.trim())
      var lastRect = sorted[i].rect

      var expanded = true
      while (expanded) {
        expanded = false
        for (j in i + 1 until sorted.size) {
          if (used[j]) continue
          val cand = sorted[j]
          val yGap = cand.rect.top - lastRect.bottom
          val maxGap = min(lastRect.height(), cand.rect.height())
          if (yGap >= -4 && yGap <= maxGap && hasXOverlap(groupRect, cand.rect)) {
            used[j] = true
            texts.add(cand.text.trim())
            groupRect.union(cand.rect)
            lastRect = cand.rect
            expanded = true
          }
        }
      }
      groups.add(
        VisualElement(
          id = id++,
          bounds = groupRect,
          role = VisualRole.TEXT,
          label = texts.filter { it.isNotEmpty() }.joinToString(" "),
          clickable = false,
          score = 1f,
        )
      )
    }
    return groups
  }

  /** Binds nearby OCR frequency/name labels and numeric/dB readouts to a slider. */
  private fun bindSliderText(
    slider: SliderDetection,
    ocrLines: List<OcrLine>,
    consumedOcr: BooleanArray,
    fallbackLabel: String,
  ): Pair<String, String?> {
    val track = slider.trackRect
    var label: String? = null
    var valueText: String? = null
    var bestLabelDist = Int.MAX_VALUE
    var bestValueDist = Int.MAX_VALUE

    for ((i, ocr) in ocrLines.withIndex()) {
      if (consumedOcr[i]) continue
      val text = ocr.text.trim()
      if (text.isEmpty()) continue
      val r = ocr.rect
      val dx = abs(r.centerX() - track.centerX())
      val isAboveOrBelow =
        dx <= max(track.width(), r.width() / 2 + 24) &&
          ((r.bottom <= track.top + 12 && track.top - r.bottom <= 110) ||
            (r.top >= track.bottom - 12 && r.top - track.bottom <= 110))
      val isBesideHorizontal =
        slider.role == VisualRole.SLIDER_HORIZONTAL &&
          abs(r.centerY() - track.centerY()) <= max(track.height(), 48) &&
          (abs(track.left - r.right) <= 180 || abs(r.left - track.right) <= 120)

      if (!isAboveOrBelow && !isBesideHorizontal) continue

      val dist =
        if (slider.role == VisualRole.SLIDER_HORIZONTAL) {
          abs(r.centerX() - track.left) + abs(r.centerY() - track.centerY())
        } else {
          dx * 2 + min(abs(r.bottom - track.top), abs(r.top - track.bottom))
        }

      if (FREQ_OR_LABEL_REGEX.matches(text)) {
        if (dist < bestLabelDist) {
          bestLabelDist = dist
          label = text
          consumedOcr[i] = true
        }
      } else if (VALUE_REGEX.matches(text)) {
        if (dist < bestValueDist) {
          bestValueDist = dist
          valueText = text
          consumedOcr[i] = true
        }
      } else if (dist < bestLabelDist && text.length <= 28) {
        bestLabelDist = dist
        label = text
        consumedOcr[i] = true
      }
    }
    return (label ?: fallbackLabel) to valueText
  }

  /** Keeps labeled native nodes and adds non-overlapping visual items (always keeping visual sliders). */
  internal fun mergeHybrid(
    visualElements: List<VisualElement>,
    nativeNodes: List<NativeNodeSnapshot>,
    startId: Int,
  ): List<VisualElement> {
    val result = ArrayList<VisualElement>()
    var id = startId
    for (node in nativeNodes) {
      val role =
        when {
          node.editable -> VisualRole.TEXT_FIELD
          node.checkable -> VisualRole.CHECKBOX
          node.valuePercent != null -> VisualRole.SLIDER_HORIZONTAL
          node.clickable -> VisualRole.BUTTON
          else -> VisualRole.TEXT
        }
      result.add(
        VisualElement(
          id = id++,
          bounds = Rect(node.bounds),
          role = role,
          label = node.label,
          valueText = node.stateDescription,
          valuePercent = node.valuePercent,
          clickable = node.clickable,
          checkable = node.checkable,
          checked = node.checked,
          selected = node.selected,
          editable = node.editable,
          classNameOverride = node.className.ifEmpty { null },
          isNativeHybrid = true,
        )
      )
    }

    for (visual in visualElements) {
      val overlapsNative =
        nativeNodes.any { native ->
          AetherPostProcessor.iou(visual.bounds, native.bounds) >= 0.35f ||
            rectOverlapRatio(visual.bounds, native.bounds) >= 0.70f
        }
      if (!overlapsNative || visual.isSlider) {
        result.add(visual)
      }
    }
    return result
  }

  internal fun sortReadingOrder(elements: List<VisualElement>, screenHeight: Int): List<VisualElement> {
    val bandHeight = max(36, screenHeight / 22)
    return elements.sortedWith(
      compareBy(
        { el ->
          val anchorY = if (el.isSlider) el.bounds.top else el.bounds.centerY()
          anchorY / bandHeight
        },
        { el -> el.bounds.left },
      )
    )
  }

  /** Preserves virtual IDs across scans by matching role compatibility and highest spatial overlap. */
  internal fun assignStableIds(
    current: List<VisualElement>,
    previous: List<VisualElement>,
  ): List<VisualElement> {
    if (previous.isEmpty()) {
      return current.mapIndexed { idx, el -> el.copy(id = idx + 1) }
    }
    val usedPrev = BooleanArray(previous.size)
    var nextNewId = (previous.maxOfOrNull { it.id } ?: 0) + 1
    return current.map { el ->
      var bestIdx = -1
      var bestScore = 0.25f
      for ((pi, prev) in previous.withIndex()) {
        if (usedPrev[pi]) continue
        if (prev.role.isSlider != el.role.isSlider) continue
        val iou = AetherPostProcessor.iou(el.bounds, prev.bounds)
        val sameLabel = el.label.isNotEmpty() && el.label.equals(prev.label, ignoreCase = true)
        val score = iou + if (sameLabel) 0.20f else 0f
        if (score > bestScore) {
          bestScore = score
          bestIdx = pi
        }
      }
      if (bestIdx >= 0) {
        usedPrev[bestIdx] = true
        el.copy(id = previous[bestIdx].id)
      } else {
        el.copy(id = nextNewId++)
      }
    }
  }

  private fun sortSliders(sliders: List<SliderDetection>): List<SliderDetection> =
    sliders.sortedWith(compareBy({ it.trackRect.top / 48 }, { it.trackRect.left }))

  private fun inferTabSelection(tabs: List<VisualElement>, bitmap: Bitmap?): List<VisualElement> {
    if (tabs.size < 2 || bitmap == null) return tabs
    val scores = tabs.map { sampleSaturation(bitmap, it.bounds) }
    val maxSat = scores.maxOrNull() ?: 0f
    val minSat = scores.minOrNull() ?: 0f
    if (maxSat - minSat < 0.12f) return tabs
    val bestIdx = scores.indexOf(maxSat)
    return tabs.mapIndexed { idx, tab -> tab.copy(selected = idx == bestIdx) }
  }

  private fun inferCheckedState(bitmap: Bitmap, rect: Rect, role: VisualRole): Boolean {
    val safe =
      Rect(
        rect.left.coerceIn(0, bitmap.width - 1),
        rect.top.coerceIn(0, bitmap.height - 1),
        rect.right.coerceIn(1, bitmap.width),
        rect.bottom.coerceIn(1, bitmap.height),
      )
    if (safe.width() < 8 || safe.height() < 8) return false
    if (role == VisualRole.SWITCH) {
      val halfW = safe.width() / 2
      val leftLuma = sampleMeanLuma(bitmap, Rect(safe.left, safe.top, safe.left + halfW, safe.bottom))
      val rightLuma = sampleMeanLuma(bitmap, Rect(safe.left + halfW, safe.top, safe.right, safe.bottom))
      return rightLuma - leftLuma > 18f || sampleSaturation(bitmap, safe) > 0.35f
    }
    return sampleSaturation(bitmap, safe) > 0.30f
  }

  private fun sampleSaturation(bitmap: Bitmap, rect: Rect): Float {
    val l = rect.left.coerceIn(0, bitmap.width - 1)
    val t = rect.top.coerceIn(0, bitmap.height - 1)
    val r = rect.right.coerceIn(l + 1, bitmap.width)
    val b = rect.bottom.coerceIn(t + 1, bitmap.height)
    val stepX = max(1, (r - l) / 8)
    val stepY = max(1, (b - t) / 8)
    var sum = 0f
    var count = 0
    var y = t
    while (y < b) {
      var x = l
      while (x < r) {
        val c = bitmap.getPixel(x, y)
        val red = ((c ushr 16) and 0xFF).toFloat()
        val grn = ((c ushr 8) and 0xFF).toFloat()
        val blu = (c and 0xFF).toFloat()
        val mx = max(red, max(grn, blu))
        val mn = min(red, min(grn, blu))
        sum += if (mx <= 1f) 0f else (mx - mn) / mx
        count++
        x += stepX
      }
      y += stepY
    }
    return if (count > 0) sum / count else 0f
  }

  private fun sampleMeanLuma(bitmap: Bitmap, rect: Rect): Float {
    val l = rect.left.coerceIn(0, bitmap.width - 1)
    val t = rect.top.coerceIn(0, bitmap.height - 1)
    val r = rect.right.coerceIn(l + 1, bitmap.width)
    val b = rect.bottom.coerceIn(t + 1, bitmap.height)
    val stepX = max(1, (r - l) / 6)
    val stepY = max(1, (b - t) / 6)
    var sum = 0f
    var count = 0
    var y = t
    while (y < b) {
      var x = l
      while (x < r) {
        val c = bitmap.getPixel(x, y)
        sum += 0.299f * ((c ushr 16) and 0xFF) + 0.587f * ((c ushr 8) and 0xFF) + 0.114f * (c and 0xFF)
        count++
        x += stepX
      }
      y += stepY
    }
    return if (count > 0) sum / count else 0f
  }

  private fun hasXOverlap(a: Rect, b: Rect): Boolean = min(a.right, b.right) > max(a.left, b.left)

  private fun overlapsMajor(a: Rect, b: Rect): Boolean =
    AetherPostProcessor.iou(a, b) >= 0.35f || rectOverlapRatio(b, a) >= 0.55f

  private fun rectOverlapRatio(inner: Rect, outer: Rect): Float {
    val ix = min(inner.right, outer.right) - max(inner.left, outer.left)
    val iy = min(inner.bottom, outer.bottom) - max(inner.top, outer.top)
    if (ix <= 0 || iy <= 0) return 0f
    val innerArea = inner.width().toLong() * inner.height().toLong()
    return if (innerArea <= 0L) 0f else (ix.toLong() * iy.toLong()).toFloat() / innerArea.toFloat()
  }
}
