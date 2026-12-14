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

import android.content.Context
import android.graphics.Region
import android.view.WindowManager
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.View
import com.google.android.accessibility.braille.common.BrailleCommonTalkBackSpeaker
import com.google.android.accessibility.braille.common.BrailleImeAction
import com.google.android.accessibility.braille.common.FeedbackManager
import com.google.android.accessibility.braille.common.ImeConnection
import com.google.android.accessibility.braille.common.translate.EditBuffer
import com.google.android.accessibility.braille.common.translate.EditBufferStub
import com.google.android.accessibility.braille.interfaces.BrailleImeForTalkBack
import com.google.android.accessibility.braille.interfaces.ScreenReaderActionPerformer.ScreenReaderAction
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleCommon
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleIme
import com.google.android.accessibility.utils.FocusFinder
import com.google.android.accessibility.utils.input.CursorGranularity
import com.google.android.accessibility.utils.output.FeedbackController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BufferedCursorMoveSoundTest {

  private lateinit var context: Context
  private var cursorSoundCount = 0
  private var outOfBoundsCount = 0
  private val spoken = mutableListOf<String>()

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    cursorSoundCount = 0
    outOfBoundsCount = 0
    spoken.clear()
    BrailleCommonTalkBackSpeaker.getInstance()
      .initialize(
        object : TalkBackForBrailleCommon {
          override fun speak(charSequence: CharSequence?, delayMs: Int, speakOptions: SpeakOptions?) {
            if (charSequence != null) spoken += charSequence.toString()
          }

          override fun speakTyped(text: CharSequence?) {}

          override fun playInsertionPointMovedSound() {
            cursorSoundCount++
          }

          override fun getFeedBackController(): FeedbackController? = null
        }
      )
  }

  @After
  fun tearDown() {
    BrailleCommonTalkBackSpeaker.getInstance().initialize(null)
  }

  @Test
  fun bufferedCursorNavigationPlaysCursorSoundOnlyWhenCursorMoves() {
    val session = BufferedBrailleSession()
    val editorInfo = EditorInfo()
    val realIc =
      object : BaseInputConnection(View(context), false) {
        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText =
          ExtractedText().apply {
            text = "hi ok"
            startOffset = 0
            selectionStart = 5
            selectionEnd = 5
          }
      }
    session.syncFromField(realIc, editorInfo, intArrayOf(5, 5))

    val feedbackManager =
      object : FeedbackManager(FeedbackController(context)) {
        override fun emitFeedback(type: Type) {
          if (type == Type.NAVIGATE_OUT_OF_BOUNDS) outOfBoundsCount++
        }
      }

    val editBuffer =
      object : EditBufferStub(context, null, BrailleCommonTalkBackSpeaker.getInstance()) {
        override fun hasHoldings(imeConnection: ImeConnection): Boolean = false

        override fun moveCursorForward(imeConnection: ImeConnection): Boolean = false

        override fun moveCursorBackward(imeConnection: ImeConnection): Boolean = false
      }

    val actor =
      BrailleImeActor(
        context,
        object : BrailleImeActor.Callback {
          override fun hideBrailleKeyboard() {}
          override fun switchToNextInputMethod() {}
          override fun showContextMenu() {}
          override fun performEditorAction() {}
          override fun submitText() {}
          override fun toggleOrientationLock() {}
          override fun switchToNextBrailleTable() {}
          override fun startEmojiSearch() {}
          override fun isConnectionValid(): Boolean = true
          override fun getImeConnection(): ImeConnection =
            ImeConnection(session.getInputConnection(), editorInfo, ImeConnection.AnnounceType.NORMAL)
          override fun getEditBuffer(): EditBuffer = editBuffer
          override fun getBufferedSession(): BufferedBrailleSession = session
        },
        fakeTalkBackForBrailleIme(),
        feedbackManager,
      )

    // At end of buffer: moving forward cannot move and plays out-of-bounds instead of cursor sound.
    actor.performAction(BrailleImeAction.MOVE_CURSOR_FORWARD)
    assertEquals(0, cursorSoundCount)
    assertEquals(1, outOfBoundsCount)

    // Moving backward by character plays cursor-moved sound.
    actor.performAction(BrailleImeAction.MOVE_CURSOR_BACKWARD)
    assertEquals(1, cursorSoundCount)
    assertEquals(1, outOfBoundsCount)

    // Moving by word backward and forward also plays cursor-moved sound.
    actor.performAction(BrailleImeAction.PREVIOUS_WORD)
    assertEquals(2, cursorSoundCount)
    actor.performAction(BrailleImeAction.NEXT_WORD)
    assertEquals(3, cursorSoundCount)

    // Jumping to beginning then trying to move backward again hits out-of-bounds cleanly.
    actor.performAction(BrailleImeAction.BEGINNING_OF_PAGE)
    assertEquals(4, cursorSoundCount)
    actor.performAction(BrailleImeAction.PREVIOUS_CHARACTER)
    assertEquals(4, cursorSoundCount)
    assertEquals(2, outOfBoundsCount)
  }

  private fun fakeTalkBackForBrailleIme(): TalkBackForBrailleIme =
    object : TalkBackForBrailleIme {
      override fun performAction(action: ScreenReaderAction, vararg arg: Any?): Boolean = true
      override fun focusInputField() {}
      override fun clickSendButton(sendWords: List<String>): Boolean = false
      override fun onBrailleImeActivated(disableEbt: Boolean, usePassThrough: Boolean, passThroughRegion: Region?) {}
      override fun onBrailleImeInactivated(usePassThrough: Boolean) {}
      override fun setInputMethodEnabled(): Boolean = true
      override fun getWindowManager(): WindowManager = context.getSystemService(WindowManager::class.java)
      override fun getServiceStatus(): TalkBackForBrailleIme.ServiceStatus = TalkBackForBrailleIme.ServiceStatus.ON
      override fun interruptSpeak() {}
      override fun disableSilenceOnProximity() {}
      override fun restoreSilenceOnProximity() {}
      override fun isContextMenuExist(): Boolean = false
      override fun isVibrationFeedbackEnabled(): Boolean = false
      override fun isUsageHintEnabled(): Boolean = false
      override fun shouldEchoBrailleCharacters(fromBrailleDisplay: Boolean): Boolean = true
      override fun shouldUseCharacterGranularity(): Boolean = true
      override fun getCurrentTextGranularity(): CursorGranularity = CursorGranularity.CHARACTER
      override fun isCurrentGranularityTypoCorrection(): Boolean = false
      override fun isHideScreenMode(): Boolean = false
      override fun resetGranularity() {}
      override fun getBrailleImeForTalkBackProvider(): TalkBackForBrailleIme.BrailleImeForTalkBackProvider? = null
      override fun setBrailleImeForTalkBack(brailleImeForTalkBack: BrailleImeForTalkBack?) {}
      override fun createFocusFinder(): FocusFinder? = null
      override fun showBrailleCommands(): Boolean = false
    }
}
