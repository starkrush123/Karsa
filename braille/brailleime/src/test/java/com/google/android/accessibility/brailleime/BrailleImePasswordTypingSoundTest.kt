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
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.google.android.accessibility.braille.common.BrailleCommonTalkBackSpeaker
import com.google.android.accessibility.braille.common.BrailleCommonUtils
import com.google.android.accessibility.braille.common.BrailleUserPreferences
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleCommon
import com.google.android.accessibility.utils.OwnKeyboards
import com.google.android.accessibility.utils.output.FeedbackController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrailleImePasswordTypingSoundTest {
  private lateinit var context: Context
  private var passwordSoundCalls = 0
  private var lastEvenIfSoundsOff = false
  private var lastWithHaptic = true
  private var passwordSoundResult = true

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    OwnKeyboards.resetBraillePasswordSoundForTesting()
    passwordSoundCalls = 0
    lastEvenIfSoundsOff = false
    lastWithHaptic = true
    passwordSoundResult = true
    BrailleCommonTalkBackSpeaker.getInstance()
      .initialize(
        object : TalkBackForBrailleCommon {
          override fun speak(charSequence: CharSequence?, delayMs: Int, speakOptions: SpeakOptions?) {}

          override fun speakTyped(text: CharSequence?) {}

          override fun playPasswordTypingSound(
            evenIfSoundsOff: Boolean,
            withHaptic: Boolean,
          ): Boolean {
            passwordSoundCalls++
            lastEvenIfSoundsOff = evenIfSoundsOff
            lastWithHaptic = withHaptic
            return passwordSoundResult
          }

          override fun getFeedBackController(): FeedbackController? = null
        }
      )
  }

  @After
  fun tearDown() {
    OwnKeyboards.resetBraillePasswordSoundForTesting()
    BrailleCommonTalkBackSpeaker.getInstance().initialize(null)
  }

  @Test
  fun maskedPasswordCharacterAndSpaceUsePasswordSoundInsteadOfRegularBrailleSound() {
    BrailleUserPreferences.writeTypingSounds(context, true)

    assertTrue(
      BrailleImeTypingSounds.play(context, BrailleImeTypingSounds.Key.CHARACTER, maskedPassword = true)
    )
    assertEquals(1, passwordSoundCalls)
    assertTrue(lastEvenIfSoundsOff)
    assertFalse(lastWithHaptic)
    assertTrue(OwnKeyboards.hadRecentBraillePasswordSound(SystemClock.uptimeMillis()))

    OwnKeyboards.resetBraillePasswordSoundForTesting()
    assertTrue(
      BrailleImeTypingSounds.play(context, BrailleImeTypingSounds.Key.SPACE, maskedPassword = true)
    )
    assertEquals(2, passwordSoundCalls)
    assertTrue(lastEvenIfSoundsOff)
    assertFalse(lastWithHaptic)
    assertTrue(OwnKeyboards.hadRecentBraillePasswordSound(SystemClock.uptimeMillis()))
  }

  @Test
  fun maskedPasswordStillUsesPasswordSoundWhenBrailleTypingSoundsOff() {
    BrailleUserPreferences.writeTypingSounds(context, false)

    assertTrue(
      BrailleImeTypingSounds.play(context, BrailleImeTypingSounds.Key.CHARACTER, maskedPassword = true)
    )
    assertEquals(1, passwordSoundCalls)
    assertFalse(lastEvenIfSoundsOff)
    assertFalse(lastWithHaptic)
    assertTrue(OwnKeyboards.hadRecentBraillePasswordSound(SystemClock.uptimeMillis()))
  }

  @Test
  fun maskedPasswordReturnsFalseWithoutMarkingWhenPasswordSoundCannotPlay() {
    BrailleUserPreferences.writeTypingSounds(context, true)
    passwordSoundResult = false

    assertFalse(
      BrailleImeTypingSounds.play(context, BrailleImeTypingSounds.Key.CHARACTER, maskedPassword = true)
    )
    assertEquals(1, passwordSoundCalls)
    assertFalse(OwnKeyboards.hadRecentBraillePasswordSound(SystemClock.uptimeMillis()))
  }

  @Test
  fun maskedPasswordDeleteAndNewLineKeepRegularBrailleTypingSounds() {
    BrailleUserPreferences.writeTypingSounds(context, true)

    assertTrue(
      BrailleImeTypingSounds.play(context, BrailleImeTypingSounds.Key.DELETE, maskedPassword = true)
    )
    assertTrue(
      BrailleImeTypingSounds.play(context, BrailleImeTypingSounds.Key.NEW_LINE, maskedPassword = true)
    )
    assertEquals(0, passwordSoundCalls)
    assertFalse(OwnKeyboards.hadRecentBraillePasswordSound(SystemClock.uptimeMillis()))
  }

  @Test
  fun isMaskedPasswordFieldExcludesVisiblePasswords() {
    val maskedText =
      EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      }
    val maskedWeb =
      EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
      }
    val maskedPin =
      EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
      }
    val visiblePassword =
      EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
      }
    val plainText = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }

    assertTrue(BrailleCommonUtils.isMaskedPasswordField(maskedText))
    assertTrue(BrailleCommonUtils.isMaskedPasswordField(maskedWeb))
    assertTrue(BrailleCommonUtils.isMaskedPasswordField(maskedPin))
    assertFalse(BrailleCommonUtils.isMaskedPasswordField(visiblePassword))
    assertFalse(BrailleCommonUtils.isMaskedPasswordField(plainText))
    assertFalse(BrailleCommonUtils.isMaskedPasswordField(null))
  }

  @Test
  fun typingSoundsDefaultIsOnAndMigrationRunsOnce() {
    val prefs =
      BrailleUserPreferences.getSharedPreferences(
        context,
        BrailleUserPreferences.BRAILLE_SHARED_PREFS_FILENAME,
      )
    prefs.edit().clear().commit()
    assertTrue(BrailleUserPreferences.readTypingSounds(context))

    // Simulate an existing user with the old off value saved before migration ran.
    prefs
      .edit()
      .clear()
      .putBoolean(
        context.getString(
          com.google.android.accessibility.braille.common.R.string.pref_brailleime_typing_sounds
        ),
        false,
      )
      .commit()
    assertTrue(BrailleUserPreferences.readTypingSounds(context))

    BrailleUserPreferences.writeTypingSounds(context, false)
    assertFalse(BrailleUserPreferences.readTypingSounds(context))
  }
}
