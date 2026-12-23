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

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LowLatencyAudioRateBoostTest {

  @Test
  fun sonicPrebufferMs_scalesAndClamps() {
    assertEquals(0, LowLatencyAudio.sonicPrebufferMs(1.0f))
    assertEquals(0, LowLatencyAudio.sonicPrebufferMs(0.5f))
    assertEquals(0, LowLatencyAudio.sonicPrebufferMs(Float.NaN))
    assertEquals(60, LowLatencyAudio.sonicPrebufferMs(1.25f))
    assertEquals(80, LowLatencyAudio.sonicPrebufferMs(2.0f))
    assertEquals(240, LowLatencyAudio.sonicPrebufferMs(4.0f))
    assertEquals(250, LowLatencyAudio.sonicPrebufferMs(6.0f))
  }

  @Test
  fun buildSpeechPieces_withRateBoost_capsEveryChunkAtMaxChunk() {
    val sentence = "This is a sample paragraph with phone number 081234567890 for speech testing. "
    val longText = sentence.repeat(14)
    assertTrue(longText.length > 1000)

    val pieces =
      FailoverTextToSpeech.buildSpeechPieces(
        longText,
        Locale.US,
        /* incomingPauseMs= */ 0,
        /* itemPauseMs= */ 20,
        /* groupLongNumbers= */ true,
        /* slowDownNumbers= */ true,
        /* splitPhrases= */ false,
        /* splitForRateBoost= */ true,
      )
    assertTrue(pieces.size > 1)
    for (piece in pieces) {
      assertTrue(
        "Chunk exceeded MAX_CHUNK (${piece.text.length}): ${piece.text}",
        piece.text.length <= SpeechChunker.MAX_CHUNK,
      )
    }
    assertTrue(pieces.any { it.pauseBeforeMs == 20 })
    assertTrue(pieces.any { it.isNumber })
    assertTrue(pieces.any { !it.isNumber })
  }
}
