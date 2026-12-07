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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SentenceStreamBufferTest {
  @Test
  fun emitsCompletedSentencesIncrementallyAndFlushesTail() {
    val buffer = SentenceStreamBuffer()
    assertEquals(emptyList<String>(), buffer.append("A brown dog sits "))
    assertEquals(emptyList<String>(), buffer.append("on a wooden bench."))
    // Wait for whitespace after period so decimals and domains do not split prematurely.
    assertEquals(
      listOf("A brown dog sits on a wooden bench."),
      buffer.append(" Behind it is a green park"),
    )
    assertEquals(
      listOf("Behind it is a green park with tall trees!"),
      buffer.append(" with tall trees! Two people walk nearby"),
    )
    assertEquals("Two people walk nearby", buffer.flush())
    assertNull(buffer.flush())
    assertEquals(
      "A brown dog sits on a wooden bench. Behind it is a green park with tall trees! Two people walk nearby",
      buffer.fullText(),
    )
  }

  @Test
  fun doesNotSplitDecimalsAbbreviationsOrNumberedPrefixes() {
    val buffer = SentenceStreamBuffer()
    assertEquals(
      emptyList<String>(),
      buffer.append("1. Dr. Budi paid Rp. 3.14 at Jl. Sudirman"),
    )
    assertEquals(
      listOf("1. Dr. Budi paid Rp. 3.14 at Jl. Sudirman today."),
      buffer.append(" today. Next sentence"),
    )
    assertEquals("Next sentence", buffer.flush())
  }

  @Test
  fun emitsAtParagraphBreakAndCjkSentenceEnds() {
    val buffer = SentenceStreamBuffer()
    assertEquals(
      listOf("Header line", "Second paragraph."),
      buffer.append("Header line\n\nSecond paragraph. More"),
    )
    assertEquals("More", buffer.flush())

    val cjk = SentenceStreamBuffer()
    assertEquals(listOf("画面には猫が写っています。"), cjk.append("画面には猫が写っています。背景は白です"))
    assertEquals("背景は白です", cjk.flush())
  }
}
