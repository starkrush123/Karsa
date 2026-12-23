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

package com.google.android.accessibility.talkback.karsaquicksettings

import android.content.Context
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.LongNumberFormatter
import com.google.android.accessibility.utils.output.SpeechRateBoost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KarsaQuickSettingsItemsTest {

  private val context = RuntimeEnvironment.getApplication()
  private val prefs = context.getSharedPreferences("karsa_quick_settings_test", Context.MODE_PRIVATE)

  @After
  fun tearDown() {
    prefs.edit().clear().commit()
  }

  @Test
  fun defaultConfig_containsAllCatalogItemsWithCoreEnabled() {
    val config = KarsaQuickSettingsItems.defaultConfig()
    assertEquals(KarsaQuickSettingId.entries.size, config.size)
    assertEquals(13, config.count { it.enabled })
    assertEquals(KarsaQuickSettingId.SPEECH_RATE, config[0].id)
    assertEquals(KarsaQuickSettingId.RATE_BOOST, config[1].id)
    assertTrue(config[0].enabled)
    assertTrue(config[1].enabled)
    assertFalse(config.first { it.id == KarsaQuickSettingId.CAPITAL_LETTERS }.enabled)
  }

  @Test
  fun defaultConfigWithContext_keepsCoreFirstAndSortsOptionalByTitle() {
    val config = KarsaQuickSettingsItems.defaultConfig(context)
    assertEquals(KarsaQuickSettingId.entries.size, config.size)
    val core = config.take(13)
    assertTrue(core.all { it.enabled })
    val optionalTitles =
      config.drop(13).map { KarsaQuickSettingsItems.title(context, it.id) }
    assertEquals(optionalTitles.sortedWith(java.text.Collator.getInstance()), optionalTitles)
  }

  @Test
  fun isCustomizable_keepsServiceItemsWhenServiceIsNullAndHidesEmptyProfiles() {
    assertTrue(
      KarsaQuickSettingsItems.isCustomizable(context, prefs, null, KarsaQuickSettingId.HIDE_SCREEN)
    )
    assertTrue(
      KarsaQuickSettingsItems.isCustomizable(context, prefs, null, KarsaQuickSettingId.LANGUAGE)
    )
    assertFalse(
      KarsaQuickSettingsItems.isCustomizable(
        context,
        prefs,
        null,
        KarsaQuickSettingId.VOICE_PROFILE,
      )
    )
    assertTrue(
      KarsaQuickSettingsItems.isAvailable(context, prefs, null, KarsaQuickSettingId.RATE_BOOST)
    )
    assertEquals(
      null,
      KarsaQuickSettingsItems.disabledReason(context, prefs, null, KarsaQuickSettingId.RATE_BOOST),
    )
    prefs.edit().putBoolean(FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY, false).commit()
    assertTrue(
      KarsaQuickSettingsItems.isAvailable(context, prefs, null, KarsaQuickSettingId.RATE_BOOST)
    )
    assertTrue(
      KarsaQuickSettingsItems.isCustomizable(context, prefs, null, KarsaQuickSettingId.RATE_BOOST)
    )
    assertEquals(
      context.getString(R.string.summary_speech_rate_boost_needs_low_latency),
      KarsaQuickSettingsItems.disabledReason(context, prefs, null, KarsaQuickSettingId.RATE_BOOST),
    )
    assertFalse(
      KarsaQuickSettingsItems.step(context, prefs, null, KarsaQuickSettingId.RATE_BOOST, forward = true)
    )
    assertFalse(
      KarsaQuickSettingsItems.selectChoice(context, prefs, null, KarsaQuickSettingId.RATE_BOOST, 3)
    )
    assertEquals(1.0f, SpeechRateBoost.activeMultiplier(prefs), 0.0001f)
    prefs.edit().remove(FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY).commit()
    assertEquals(10, KarsaQuickSettingsItems.choices(context, prefs, null, KarsaQuickSettingId.RATE_BOOST).size)
    assertTrue(
      KarsaQuickSettingsItems.selectChoice(context, prefs, null, KarsaQuickSettingId.RATE_BOOST, 3)
    )
    assertEquals(2.0f, SpeechRateBoost.activeMultiplier(prefs), 0.0001f)
    assertEquals(
      "2x",
      KarsaQuickSettingsItems.valueLabel(context, prefs, null, KarsaQuickSettingId.RATE_BOOST),
    )
    assertTrue(
      KarsaQuickSettingsItems.step(context, prefs, null, KarsaQuickSettingId.RATE_BOOST, forward = true)
    )
    assertEquals(2.5f, SpeechRateBoost.activeMultiplier(prefs), 0.0001f)
  }

  @Test
  fun saveAndLoadConfig_preservesOrderEnabledFlagsAndAppendsMissingItems() {
    val custom =
      listOf(
        KarsaQuickSettingConfig(KarsaQuickSettingId.PUNCTUATION, true),
        KarsaQuickSettingConfig(KarsaQuickSettingId.SPEECH_RATE, false),
        KarsaQuickSettingConfig(KarsaQuickSettingId.ITEM_PAUSE, true),
      )
    KarsaQuickSettingsItems.saveConfig(prefs, custom)

    val loaded = KarsaQuickSettingsItems.loadConfig(prefs)
    assertEquals(KarsaQuickSettingId.entries.size, loaded.size)
    assertEquals(KarsaQuickSettingId.PUNCTUATION, loaded[0].id)
    assertTrue(loaded[0].enabled)
    assertEquals(KarsaQuickSettingId.SPEECH_RATE, loaded[1].id)
    assertFalse(loaded[1].enabled)
    assertEquals(KarsaQuickSettingId.RATE_BOOST, loaded[2].id)
    assertTrue(loaded[2].enabled)
    assertEquals(KarsaQuickSettingId.ITEM_PAUSE, loaded[3].id)
    assertTrue(loaded[3].enabled)

    KarsaQuickSettingsItems.resetConfig(prefs)
    assertEquals(KarsaQuickSettingsItems.defaultConfig(), KarsaQuickSettingsItems.loadConfig(prefs))
  }

  @Test
  fun migrateRateBoostOrder_movesRateBoostBelowSpeechRateOnceAndPreservesLaterReorder() {
    prefs
      .edit()
      .putString(
        KarsaQuickSettingsItems.PREF_CONFIG_KEY,
        "SPEECH_RATE:1,SPEECH_VOLUME:1,RATE_BOOST:1",
      )
      .commit()

    val migrated = KarsaQuickSettingsItems.loadConfig(prefs)
    assertEquals(KarsaQuickSettingId.SPEECH_RATE, migrated[0].id)
    assertEquals(KarsaQuickSettingId.RATE_BOOST, migrated[1].id)
    assertEquals(KarsaQuickSettingId.SPEECH_VOLUME, migrated[2].id)

    // A later user reorder must be preserved without re-migrating.
    KarsaQuickSettingsItems.saveConfig(
      prefs,
      listOf(
        KarsaQuickSettingConfig(KarsaQuickSettingId.SPEECH_RATE, true),
        KarsaQuickSettingConfig(KarsaQuickSettingId.SPEECH_VOLUME, true),
        KarsaQuickSettingConfig(KarsaQuickSettingId.RATE_BOOST, true),
      ),
    )
    val reordered = KarsaQuickSettingsItems.loadConfig(prefs)
    assertEquals(KarsaQuickSettingId.SPEECH_RATE, reordered[0].id)
    assertEquals(KarsaQuickSettingId.SPEECH_VOLUME, reordered[1].id)
    assertEquals(KarsaQuickSettingId.RATE_BOOST, reordered[2].id)
  }

  @Test
  fun parseConfig_ignoresUnknownAndDuplicateEntries() {
    val parsed =
      KarsaQuickSettingsItems.parseConfig("UNKNOWN_ITEM:1,AUDIO_DUCKING:0,AUDIO_DUCKING:1")
    assertEquals(KarsaQuickSettingId.entries.size, parsed.size)
    assertEquals(KarsaQuickSettingId.AUDIO_DUCKING, parsed[0].id)
    assertFalse(parsed[0].enabled)
  }

  @Test
  fun toggleSettings_stepAndToggleFlipState() {
    val initial =
      KarsaQuickSettingsItems.readToggle(context, prefs, null, KarsaQuickSettingId.AUDIO_DUCKING)
    assertTrue(
      KarsaQuickSettingsItems.step(
        context,
        prefs,
        null,
        KarsaQuickSettingId.AUDIO_DUCKING,
        forward = true,
      )
    )
    assertEquals(
      !initial,
      KarsaQuickSettingsItems.readToggle(context, prefs, null, KarsaQuickSettingId.AUDIO_DUCKING),
    )
    assertTrue(
      KarsaQuickSettingsItems.toggle(context, prefs, null, KarsaQuickSettingId.AUDIO_DUCKING)
    )
    assertEquals(
      initial,
      KarsaQuickSettingsItems.readToggle(context, prefs, null, KarsaQuickSettingId.AUDIO_DUCKING),
    )
  }

  @Test
  fun sliderSettings_stepClampAndFormatValues() {
    assertTrue(
      KarsaQuickSettingsItems.setSliderValue(context, prefs, KarsaQuickSettingId.ITEM_PAUSE, 40)
    )
    assertEquals(
      context.getString(R.string.template_milliseconds, 40),
      KarsaQuickSettingsItems.valueLabel(context, prefs, null, KarsaQuickSettingId.ITEM_PAUSE),
    )
    assertTrue(
      KarsaQuickSettingsItems.step(
        context,
        prefs,
        null,
        KarsaQuickSettingId.ITEM_PAUSE,
        forward = true,
      )
    )
    assertEquals(50, prefs.getInt(FailoverTextToSpeech.PREF_ITEM_PAUSE_MS_KEY, -1))
    assertTrue(
      KarsaQuickSettingsItems.setSliderValue(context, prefs, KarsaQuickSettingId.ITEM_PAUSE, 0)
    )
    assertEquals(
      context.getString(R.string.value_item_pause_off),
      KarsaQuickSettingsItems.valueLabel(context, prefs, null, KarsaQuickSettingId.ITEM_PAUSE),
    )
    // Clamped at lower bound.
    assertFalse(
      KarsaQuickSettingsItems.step(
        context,
        prefs,
        null,
        KarsaQuickSettingId.ITEM_PAUSE,
        forward = false,
      )
    )
  }

  @Test
  fun longNumberSettings_toggleAndChoicesUpdatePreferences() {
    val defaultConfig = KarsaQuickSettingsItems.defaultConfig()
    assertFalse(defaultConfig.first { it.id == KarsaQuickSettingId.LONG_NUMBER_DIGITS }.enabled)
    assertFalse(defaultConfig.first { it.id == KarsaQuickSettingId.NUMBER_SPEECH_RATE }.enabled)

    assertTrue(
      KarsaQuickSettingsItems.readToggle(
        context,
        prefs,
        null,
        KarsaQuickSettingId.LONG_NUMBER_DIGITS,
      )
    )
    assertTrue(
      KarsaQuickSettingsItems.toggle(context, prefs, null, KarsaQuickSettingId.LONG_NUMBER_DIGITS)
    )
    assertFalse(
      prefs.getBoolean(LongNumberFormatter.PREF_GROUP_LONG_NUMBERS_KEY, true)
    )

    val choices =
      KarsaQuickSettingsItems.choices(
        context,
        prefs,
        null,
        KarsaQuickSettingId.NUMBER_SPEECH_RATE,
      )
    assertEquals(11, choices.size)
    assertEquals(context.getString(R.string.value_off), choices[0].label)
    assertTrue(choices[0].selected)
    assertEquals(context.getString(R.string.tb_template_percent, "20"), choices[4].label)

    assertTrue(
      KarsaQuickSettingsItems.selectChoice(
        context,
        prefs,
        null,
        KarsaQuickSettingId.NUMBER_SPEECH_RATE,
        4,
      )
    )
    assertEquals(
      20,
      prefs.getInt(LongNumberFormatter.PREF_NUMBER_SPEECH_RATE_REDUCTION_KEY, -1),
    )
    assertTrue(
      KarsaQuickSettingsItems.step(
        context,
        prefs,
        null,
        KarsaQuickSettingId.NUMBER_SPEECH_RATE,
        forward = true,
      )
    )
    assertEquals(
      25,
      prefs.getInt(LongNumberFormatter.PREF_NUMBER_SPEECH_RATE_REDUCTION_KEY, -1),
    )
  }

  @Test
  fun choiceSettings_stepAndSelectChoiceUpdatePreference() {
    val choices =
      KarsaQuickSettingsItems.choices(context, prefs, null, KarsaQuickSettingId.PUNCTUATION)
    assertTrue(choices.size >= 3)
    val before =
      KarsaQuickSettingsItems.valueLabel(context, prefs, null, KarsaQuickSettingId.PUNCTUATION)
    assertTrue(
      KarsaQuickSettingsItems.step(
        context,
        prefs,
        null,
        KarsaQuickSettingId.PUNCTUATION,
        forward = true,
      )
    )
    val after =
      KarsaQuickSettingsItems.valueLabel(context, prefs, null, KarsaQuickSettingId.PUNCTUATION)
    assertNotEquals(before, after)

    assertTrue(
      KarsaQuickSettingsItems.selectChoice(
        context,
        prefs,
        null,
        KarsaQuickSettingId.PUNCTUATION,
        0,
      )
    )
    assertEquals(
      choices[0].label,
      KarsaQuickSettingsItems.valueLabel(context, prefs, null, KarsaQuickSettingId.PUNCTUATION),
    )
  }

  @Test
  fun filterItems_matchesTitleAndValueCaseInsensitively() {
    val items =
      listOf(
        KarsaQuickSettingId.SPEECH_RATE,
        KarsaQuickSettingId.AUDIO_DUCKING,
        KarsaQuickSettingId.PUNCTUATION,
      )
    val byTitle =
      KarsaQuickSettingsItems.filterItems(context, prefs, null, items, "punct")
    assertEquals(listOf(KarsaQuickSettingId.PUNCTUATION), byTitle)

    val noMatch =
      KarsaQuickSettingsItems.filterItems(context, prefs, null, items, "zzzz_no_match")
    assertTrue(noMatch.isEmpty())
  }

  @Test
  fun overlayClosesForOtherAppsOnly() {
    assertFalse(KarsaQuickSettingsOverlay.closesFor(null, "com.app.a", "io.github.starkrush123.karsa"))
    assertFalse(
      KarsaQuickSettingsOverlay.closesFor(
        "io.github.starkrush123.karsa",
        "com.app.a",
        "io.github.starkrush123.karsa",
      )
    )
    assertFalse(
      KarsaQuickSettingsOverlay.closesFor(
        "com.android.systemui",
        "com.app.a",
        "io.github.starkrush123.karsa",
      )
    )
    assertFalse(
      KarsaQuickSettingsOverlay.closesFor("com.app.a", "com.app.a", "io.github.starkrush123.karsa")
    )
    assertTrue(
      KarsaQuickSettingsOverlay.closesFor("com.app.b", "com.app.a", "io.github.starkrush123.karsa")
    )
  }
}
