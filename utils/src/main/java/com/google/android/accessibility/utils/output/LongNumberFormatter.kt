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
 * Formats long numbers and phone numbers into VoiceOver-style digit groups separated by Karsa's
 * inter-item pause (`pauseBeforeMs`), or commas when that pause is 0 ms.
 */
object LongNumberFormatter {
  const val PREF_GROUP_LONG_NUMBERS_KEY = "pref_group_long_numbers"
  const val GROUP_LONG_NUMBERS_DEFAULT = true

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

  /** A spoken piece produced by [format], with its offset in the source text and pause before it. */
  data class Piece(val text: CharSequence, val originalOffset: Int, val pauseBeforeMs: Int)

  private class NumberMatch(
    val start: Int,
    val end: Int,
    val hasPlus: Boolean,
    val groups: List<String>,
  )

  private class SpanInfo(val span: Any, val start: Int, val end: Int, val flags: Int)

  /** Adaptive group sizes matching common phone, OTP, and card reading rhythms. */
  @JvmStatic
  fun groupSizes(digitCount: Int): IntArray {
    if (digitCount <= 4) return intArrayOf(digitCount.coerceAtLeast(0))
    if (digitCount <= 16) return fixedGroupSizes(digitCount)
    val sizes = ArrayList<Int>()
    var remaining = digitCount
    while (remaining > 16) {
      sizes.add(4)
      remaining -= 4
    }
    for (size in fixedGroupSizes(remaining)) {
      sizes.add(size)
    }
    return sizes.toIntArray()
  }

  private fun fixedGroupSizes(digitCount: Int): IntArray =
    when (digitCount) {
      5 -> intArrayOf(3, 2)
      6 -> intArrayOf(3, 3)
      7 -> intArrayOf(3, 4)
      8 -> intArrayOf(4, 4)
      9 -> intArrayOf(3, 3, 3)
      10 -> intArrayOf(4, 3, 3)
      11 -> intArrayOf(4, 3, 4)
      12 -> intArrayOf(4, 4, 4)
      13 -> intArrayOf(4, 3, 3, 3)
      14 -> intArrayOf(4, 4, 3, 3)
      15 -> intArrayOf(4, 4, 4, 3)
      16 -> intArrayOf(4, 4, 4, 4)
      else -> intArrayOf(digitCount)
    }

  /** Whether [text] contains any long number or phone number that [format] would rewrite. */
  @JvmStatic
  fun hasFormattableNumber(text: CharSequence?): Boolean {
    if (text == null || text.length < 5 || !hasAtLeastFiveAsciiDigits(text)) return false
    return findMatches(text).isNotEmpty()
  }

  /**
   * Formats long numbers and phone numbers in [text] into digit-by-digit groups. When [pauseMs] is
   * positive, groups after the first start new [Piece]s with `pauseBeforeMs = pauseMs`; otherwise
   * groups are joined with `", "` inside a single piece.
   */
  @JvmStatic
  fun format(text: CharSequence, pauseMs: Int): List<Piece> {
    if (text.length < 5 || !hasAtLeastFiveAsciiDigits(text)) {
      return listOf(Piece(text, 0, 0))
    }
    val matches = findMatches(text)
    if (matches.isEmpty()) {
      return listOf(Piece(text, 0, 0))
    }
    val spans = extractSpans(text)
    if (pauseMs <= 0) {
      val builder = StringBuilder(text.length + matches.size * 12)
      val replacements = ArrayList<IntArray>(matches.size)
      var cursor = 0
      for (match in matches) {
        builder.append(text, cursor, match.start)
        val newStart = builder.length
        appendPrefixSpaceIfNeeded(text, match.start, builder)
        if (match.hasPlus) builder.append("+ ")
        for (g in match.groups.indices) {
          if (g > 0) builder.append(", ")
          appendSpacedDigits(match.groups[g], builder)
        }
        appendSuffixSpaceIfNeeded(text, match.end, builder)
        replacements.add(intArrayOf(match.start, match.end, newStart, builder.length))
        cursor = match.end
      }
      builder.append(text, cursor, text.length)
      return listOf(Piece(applySpans(builder.toString(), spans, replacements), 0, 0))
    }

    val pieces = ArrayList<Piece>(matches.size * 3)
    var pieceStartOrig = 0
    var currentPause = 0
    val current = StringBuilder()
    val currentReps = ArrayList<IntArray>()
    var cursor = 0

    for (match in matches) {
      current.append(text, cursor, match.start)
      val firstRepStart = current.length
      appendPrefixSpaceIfNeeded(text, match.start, current)
      if (match.hasPlus) current.append("+ ")
      appendSpacedDigits(match.groups[0], current)
      val singleGroup = match.groups.size == 1
      if (singleGroup) {
        appendSuffixSpaceIfNeeded(text, match.end, current)
        currentReps.add(intArrayOf(match.start, match.end, firstRepStart, current.length))
      } else {
        currentReps.add(intArrayOf(match.start, match.end, firstRepStart, current.length))
        pieces.add(
          Piece(
            sliceWithSpans(current.toString(), spans, pieceStartOrig, match.end, currentReps),
            pieceStartOrig,
            currentPause,
          )
        )
        current.setLength(0)
        currentReps.clear()
        for (g in 1 until match.groups.size) {
          val isLastGroup = g == match.groups.size - 1
          val groupBuf = StringBuilder(match.groups[g].length * 2 + 1)
          appendSpacedDigits(match.groups[g], groupBuf)
          if (isLastGroup) {
            current.append(groupBuf)
            appendSuffixSpaceIfNeeded(text, match.end, current)
            pieceStartOrig = match.start
            currentPause = pauseMs
            currentReps.add(intArrayOf(match.start, match.end, 0, current.length))
          } else {
            pieces.add(
              Piece(
                sliceWithSpans(
                  groupBuf.toString(),
                  spans,
                  match.start,
                  match.end,
                  listOf(intArrayOf(match.start, match.end, 0, groupBuf.length)),
                ),
                match.start,
                pauseMs,
              )
            )
          }
        }
      }
      cursor = match.end
    }
    current.append(text, cursor, text.length)
    if (current.isNotEmpty()) {
      pieces.add(
        Piece(
          sliceWithSpans(current.toString(), spans, pieceStartOrig, text.length, currentReps),
          pieceStartOrig,
          currentPause,
        )
      )
    }
    return pieces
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

  private fun appendSpacedDigits(group: String, out: StringBuilder) {
    for (i in group.indices) {
      if (i > 0) out.append(' ')
      out.append(group[i])
    }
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

  private fun isDatePattern(hasPlus: Boolean, separators: List<Char>, groups: List<String>): Boolean {
    if (hasPlus || groups.size != 3 || separators.any { it != '-' }) return false
    val a = groups[0].length
    val b = groups[1].length
    val c = groups[2].length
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

    val groups = ArrayList<String>()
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
    groups.add(firstGroup)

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
      groups.add(group)
      separators.add(sepChar)
      lastEnd = pos
    }

    if (groups.size < 2) return null
    // When preceded by '(', only count as a formatted phone if there was a closing ')' consumed above.
    if (hasLeadingParen && !openParen) return null
    if (isDecimalOrThousandBoundary(text, index, lastEnd)) return null
    if (isPrecededByCurrency(text, index)) return null
    if (isDatePattern(hasPlus, separators, groups)) return null
    if (hasDigitTtsSpan(text, index, lastEnd)) return null

    val totalDigits = groups.sumOf { it.length }
    val qualifies = totalDigits >= 6 || (totalDigits >= 5 && (hasPlus || startsWithZero || hasLeadingParen))
    if (!qualifies) return null
    // Avoid splitting short numeric ranges like "2020-2026" or "100-500".
    if (groups.size == 2 && !hasPlus && !startsWithZero && !hasLeadingParen && totalDigits < 9) {
      return null
    }

    val expanded = ArrayList<String>(groups.size)
    for (group in groups) {
      if (group.length >= 5) {
        expanded.addAll(splitBySizes(group, groupSizes(group.length)))
      } else {
        expanded.add(group)
      }
    }
    return NumberMatch(index, lastEnd, hasPlus, expanded)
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
    return NumberMatch(index, end, hasPlus, splitBySizes(digits, groupSizes(digitCount)))
  }

  private fun splitBySizes(digits: String, sizes: IntArray): List<String> {
    val out = ArrayList<String>(sizes.size)
    var offset = 0
    for (size in sizes) {
      val end = (offset + size).coerceAtMost(digits.length)
      if (offset < end) out.add(digits.substring(offset, end))
      offset = end
    }
    return out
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
      val relStart = (maxOf(info.start, origStart) - origStart)
      val relEnd = (minOf(info.end, origEnd) - origStart)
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
