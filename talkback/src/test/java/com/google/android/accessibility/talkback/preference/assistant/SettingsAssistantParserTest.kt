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

package com.google.android.accessibility.talkback.preference.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsAssistantParserTest {

  @Test
  fun parsesCleanJsonWithChangesAndOpenKey() {
    val raw =
      """{"reply":"Speech rate set to 120%.","changes":[{"key":"pref_speech_rate_seekbar_key_int","value":120}],"open":"pref_speech_screen"}"""
    val parsed = SettingsAssistantParser.parse(raw)
    assertEquals("Speech rate set to 120%.", parsed.reply)
    assertEquals(1, parsed.changes.size)
    assertEquals("pref_speech_rate_seekbar_key_int", parsed.changes[0].key)
    assertEquals(120, parsed.changes[0].value)
    assertEquals("pref_speech_screen", parsed.openKey)
    assertTrue(parsed.lookupTerms.isEmpty())
  }

  @Test
  fun parsesFencedJsonAndLookupTerms() {
    val raw =
      """
      ```json
      {"reply":"","lookup":["torch","flashlight","senter"]}
      ```
      """.trimIndent()
    val parsed = SettingsAssistantParser.parse(raw)
    assertEquals(listOf("torch", "flashlight", "senter"), parsed.lookupTerms)
    assertNull(parsed.openKey)
  }

  @Test
  fun fallsBackToPlainTextWhenModelIgnoresJson() {
    val raw = "Open Speech settings to adjust voice pitch."
    val parsed = SettingsAssistantParser.parse(raw)
    assertEquals(raw, parsed.reply)
    assertTrue(parsed.changes.isEmpty())
  }
}
