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
import com.google.android.accessibility.talkback.commands.CommandMenus
import com.google.android.accessibility.talkback.commands.Commands
import com.google.android.accessibility.talkback.gesture.EdgeMenus
import com.google.android.accessibility.talkback.gesture.EdgeSwipeTracker.MenuEdge
import com.google.android.accessibility.talkback.karsaquicksettings.KarsaQuickSettingId
import com.google.android.accessibility.talkback.karsaquicksettings.KarsaQuickSettingsItems
import com.google.android.accessibility.talkback.preference.ItemOrder
import com.google.android.accessibility.talkback.quicksettings.QuickControl
import com.google.android.accessibility.talkback.quicksettings.QuickItem
import com.google.android.accessibility.talkback.quicksettings.QuickSettingsItems
import com.google.android.accessibility.talkback.selector.ReadingControlLists
import com.google.android.accessibility.talkback.selector.SelectorController
import com.google.android.accessibility.talkback.soundthemes.SoundThemes
import com.google.android.accessibility.talkback.soundthemes.SpatialAudio
import com.google.android.accessibility.utils.FormFactorUtils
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
    FormFactorUtils.initialize(context)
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

  @Test
  fun appliesAndUndoesReadingControlsAndKarsaMenuOps() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val defaultKeys = SelectorController.defaultOrderKeys(context)
    val targetControl = context.getString(R.string.pref_selector_text_entities_key)
    val beforeControls = ItemOrder.ordered(prefs, ItemOrder.READING_CONTROLS_KEY, defaultKeys)
    val commands = Commands.categories(context).flatMap { it.commands }.distinctBy { it.value }
    val firstCmd = commands[0].value
    val secondCmd = commands[1].value
    val beforeKarsa = CommandMenus.items(context, prefs, CommandMenus.KARSA_MENU)

    val result =
      SettingsAssistantApplier.apply(
        context,
        AssistantResponse(
          reply = "Updated reading controls and Karsa menu.",
          menuOps =
            listOf(
              MenuOperation(menu = "reading_controls", op = "add", item = targetControl, position = 1),
              MenuOperation(
                menu = "karsa_menu",
                op = "organize",
                tree =
                  listOf(
                    MenuTreeSpec.Submenu("Quick Tools", listOf(MenuTreeSpec.Item(firstCmd))),
                    MenuTreeSpec.Item(secondCmd),
                  ),
              ),
            ),
        ),
        emptyList(),
      )

    assertTrue(result.applied.isNotEmpty())
    assertNotNull(result.undoSnapshot)
    assertTrue(prefs.getBoolean(targetControl, false))
    assertEquals(targetControl, ItemOrder.ordered(prefs, ItemOrder.READING_CONTROLS_KEY, defaultKeys).first())
    val updatedKarsa = CommandMenus.items(context, prefs, CommandMenus.KARSA_MENU)
    assertEquals(2, updatedKarsa.size)
    val sub = updatedKarsa[0] as CommandMenus.Submenu
    assertEquals("Quick Tools", sub.name)
    assertEquals(listOf(CommandMenus.Command(firstCmd)), sub.children)
    assertEquals(CommandMenus.Command(secondCmd), updatedKarsa[1])

    SettingsAssistantApplier.undo(context, result.undoSnapshot!!)
    assertEquals(beforeControls, ItemOrder.ordered(prefs, ItemOrder.READING_CONTROLS_KEY, defaultKeys))
    assertEquals(beforeKarsa, CommandMenus.items(context, prefs, CommandMenus.KARSA_MENU))
  }

  @Test
  fun appliesAndUndoesReadingListsEdgeAndQuickSettingsOps() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val commands = Commands.categories(context).flatMap { it.commands }.distinctBy { it.value }
    val cmdA = commands[0].value
    val cmdB = commands[1].value
    val controlKey = context.getString(R.string.pref_selector_text_entities_key)
    val unassigned = context.getString(R.string.shortcut_value_unassigned)

    val beforeListCount = ReadingControlLists.read(prefs).size
    val beforeEdge = EdgeMenus.items(prefs, MenuEdge.LEFT, unassigned)
    val beforeKarsaQs = KarsaQuickSettingsItems.loadConfig(context, prefs)
    val beforeSysQs = QuickSettingsItems.saved(prefs)

    val result =
      SettingsAssistantApplier.apply(
        context,
        AssistantResponse(
          reply = "Updated lists and quick settings.",
          menuOps =
            listOf(
              MenuOperation(menu = "reading_control_list", op = "create_menu", name = "Work", items = listOf(controlKey)),
              MenuOperation(menu = "edge_left", op = "add", item = cmdA, position = 1),
              MenuOperation(menu = "edge_left", op = "add", item = cmdB, position = 1),
              MenuOperation(menu = "karsa_quick_settings", op = "move", item = KarsaQuickSettingId.HIDE_SCREEN.name, position = 1),
              MenuOperation(menu = "system_quick_settings", op = "move", item = QuickControl.AIRPLANE_MODE.name, position = 1),
            ),
        ),
        emptyList(),
      )

    assertNotNull(result.undoSnapshot)
    assertEquals(beforeListCount + 1, ReadingControlLists.read(prefs).size)
    assertEquals(listOf(cmdB, cmdA), EdgeMenus.items(prefs, MenuEdge.LEFT, unassigned).take(2))
    assertEquals(KarsaQuickSettingId.HIDE_SCREEN, KarsaQuickSettingsItems.loadConfig(context, prefs).first().id)
    assertEquals(QuickItem.Control(QuickControl.AIRPLANE_MODE), QuickSettingsItems.saved(prefs).first())

    SettingsAssistantApplier.undo(context, result.undoSnapshot!!)
    assertEquals(beforeListCount, ReadingControlLists.read(prefs).size)
    assertEquals(beforeEdge, EdgeMenus.items(prefs, MenuEdge.LEFT, unassigned))
    assertEquals(beforeKarsaQs, KarsaQuickSettingsItems.loadConfig(context, prefs))
    assertEquals(beforeSysQs, QuickSettingsItems.saved(prefs))
  }
}
