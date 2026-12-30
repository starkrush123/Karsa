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

import android.content.Context
import android.os.Bundle
import androidx.core.content.edit
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.soundthemes.SoundThemes
import com.google.android.accessibility.talkback.soundthemes.SpatialAudio
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.VoiceProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsAssistantApplierTest {
  private lateinit var context: Context

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    SharedPreferencesUtils.getSharedPreferences(context).edit(commit = true) { clear() }
  }

  @Test
  fun appliesBooleanListMultiSelectAndUndoesCleanly() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val catalog =
      listOf(
        SettingDescriptor(
          key = "test_bool",
          title = "Hints",
          summary = null,
          path = emptyList(),
          screen = "s",
          args = Bundle(),
          kind = SettingKind.BOOLEAN,
        ),
        SettingDescriptor(
          key = "test_list",
          title = "Direction",
          summary = null,
          path = emptyList(),
          screen = "s",
          args = Bundle(),
          kind = SettingKind.LIST,
          choices = listOf("above" to "Read above", "below" to "Read below"),
        ),
        SettingDescriptor(
          key = "test_multi",
          title = "Items",
          summary = null,
          path = emptyList(),
          screen = "s",
          args = Bundle(),
          kind = SettingKind.MULTI_SELECT,
          choices = listOf("a" to "Alpha", "b" to "Beta"),
        ),
      )
    prefs.edit(commit = true) {
      putString("test_list", "above")
    }

    val response =
      AssistantResponse(
        reply = "Updated.",
        changes =
          listOf(
            AssistantChange("test_bool", true),
            AssistantChange("test_list", "Read below"),
            AssistantChange("test_multi", listOf("a", "Beta")),
          ),
      )
    val result = SettingsAssistantApplier.apply(context, response, catalog)
    assertEquals(3, result.applied.size)
    assertTrue(prefs.getBoolean("test_bool", false))
    assertEquals("below", prefs.getString("test_list", null))
    assertEquals(setOf("a", "b"), prefs.getStringSet("test_multi", emptySet()))
    assertNotNull(result.undoSnapshot)

    SettingsAssistantApplier.undo(context, result.undoSnapshot!!)
    assertFalse(prefs.contains("test_bool"))
    assertEquals("above", prefs.getString("test_list", null))
    assertFalse(prefs.contains("test_multi"))
  }

  @Test
  fun updatesSpeechRateWithAndWithoutActiveVoiceProfileAndClampsRange() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val rateKey = context.getString(R.string.pref_speech_rate_seekbar_key_int)
    val rateStrKey = context.getString(R.string.pref_speech_rate_key)
    val catalog =
      listOf(
        SettingDescriptor(
          key = rateKey,
          title = "Speech rate",
          summary = null,
          path = listOf("Speech"),
          screen = "s",
          args = Bundle(),
          kind = SettingKind.INT_RANGE,
          min = 10,
          max = 600,
          step = 5,
        )
      )

    // Without active voice profile: updates both int and string keys and clamps max.
    val res1 =
      SettingsAssistantApplier.apply(
        context,
        AssistantResponse("ok", listOf(AssistantChange(rateKey, 999))),
        catalog,
      )
    assertEquals(600, prefs.getInt(rateKey, 0))
    assertEquals("6.0", prefs.getString(rateStrKey, null))
    SettingsAssistantApplier.undo(context, res1.undoSnapshot!!)
    assertFalse(prefs.contains(rateKey))
    assertFalse(prefs.contains(rateStrKey))

    // With active voice profile: updates profile rate key only.
    prefs.edit(commit = true) {
      putString(VoiceProfiles.PREF_IDS, "custom1")
      putString(VoiceProfiles.PREF_ACTIVE, "custom1")
    }
    val res2 =
      SettingsAssistantApplier.apply(
        context,
        AssistantResponse("ok", listOf(AssistantChange(rateKey, 150))),
        catalog,
      )
    val profileRateKey = VoiceProfiles.key("custom1", VoiceProfiles.RATE)
    assertEquals("1.5", prefs.getString(profileRateKey, null))
    SettingsAssistantApplier.undo(context, res2.undoSnapshot!!)
    assertFalse(prefs.contains(profileRateKey))
  }

  @Test
  fun blocksSecretsAndOpenOnlySettingsAndReturnsOpenDescriptor() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val catalog =
      listOf(
        SettingDescriptor(
          key = "pref_gemini_api_key",
          title = "API key",
          summary = null,
          path = emptyList(),
          screen = "s",
          args = Bundle(),
          kind = SettingKind.TEXT,
        ),
        SettingDescriptor(
          key = "pref_system_tts_settings_key",
          title = "TTS settings",
          summary = null,
          path = listOf("Speech"),
          screen = "s",
          args = Bundle(),
          kind = SettingKind.OPEN_ONLY,
        ),
      )
    val result =
      SettingsAssistantApplier.apply(
        context,
        AssistantResponse(
          reply = "Open TTS settings.",
          changes =
            listOf(
              AssistantChange("pref_gemini_api_key", "bad"),
              AssistantChange("pref_system_tts_settings_key", true),
            ),
          openKey = "pref_system_tts_settings_key",
        ),
        catalog,
      )
    assertTrue(result.applied.isEmpty())
    assertNull(prefs.getString("pref_gemini_api_key", null))
    assertEquals("pref_system_tts_settings_key", result.openDescriptor?.key)
  }

  @Test
  fun switchesSoundThemeAndUndoes() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val installed = SoundThemes.installed(context)
    val catalog =
      listOf(
        SettingDescriptor(
          key = SettingsAssistantRetriever.KEY_SOUND_THEME,
          title = "Sound theme",
          summary = null,
          path = listOf("Sound"),
          screen = "s",
          args = Bundle(),
          kind = SettingKind.LIST,
          choices = installed.map { it.id to it.manifest.name },
          isVirtual = true,
        )
      )
    prefs.edit(commit = true) { putBoolean(SpatialAudio.PREF_3D, true) }
    val before = SoundThemes.activeId(prefs)
    val target = installed.first { it.id != before }.id
    val result =
      SettingsAssistantApplier.apply(
        context,
        AssistantResponse("Switched theme.", listOf(AssistantChange(SettingsAssistantRetriever.KEY_SOUND_THEME, target))),
        catalog,
      )
    assertEquals(target, SoundThemes.activeId(prefs))
    assertTrue(SpatialAudio.isEnabled(prefs))
    assertNotNull(result.undoSnapshot)
    SettingsAssistantApplier.undo(context, result.undoSnapshot!!)
    assertEquals(before, SoundThemes.activeId(prefs))
    assertTrue(SpatialAudio.isEnabled(prefs))
  }
}
