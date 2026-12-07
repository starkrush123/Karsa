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

package com.google.android.accessibility.talkback.actor.gemini

/**
 * Buffers streamed text deltas and emits speakable sentences as soon as a safe sentence boundary
 * arrives, avoiding splits on decimals, abbreviations, and numbered list prefixes.
 */
class SentenceStreamBuffer(private val minSentenceChars: Int = DEFAULT_MIN_SENTENCE_CHARS) {
  private val pending = StringBuilder()
  private val full = StringBuilder()

  /** Appends [delta] and returns any newly completed sentences in arrival order. */
  fun append(delta: String): List<String> {
    if (delta.isEmpty()) return emptyList()
    full.append(delta)
    pending.append(delta)
    val emitted = mutableListOf<String>()
    while (true) {
      val boundary = findBoundary(pending)
      if (boundary < 0) break
      val sentence = pending.substring(0, boundary).trim()
      pending.delete(0, boundary)
      trimLeadingWhitespace(pending)
      if (sentence.isNotEmpty()) {
        emitted.add(sentence)
      }
    }
    return emitted
  }

  /** Flushes any buffered trailing text at the end of a stream, or null when empty. */
  fun flush(): String? {
    val tail = pending.toString().trim()
    pending.setLength(0)
    return tail.ifEmpty { null }
  }

  /** Returns all accumulated text received so far, trimmed. */
  fun fullText(): String = full.toString().trim()

  /** Clears buffered and accumulated text. */
  fun clear() {
    pending.setLength(0)
    full.setLength(0)
  }

  private fun findBoundary(buf: StringBuilder): Int {
    val len = buf.length
    var i = 0
    while (i < len) {
      val c = buf[i]
      if (c == '\n') {
        val next = i + 1
        if (next < len && buf[next] == '\n') {
          if (hasContent(buf, i)) return next + 1
        } else if (i >= minSentenceChars && hasContent(buf, i)) {
          return next
        }
      } else if (c in CJK_SENTENCE_ENDS) {
        val end = consumeClosing(buf, i + 1)
        if (hasContent(buf, end)) return end
      } else if (c == '.' || c == '!' || c == '?') {
        val end = consumeClosing(buf, i + 1)
        // Require a following whitespace or newline so decimals and domains stay intact.
        if (end < len && buf[end].isWhitespace() && !isFalsePeriod(buf, i, c)) {
          val candidateLength = trimmedLength(buf, end)
          if (candidateLength >= minSentenceChars || buf[end] == '\n') {
            return end
          }
        }
      }
      i++
    }
    return -1
  }

  private fun consumeClosing(buf: StringBuilder, start: Int): Int {
    var i = start
    while (i < buf.length && buf[i] in CLOSING_CHARS) {
      i++
    }
    return i
  }

  private fun isFalsePeriod(buf: StringBuilder, index: Int, ch: Char): Boolean {
    if (ch != '.') return false
    // Ellipsis or consecutive dots: wait for the last dot.
    if (index + 1 < buf.length && buf[index + 1] == '.') return true
    if (index > 0 && buf[index - 1].isDigit()) {
      // Avoid splitting numbered list prefixes like "1. " at the start of a line.
      val wordStart = wordStart(buf, index)
      if (wordStart == 0 || buf[wordStart - 1] == '\n') {
        var allDigits = true
        for (j in wordStart until index) {
          if (!buf[j].isDigit()) {
            allDigits = false
            break
          }
        }
        if (allDigits && index - wordStart <= 3) return true
      }
    }
    val wordStart = wordStart(buf, index)
    val wordLen = index - wordStart
    if (wordLen == 1 && buf[wordStart].isLetter()) {
      // Single-letter initial such as "J." or "e."
      return true
    }
    if (wordLen in 2..6) {
      val word = buf.substring(wordStart, index).lowercase()
      if (word in ABBREVIATIONS) return true
    }
    return false
  }

  private fun wordStart(buf: StringBuilder, endExclusive: Int): Int {
    var start = endExclusive
    while (start > 0 && !buf[start - 1].isWhitespace() && buf[start - 1] != '(' && buf[start - 1] != '"') {
      start--
    }
    return start
  }

  private fun hasContent(buf: StringBuilder, endExclusive: Int): Boolean =
    trimmedLength(buf, endExclusive) > 0

  private fun trimmedLength(buf: StringBuilder, endExclusive: Int): Int {
    var left = 0
    while (left < endExclusive && buf[left].isWhitespace()) left++
    var right = endExclusive
    while (right > left && buf[right - 1].isWhitespace()) right--
    return right - left
  }

  private fun trimLeadingWhitespace(buf: StringBuilder) {
    var count = 0
    while (count < buf.length && buf[count].isWhitespace()) count++
    if (count > 0) buf.delete(0, count)
  }

  companion object {
    const val DEFAULT_MIN_SENTENCE_CHARS = 12
    private const val CJK_SENTENCE_ENDS = "。！？"
    private const val CLOSING_CHARS = "\"')]}»”’"
    private val ABBREVIATIONS =
      setOf(
        "mr",
        "mrs",
        "ms",
        "dr",
        "prof",
        "sr",
        "jr",
        "st",
        "vs",
        "etc",
        "eg",
        "ie",
        "no",
        "fig",
        "vol",
        "approx",
        "rp",
        "jl",
        "dkk",
        "dll",
        "dsb",
        "yth",
        "hlm",
      )
  }
}
