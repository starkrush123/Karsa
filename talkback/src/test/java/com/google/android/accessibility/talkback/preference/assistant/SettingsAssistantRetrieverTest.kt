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

import android.os.Bundle
import com.google.android.accessibility.talkback.soundthemes.SpatialAudio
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
class SettingsAssistantRetrieverTest {

  @Test
  fun blocksSecretsCredentialsAndInternalState() {
    assertTrue(SettingsAssistantRetriever.isBlockedKey("pref_gemini_api_key"))
    assertTrue(SettingsAssistantRetriever.isBlockedKey("pref_ai_openai_api_key"))
    assertTrue(SettingsAssistantRetriever.isBlockedKey("pref_cloud_backup_key"))
    assertTrue(SettingsAssistantRetriever.isBlockedKey("pref_cloud_backup_include_secrets"))
    assertTrue(SettingsAssistantRetriever.isBlockedKey("pref_cloud_account_reset_password"))
    assertTrue(SettingsAssistantRetriever.isBlockedKey("remote_secret_token"))
    assertTrue(SettingsAssistantRetriever.isBlockedKey("migration_done"))
    assertTrue(SettingsAssistantRetriever.isBlockedKey(SpatialAudio.PREF_3D_MIGRATED_OFF))
    assertFalse(SettingsAssistantRetriever.isBlockedKey("pref_speak_password_characters"))
    assertFalse(SettingsAssistantRetriever.isBlockedKey("pref_ai_dictation"))
    assertFalse(SettingsAssistantRetriever.isBlockedKey("pref_ai_actions_included_key"))
    assertFalse(SettingsAssistantRetriever.isBlockedKey("pref_speech_rate_seekbar_key_int"))
    assertFalse(SettingsAssistantRetriever.isBlockedKey("pref_a11y_hints_key"))
    assertFalse(SettingsAssistantRetriever.isBlockedKey("pref_ai_settings_assistant_choice"))
  }

  @Test
  fun bm25RetrievesRelevantSettingUsingBilingualSynonymsAndTypos() {
    val catalog =
      listOf(
        SettingDescriptor(
          key = "pref_speech_rate_seekbar_key_int",
          title = "Speech rate",
          summary = "Adjust how fast Karsa speaks",
          path = listOf("Speech"),
          screen = "com.example.Speech",
          args = Bundle(),
          kind = SettingKind.INT_RANGE,
          min = 10,
          max = 600,
          step = 5,
        ),
        SettingDescriptor(
          key = "pref_vibration_key",
          title = "Vibration feedback",
          summary = "Vibrate on focus",
          path = listOf("Sound and vibration"),
          screen = "com.example.Sound",
          args = Bundle(),
          kind = SettingKind.BOOLEAN,
        ),
      )

    val byIndonesian = SettingsAssistantRetriever.retrieveSettings(catalog, "bikin bicara lebih pelan")
    assertEquals("pref_speech_rate_seekbar_key_int", byIndonesian.firstOrNull()?.key)

    val byTypo = SettingsAssistantRetriever.retrieveSettings(catalog, "vibrtaion")
    assertEquals("pref_vibration_key", byTypo.firstOrNull()?.key)
  }

  @Test
  fun parsesMarkdownGuideSectionsAndBuildsBoundedHistory() {
    val markdown =
      """
      ## Speech {#speech}
      Intro paragraph explaining speech options in Karsa clearly.

      ### Change speech rate {#speech-rate}
      Move the [Speech rate](#speech-rate) slider or use reading controls to speak slower or faster.
      """.trimIndent()
    val sections = SettingsAssistantRetriever.parseMarkdownSections("06-speech.md", markdown, limit = 10)
    assertEquals(2, sections.size)
    assertEquals("Change speech rate", sections[1].title)
    assertTrue(sections[1].body.contains("Speech rate slider"))

    val history =
      (1..12).flatMap { i ->
        listOf(
          AssistantMessage(id = i * 2L - 1, isUser = true, text = "Question $i ".repeat(20)),
          AssistantMessage(
            id = i * 2L,
            isUser = false,
            text = "Answer $i ".repeat(20),
            changes = listOf(AppliedChange("k$i", "Speech rate", "120%")),
          ),
        )
      }
    val formatted = SettingsAssistantRetriever.formatHistory(history)
    assertTrue(formatted.length <= 2_000)
    assertTrue(formatted.contains("[changed: Speech rate=120%]"))
    assertFalse(formatted.contains("Question 1 "))
  }

  @Test
  fun promptIncludesStyleRulesAndCompactContext() {
    val context = RuntimeEnvironment.getApplication()
    val descriptor =
      SettingDescriptor(
        key = "pref_a11y_hints_key",
        title = "Speak usage hints",
        summary = "Hints are spoken",
        path = listOf("Verbosity"),
        screen = "com.example.Verbosity",
        args = Bundle(),
        kind = SettingKind.BOOLEAN,
      )
    val prompt =
      SettingsAssistantRetriever.buildPrompt(
        context = context,
        query = "turn off hints",
        catalog = listOf(descriptor),
        matchedSettings = listOf(descriptor),
        matchedGuide = listOf(GuideSection("Verbosity", "Hints", "Turn off usage hints to hear less speech.")),
        history = emptyList(),
        allowLookup = true,
      )
    assertTrue(prompt.contains("Use ONE term only"))
    assertTrue(prompt.contains("parentheses ()"))
    assertTrue(prompt.contains("2 to 4 clear sentences"))
    assertTrue(prompt.contains("pref_a11y_hints_key|Speak usage hints|Verbosity|bool|"))
    assertTrue(prompt.contains("[Hints]"))
  }

  @Test
  fun promptIncludesMenuContextWhenQueryMentionsMenus() {
    val context = RuntimeEnvironment.getApplication()
    val prompt =
      SettingsAssistantRetriever.buildPrompt(
        context = context,
        query = "rapikan menu karsa dan reading controls",
        catalog = emptyList(),
        matchedSettings = emptyList(),
        matchedGuide = emptyList(),
        history = emptyList(),
        allowLookup = true,
      )
    assertTrue(prompt.contains("MENUS:"))
    assertTrue(prompt.contains("MENU reading_controls"))
    assertTrue(prompt.contains("MENU karsa_menu"))
    assertTrue(prompt.contains("menu_ops"))
  }
}
