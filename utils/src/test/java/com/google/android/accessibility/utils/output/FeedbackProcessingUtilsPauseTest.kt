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

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.LocaleSpan
import com.google.android.accessibility.utils.StringBuilderUtils
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeedbackProcessingUtilsPauseTest {
  private lateinit var context: Context

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    LanguageSwitch.setVoiceLanguage(Locale.US)
  }

  private fun generate(text: CharSequence, separatorPauseMs: Int): FeedbackItem =
    FeedbackProcessingUtils.generateFeedbackItemFromInput(
      context,
      text,
      /* usePunctuation= */ false,
      SpeechControllerImpl.InlineFormattingHistory(""),
      TextFormattingUtils.OPTION_NONE,
      TextFormattingUtils.FEEDBACK_MODE_NONE,
      /* removeUnnecessarySpans= */ true,
      /* earcons= */ null,
      /* haptics= */ null,
      /* flags= */ 0,
      SpeechController.UTTERANCE_GROUP_DEFAULT,
      /* speechParams= */ null,
      /* nonSpeechParams= */ null,
      /* eventId= */ null,
      separatorPauseMs,
    )

  @Test
  fun splitsIdentifierSeparatedPartsWithPauseAndPreservesAggregateText() {
    val joined = SpannableStringBuilder()
    StringBuilderUtils.appendWithSeparator(joined, /* wrapSeparatorWithIdentifierSpan= */ true, "OK", "Button", "Disabled")

    val item = generate(joined, separatorPauseMs = 50)
    assertEquals(3, item.fragments.size)
    assertEquals("OK", item.fragments[0].text.toString())
    assertEquals(0, item.fragments[0].pauseBeforeMs)
    assertEquals("Button", item.fragments[1].text.toString())
    assertEquals(50, item.fragments[1].pauseBeforeMs)
    assertEquals("Disabled", item.fragments[2].text.toString())
    assertEquals(50, item.fragments[2].pauseBeforeMs)
    assertEquals("OK, Button, Disabled", item.aggregateText.toString())
  }

  @Test
  fun zeroPauseKeepsSingleCommaSeparatedFragment() {
    val joined = SpannableStringBuilder()
    StringBuilderUtils.appendWithSeparator(joined, /* wrapSeparatorWithIdentifierSpan= */ true, "OK", "Button")

    val item = generate(joined, separatorPauseMs = 0)
    assertEquals(1, item.fragments.size)
    assertEquals("OK, Button", item.fragments[0].text.toString())
    assertEquals(0, item.fragments[0].pauseBeforeMs)
  }

  @Test
  fun plainSpaceWithoutIdentifierSpanIsNotSplit() {
    val item = generate("OK Button", separatorPauseMs = 50)
    assertEquals(1, item.fragments.size)
    assertEquals("OK Button", item.fragments[0].text.toString())
    assertEquals(0, item.fragments[0].pauseBeforeMs)
  }

  @Test
  fun localeSpanTransitionAtSeparatorPreservesPause() {
    val joined = SpannableStringBuilder("OK")
    joined.setSpan(LocaleSpan(Locale.US), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    StringBuilderUtils.appendWithSeparator(joined, /* wrapSeparatorWithIdentifierSpan= */ true, "Tombol")

    val item = generate(joined, separatorPauseMs = 75)
    assertEquals(2, item.fragments.size)
    assertEquals("OK", item.fragments[0].text.toString())
    assertEquals(0, item.fragments[0].pauseBeforeMs)
    assertEquals("Tombol", item.fragments[1].text.toString())
    assertEquals(75, item.fragments[1].pauseBeforeMs)
  }

  @Test
  fun pitchSpanBeforeSeparatorAppliesLowerPitchAndPreservesPause() {
    val joined = SpannableStringBuilder(PitchSpan.wrap("Toolbar"))
    StringBuilderUtils.appendWithSeparator(joined, /* wrapSeparatorWithIdentifierSpan= */ true, "Back")

    val item = generate(joined, separatorPauseMs = 40)
    assertEquals(2, item.fragments.size)
    assertEquals("Toolbar", item.fragments[0].text.toString())
    assertEquals(
      PitchSpan.LOWER_PITCH,
      item.fragments[0].speechParams.getFloat(FailoverTextToSpeech.SpeechParam.PITCH, 1f),
      0.001f,
    )
    assertEquals(0, item.fragments[0].pauseBeforeMs)
    assertEquals("Back", item.fragments[1].text.toString())
    assertEquals(
      1f,
      item.fragments[1].speechParams.getFloat(FailoverTextToSpeech.SpeechParam.PITCH, 1f),
      0.001f,
    )
    assertEquals(40, item.fragments[1].pauseBeforeMs)
  }

  @Test
  fun pitchSpanAfterSeparatorAppliesLowerPitchAndPreservesPause() {
    val joined = SpannableStringBuilder("Activate")
    StringBuilderUtils.appendWithSeparator(
      joined,
      /* wrapSeparatorWithIdentifierSpan= */ true,
      PitchSpan.wrap("default"),
    )

    val item = generate(joined, separatorPauseMs = 40)
    assertEquals(2, item.fragments.size)
    assertEquals("Activate", item.fragments[0].text.toString())
    assertEquals(
      1f,
      item.fragments[0].speechParams.getFloat(FailoverTextToSpeech.SpeechParam.PITCH, 1f),
      0.001f,
    )
    assertEquals(0, item.fragments[0].pauseBeforeMs)
    assertEquals("default", item.fragments[1].text.toString())
    assertEquals(
      PitchSpan.LOWER_PITCH,
      item.fragments[1].speechParams.getFloat(FailoverTextToSpeech.SpeechParam.PITCH, 1f),
      0.001f,
    )
    assertEquals(40, item.fragments[1].pauseBeforeMs)
  }

  @Test
  fun computePauseFramesSubtractsElapsedTimeSincePreviousStream() {
    assertEquals(1440L, LowLatencyAudio.computePauseFrames(50, 1000L, 1020L, 48000))
    assertEquals(0L, LowLatencyAudio.computePauseFrames(50, 1000L, 1060L, 48000))
    assertEquals(2400L, LowLatencyAudio.computePauseFrames(50, 0L, 1000L, 48000))
    assertEquals(0L, LowLatencyAudio.computePauseFrames(0, 1000L, 1005L, 48000))
  }
}
