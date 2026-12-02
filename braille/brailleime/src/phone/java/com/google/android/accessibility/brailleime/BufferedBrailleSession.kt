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

package com.google.android.accessibility.brailleime

import android.os.Build
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.SurroundingText
import android.view.inputmethod.TextAttribute
import androidx.annotation.RequiresApi
import com.google.android.accessibility.braille.common.BrailleCommonUtils
import com.google.android.accessibility.utils.OwnKeyboards
import java.text.BreakIterator

/**
 * Buffers braille keyboard edits and cursor navigation in memory so typing stays free of per-key
 * Binder IPC, then commits the minimal diff atomically when the keyboard closes or flushes.
 */
class BufferedBrailleSession {

  enum class Mode {
    INACTIVE,
    FULL_DOCUMENT,
    DELTA_WINDOW,
    DELTA_PASSWORD,
    DELTA_ONLY,
  }

  enum class MoveUnit {
    CHARACTER,
    WORD,
    LINE,
    PARAGRAPH,
    START,
    END,
  }

  data class OperationDiff(
    val inserted: String,
    val deleted: String,
    val completedWord: String?,
    val passwordMode: Boolean,
  )

  data class CursorMoveResult(
    val moved: Boolean,
    val spokenText: String,
    val atBoundary: Boolean,
    val passwordMode: Boolean,
  )

  private val buffer = StringBuilder()
  private var mode = Mode.INACTIVE
  private var originalText = ""
  private var origSelStart = 0
  private var origSelEnd = 0
  private var origBeforeLen = 0
  private var origSelectedLen = 0
  private var origAfterLen = 0
  private var baseWindowOffset = -1
  private var initialCursorHint = -1

  private var selStart = 0
  private var selEnd = 0
  private var composingStart = -1
  private var composingEnd = -1
  private var deletedBeforeOriginal = 0
  private var deletedAfterOriginal = 0
  private var batchDepth = 0
  private var flushing = false

  private val opInserted = StringBuilder()
  private val opDeleted = StringBuilder()
  private var opCompletedWord: String? = null

  private val localConnection = LocalInputConnection()

  fun isActive(): Boolean = mode != Mode.INACTIVE

  fun isPasswordMode(): Boolean = mode == Mode.DELTA_PASSWORD

  fun isFlushing(): Boolean = flushing

  fun getMode(): Mode = mode

  fun getInputConnection(): InputConnection = localConnection

  fun getCurrentText(): String = buffer.toString()

  fun getSelectionStart(): Int = selStart

  fun getSelectionEnd(): Int = selEnd

  fun isDirty(): Boolean =
    when (mode) {
      Mode.INACTIVE -> false
      Mode.FULL_DOCUMENT ->
        buffer.toString() != originalText || selStart != origSelStart || selEnd != origSelEnd
      Mode.DELTA_WINDOW ->
        buffer.toString() != originalText || selStart != origSelStart || selEnd != origSelEnd
      Mode.DELTA_PASSWORD,
      Mode.DELTA_ONLY ->
        buffer.isNotEmpty() || deletedBeforeOriginal > 0 || deletedAfterOriginal > 0
    }

  /** Reads the active field's text and cursor position into the local buffer. */
  fun syncFromField(
    realIc: InputConnection?,
    editorInfo: EditorInfo?,
    talkBackSelection: IntArray?,
  ) {
    clearInternal()
    if (realIc == null) {
      return
    }
    val hintSel = resolveSelectionHint(editorInfo, talkBackSelection)
    if (editorInfo != null && BrailleCommonUtils.isPasswordField(editorInfo)) {
      mode = Mode.DELTA_PASSWORD
      initialCursorHint = hintSel?.first ?: -1
      return
    }

    val extracted = safeGetExtractedText(realIc)
    if (
      extracted != null &&
        extracted.text != null &&
        extracted.startOffset == 0 &&
        extracted.text.length <= MAX_FULL_DOC_CHARS
    ) {
      val text = extracted.text.toString()
      val sel =
        resolveExtractedSelection(extracted, hintSel, text.length)
      initFullDocument(text, sel.first, sel.second)
      return
    }

    val surrounding = readSurroundingFallback(realIc, editorInfo)
    if (surrounding != null) {
      val before = surrounding.before
      val selected = surrounding.selected
      val after = surrounding.after
      val fullGuess =
        before.length < MAX_WINDOW_CHARS &&
          after.length < MAX_WINDOW_CHARS &&
          (hintSel == null || hintSel.first == before.length)
      val combined = before + selected + after
      if (fullGuess && combined.length <= MAX_FULL_DOC_CHARS) {
        initFullDocument(combined, before.length, before.length + selected.length)
      } else {
        mode = Mode.DELTA_WINDOW
        originalText = combined
        buffer.append(combined)
        origBeforeLen = before.length
        origSelectedLen = selected.length
        origAfterLen = after.length
        selStart = before.length
        selEnd = before.length + selected.length
        origSelStart = selStart
        origSelEnd = selEnd
        baseWindowOffset =
          if (surrounding.offset >= 0) {
            surrounding.offset
          } else if (hintSel != null && hintSel.first >= before.length) {
            hintSel.first - before.length
          } else {
            -1
          }
      }
      return
    }

    mode = Mode.DELTA_ONLY
    initialCursorHint = hintSel?.first ?: -1
  }

  /** Keeps cursor aligned when Karsa moves selection externally before any local edits exist. */
  fun onExternalSelectionUpdated(newSelStart: Int, newSelEnd: Int) {
    if (!isActive() || flushing || isDirty()) {
      return
    }
    if (newSelStart < 0 || newSelEnd < 0) {
      return
    }
    val start = minOf(newSelStart, newSelEnd)
    val end = maxOf(newSelStart, newSelEnd)
    when (mode) {
      Mode.FULL_DOCUMENT -> {
        val clampedStart = start.coerceIn(0, buffer.length)
        val clampedEnd = end.coerceIn(clampedStart, buffer.length)
        selStart = clampedStart
        selEnd = clampedEnd
        origSelStart = clampedStart
        origSelEnd = clampedEnd
      }
      Mode.DELTA_WINDOW -> {
        if (baseWindowOffset >= 0) {
          val relStart = start - baseWindowOffset
          val relEnd = end - baseWindowOffset
          if (relStart in 0..buffer.length && relEnd in relStart..buffer.length) {
            selStart = relStart
            selEnd = relEnd
            origSelStart = relStart
            origSelEnd = relEnd
          }
        }
      }
      Mode.DELTA_PASSWORD,
      Mode.DELTA_ONLY -> {
        initialCursorHint = start
      }
      Mode.INACTIVE -> {}
    }
  }

  fun beginOperation() {
    opInserted.setLength(0)
    opDeleted.setLength(0)
    opCompletedWord = null
  }

  fun consumeOperationDiff(): OperationDiff {
    val diff =
      OperationDiff(
        inserted = opInserted.toString(),
        deleted = opDeleted.toString(),
        completedWord = opCompletedWord,
        passwordMode = mode == Mode.DELTA_PASSWORD,
      )
    opInserted.setLength(0)
    opDeleted.setLength(0)
    opCompletedWord = null
    return diff
  }

  /** Returns whether deleting backward would remove anything from the local buffer or field. */
  fun isNothingToDelete(): Boolean =
    when (mode) {
      Mode.INACTIVE -> true
      Mode.FULL_DOCUMENT -> selStart == 0 && selEnd == 0
      Mode.DELTA_WINDOW -> selStart == 0 && selEnd == 0 && baseWindowOffset == 0
      Mode.DELTA_PASSWORD,
      Mode.DELTA_ONLY ->
        selStart == 0 && selEnd == 0 && initialCursorHint == 0
    }

  /** Moves the cursor locally without touching the target app's InputConnection. */
  fun moveCursor(unit: MoveUnit, forward: Boolean): CursorMoveResult {
    if (!isActive()) {
      return CursorMoveResult(false, "", true, false)
    }
    composingStart = -1
    composingEnd = -1
    val len = buffer.length
    val current = if (forward) selEnd else selStart
    val target =
      when (unit) {
        MoveUnit.START -> 0
        MoveUnit.END -> len
        MoveUnit.CHARACTER ->
          if (forward) nextCharBoundary(buffer, current) else prevCharBoundary(buffer, current)
        MoveUnit.WORD ->
          if (forward) nextWordBoundary(buffer, current) else prevWordBoundary(buffer, current)
        MoveUnit.LINE ->
          if (forward) nextLineBoundary(buffer, current) else prevLineBoundary(buffer, current)
        MoveUnit.PARAGRAPH ->
          if (forward) nextParagraphBoundary(buffer, current)
          else prevParagraphBoundary(buffer, current)
      }

    if (target == current && selStart == selEnd) {
      return CursorMoveResult(false, "", true, mode == Mode.DELTA_PASSWORD)
    }
    val spanStart = minOf(current, target)
    val spanEnd = maxOf(current, target)
    selStart = target
    selEnd = target
    val traversed =
      if (mode == Mode.DELTA_PASSWORD) {
        if (spanEnd > spanStart) PASSWORD_BULLET else ""
      } else {
        buffer.substring(spanStart, spanEnd)
      }
    return CursorMoveResult(
      moved = true,
      spokenText = traversed,
      atBoundary = target == 0 || target == len,
      passwordMode = mode == Mode.DELTA_PASSWORD,
    )
  }

  /**
   * Commits buffered edits and final cursor selection to [realIc] in one atomic batch, then marks
   * the session clean (and zeroes memory for password fields).
   */
  fun flushTo(realIc: InputConnection?): Boolean {
    if (!isActive() || realIc == null) {
      return false
    }
    if (!isDirty()) {
      if (mode == Mode.DELTA_PASSWORD) {
        clearSecure()
      }
      return false
    }
    flushing = true
    OwnKeyboards.markBrailleBufferedFlush()
    try {
      when (mode) {
        Mode.FULL_DOCUMENT -> flushFullDocument(realIc)
        Mode.DELTA_WINDOW -> flushDeltaWindow(realIc)
        Mode.DELTA_PASSWORD -> {
          flushDeltaOnly(realIc)
          clearSecure()
        }
        Mode.DELTA_ONLY -> flushDeltaOnly(realIc)
        Mode.INACTIVE -> return false
      }
      return true
    } finally {
      flushing = false
    }
  }

  /** Clears buffered state and overwrites characters in memory so passwords leave no trace. */
  fun clear() {
    clearInternal()
  }

  private fun clearSecure() {
    for (i in 0 until buffer.length) {
      buffer.setCharAt(i, '\u0000')
    }
    buffer.setLength(0)
    selStart = 0
    selEnd = 0
    composingStart = -1
    composingEnd = -1
    deletedBeforeOriginal = 0
    deletedAfterOriginal = 0
    opInserted.setLength(0)
    opDeleted.setLength(0)
    opCompletedWord = null
  }

  private fun clearInternal() {
    clearSecure()
    mode = Mode.INACTIVE
    originalText = ""
    origSelStart = 0
    origSelEnd = 0
    origBeforeLen = 0
    origSelectedLen = 0
    origAfterLen = 0
    baseWindowOffset = -1
    initialCursorHint = -1
    batchDepth = 0
  }

  private fun initFullDocument(text: String, start: Int, end: Int) {
    mode = Mode.FULL_DOCUMENT
    originalText = text
    buffer.append(text)
    selStart = start.coerceIn(0, text.length)
    selEnd = end.coerceIn(selStart, text.length)
    origSelStart = selStart
    origSelEnd = selEnd
  }

  private fun flushFullDocument(realIc: InputConnection) {
    val current = buffer.toString()
    val textChanged = current != originalText
    realIc.beginBatchEdit()
    try {
      realIc.finishComposingText()
      if (textChanged) {
        val prefix = commonPrefixLength(originalText, current)
        val suffix = commonSuffixLength(originalText, current, prefix)
        val replaceStart = prefix
        val replaceEnd = originalText.length - suffix
        val replacement = current.substring(prefix, current.length - suffix)
        realIc.setSelection(replaceStart, replaceEnd)
        realIc.commitText(replacement, 1)
      }
      realIc.setSelection(selStart, selEnd)
    } finally {
      realIc.endBatchEdit()
    }
    originalText = current
    origSelStart = selStart
    origSelEnd = selEnd
    composingStart = -1
    composingEnd = -1
  }

  private fun flushDeltaWindow(realIc: InputConnection) {
    val current = buffer.toString()
    val origBefore = originalText.substring(0, origBeforeLen)
    val origAfterStart = origBeforeLen + origSelectedLen
    val origAfter = originalText.substring(origAfterStart)

    val prefix = commonPrefixLength(origBefore, current)
    val maxSuffix = minOf(origAfter.length, current.length - prefix)
    var suffix = 0
    while (
      suffix < maxSuffix &&
        origAfter[origAfter.length - 1 - suffix] == current[current.length - 1 - suffix]
    ) {
      suffix++
    }
    if (
      suffix > 0 &&
        suffix < maxSuffix &&
        Character.isLowSurrogate(origAfter[origAfter.length - suffix])
    ) {
      suffix--
    }

    val deleteBefore = origBeforeLen - prefix
    val deleteAfter = origAfterLen - suffix
    val replacement = current.substring(prefix, current.length - suffix)

    realIc.beginBatchEdit()
    try {
      realIc.finishComposingText()
      if (origSelectedLen > 0) {
        realIc.commitText("", 1)
      }
      if (deleteBefore > 0 || deleteAfter > 0) {
        realIc.deleteSurroundingText(deleteBefore, deleteAfter)
      }
      if (replacement.isNotEmpty()) {
        realIc.commitText(replacement, 1)
      }
      if (baseWindowOffset >= 0) {
        realIc.setSelection(baseWindowOffset + selStart, baseWindowOffset + selEnd)
      }
    } finally {
      realIc.endBatchEdit()
    }
    originalText = current
    origBeforeLen = selStart
    origSelectedLen = selEnd - selStart
    origAfterLen = current.length - selEnd
    origSelStart = selStart
    origSelEnd = selEnd
    composingStart = -1
    composingEnd = -1
  }

  private fun flushDeltaOnly(realIc: InputConnection) {
    val textToCommit = buffer.toString()
    val cursorOffsetFromStart = selStart
    realIc.beginBatchEdit()
    try {
      realIc.finishComposingText()
      if (deletedBeforeOriginal > 0 || deletedAfterOriginal > 0) {
        realIc.deleteSurroundingText(deletedBeforeOriginal, deletedAfterOriginal)
      }
      if (textToCommit.isNotEmpty()) {
        realIc.commitText(textToCommit, 1)
      }
      if (
        initialCursorHint >= 0 &&
          (selStart != textToCommit.length || selEnd != textToCommit.length)
      ) {
        val base = (initialCursorHint - deletedBeforeOriginal).coerceAtLeast(0)
        realIc.setSelection(base + cursorOffsetFromStart, base + selEnd)
      }
    } finally {
      realIc.endBatchEdit()
    }
    if (initialCursorHint >= 0) {
      initialCursorHint = (initialCursorHint - deletedBeforeOriginal).coerceAtLeast(0) + selStart
    }
    buffer.setLength(0)
    selStart = 0
    selEnd = 0
    composingStart = -1
    composingEnd = -1
    deletedBeforeOriginal = 0
    deletedAfterOriginal = 0
  }

  private fun applyReplace(
    replaceStart: Int,
    replaceEnd: Int,
    newText: CharSequence,
    newCursorPosition: Int,
    asComposing: Boolean,
  ) {
    val start = replaceStart.coerceIn(0, buffer.length)
    val end = replaceEnd.coerceIn(start, buffer.length)
    val incoming = clampIncoming(newText.toString(), end - start)
    val previous = buffer.substring(start, end)

    val common = commonPrefixLength(previous, incoming)
    val removedTail = previous.substring(common)
    val addedTail = incoming.substring(common)
    if (removedTail.isNotEmpty()) {
      opDeleted.append(removedTail)
    }
    if (addedTail.isNotEmpty()) {
      opInserted.append(addedTail)
    }

    buffer.replace(start, end, incoming)

    if (asComposing && incoming.isNotEmpty()) {
      composingStart = start
      composingEnd = start + incoming.length
    } else {
      composingStart = -1
      composingEnd = -1
    }

    val cursor =
      if (newCursorPosition > 0) {
        (start + incoming.length + newCursorPosition - 1).coerceIn(0, buffer.length)
      } else {
        (start + newCursorPosition).coerceIn(0, buffer.length)
      }
    selStart = cursor
    selEnd = cursor

    if (!asComposing && addedTail.isNotEmpty()) {
      val lastChar = addedTail[addedTail.length - 1]
      if (lastChar == ' ' || lastChar == '\n') {
        val word = extractWordBefore(cursor - 1)
        if (word.isNotEmpty()) {
          opCompletedWord = word
        }
      }
    }
  }

  private fun clampIncoming(text: String, replacingLen: Int): String {
    val room = (MAX_BUFFER_CHARS - (buffer.length - replacingLen)).coerceAtLeast(0)
    if (text.length <= room) {
      return text
    }
    var cut = room
    if (cut > 0 && Character.isHighSurrogate(text[cut - 1])) {
      cut--
    }
    return text.substring(0, cut)
  }

  private fun extractWordBefore(endExclusive: Int): String {
    var end = endExclusive.coerceIn(0, buffer.length)
    while (end > 0 && buffer[end - 1].isWhitespace()) {
      end--
    }
    var start = end
    while (start > 0 && !buffer[start - 1].isWhitespace()) {
      start--
    }
    return if (end > start) buffer.substring(start, end) else ""
  }

  private fun deleteBackwardOneChar(): Boolean {
    if (selStart != selEnd) {
      val removed = buffer.substring(selStart, selEnd)
      opDeleted.append(removed)
      buffer.delete(selStart, selEnd)
      selEnd = selStart
      clearComposingIfInvalid()
      return true
    }
    if (selStart > 0) {
      val prev = prevCharBoundary(buffer, selStart)
      val removed = buffer.substring(prev, selStart)
      opDeleted.append(removed)
      buffer.delete(prev, selStart)
      adjustComposingAfterDelete(prev, selStart)
      selStart = prev
      selEnd = prev
      return true
    }
    if (mode == Mode.DELTA_PASSWORD || mode == Mode.DELTA_ONLY) {
      if (initialCursorHint != 0) {
        deletedBeforeOriginal++
        opDeleted.append(if (mode == Mode.DELTA_PASSWORD) PASSWORD_BULLET else " ")
        return true
      }
    }
    return false
  }

  private fun deleteForwardOneChar(): Boolean {
    if (selStart != selEnd) {
      val removed = buffer.substring(selStart, selEnd)
      opDeleted.append(removed)
      buffer.delete(selStart, selEnd)
      selEnd = selStart
      clearComposingIfInvalid()
      return true
    }
    if (selEnd < buffer.length) {
      val next = nextCharBoundary(buffer, selEnd)
      val removed = buffer.substring(selEnd, next)
      opDeleted.append(removed)
      buffer.delete(selEnd, next)
      adjustComposingAfterDelete(selEnd, next)
      return true
    }
    if (mode == Mode.DELTA_PASSWORD || mode == Mode.DELTA_ONLY) {
      deletedAfterOriginal++
      opDeleted.append(if (mode == Mode.DELTA_PASSWORD) PASSWORD_BULLET else " ")
      return true
    }
    return false
  }

  private fun deleteSurroundingInternal(beforeLength: Int, afterLength: Int): Boolean {
    val before = beforeLength.coerceAtLeast(0)
    val after = afterLength.coerceAtLeast(0)
    if (after > 0) {
      val availAfter = buffer.length - selEnd
      val delAfter = minOf(after, availAfter)
      if (delAfter > 0) {
        var delEnd = selEnd + delAfter
        if (delEnd < buffer.length && Character.isLowSurrogate(buffer[delEnd])) {
          delEnd++
        }
        opDeleted.append(buffer.substring(selEnd, delEnd))
        buffer.delete(selEnd, delEnd)
        adjustComposingAfterDelete(selEnd, delEnd)
      }
      val overflowAfter = after - delAfter
      if (overflowAfter > 0 && (mode == Mode.DELTA_PASSWORD || mode == Mode.DELTA_ONLY)) {
        deletedAfterOriginal += overflowAfter
      }
    }
    if (before > 0) {
      val delBefore = minOf(before, selStart)
      if (delBefore > 0) {
        var delStart = selStart - delBefore
        if (delStart > 0 && Character.isLowSurrogate(buffer[delStart])) {
          delStart--
        }
        opDeleted.insert(0, buffer.substring(delStart, selStart))
        buffer.delete(delStart, selStart)
        val removedLen = selStart - delStart
        adjustComposingAfterDelete(delStart, selStart)
        selStart -= removedLen
        selEnd -= removedLen
      }
      val overflowBefore = before - delBefore
      if (overflowBefore > 0 && (mode == Mode.DELTA_PASSWORD || mode == Mode.DELTA_ONLY)) {
        deletedBeforeOriginal += overflowBefore
        if (mode == Mode.DELTA_PASSWORD) {
          opDeleted.append(PASSWORD_BULLET)
        }
      }
    }
    return true
  }

  private fun adjustComposingAfterDelete(delStart: Int, delEnd: Int) {
    if (composingStart < 0 || composingEnd < 0) {
      return
    }
    val delLen = delEnd - delStart
    when {
      delEnd <= composingStart -> {
        composingStart -= delLen
        composingEnd -= delLen
      }
      delStart >= composingEnd -> {}
      else -> {
        val newStart = minOf(composingStart, delStart)
        val overlap = minOf(composingEnd, delEnd) - maxOf(composingStart, delStart)
        composingStart = newStart
        composingEnd = (composingEnd - delLen).coerceAtLeast(newStart)
        if (overlap > 0 && composingEnd <= composingStart) {
          composingStart = -1
          composingEnd = -1
        }
      }
    }
    clearComposingIfInvalid()
  }

  private fun clearComposingIfInvalid() {
    if (composingStart < 0 || composingEnd <= composingStart || composingEnd > buffer.length) {
      composingStart = -1
      composingEnd = -1
    }
  }

  private inner class LocalInputConnection : InputConnectionWrapper(null, true) {
    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
      if (n <= 0 || selStart <= 0) return ""
      val start = (selStart - n).coerceAtLeast(0)
      return buffer.substring(start, selStart)
    }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence {
      if (n <= 0 || selEnd >= buffer.length) return ""
      val end = (selEnd + n).coerceAtMost(buffer.length)
      return buffer.substring(selEnd, end)
    }

    override fun getSelectedText(flags: Int): CharSequence? =
      if (selStart < selEnd) buffer.substring(selStart, selEnd) else null

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText {
      return ExtractedText().apply {
        text = buffer.toString()
        startOffset = 0
        selectionStart = selStart
        selectionEnd = selEnd
      }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): SurroundingText {
      val bLen = beforeLength.coerceAtLeast(0)
      val aLen = afterLength.coerceAtLeast(0)
      val start = (selStart - bLen).coerceAtLeast(0)
      val end = (selEnd + aLen).coerceAtMost(buffer.length)
      return SurroundingText(
        buffer.substring(start, end),
        selStart - start,
        selEnd - start,
        start,
      )
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
      val replaceStart = if (composingStart >= 0) composingStart else selStart
      val replaceEnd = if (composingEnd >= 0) composingEnd else selEnd
      applyReplace(replaceStart, replaceEnd, text ?: "", newCursorPosition, asComposing = true)
      return true
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun setComposingText(
      text: CharSequence,
      newCursorPosition: Int,
      textAttribute: TextAttribute?,
    ): Boolean = setComposingText(text, newCursorPosition)

    override fun setComposingRegion(start: Int, end: Int): Boolean {
      val s = minOf(start, end).coerceIn(0, buffer.length)
      val e = maxOf(start, end).coerceIn(s, buffer.length)
      if (s == e) {
        composingStart = -1
        composingEnd = -1
      } else {
        composingStart = s
        composingEnd = e
      }
      return true
    }

    override fun finishComposingText(): Boolean {
      composingStart = -1
      composingEnd = -1
      return true
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
      val replaceStart = if (composingStart >= 0) composingStart else selStart
      val replaceEnd = if (composingEnd >= 0) composingEnd else selEnd
      applyReplace(replaceStart, replaceEnd, text ?: "", newCursorPosition, asComposing = false)
      return true
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun commitText(
      text: CharSequence,
      newCursorPosition: Int,
      textAttribute: TextAttribute?,
    ): Boolean = commitText(text, newCursorPosition)

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
      deleteSurroundingInternal(beforeLength, afterLength)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
      var beforeChars = 0
      var pos = selStart
      repeat(beforeLength.coerceAtLeast(0)) {
        if (pos > 0) {
          val cp = Character.codePointBefore(buffer, pos)
          val step = Character.charCount(cp)
          pos -= step
          beforeChars += step
        }
      }
      var afterChars = 0
      var endPos = selEnd
      repeat(afterLength.coerceAtLeast(0)) {
        if (endPos < buffer.length) {
          val cp = Character.codePointAt(buffer, endPos)
          val step = Character.charCount(cp)
          endPos += step
          afterChars += step
        }
      }
      return deleteSurroundingInternal(beforeChars, afterChars)
    }

    override fun setSelection(start: Int, end: Int): Boolean {
      val s = minOf(start, end).coerceIn(0, buffer.length)
      val e = maxOf(start, end).coerceIn(s, buffer.length)
      selStart = s
      selEnd = e
      return true
    }

    override fun sendKeyEvent(event: KeyEvent?): Boolean {
      if (event == null || event.action != KeyEvent.ACTION_DOWN) {
        return true
      }
      return when (event.keyCode) {
        KeyEvent.KEYCODE_DEL -> deleteBackwardOneChar()
        KeyEvent.KEYCODE_FORWARD_DEL -> deleteForwardOneChar()
        else -> true
      }
    }

    override fun beginBatchEdit(): Boolean {
      batchDepth++
      return true
    }

    override fun endBatchEdit(): Boolean {
      if (batchDepth > 0) {
        batchDepth--
      }
      return batchDepth > 0
    }

    override fun getCursorCapsMode(reqModes: Int): Int = 0

    override fun performEditorAction(editorAction: Int): Boolean = false

    override fun performContextMenuAction(id: Int): Boolean = false
  }

  private data class SurroundingSnapshot(
    val before: String,
    val selected: String,
    val after: String,
    val offset: Int,
  )

  private fun safeGetExtractedText(realIc: InputConnection): ExtractedText? =
    try {
      realIc.getExtractedText(ExtractedTextRequest(), 0)
    } catch (_: RuntimeException) {
      null
    }

  private fun readSurroundingFallback(
    realIc: InputConnection,
    editorInfo: EditorInfo?,
  ): SurroundingSnapshot? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val surrounding =
        try {
          realIc.getSurroundingText(MAX_WINDOW_CHARS, MAX_WINDOW_CHARS, 0)
            ?: editorInfo?.getInitialSurroundingText(MAX_WINDOW_CHARS, MAX_WINDOW_CHARS, 0)
        } catch (_: RuntimeException) {
          null
        }
      if (surrounding != null) {
        val text = surrounding.text.toString()
        val sStart = minOf(surrounding.selectionStart, surrounding.selectionEnd).coerceIn(0, text.length)
        val sEnd = maxOf(surrounding.selectionStart, surrounding.selectionEnd).coerceIn(sStart, text.length)
        return SurroundingSnapshot(
          before = text.substring(0, sStart),
          selected = text.substring(sStart, sEnd),
          after = text.substring(sEnd),
          offset = surrounding.offset,
        )
      }
    }
    val before =
      try {
        realIc.getTextBeforeCursor(MAX_WINDOW_CHARS, 0)
          ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            editorInfo?.getInitialTextBeforeCursor(MAX_WINDOW_CHARS, 0)
          } else {
            null
          }
      } catch (_: RuntimeException) {
        null
      }
    val after =
      try {
        realIc.getTextAfterCursor(MAX_WINDOW_CHARS, 0)
          ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            editorInfo?.getInitialTextAfterCursor(MAX_WINDOW_CHARS, 0)
          } else {
            null
          }
      } catch (_: RuntimeException) {
        null
      }
    if (before == null || after == null) {
      return null
    }
    val selected =
      try {
        realIc.getSelectedText(0)
          ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            editorInfo?.getInitialSelectedText(0)
          } else {
            null
          }
          ?: ""
      } catch (_: RuntimeException) {
        ""
      }
    return SurroundingSnapshot(before.toString(), selected.toString(), after.toString(), -1)
  }

  private fun resolveSelectionHint(
    editorInfo: EditorInfo?,
    talkBackSelection: IntArray?,
  ): Pair<Int, Int>? {
    if (editorInfo != null && editorInfo.initialSelStart >= 0 && editorInfo.initialSelEnd >= 0) {
      val s = minOf(editorInfo.initialSelStart, editorInfo.initialSelEnd)
      val e = maxOf(editorInfo.initialSelStart, editorInfo.initialSelEnd)
      return s to e
    }
    if (talkBackSelection != null && talkBackSelection.size >= 2 && talkBackSelection[0] >= 0 && talkBackSelection[1] >= 0) {
      val s = minOf(talkBackSelection[0], talkBackSelection[1])
      val e = maxOf(talkBackSelection[0], talkBackSelection[1])
      return s to e
    }
    return null
  }

  private fun resolveExtractedSelection(
    extracted: ExtractedText,
    hintSel: Pair<Int, Int>?,
    length: Int,
  ): Pair<Int, Int> {
    val rawStart: Int
    val rawEnd: Int
    if (extracted.selectionStart >= 0 && extracted.selectionEnd >= 0) {
      rawStart = minOf(extracted.selectionStart, extracted.selectionEnd)
      rawEnd = maxOf(extracted.selectionStart, extracted.selectionEnd)
    } else if (hintSel != null) {
      rawStart = hintSel.first
      rawEnd = hintSel.second
    } else {
      rawStart = length
      rawEnd = length
    }
    val clampedStart = rawStart.coerceIn(0, length)
    val clampedEnd = rawEnd.coerceIn(clampedStart, length)
    return clampedStart to clampedEnd
  }

  companion object {
    private const val MAX_FULL_DOC_CHARS = 65_536
    private const val MAX_WINDOW_CHARS = 8_192
    private const val MAX_BUFFER_CHARS = 131_072
    private const val PASSWORD_BULLET = "\u2022"

    internal fun commonPrefixLength(a: String, b: String): Int {
      var len = 0
      val max = minOf(a.length, b.length)
      while (len < max && a[len] == b[len]) {
        len++
      }
      if (len > 0 && len < max && Character.isHighSurrogate(a[len - 1])) {
        len--
      }
      return len
    }

    internal fun commonSuffixLength(a: String, b: String, prefixLen: Int): Int {
      var len = 0
      val max = minOf(a.length - prefixLen, b.length - prefixLen)
      while (len < max && a[a.length - 1 - len] == b[b.length - 1 - len]) {
        len++
      }
      if (len > 0 && len < max && Character.isLowSurrogate(a[a.length - len])) {
        len--
      }
      return len
    }

    private fun nextCharBoundary(text: CharSequence, index: Int): Int {
      if (index >= text.length) return text.length
      val it = BreakIterator.getCharacterInstance()
      it.setText(text.toString())
      val next = it.following(index)
      return if (next == BreakIterator.DONE) text.length else next
    }

    private fun prevCharBoundary(text: CharSequence, index: Int): Int {
      if (index <= 0) return 0
      val it = BreakIterator.getCharacterInstance()
      it.setText(text.toString())
      val prev = it.preceding(index)
      return if (prev == BreakIterator.DONE) 0 else prev
    }

    private fun nextWordBoundary(text: CharSequence, index: Int): Int {
      var i = index.coerceIn(0, text.length)
      while (i < text.length && text[i].isWhitespace()) i++
      while (i < text.length && !text[i].isWhitespace()) i++
      while (i < text.length && text[i] == ' ') i++
      return i
    }

    private fun prevWordBoundary(text: CharSequence, index: Int): Int {
      var i = index.coerceIn(0, text.length)
      while (i > 0 && text[i - 1].isWhitespace()) i--
      while (i > 0 && !text[i - 1].isWhitespace()) i--
      return i
    }

    private fun nextLineBoundary(text: CharSequence, index: Int): Int {
      var i = index.coerceIn(0, text.length)
      if (i >= text.length) return text.length
      while (i < text.length && text[i] != '\n') i++
      if (i < text.length && text[i] == '\n') i++
      return i
    }

    private fun prevLineBoundary(text: CharSequence, index: Int): Int {
      var i = index.coerceIn(0, text.length)
      if (i <= 0) return 0
      if (text[i - 1] == '\n') i--
      while (i > 0 && text[i - 1] != '\n') i--
      return i
    }

    private fun nextParagraphBoundary(text: CharSequence, index: Int): Int {
      var i = index.coerceIn(0, text.length)
      while (i < text.length && text[i] == '\n') i++
      while (i < text.length) {
        if (text[i] == '\n' && (i + 1 >= text.length || text[i + 1] == '\n')) {
          while (i < text.length && text[i] == '\n') i++
          return i
        }
        i++
      }
      return text.length
    }

    private fun prevParagraphBoundary(text: CharSequence, index: Int): Int {
      var i = index.coerceIn(0, text.length)
      while (i > 0 && text[i - 1] == '\n') i--
      while (i > 0) {
        if (text[i - 1] == '\n' && (i - 1 == 0 || text[i - 2] == '\n')) {
          return i
        }
        i--
      }
      return 0
    }
  }
}
