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

  @Test
  fun parsesMenuOpsWithOrganizeTreeAndPosition() {
    val raw =
      """
      {
        "reply": "Reading controls and Karsa menu updated. You can undo anytime.",
        "menu_ops": [
          {"menu": "reading_controls", "op": "move", "item": "pref_selector_rate_key", "position": 1},
          {"menu": "karsa_menu", "op": "organize", "tree": [
            {"submenu": "Media", "items": ["play_pause", "next_track"]},
            {"item": "read_from_top"}
          ]}
        ]
      }
      """.trimIndent()
    val parsed = SettingsAssistantParser.parse(raw)
    assertEquals(2, parsed.menuOps.size)
    assertEquals("reading_controls", parsed.menuOps[0].menu)
    assertEquals("move", parsed.menuOps[0].op)
    assertEquals(1, parsed.menuOps[0].position)
    assertEquals("karsa_menu", parsed.menuOps[1].menu)
    assertEquals("organize", parsed.menuOps[1].op)
    assertEquals(2, parsed.menuOps[1].tree.size)
    val sub = parsed.menuOps[1].tree[0] as MenuTreeSpec.Submenu
    assertEquals("Media", sub.name)
    assertEquals(listOf(MenuTreeSpec.Item("play_pause"), MenuTreeSpec.Item("next_track")), sub.items)
  }
}
