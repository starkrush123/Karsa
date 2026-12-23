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

package com.google.android.accessibility.utils.output

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.TtsSpan
import java.util.Locale

/**
 * Formats long numbers and phone numbers into per-digit speech pieces separated by Karsa's
 * inter-item pause (`1x` within a segment, `2x` across original spaces or hyphens), or commas
 * when that pause is 0 ms, and calculates proportional speech-rate reduction for number pieces.
 */
object LongNumberFormatter {
  const val PREF_GROUP_LONG_NUMBERS_KEY = "pref_group_long_numbers"
  const val GROUP_LONG_NUMBERS_DEFAULT = true

  const val PREF_NUMBER_SPEECH_RATE_REDUCTION_KEY = "pref_number_speech_rate_reduction"
  const val NUMBER_RATE_REDUCTION_DEFAULT = 0
  const val NUMBER_RATE_REDUCTION_MIN = 0
  const val NUMBER_RATE_REDUCTION_MAX = 50
  const val NUMBER_RATE_REDUCTION_STEP = 5

  private const val MIN_TTS_RATE = 0.1f

  private val CURRENCY_CODES =
    setOf(
      "rp",
      "idr",
      "usd",
      "eur",
      "gbp",
      "sgd",
      "myr",
      "jpy",
      "aud",
      "cad",
      "cny",
      "rmb",
      "hkd",
      "thb",
      "php",
      "vnd",
      "krw",
      "inr",
      "sar",
      "aed",
      "chf",
      "btc",
      "eth",
      "usdt",
    )

  /** Resolved TTS rate and Sonic stretch factor after applying number rate reduction. */
  data class EffectiveSpeed(val ttsRate: Float, val sonicSpeed: Float)

  /** A spoken piece produced by [format], with its offset, preceding pause, and number flag. */
  data class Piece
  @JvmOverloads
  constructor(
    val text: CharSequence,
    val originalOffset: Int,
    val pauseBeforeMs: Int,
    val isNumber: Boolean = false,
  )

  private class Segment(val digits: String, val startOffset: Int)

  private class NumberMatch(
    val start: Int,
    val end: Int,
    val hasPlus: Boolean,
    val segments: List<Segment>,
  )

  private class SpanInfo(val span: Any, val start: Int, val end: Int, val flags: Int)

  private class PendingPiece(
    var text: String,
    var origStart: Int,
    var origEnd: Int,
    val pauseBeforeMs: Int,
    val isNumber: Boolean,
    val replacements: MutableList<IntArray>,
  )

  @JvmStatic
  fun clampRateReductionPercent(percent: Int): Int =
    percent.coerceIn(NUMBER_RATE_REDUCTION_MIN, NUMBER_RATE_REDUCTION_MAX)

  @JvmStatic
  fun snapRateReductionPercent(percent: Int): Int {
    val clamped = clampRateReductionPercent(percent)
    val snapped = ((clamped + NUMBER_RATE_REDUCTION_STEP / 2) / NUMBER_RATE_REDUCTION_STEP) *
      NUMBER_RATE_REDUCTION_STEP
    return clampRateReductionPercent(snapped)
  }

  @JvmStatic
  fun rateMultiplier(reductionPercent: Int): Float =
    (100 - clampRateReductionPercent(reductionPercent)) / 100f

  /**
   * Reduces total effective speed proportionally, trimming Sonic rate boost first before lowering
   * the underlying TTS engine rate.
   */
  @JvmStatic
  fun resolveSpeed(ttsRate: Float, sonicBoost: Float, reductionPercent: Int): EffectiveSpeed {
    val multiplier = rateMultiplier(reductionPercent)
    if (multiplier >= 0.9999f) {
      return EffectiveSpeed(ttsRate, sonicBoost)
    }
    val safeBoost = if (sonicBoost.isFinite() && sonicBoost > 1.0001f) sonicBoost else 1f
    val combined = safeBoost * multiplier
    return if (combined > 1.0001f) {
      EffectiveSpeed(ttsRate, combined)
    } else {
      EffectiveSpeed((ttsRate * combined).coerceAtLeast(MIN_TTS_RATE), 1f)
    }
  }

  /** Whether [text] contains any long number or phone number that [format] would rewrite. */
  @JvmStatic
  fun hasFormattableNumber(text: CharSequence?): Boolean {
    if (text == null || text.length < 5 || !hasAtLeastFiveAsciiDigits(text)) return false
    return findMatches(text).isNotEmpty()
  }

  /**
   * Formats long numbers and phone numbers in [text]. When [separateDigits] is true and [pauseMs]
   * is positive, each digit becomes its own [Piece] (`1x` pause within a segment, `2x` across
   * original spaces or hyphens). When [pauseMs] is 0, digits are joined with `", "`.
   */
  @JvmStatic
  @JvmOverloads
  fun format(
    text: CharSequence,
    pauseMs: Int,
    separateDigits: Boolean = true,
    slowDownNumbers: Boolean = false,
  ): List<Piece> {
    if ((!separateDigits && !slowDownNumbers) || text.length < 5 || !hasAtLeastFiveAsciiDigits(text)) {
      return listOf(Piece(text, 0, 0, isNumber = false))
    }
    val matches = findMatches(text)
    if (matches.isEmpty()) {
      return listOf(Piece(text, 0, 0, isNumber = false))
    }
    val spans = extractSpans(text)

    if (separateDigits && pauseMs <= 0 && !slowDownNumbers) {
      val builder = StringBuilder(text.length + matches.size * 16)
      val replacements = ArrayList<IntArray>(matches.size)
      var cursor = 0
      for (match in matches) {
        builder.append(text, cursor, match.start)
        val newStart = builder.length
        appendPrefixSpaceIfNeeded(text, match.start, builder)
        appendCommaSeparatedDigits(match, builder)
        appendSuffixSpaceIfNeeded(text, match.end, builder)
        replacements.add(intArrayOf(match.start, match.end, newStart, builder.length))
        cursor = match.end
      }
      builder.append(text, cursor, text.length)
      return listOf(Piece(applySpans(builder.toString(), spans, replacements), 0, 0, isNumber = false))
    }

    val pending = ArrayList<PendingPiece>(matches.size * 4)
    val leadingPunct = StringBuilder()
    var leadingStart = -1
    var cursor = 0

    fun flushGap(gapStart: Int, gapEnd: Int) {
      if (gapStart >= gapEnd) return
      val (trimStart, trimEnd) = trimBounds(text, gapStart, gapEnd)
      if (trimStart >= trimEnd) return
      val slice = text.subSequence(trimStart, trimEnd).toString()
      if (hasSpeakableContent(text, trimStart, trimEnd)) {
        val textOut = if (leadingPunct.isNotEmpty()) "$leadingPunct$slice" else slice
        val origStart = if (leadingStart >= 0) leadingStart else trimStart
        leadingPunct.setLength(0)
        leadingStart = -1
        pending.add(
          PendingPiece(textOut, origStart, trimEnd, pauseBeforeMs = 0, isNumber = false, ArrayList())
        )
      } else if (pending.isNotEmpty()) {
        // Attach punctuation-only fragments to a neighbor so LowLatencyAudio never sees onNoAudio.
        val last = pending.last()
        last.text += slice
        last.origEnd = maxOf(last.origEnd, trimEnd)
      } else {
        if (leadingStart < 0) leadingStart = trimStart
        leadingPunct.append(slice)
      }
    }

    fun addNumberPiece(
      pieceText: String,
      origStart: Int,
      origEnd: Int,
      piecePauseMs: Int,
      repOldStart: Int,
      repOldEnd: Int,
    ) {
      val prefixLen = leadingPunct.length
      val combinedText = if (prefixLen > 0) "$leadingPunct$pieceText" else pieceText
      val combinedOrigStart = if (leadingStart >= 0) minOf(leadingStart, origStart) else origStart
      leadingPunct.setLength(0)
      leadingStart = -1
      val reps = ArrayList<IntArray>(1)
      reps.add(intArrayOf(repOldStart, repOldEnd, prefixLen, prefixLen + pieceText.length))
      pending.add(
        PendingPiece(combinedText, combinedOrigStart, origEnd, piecePauseMs, isNumber = true, reps)
      )
    }

    for (match in matches) {
      flushGap(cursor, match.start)
      when {
        !separateDigits -> {
          val raw = text.subSequence(match.start, match.end).toString()
          addNumberPiece(raw, match.start, match.end, 0, match.start, match.end)
        }
        pauseMs <= 0 -> {
          val buf = StringBuilder(match.end - match.start + 16)
          appendCommaSeparatedDigits(match, buf)
          addNumberPiece(buf.toString(), match.start, match.end, 0, match.start, match.end)
        }
        else -> {
          var firstDigit = true
          for (s in match.segments.indices) {
            val segment = match.segments[s]
            for (d in segment.digits.indices) {
              val digit = segment.digits[d]
              val digitText =
                if (firstDigit && match.hasPlus) "+ $digit" else digit.toString()
              val piecePause =
                when {
                  firstDigit -> 0
                  d == 0 -> pauseMs * 2
                  else -> pauseMs
                }
              val origStart = if (firstDigit && match.hasPlus) match.start else segment.startOffset + d
              addNumberPiece(
                digitText,
                origStart,
                segment.startOffset + d + 1,
                piecePause,
                match.start,
                match.end,
              )
              firstDigit = false
            }
          }
        }
      }
      cursor = match.end
    }
    flushGap(cursor, text.length)

    if (leadingPunct.isNotEmpty()) {
      if (pending.isNotEmpty()) {
        val last = pending.last()
        last.text += leadingPunct.toString()
      } else {
        return listOf(Piece(text, 0, 0, isNumber = false))
      }
    }

    val result = ArrayList<Piece>(pending.size)
    for (p in pending) {
      val mapped = sliceWithSpans(p.text, spans, p.origStart, p.origEnd, p.replacements)
      result.add(Piece(mapped, p.origStart, p.pauseBeforeMs, p.isNumber))
    }
    return result
  }

  private fun appendPrefixSpaceIfNeeded(text: CharSequence, matchStart: Int, out: StringBuilder) {
    if (matchStart > 0 && Character.isLetter(text[matchStart - 1])) {
      out.append(' ')
    }
  }

  private fun appendSuffixSpaceIfNeeded(text: CharSequence, matchEnd: Int, out: StringBuilder) {
    if (matchEnd < text.length && Character.isLetter(text[matchEnd])) {
      out.append(' ')
    }
  }

  private fun appendCommaSeparatedDigits(match: NumberMatch, out: StringBuilder) {
    if (match.hasPlus) out.append("+ ")
    var first = true
    for (segment in match.segments) {
      for (d in segment.digits.indices) {
        if (!first) out.append(", ")
        out.append(segment.digits[d])
        first = false
      }
    }
  }

  private fun trimBounds(text: CharSequence, start: Int, end: Int): Pair<Int, Int> {
    var s = start
    var e = end
    while (s < e && text[s].isWhitespace()) s++
    while (e > s && text[e - 1].isWhitespace()) e--
    return s to e
  }

  private fun hasSpeakableContent(text: CharSequence, start: Int, end: Int): Boolean {
    for (i in start until end) {
      val c = text[i]
      if (Character.isLetterOrDigit(c)) return true
      val type = Character.getType(c)
      if (type == Character.CURRENCY_SYMBOL.toInt() || type == Character.OTHER_SYMBOL.toInt()) {
        return true
      }
    }
    if (text is Spanned) {
      val spans = text.getSpans(start, end, TtsSpan::class.java)
      for (span in spans) {
        if (text.getSpanStart(span) < end && text.getSpanEnd(span) > start) {
          return true
        }
      }
    }
    return false
  }

  private fun hasAtLeastFiveAsciiDigits(text: CharSequence): Boolean {
    var count = 0
    for (i in 0 until text.length) {
      if (isAsciiDigit(text[i])) {
        count++
        if (count >= 5) return true
      }
    }
    return false
  }

  private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

  private fun isGroupSeparator(c: Char): Boolean = c == ' ' || c == '-' || c == '\u2013'

  private fun isDecimalOrThousandBoundary(text: CharSequence, start: Int, end: Int): Boolean {
    if (start >= 2 && (text[start - 1] == '.' || text[start - 1] == ',') && isAsciiDigit(text[start - 2])) {
      return true
    }
    if (end + 1 < text.length && (text[end] == '.' || text[end] == ',') && isAsciiDigit(text[end + 1])) {
      return true
    }
    return false
  }

  private fun isCoveredByTtsSpan(text: CharSequence, start: Int, end: Int): Boolean {
    if (text !is Spanned) return false
    val spans = text.getSpans(start, end, TtsSpan::class.java)
    for (span in spans) {
      val s = text.getSpanStart(span)
      val e = text.getSpanEnd(span)
      if (s <= start && e >= end) return true
    }
    return false
  }

  private fun hasDigitTtsSpan(text: CharSequence, start: Int, end: Int): Boolean {
    if (text !is Spanned) return false
    val spans = text.getSpans(start, end, TtsSpan::class.java)
    for (span in spans) {
      val s = text.getSpanStart(span)
      val e = text.getSpanEnd(span)
      for (i in maxOf(start, s) until minOf(end, e)) {
        if (isAsciiDigit(text[i])) return true
      }
    }
    return false
  }

  private fun isPrecededByCurrency(text: CharSequence, start: Int): Boolean {
    var i = start - 1
    while (i >= 0 && (text[i] == ' ' || text[i] == '\u00a0' || text[i] == '\u202f')) {
      i--
    }
    if (i < 0) return false
    if (text[i] == '+' || text[i] == '-' || text[i] == '\u2212') {
      i--
      while (i >= 0 && (text[i] == ' ' || text[i] == '\u00a0' || text[i] == '\u202f')) {
        i--
      }
      if (i < 0) return false
    }
    if (text[i] == '.') {
      i--
      if (i < 0) return false
    }
    if (Character.getType(text[i]) == Character.CURRENCY_SYMBOL.toInt()) {
      return true
    }
    if (!Character.isLetter(text[i])) return false
    val wordEnd = i + 1
    while (i >= 0 && Character.isLetter(text[i])) {
      i--
    }
    val wordStart = i + 1
    val word = text.subSequence(wordStart, wordEnd).toString().lowercase(Locale.ROOT)
    return word in CURRENCY_CODES
  }

  private fun isDatePattern(hasPlus: Boolean, separators: List<Char>, segments: List<Segment>): Boolean {
    if (hasPlus || segments.size != 3 || separators.any { it != '-' }) return false
    val a = segments[0].digits.length
    val b = segments[1].digits.length
    val c = segments[2].digits.length
    return (a == 4 && b in 1..2 && c in 1..2) || (a in 1..2 && b in 1..2 && c == 4)
  }

  private fun findMatches(text: CharSequence): List<NumberMatch> {
    val matches = ArrayList<NumberMatch>()
    val len = text.length
    var i = 0
    while (i < len) {
      val phone = tryParseFormattedSequence(text, i)
      if (phone != null) {
        matches.add(phone)
        i = phone.end
        continue
      }
      val contiguous = tryParseContiguousRun(text, i)
      if (contiguous != null) {
        matches.add(contiguous)
        i = contiguous.end
        continue
      }
      i++
    }
    return matches
  }

  private fun tryParseFormattedSequence(text: CharSequence, index: Int): NumberMatch? {
    val len = text.length
    var pos = index
    var hasPlus = false
    var hasLeadingParen = false
    var startsWithZero = false
    val c = text[pos]

    if (c == '+') {
      if (pos > 0 && Character.isLetterOrDigit(text[pos - 1])) return null
      if (pos + 1 >= len || (!isAsciiDigit(text[pos + 1]) && text[pos + 1] != '(')) return null
      hasPlus = true
      pos++
    } else if (c == '(') {
      if (pos > 0 && isAsciiDigit(text[pos - 1])) return null
      if (pos + 1 >= len || !isAsciiDigit(text[pos + 1])) return null
      hasLeadingParen = true
    } else if (isAsciiDigit(c)) {
      if (pos > 0 && isAsciiDigit(text[pos - 1])) return null
      startsWithZero = c == '0'
    } else {
      return null
    }

    val segments = ArrayList<Segment>()
    val separators = ArrayList<Char>()
    var openParen = false

    if (pos < len && text[pos] == '(') {
      openParen = true
      pos++
    }
    val firstStart = pos
    while (pos < len && isAsciiDigit(text[pos])) pos++
    if (pos == firstStart) return null
    val firstGroup = text.subSequence(firstStart, pos).toString()
    if (firstGroup.startsWith("0")) startsWithZero = true
    segments.add(Segment(firstGroup, firstStart))

    if (openParen) {
      if (pos >= len || text[pos] != ')') return null
      pos++
      hasLeadingParen = true
    }

    var lastEnd = pos
    while (pos < len) {
      val sepStart = pos
      val sepChar = text[pos]
      if (!isGroupSeparator(sepChar)) {
        break
      }
      pos++
      if (pos >= len || !isAsciiDigit(text[pos])) {
        pos = sepStart
        break
      }
      val gStart = pos
      while (pos < len && isAsciiDigit(text[pos])) pos++
      val group = text.subSequence(gStart, pos).toString()
      segments.add(Segment(group, gStart))
      separators.add(sepChar)
      lastEnd = pos
    }

    if (segments.size < 2) return null
    // Only treat a leading '(' as a formatted phone if its closing ')' was consumed above.
    if (hasLeadingParen && !openParen) return null
    if (isDecimalOrThousandBoundary(text, index, lastEnd)) return null
    if (isPrecededByCurrency(text, index)) return null
    if (isDatePattern(hasPlus, separators, segments)) return null
    if (hasDigitTtsSpan(text, index, lastEnd)) return null

    val totalDigits = segments.sumOf { it.digits.length }
    val qualifies = totalDigits >= 6 || (totalDigits >= 5 && (hasPlus || startsWithZero || hasLeadingParen))
    if (!qualifies) return null
    // Avoid splitting short numeric ranges like "2020-2026" or "100-500".
    if (segments.size == 2 && !hasPlus && !startsWithZero && !hasLeadingParen && totalDigits < 9) {
      return null
    }

    return NumberMatch(index, lastEnd, hasPlus, segments)
  }

  private fun tryParseContiguousRun(text: CharSequence, index: Int): NumberMatch? {
    val len = text.length
    var start = index
    var hasPlus = false
    if (text[start] == '+') {
      if (start > 0 && Character.isLetterOrDigit(text[start - 1])) return null
      if (start + 1 >= len || !isAsciiDigit(text[start + 1])) return null
      hasPlus = true
      start++
    } else if (!isAsciiDigit(text[start])) {
      return null
    } else if (start > 0 && isAsciiDigit(text[start - 1])) {
      return null
    }

    var end = start
    while (end < len && isAsciiDigit(text[end])) end++
    val digitCount = end - start
    if (digitCount < 5) return null
    if (isDecimalOrThousandBoundary(text, start, end)) return null
    if (isPrecededByCurrency(text, index)) return null
    if (isCoveredByTtsSpan(text, start, end)) return null

    val attachedToLetter =
      (index > 0 && Character.isLetter(text[index - 1])) ||
        (end < len && Character.isLetter(text[end]))
    val digits = text.subSequence(start, end).toString()
    if (!hasPlus && !attachedToLetter && digitCount in 5..9 && digits[0] != '0' && digits.endsWith("000")) {
      return null
    }
    return NumberMatch(index, end, hasPlus, listOf(Segment(digits, start)))
  }

  private fun extractSpans(text: CharSequence): List<SpanInfo> {
    if (text !is Spanned) return emptyList()
    val raw = text.getSpans(0, text.length, Any::class.java)
    if (raw.isEmpty()) return emptyList()
    val out = ArrayList<SpanInfo>(raw.size)
    for (span in raw) {
      val s = text.getSpanStart(span)
      val e = text.getSpanEnd(span)
      if (s < e) {
        out.add(SpanInfo(span, s, e, text.getSpanFlags(span)))
      }
    }
    return out
  }

  private fun applySpans(
    result: String,
    spans: List<SpanInfo>,
    replacements: List<IntArray>,
  ): CharSequence {
    if (spans.isEmpty()) return result
    val ssb = SpannableStringBuilder(result)
    for (info in spans) {
      if (
        info.span is TtsSpan &&
          replacements.any { info.start >= it[0] && info.end <= it[1] }
      ) {
        continue
      }
      val mappedStart = mapOffset(info.start, replacements, isEnd = false)
      val mappedEnd = mapOffset(info.end, replacements, isEnd = true)
      if (mappedStart in 0 until mappedEnd && mappedEnd <= ssb.length) {
        ssb.setSpan(info.span, mappedStart, mappedEnd, info.flags)
      }
    }
    return ssb
  }

  private fun sliceWithSpans(
    result: String,
    spans: List<SpanInfo>,
    origStart: Int,
    origEnd: Int,
    replacements: List<IntArray>,
  ): CharSequence {
    if (spans.isEmpty()) return result
    var ssb: SpannableStringBuilder? = null
    val shifted =
      ArrayList<IntArray>(replacements.size).apply {
        for (rep in replacements) {
          add(intArrayOf(rep[0] - origStart, rep[1] - origStart, rep[2], rep[3]))
        }
      }
    for (info in spans) {
      if (info.end <= origStart || info.start >= origEnd) continue
      // Drop punctuation TtsSpans that belonged strictly inside a rewritten number match.
      if (
        info.span is TtsSpan &&
          replacements.any { info.start >= it[0] && info.end <= it[1] }
      ) {
        continue
      }
      val relStart = maxOf(info.start, origStart) - origStart
      val relEnd = minOf(info.end, origEnd) - origStart
      val mappedStart = mapOffset(relStart, shifted, isEnd = false)
      val mappedEnd = mapOffset(relEnd, shifted, isEnd = true)
      if (mappedStart in 0 until mappedEnd && mappedEnd <= result.length) {
        val builder = ssb ?: SpannableStringBuilder(result).also { ssb = it }
        builder.setSpan(info.span, mappedStart, mappedEnd, info.flags)
      }
    }
    return ssb ?: result
  }

  private fun mapOffset(orig: Int, replacements: List<IntArray>, isEnd: Boolean): Int {
    var shift = 0
    for (rep in replacements) {
      val oldStart = rep[0]
      val oldEnd = rep[1]
      val newStart = rep[2]
      val newEnd = rep[3]
      if (orig < oldStart) break
      if (orig <= oldEnd) {
        return if (orig == oldStart) {
          newStart
        } else if (orig == oldEnd || isEnd) {
          newEnd
        } else {
          newStart
        }
      }
      shift = newEnd - oldEnd
    }
    return orig + shift
  }
}
