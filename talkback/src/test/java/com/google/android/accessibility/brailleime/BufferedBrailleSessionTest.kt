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

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnectionWrapper
import com.google.android.accessibility.braille.common.BrailleUserPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BufferedBrailleSessionTest {

  private class FakeRealInputConnection(
    initialText: String,
    var selStart: Int = initialText.length,
    var selEnd: Int = initialText.length,
    private val supportExtractedText: Boolean = true,
  ) : InputConnectionWrapper(null, true) {
    val text = StringBuilder(initialText)
    var batchEdits = 0
    var activeBatchDepth = 0
    var commitCalls = 0
    var deleteCalls = 0
    var selectionCalls = 0

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
      if (!supportExtractedText) return null
      return ExtractedText().apply {
        text = this@FakeRealInputConnection.text.toString()
        startOffset = 0
        selectionStart = selStart
        selectionEnd = selEnd
      }
    }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence =
      text.substring((selStart - n).coerceAtLeast(0), selStart)

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence =
      text.substring(selEnd, (selEnd + n).coerceAtMost(text.length))

    override fun getSelectedText(flags: Int): CharSequence? =
      if (selStart < selEnd) text.substring(selStart, selEnd) else null

    override fun beginBatchEdit(): Boolean {
      batchEdits++
      activeBatchDepth++
      return true
    }

    override fun endBatchEdit(): Boolean {
      activeBatchDepth--
      return activeBatchDepth > 0
    }

    override fun finishComposingText(): Boolean = true

    override fun setSelection(start: Int, end: Int): Boolean {
      selectionCalls++
      selStart = start.coerceIn(0, text.length)
      selEnd = end.coerceIn(selStart, text.length)
      return true
    }

    override fun commitText(newText: CharSequence?, newCursorPosition: Int): Boolean {
      commitCalls++
      val incoming = newText?.toString().orEmpty()
      text.replace(selStart, selEnd, incoming)
      val cursor =
        if (newCursorPosition > 0) selStart + incoming.length + newCursorPosition - 1
        else selStart + newCursorPosition
      selStart = cursor.coerceIn(0, text.length)
      selEnd = selStart
      return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
      deleteCalls++
      val afterEnd = (selEnd + afterLength).coerceAtMost(text.length)
      text.delete(selEnd, afterEnd)
      val beforeStart = (selStart - beforeLength).coerceAtLeast(0)
      text.delete(beforeStart, selStart)
      val delta = selStart - beforeStart
      selStart -= delta
      selEnd -= delta
      return true
    }
  }

  @Test
  fun bufferedTypingPreference_defaultsOff() {
    val context = RuntimeEnvironment.getApplication()
    assertFalse(BrailleUserPreferences.readBufferedTyping(context))
  }

  @Test
  fun syncsCursorMidText_buffersLocallyWithZeroRealIpc_andFlushesMinimalDiff() {
    val realIc = FakeRealInputConnection("Halo dunia", selStart = 5, selEnd = 5)
    val info = EditorInfo().apply {
      inputType = InputType.TYPE_CLASS_TEXT
      initialSelStart = 5
      initialSelEnd = 5
    }
    val session = BufferedBrailleSession()
    session.syncFromField(realIc, info, null)

    val ic = session.getInputConnection()
    session.beginOperation()
    ic.setComposingText("b", 1)
    assertEquals("b", session.consumeOperationDiff().inserted)

    session.beginOperation()
    ic.setComposingText("baru", 1)
    assertEquals("aru", session.consumeOperationDiff().inserted)

    session.beginOperation()
    ic.finishComposingText()
    ic.commitText(" ", 1)
    val spaceDiff = session.consumeOperationDiff()
    assertEquals(" ", spaceDiff.inserted)
    assertEquals("baru", spaceDiff.completedWord)

    // Real InputConnection has not been mutated while typing.
    assertEquals("Halo dunia", realIc.text.toString())
    assertEquals(0, realIc.commitCalls)

    assertTrue(session.flushTo(realIc))
    assertEquals("Halo baru dunia", realIc.text.toString())
    assertEquals(10, realIc.selStart)
    assertEquals(10, realIc.selEnd)
    assertEquals(1, realIc.batchEdits)
    assertEquals(0, realIc.activeBatchDepth)
    assertFalse(session.isDirty())
    // Second flush is an idempotent no-op.
    assertFalse(session.flushTo(realIc))
  }

  @Test
  fun localCursorNavigation_movesByCharacterWordAndLineAndAppliesEditsAtSyncedPosition() {
    val realIc = FakeRealInputConnection("satu dua\ntiga", selStart = 0, selEnd = 0)
    val info = EditorInfo().apply {
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
      initialSelStart = 0
      initialSelEnd = 0
    }
    val session = BufferedBrailleSession()
    session.syncFromField(realIc, info, null)

    val wordMove = session.moveCursor(BufferedBrailleSession.MoveUnit.WORD, forward = true)
    assertTrue(wordMove.moved)
    assertEquals("satu ", wordMove.spokenText)
    assertEquals(5, session.getSelectionStart())

    val charMove = session.moveCursor(BufferedBrailleSession.MoveUnit.CHARACTER, forward = true)
    assertTrue(charMove.moved)
    assertEquals("d", charMove.spokenText)
    assertEquals(6, session.getSelectionStart())

    // Delete 'd' via KeyEvent and type 'D'.
    session.beginOperation()
    session.getInputConnection().sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
    session.getInputConnection().sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
    assertEquals("d", session.consumeOperationDiff().deleted)

    session.getInputConnection().commitText("D", 1)
    assertTrue(session.flushTo(realIc))
    assertEquals("satu Dua\ntiga", realIc.text.toString())
    assertEquals(6, realIc.selStart)
  }

  @Test
  fun externalSelectionUpdate_keepsCleanBufferSyncedWithKarsaCursor() {
    val realIc = FakeRealInputConnection("abcdef", selStart = 1, selEnd = 1)
    val info = EditorInfo().apply {
      inputType = InputType.TYPE_CLASS_TEXT
      initialSelStart = 1
      initialSelEnd = 1
    }
    val session = BufferedBrailleSession()
    session.syncFromField(realIc, info, null)

    session.onExternalSelectionUpdated(4, 4)
    assertEquals(4, session.getSelectionStart())
    session.getInputConnection().commitText("X", 1)
    assertTrue(session.flushTo(realIc))
    assertEquals("abcdXef", realIc.text.toString())
    assertEquals(5, realIc.selStart)
  }

  @Test
  fun surroundingFallback_worksWhenExtractedTextReturnsNull() {
    val realIc =
      FakeRealInputConnection(
        "karsa braille",
        selStart = 6,
        selEnd = 6,
        supportExtractedText = false,
      )
    val info = EditorInfo().apply {
      inputType = InputType.TYPE_CLASS_TEXT
      initialSelStart = 6
      initialSelEnd = 6
    }
    val session = BufferedBrailleSession()
    session.syncFromField(realIc, info, null)

    session.getInputConnection().commitText("cepat ", 1)
    assertTrue(session.flushTo(realIc))
    assertEquals("karsa cepat braille", realIc.text.toString())
    assertEquals(12, realIc.selStart)
  }

  @Test
  fun passwordField_usesDeltaPasswordModeAndClearsMemoryAfterFlush() {
    val realIc = FakeRealInputConnection("secret", selStart = 6, selEnd = 6)
    val info = EditorInfo().apply {
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      initialSelStart = 6
      initialSelEnd = 6
    }
    val session = BufferedBrailleSession()
    session.syncFromField(realIc, info, null)

    assertEquals(BufferedBrailleSession.Mode.DELTA_PASSWORD, session.getMode())
    assertEquals("", session.getCurrentText())

    session.beginOperation()
    session.getInputConnection().commitText("1", 1)
    val diff = session.consumeOperationDiff()
    assertTrue(diff.passwordMode)
    assertEquals("1", diff.inserted)

    assertTrue(session.flushTo(realIc))
    assertEquals("secret1", realIc.text.toString())
    assertEquals("", session.getCurrentText())
    assertFalse(session.isDirty())
  }
}
