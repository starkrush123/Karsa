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
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.LanguageActor
import com.google.android.accessibility.talkback.actor.SpeechRateAndPitchActor
import com.google.android.accessibility.talkback.backup.SettingsProfiles
import com.google.android.accessibility.talkback.focusmanagement.LiftToActivateMode
import com.google.android.accessibility.talkback.gesture.GestureProfiles
import com.google.android.accessibility.talkback.keyboardecho.KeyboardEchoSettings
import com.google.android.accessibility.talkback.notifications.NotificationSettings
import com.google.android.accessibility.talkback.preference.base.NumberSpeechRatePreference
import com.google.android.accessibility.talkback.speech.VoiceProfileNames
import com.google.android.accessibility.talkback.translation.TranslationSettings
import com.google.android.accessibility.utils.FeatureSupport
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.ValueSteps
import com.google.android.accessibility.utils.input.TextEventFilter.TypingInput
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.LongNumberFormatter
import com.google.android.accessibility.utils.output.SpeechEqualizer
import com.google.android.accessibility.utils.output.SpeechRateBoost
import com.google.android.accessibility.utils.output.VoiceProfiles
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Screen reader settings available in Karsa's VoiceOver-style Quick Settings overlay, plus
 * persistence for which items are enabled and in what order.
 */
enum class KarsaQuickSettingId(
  @StringRes val titleRes: Int,
  val kind: Kind,
  val enabledByDefault: Boolean,
) {
  SPEECH_RATE(R.string.title_pref_talkback_speech_rate, Kind.SLIDER, true),
  RATE_BOOST(R.string.title_pref_speech_rate_boost, Kind.CHOICE, true),
  SPEECH_VOLUME(R.string.title_pref_speech_volume, Kind.SLIDER, true),
  SPEECH_PITCH(R.string.title_pref_speech_pitch, Kind.SLIDER, true),
  AUDIO_DUCKING(R.string.title_pref_use_audio_focus, Kind.TOGGLE, true),
  SOUND_FEEDBACK(R.string.title_pref_soundback, Kind.TOGGLE, true),
  VIBRATION_FEEDBACK(R.string.title_pref_vibration, Kind.TOGGLE, true),
  PUNCTUATION(R.string.title_pref_punctuation, Kind.CHOICE, true),
  USAGE_HINTS(R.string.title_pref_a11y_hints, Kind.TOGGLE, true),
  ITEM_PAUSE(R.string.title_pref_item_pause_ms, Kind.SLIDER, true),
  LANGUAGE(R.string.spoken_language, Kind.CHOICE, true),
  KEYBOARD_ECHO_ON_SCREEN(R.string.title_keyboard_echo_on_screen, Kind.CHOICE, true),
  HIDE_SCREEN(R.string.shortcut_enable_dimming, Kind.TOGGLE, true),

  // Additional settings that users can enable and reorder in Settings > Karsa quick settings.
  SOUND_VOLUME(R.string.title_pref_soundback_volume, Kind.SLIDER, false),
  VIBRATION_STRENGTH(R.string.title_pref_vibration_strength, Kind.SLIDER, false),
  VOICE_PROFILE(R.string.title_selector_voice_profile, Kind.CHOICE, false),
  TTS_ENGINE(R.string.title_pref_tts_engine, Kind.CHOICE, false),
  SPEECH_EQUALIZER(R.string.title_pref_speech_equalizer, Kind.TOGGLE, false),
  SPEAK_ROLES(R.string.pref_speak_roles_title, Kind.TOGGLE, false),
  SPEAK_ROLE_WITHOUT_PAUSE(R.string.pref_speak_role_without_pause_title, Kind.TOGGLE, false),
  EMOJI_SPEECH(R.string.title_pref_emoji_speech, Kind.CHOICE, false),
  CAPITAL_LETTERS(R.string.title_pref_capital_letters, Kind.CHOICE, false),
  TEXT_FORMATTING(R.string.title_text_formatting_inline, Kind.TOGGLE, false),
  PHONETIC_LETTERS(R.string.title_pref_phonetic_letters_review, Kind.CHOICE, false),
  LONG_NUMBER_DIGITS(R.string.title_pref_group_long_numbers, Kind.TOGGLE, false),
  NUMBER_SPEECH_RATE(R.string.title_pref_number_speech_rate_reduction, Kind.CHOICE, false),
  KEYBOARD_ECHO_PHYSICAL(R.string.title_keyboard_echo_physical, Kind.CHOICE, false),
  LIFT_TO_ACTIVATE(R.string.title_pref_lift_to_activate, Kind.CHOICE, false),
  SPEAK_NOTIFICATIONS(R.string.notification_category_title, Kind.TOGGLE, false),
  AUTO_TRANSLATION(R.string.title_pref_translation_auto, Kind.TOGGLE, false),
  WRAP_AROUND(R.string.title_pref_wrap_around, Kind.TOGGLE, false),
  LIGHTWEIGHT_MODE(R.string.title_pref_lightweight_mode, Kind.TOGGLE, false),
  SPEAK_USER_FOCUS(R.string.title_pref_speak_user_focus, Kind.CHOICE, false),
  GESTURE_PROFILE(R.string.title_gesture_profile, Kind.CHOICE, false),
  SETTINGS_PROFILE(R.string.title_pref_settings_profiles, Kind.CHOICE, false);

  enum class Kind {
    TOGGLE,
    SLIDER,
    CHOICE,
  }
}

/** One entry in the saved customization state: its setting ID and whether it appears in the panel. */
data class KarsaQuickSettingConfig(val id: KarsaQuickSettingId, val enabled: Boolean)

/** One selectable option inside a [KarsaQuickSettingId.Kind.CHOICE] sub-page. */
data class KarsaQuickChoice(val value: String, val label: String, val selected: Boolean)

/** Bounds and current value of a [KarsaQuickSettingId.Kind.SLIDER] setting. */
data class KarsaQuickSliderRange(val min: Int, val max: Int, val step: Int, val value: Int)

/** Manages persistence, filtering, reading, and updating of Karsa Quick Settings items. */
object KarsaQuickSettingsItems {
  const val PREF_CONFIG_KEY = "pref_karsa_quick_settings_config"
  private const val PREF_RATE_BOOST_ORDER_MIGRATED =
    "pref_karsa_quick_settings_rate_boost_ordered_v1"
  private const val PERCENT_MIN = 5
  private const val PERCENT_STEP = 5
  private const val PITCH_STEP_PERCENT = 10
  private const val VIBRATION_MAX_PERCENT = 200

  @JvmStatic
  fun defaultConfig(): List<KarsaQuickSettingConfig> =
    KarsaQuickSettingId.entries.map { KarsaQuickSettingConfig(it, it.enabledByDefault) }

  /** Default items with enabled core settings first and optional settings sorted by localized title. */
  @JvmStatic
  fun defaultConfig(context: Context): List<KarsaQuickSettingConfig> {
    val collator = Collator.getInstance(Locale.getDefault())
    val defaults = KarsaQuickSettingId.entries.filter { it.enabledByDefault }
    val optional =
      KarsaQuickSettingId.entries
        .filterNot { it.enabledByDefault }
        .sortedWith { a, b -> collator.compare(title(context, a), title(context, b)) }
    return (defaults + optional).map { KarsaQuickSettingConfig(it, it.enabledByDefault) }
  }

  @JvmStatic
  fun loadConfig(prefs: SharedPreferences): List<KarsaQuickSettingConfig> {
    migrateRateBoostOrder(prefs)
    return parseConfig(prefs.getString(PREF_CONFIG_KEY, null))
  }

  /** Loads saved order and enabled flags, falling back to [defaultConfig] sorted for the locale. */
  @JvmStatic
  fun loadConfig(context: Context, prefs: SharedPreferences): List<KarsaQuickSettingConfig> {
    migrateRateBoostOrder(prefs)
    val raw = prefs.getString(PREF_CONFIG_KEY, null)
    if (raw.isNullOrBlank()) {
      return defaultConfig(context)
    }
    return parseConfig(raw)
  }

  /**
   * Moves `RATE_BOOST` right below `SPEECH_RATE` once for users who saved a custom order before
   * `RATE_BOOST` existed.
   */
  @JvmStatic
  internal fun migrateRateBoostOrder(prefs: SharedPreferences) {
    val raw = prefs.getString(PREF_CONFIG_KEY, null)
    if (raw.isNullOrBlank() || prefs.getBoolean(PREF_RATE_BOOST_ORDER_MIGRATED, false)) {
      return
    }
    val parsed = parseConfig(raw).toMutableList()
    val rateBoostIndex = parsed.indexOfFirst { it.id == KarsaQuickSettingId.RATE_BOOST }
    val speechRateIndex = parsed.indexOfFirst { it.id == KarsaQuickSettingId.SPEECH_RATE }
    val targetIndex = if (speechRateIndex >= 0) speechRateIndex + 1 else 0
    if (rateBoostIndex >= 0 && rateBoostIndex != targetIndex) {
      val entry = parsed.removeAt(rateBoostIndex)
      val adjustedTarget =
        if (rateBoostIndex < targetIndex) (targetIndex - 1).coerceAtLeast(0) else targetIndex
      parsed.add(adjustedTarget, entry)
      prefs.edit {
        putString(PREF_CONFIG_KEY, serializeConfig(parsed))
        putBoolean(PREF_RATE_BOOST_ORDER_MIGRATED, true)
      }
      return
    }
    prefs.edit { putBoolean(PREF_RATE_BOOST_ORDER_MIGRATED, true) }
  }

  /** Persists the user's ordered configuration. */
  @JvmStatic
  fun saveConfig(prefs: SharedPreferences, config: List<KarsaQuickSettingConfig>) {
    prefs.edit { putString(PREF_CONFIG_KEY, serializeConfig(config)) }
  }

  /** Restores the default enabled set and catalog order. */
  @JvmStatic
  fun resetConfig(prefs: SharedPreferences) {
    prefs.edit { remove(PREF_CONFIG_KEY) }
  }

  /** Parses a serialized config string (`ID:1,ID:0,...`), preserving order and adding missing IDs. */
  internal fun parseConfig(raw: String?): List<KarsaQuickSettingConfig> {
    if (raw.isNullOrBlank()) {
      return defaultConfig()
    }
    val byName = KarsaQuickSettingId.entries.associateBy { it.name }
    val seen = LinkedHashSet<KarsaQuickSettingId>(KarsaQuickSettingId.entries.size)
    val result = ArrayList<KarsaQuickSettingConfig>(KarsaQuickSettingId.entries.size)
    for (token in raw.split(',')) {
      val sep = token.indexOf(':')
      val name = if (sep >= 0) token.substring(0, sep).trim() else token.trim()
      val id = byName[name] ?: continue
      if (!seen.add(id)) continue
      val enabled = if (sep >= 0) token.substring(sep + 1).trim() == "1" else id.enabledByDefault
      result.add(KarsaQuickSettingConfig(id, enabled))
    }
    for (id in KarsaQuickSettingId.entries) {
      if (!seen.add(id)) continue
      if (id == KarsaQuickSettingId.RATE_BOOST) {
        val speechRateIndex = result.indexOfFirst { it.id == KarsaQuickSettingId.SPEECH_RATE }
        if (speechRateIndex >= 0) {
          result.add(speechRateIndex + 1, KarsaQuickSettingConfig(id, id.enabledByDefault))
          continue
        }
      }
      result.add(KarsaQuickSettingConfig(id, id.enabledByDefault))
    }
    return result
  }

  /** Serializes a config list into a compact bounded string (`ID:1,ID:0,...`). */
  internal fun serializeConfig(config: List<KarsaQuickSettingConfig>): String {
    val seen = HashSet<KarsaQuickSettingId>(config.size)
    return config
      .filter { seen.add(it.id) }
      .joinToString(",") { "${it.id.name}:${if (it.enabled) "1" else "0"}" }
  }

  /** Returns the enabled settings currently available on this device, in user order. */
  @JvmStatic
  fun activeItems(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService? = TalkBackService.getInstance(),
  ): List<KarsaQuickSettingId> =
    loadConfig(prefs)
      .asSequence()
      .filter { it.enabled }
      .map { it.id }
      .filter { isAvailable(context, prefs, service, it) }
      .toList()

  /** Filters [items] by [query] matching either title or current value label, case-insensitively. */
  @JvmStatic
  fun filterItems(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    items: List<KarsaQuickSettingId>,
    query: String,
  ): List<KarsaQuickSettingId> {
    val needle = query.trim().lowercase(Locale.getDefault())
    if (needle.isEmpty()) return items
    return items.filter { id ->
      title(context, id).lowercase(Locale.getDefault()).contains(needle) ||
        valueLabel(context, prefs, service, id).lowercase(Locale.getDefault()).contains(needle)
    }
  }

  /** Returns the user-visible title for [id]. */
  @JvmStatic
  fun title(context: Context, id: KarsaQuickSettingId): String = context.getString(id.titleRes)

  /**
   * Returns whether [id] should appear on the customization screen. Service-dependent settings
   * remain customizable when Karsa is currently off so users can configure them beforehand.
   */
  @JvmStatic
  fun isCustomizable(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    id: KarsaQuickSettingId,
  ): Boolean {
    if (service != null) {
      return isAvailable(context, prefs, service, id)
    }
    return when (id) {
      KarsaQuickSettingId.HIDE_SCREEN,
      KarsaQuickSettingId.LANGUAGE -> true
      KarsaQuickSettingId.RATE_BOOST -> SpeechRateBoost.isDeviceSupported(context)
      else -> isAvailable(context, prefs, null, id)
    }
  }

  /** Returns whether [id] is supported and meaningful in the current device/service state. */
  @JvmStatic
  fun isAvailable(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    id: KarsaQuickSettingId,
  ): Boolean =
    when (id) {
      KarsaQuickSettingId.RATE_BOOST -> SpeechRateBoost.isDeviceSupported(context)
      KarsaQuickSettingId.VIBRATION_FEEDBACK,
      KarsaQuickSettingId.VIBRATION_STRENGTH -> FeatureSupport.isVibratorSupported(context)
      KarsaQuickSettingId.LANGUAGE ->
        service?.actorState?.languageState?.allowSelectLanguage() == true
      KarsaQuickSettingId.HIDE_SCREEN -> service != null
      KarsaQuickSettingId.VOICE_PROFILE -> VoiceProfiles.ids(prefs).isNotEmpty()
      KarsaQuickSettingId.TTS_ENGINE ->
        FailoverTextToSpeech.getInstalledTtsEngines(context.packageManager).size > 1
      KarsaQuickSettingId.GESTURE_PROFILE -> GestureProfiles.read(prefs).isNotEmpty()
      KarsaQuickSettingId.SETTINGS_PROFILE -> SettingsProfiles.choices(context).first.isNotEmpty()
      else -> true
    }

  /**
   * Returns a user-facing reason when [id] is currently disabled, or `null` when it can be
   * changed.
   */
  @JvmStatic
  fun disabledReason(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    id: KarsaQuickSettingId,
  ): String? =
    when (id) {
      KarsaQuickSettingId.RATE_BOOST -> {
        if (!SpeechRateBoost.isLowLatencyEnabled(context, prefs)) {
          context.getString(R.string.summary_speech_rate_boost_needs_low_latency)
        } else if (service?.speechController?.failoverTts?.supportsRateBoost() == false) {
          context.getString(R.string.summary_speech_rate_boost_engine_unsupported)
        } else {
          null
        }
      }
      else -> null
    }

  /** Returns the spoken and visual current value label for [id]. */
  @JvmStatic
  fun valueLabel(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    id: KarsaQuickSettingId,
  ): String {
    disabledReason(context, prefs, service, id)?.let { return it }
    return when (id.kind) {
      KarsaQuickSettingId.Kind.TOGGLE ->
        context.getString(
          if (readToggle(context, prefs, service, id)) R.string.value_on else R.string.value_off
        )
      KarsaQuickSettingId.Kind.SLIDER -> {
        val range = sliderRange(context, prefs, id)
        formatSliderValue(context, id, range.value)
      }
      KarsaQuickSettingId.Kind.CHOICE -> {
        val options = choices(context, prefs, service, id)
        options.firstOrNull { it.selected }?.label ?: options.firstOrNull()?.label.orEmpty()
      }
    }
  }

  /** Formats a slider value for display and speech. */
  @JvmStatic
  fun formatSliderValue(context: Context, id: KarsaQuickSettingId, value: Int): String =
    if (id == KarsaQuickSettingId.ITEM_PAUSE) {
      if (value <= 0) context.getString(R.string.value_item_pause_off)
      else context.getString(R.string.template_milliseconds, value)
    } else {
      context.getString(R.string.tb_template_percent, value.toString())
    }

  /** Reads the boolean value of a [KarsaQuickSettingId.Kind.TOGGLE] setting. */
  @JvmStatic
  fun readToggle(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    id: KarsaQuickSettingId,
  ): Boolean {
    val res = context.resources
    return when (id) {
      KarsaQuickSettingId.AUDIO_DUCKING ->
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          res,
          R.string.pref_use_audio_focus_key,
          R.bool.pref_use_audio_focus_default,
        )
      KarsaQuickSettingId.SOUND_FEEDBACK ->
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          res,
          R.string.pref_soundback_key,
          R.bool.pref_soundback_default,
        )
      KarsaQuickSettingId.VIBRATION_FEEDBACK ->
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          res,
          R.string.pref_vibration_key,
          R.bool.pref_vibration_default,
        )
      KarsaQuickSettingId.USAGE_HINTS ->
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          res,
          R.string.pref_a11y_hints_key,
          R.bool.pref_a11y_hints_default,
        )
      KarsaQuickSettingId.HIDE_SCREEN ->
        service?.actorState?.dimScreen?.isDimmingEnabled == true
      KarsaQuickSettingId.SPEECH_EQUALIZER -> {
        val profileId = VoiceProfiles.activeId(prefs)
        val key =
          if (profileId.isEmpty()) SpeechEqualizer.PREF_DEFAULT_ON
          else VoiceProfiles.key(profileId, VoiceProfiles.EQUALIZER_ON)
        prefs.getBoolean(key, false)
      }
      KarsaQuickSettingId.SPEAK_ROLES ->
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          res,
          R.string.pref_speak_roles_key,
          R.bool.pref_speak_roles_default,
        )
      KarsaQuickSettingId.SPEAK_ROLE_WITHOUT_PAUSE ->
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          res,
          R.string.pref_speak_role_without_pause_key,
          R.bool.pref_speak_role_without_pause_default,
        )
      KarsaQuickSettingId.TEXT_FORMATTING ->
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          res,
          R.string.pref_formatting_inline_key,
          R.bool.pref_formatting_inline_default,
        )
      KarsaQuickSettingId.SPEAK_NOTIFICATIONS ->
        prefs.getBoolean(NotificationSettings.Companion.Keys.ENABLED, false)
      KarsaQuickSettingId.AUTO_TRANSLATION -> TranslationSettings.auto(prefs)
      KarsaQuickSettingId.WRAP_AROUND ->
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          res,
          R.string.pref_wrap_around_key,
          R.bool.pref_wrap_around_default,
        )
      KarsaQuickSettingId.LIGHTWEIGHT_MODE ->
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          res,
          R.string.pref_lightweight_mode_key,
          R.bool.pref_lightweight_mode_default,
        )
      KarsaQuickSettingId.LONG_NUMBER_DIGITS ->
        prefs.getBoolean(
          LongNumberFormatter.PREF_GROUP_LONG_NUMBERS_KEY,
          LongNumberFormatter.GROUP_LONG_NUMBERS_DEFAULT,
        )
      else -> false
    }
  }

  /** Toggles a [KarsaQuickSettingId.Kind.TOGGLE] setting and returns true if updated. */
  @JvmStatic
  fun toggle(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    id: KarsaQuickSettingId,
  ): Boolean {
    val next = !readToggle(context, prefs, service, id)
    return when (id) {
      KarsaQuickSettingId.AUDIO_DUCKING -> putBoolean(prefs, context, R.string.pref_use_audio_focus_key, next)
      KarsaQuickSettingId.SOUND_FEEDBACK -> putBoolean(prefs, context, R.string.pref_soundback_key, next)
      KarsaQuickSettingId.VIBRATION_FEEDBACK -> putBoolean(prefs, context, R.string.pref_vibration_key, next)
      KarsaQuickSettingId.USAGE_HINTS -> putBoolean(prefs, context, R.string.pref_a11y_hints_key, next)
      KarsaQuickSettingId.HIDE_SCREEN -> {
        val activeService = service ?: return false
        val action =
          if (next) Feedback.DimScreen.Action.DIM else Feedback.DimScreen.Action.BRIGHTEN
        activeService.pipelineFeedbackReturner?.returnFeedback(
          EVENT_ID_UNTRACKED,
          Feedback.dimScreen(action),
        ) == true
      }
      KarsaQuickSettingId.SPEECH_EQUALIZER -> {
        val profileId = VoiceProfiles.activeId(prefs)
        val key =
          if (profileId.isEmpty()) SpeechEqualizer.PREF_DEFAULT_ON
          else VoiceProfiles.key(profileId, VoiceProfiles.EQUALIZER_ON)
        prefs.edit { putBoolean(key, next) }
        true
      }
      KarsaQuickSettingId.SPEAK_ROLES -> putBoolean(prefs, context, R.string.pref_speak_roles_key, next)
      KarsaQuickSettingId.SPEAK_ROLE_WITHOUT_PAUSE ->
        putBoolean(prefs, context, R.string.pref_speak_role_without_pause_key, next)
      KarsaQuickSettingId.TEXT_FORMATTING ->
        putBoolean(prefs, context, R.string.pref_formatting_inline_key, next)
      KarsaQuickSettingId.SPEAK_NOTIFICATIONS -> {
        prefs.edit { putBoolean(NotificationSettings.Companion.Keys.ENABLED, next) }
        true
      }
      KarsaQuickSettingId.AUTO_TRANSLATION -> {
        TranslationSettings.setAuto(prefs, next)
        true
      }
      KarsaQuickSettingId.WRAP_AROUND -> putBoolean(prefs, context, R.string.pref_wrap_around_key, next)
      KarsaQuickSettingId.LIGHTWEIGHT_MODE ->
        putBoolean(prefs, context, R.string.pref_lightweight_mode_key, next)
      KarsaQuickSettingId.LONG_NUMBER_DIGITS -> {
        prefs.edit { putBoolean(LongNumberFormatter.PREF_GROUP_LONG_NUMBERS_KEY, next) }
        true
      }
      else -> false
    }
  }

  /** Returns slider bounds, step, and current value for a [KarsaQuickSettingId.Kind.SLIDER] item. */
  @JvmStatic
  fun sliderRange(
    context: Context,
    prefs: SharedPreferences,
    id: KarsaQuickSettingId,
  ): KarsaQuickSliderRange {
    val res = context.resources
    return when (id) {
      KarsaQuickSettingId.SPEECH_RATE -> {
        val min = (SpeechRateAndPitchActor.RATE_MINIMUM * 100f).roundToInt()
        val max = (SpeechRateAndPitchActor.RATE_MAXIMUM * 100f).roundToInt()
        val profileId = VoiceProfiles.activeId(prefs)
        val rate =
          if (profileId.isEmpty()) {
            SharedPreferencesUtils.getFloatFromStringPref(
              prefs,
              res,
              R.string.pref_speech_rate_key,
              R.string.pref_speech_rate_default,
            )
          } else {
            VoiceProfiles.read(prefs, profileId).rate()
          }
        val step = SpeechRateAndPitchActor.rateStep(prefs).let { if (it > 0) it else PERCENT_STEP }
        KarsaQuickSliderRange(min, max, step, (rate * 100f).roundToInt().coerceIn(min, max))
      }
      KarsaQuickSettingId.SPEECH_VOLUME -> {
        val min = res.getInteger(R.integer.pref_speech_volume_min)
        val max = 100
        val profileId = VoiceProfiles.activeId(prefs)
        val value =
          if (profileId.isEmpty()) {
            SharedPreferencesUtils.getIntFromStringPref(
              prefs,
              res,
              R.string.pref_speech_volume_key,
              R.string.pref_speech_volume_default,
            )
          } else {
            VoiceProfiles.read(prefs, profileId).volume()
          }
        KarsaQuickSliderRange(min, max, PERCENT_STEP, value.coerceIn(min, max))
      }
      KarsaQuickSettingId.SPEECH_PITCH -> {
        val min = (SpeechRateAndPitchActor.PITCH_MINIMUM * 100f).roundToInt()
        val max = (SpeechRateAndPitchActor.PITCH_MAXIMUM * 100f).roundToInt()
        val profileId = VoiceProfiles.activeId(prefs)
        val pitch =
          if (profileId.isEmpty()) {
            SharedPreferencesUtils.getFloatFromStringPref(
              prefs,
              res,
              R.string.pref_speech_pitch_key,
              R.string.pref_speech_pitch_default,
            )
          } else {
            VoiceProfiles.read(prefs, profileId).pitch()
          }
        KarsaQuickSliderRange(
          min,
          max,
          PITCH_STEP_PERCENT,
          (pitch * 100f).roundToInt().coerceIn(min, max),
        )
      }
      KarsaQuickSettingId.ITEM_PAUSE -> {
        val min = FailoverTextToSpeech.ITEM_PAUSE_MS_MIN
        val max = FailoverTextToSpeech.ITEM_PAUSE_MS_MAX
        val step = FailoverTextToSpeech.ITEM_PAUSE_MS_STEP
        val value =
          prefs
            .getInt(
              FailoverTextToSpeech.PREF_ITEM_PAUSE_MS_KEY,
              FailoverTextToSpeech.ITEM_PAUSE_MS_DEFAULT,
            )
            .coerceIn(min, max)
        KarsaQuickSliderRange(min, max, step, value)
      }
      KarsaQuickSettingId.SOUND_VOLUME -> {
        val value =
          SharedPreferencesUtils.getIntFromStringPref(
              prefs,
              res,
              R.string.pref_soundback_volume_key,
              R.string.pref_soundback_volume_default,
            )
            .coerceIn(PERCENT_MIN, 100)
        KarsaQuickSliderRange(PERCENT_MIN, 100, PERCENT_STEP, value)
      }
      KarsaQuickSettingId.VIBRATION_STRENGTH -> {
        val defaultStrength = res.getInteger(R.integer.pref_vibration_strength_default)
        val value =
          prefs
            .getInt(context.getString(R.string.pref_vibration_strength_key), defaultStrength)
            .coerceIn(PERCENT_MIN, VIBRATION_MAX_PERCENT)
        KarsaQuickSliderRange(PERCENT_MIN, VIBRATION_MAX_PERCENT, PERCENT_STEP, value)
      }
      else -> KarsaQuickSliderRange(0, 100, 1, 0)
    }
  }

  /** Writes a new value for a [KarsaQuickSettingId.Kind.SLIDER] setting and returns true if changed. */
  @JvmStatic
  fun setSliderValue(
    context: Context,
    prefs: SharedPreferences,
    id: KarsaQuickSettingId,
    rawValue: Int,
  ): Boolean {
    val range = sliderRange(context, prefs, id)
    val clamped = rawValue.coerceIn(range.min, range.max)
    if (clamped == range.value) return false
    when (id) {
      KarsaQuickSettingId.SPEECH_RATE -> {
        val rate = clamped / 100f
        val profileId = VoiceProfiles.activeId(prefs)
        if (profileId.isNotEmpty()) {
          prefs.edit { putString(VoiceProfiles.key(profileId, VoiceProfiles.RATE), rate.toString()) }
        } else {
          prefs.edit {
            putString(context.getString(R.string.pref_speech_rate_key), rate.toString())
            putInt(context.getString(R.string.pref_speech_rate_seekbar_key_int), clamped)
          }
        }
      }
      KarsaQuickSettingId.SPEECH_VOLUME -> {
        val profileId = VoiceProfiles.activeId(prefs)
        if (profileId.isNotEmpty()) {
          prefs.edit {
            putString(VoiceProfiles.key(profileId, VoiceProfiles.VOLUME), clamped.toString())
          }
        } else {
          prefs.edit {
            putString(context.getString(R.string.pref_speech_volume_key), clamped.toString())
            putInt(context.getString(R.string.pref_speech_volume_seekbar_key_int), clamped)
          }
        }
      }
      KarsaQuickSettingId.SPEECH_PITCH -> {
        val pitch = clamped / 100f
        val profileId = VoiceProfiles.activeId(prefs)
        if (profileId.isNotEmpty()) {
          prefs.edit {
            putString(VoiceProfiles.key(profileId, VoiceProfiles.PITCH), pitch.toString())
          }
        } else {
          prefs.edit {
            putString(context.getString(R.string.pref_speech_pitch_key), pitch.toString())
            putInt(context.getString(R.string.pref_speech_pitch_seekbar_key_int), clamped)
          }
        }
      }
      KarsaQuickSettingId.ITEM_PAUSE -> {
        val snapped =
          ((clamped + range.step / 2) / range.step * range.step).coerceIn(range.min, range.max)
        if (snapped == range.value) return false
        prefs.edit { putInt(FailoverTextToSpeech.PREF_ITEM_PAUSE_MS_KEY, snapped) }
      }
      KarsaQuickSettingId.SOUND_VOLUME -> {
        prefs.edit {
          putString(context.getString(R.string.pref_soundback_volume_key), clamped.toString())
          putInt(context.getString(R.string.pref_soundback_volume_seekbar_key_int), clamped)
        }
      }
      KarsaQuickSettingId.VIBRATION_STRENGTH -> {
        prefs.edit { putInt(context.getString(R.string.pref_vibration_strength_key), clamped) }
      }
      else -> return false
    }
    return true
  }

  /** Returns the ordered options for a [KarsaQuickSettingId.Kind.CHOICE] setting. */
  @JvmStatic
  fun choices(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    id: KarsaQuickSettingId,
  ): List<KarsaQuickChoice> {
    val res = context.resources
    return when (id) {
      KarsaQuickSettingId.RATE_BOOST -> {
        val current = SpeechRateBoost.activeValue(prefs)
        val labels = SpeechRateBoost.labels(context.getString(R.string.value_off))
        SpeechRateBoost.VALUES.mapIndexed { index, value ->
          KarsaQuickChoice(value, labels[index].toString(), value == current)
        }
      }
      KarsaQuickSettingId.PUNCTUATION ->
        arrayChoices(
          prefs,
          context,
          R.string.pref_punctuation_verbosity,
          R.string.pref_punctuation_verbosity_default,
          R.array.pref_punctuation_entries,
          R.array.pref_punctuation_values,
        )
      KarsaQuickSettingId.EMOJI_SPEECH ->
        arrayChoices(
          prefs,
          context,
          R.string.pref_emoji_speech_key,
          R.string.pref_emoji_speech_default,
          R.array.pref_emoji_speech_entries,
          R.array.pref_emoji_speech_values,
        )
      KarsaQuickSettingId.CAPITAL_LETTERS ->
        arrayChoices(
          prefs,
          context,
          R.string.pref_capital_letters_key,
          R.string.pref_capital_letters_default,
          R.array.pref_capital_letters_entries,
          R.array.pref_capital_letters_values,
        )
      KarsaQuickSettingId.PHONETIC_LETTERS ->
        arrayChoices(
          prefs,
          context,
          R.string.pref_phonetic_letters_review_mode_key,
          R.string.pref_phonetic_letters_review_mode_default,
          R.array.pref_phonetic_letters_mode_entries,
          R.array.pref_phonetic_letters_mode_values,
        )
      KarsaQuickSettingId.NUMBER_SPEECH_RATE -> {
        val current =
          LongNumberFormatter.snapRateReductionPercent(
            prefs.getInt(
              LongNumberFormatter.PREF_NUMBER_SPEECH_RATE_REDUCTION_KEY,
              LongNumberFormatter.NUMBER_RATE_REDUCTION_DEFAULT,
            )
          )
        NumberSpeechRatePreference.choiceValues().map { percent ->
          KarsaQuickChoice(
            percent.toString(),
            NumberSpeechRatePreference.formatValue(context, percent),
            percent == current,
          )
        }
      }
      KarsaQuickSettingId.KEYBOARD_ECHO_ON_SCREEN ->
        keyboardEchoChoices(prefs, res, TypingInput.ON_SCREEN_KEYBOARD)
      KarsaQuickSettingId.KEYBOARD_ECHO_PHYSICAL ->
        keyboardEchoChoices(prefs, res, TypingInput.PHYSICAL_KEYBOARD)
      KarsaQuickSettingId.LIFT_TO_ACTIVATE -> {
        val current =
          LiftToActivateMode.fromPrefValue(
            prefs.getString(context.getString(R.string.pref_lift_to_activate_key), null)
          )
        val entries = res.getStringArray(R.array.pref_lift_to_activate_entries)
        LiftToActivateMode.values().mapIndexed { index, mode ->
          val label = entries.getOrElse(index) { mode.prefValue }
          KarsaQuickChoice(mode.prefValue, label, mode == current)
        }
      }
      KarsaQuickSettingId.SPEAK_USER_FOCUS ->
        arrayChoices(
          prefs,
          context,
          R.string.pref_speak_user_focus_key,
          R.string.pref_speak_user_focus_default,
          R.array.pref_speak_user_focus_entries,
          R.array.pref_speak_user_focus_values,
        )
      KarsaQuickSettingId.LANGUAGE -> {
        val languageState = service?.actorState?.languageState ?: return emptyList()
        val installed = languageState.installedLanguages ?: return emptyList()
        val current = languageState.currentLanguage
        installed.map { locale ->
          val tag = locale?.toLanguageTag().orEmpty()
          KarsaQuickChoice(tag, LanguageActor.getLocaleString(context, locale), locale == current)
        }
      }
      KarsaQuickSettingId.VOICE_PROFILE -> {
        val activeId = VoiceProfiles.activeId(prefs)
        val names = VoiceProfileNames.names(context, prefs)
        val list = ArrayList<KarsaQuickChoice>()
        list.add(
          KarsaQuickChoice(
            "",
            context.getString(R.string.voice_profile_default),
            activeId.isEmpty(),
          )
        )
        for (profileId in VoiceProfiles.ids(prefs)) {
          list.add(KarsaQuickChoice(profileId, names[profileId] ?: profileId, profileId == activeId))
        }
        list
      }
      KarsaQuickSettingId.TTS_ENGINE -> {
        val current = prefs.getString(context.getString(R.string.pref_tts_engine_key), "").orEmpty()
        val engines = FailoverTextToSpeech.getInstalledTtsEngines(context.packageManager)
        val list = ArrayList<KarsaQuickChoice>(engines.size + 1)
        list.add(
          KarsaQuickChoice(
            "",
            context.getString(R.string.summary_pref_tts_engine_default),
            current.isEmpty(),
          )
        )
        for (engine in engines) {
          list.add(
            KarsaQuickChoice(
              engine,
              FailoverTextToSpeech.getEngineDisplayName(context, engine),
              engine == current,
            )
          )
        }
        list
      }
      KarsaQuickSettingId.GESTURE_PROFILE -> {
        val activeId = GestureProfiles.activeId(prefs)
        val profiles = GestureProfiles.read(prefs)
        val list = ArrayList<KarsaQuickChoice>(profiles.size + 1)
        list.add(
          KarsaQuickChoice(
            "",
            context.getString(R.string.gesture_profile_default),
            activeId.isEmpty(),
          )
        )
        for (profile in profiles) {
          list.add(KarsaQuickChoice(profile.id, profile.name, profile.id == activeId))
        }
        list
      }
      KarsaQuickSettingId.SETTINGS_PROFILE -> {
        val (profiles, activeId) = SettingsProfiles.choices(context)
        val list = ArrayList<KarsaQuickChoice>(profiles.size + 1)
        list.add(
          KarsaQuickChoice(
            "",
            context.getString(R.string.settings_profile_none),
            activeId.isEmpty(),
          )
        )
        for (profile in profiles) {
          list.add(KarsaQuickChoice(profile.id, profile.name, profile.id == activeId))
        }
        list
      }
      else -> emptyList()
    }
  }

  /** Selects the option at [index] for a [KarsaQuickSettingId.Kind.CHOICE] setting. */
  @JvmStatic
  fun selectChoice(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    id: KarsaQuickSettingId,
    index: Int,
  ): Boolean {
    if (disabledReason(context, prefs, service, id) != null) return false
    val options = choices(context, prefs, service, id)
    if (index !in options.indices) return false
    val chosen = options[index]
    when (id) {
      KarsaQuickSettingId.RATE_BOOST ->
        SpeechRateBoost.setValue(prefs, VoiceProfiles.activeId(prefs), chosen.value)
      KarsaQuickSettingId.PUNCTUATION ->
        putString(prefs, context, R.string.pref_punctuation_verbosity, chosen.value)
      KarsaQuickSettingId.EMOJI_SPEECH ->
        putString(prefs, context, R.string.pref_emoji_speech_key, chosen.value)
      KarsaQuickSettingId.CAPITAL_LETTERS ->
        putString(prefs, context, R.string.pref_capital_letters_key, chosen.value)
      KarsaQuickSettingId.PHONETIC_LETTERS ->
        putString(prefs, context, R.string.pref_phonetic_letters_review_mode_key, chosen.value)
      KarsaQuickSettingId.NUMBER_SPEECH_RATE -> {
        val snapped = LongNumberFormatter.snapRateReductionPercent(chosen.value.toInt())
        prefs.edit {
          putInt(LongNumberFormatter.PREF_NUMBER_SPEECH_RATE_REDUCTION_KEY, snapped)
        }
      }
      KarsaQuickSettingId.KEYBOARD_ECHO_ON_SCREEN ->
        KeyboardEchoSettings.write(
          prefs,
          context.resources,
          TypingInput.ON_SCREEN_KEYBOARD,
          chosen.value.toInt(),
        )
      KarsaQuickSettingId.KEYBOARD_ECHO_PHYSICAL ->
        KeyboardEchoSettings.write(
          prefs,
          context.resources,
          TypingInput.PHYSICAL_KEYBOARD,
          chosen.value.toInt(),
        )
      KarsaQuickSettingId.LIFT_TO_ACTIVATE ->
        putString(prefs, context, R.string.pref_lift_to_activate_key, chosen.value)
      KarsaQuickSettingId.SPEAK_USER_FOCUS ->
        putString(prefs, context, R.string.pref_speak_user_focus_key, chosen.value)
      KarsaQuickSettingId.LANGUAGE -> {
        val activeService = service ?: return false
        val locale = if (chosen.value.isEmpty()) null else Locale.forLanguageTag(chosen.value)
        activeService.pipelineFeedbackReturner?.returnFeedback(
          EVENT_ID_UNTRACKED,
          Feedback.setLanguage(locale),
        )
      }
      KarsaQuickSettingId.VOICE_PROFILE ->
        prefs.edit { putString(VoiceProfiles.PREF_ACTIVE, chosen.value) }
      KarsaQuickSettingId.TTS_ENGINE ->
        putString(prefs, context, R.string.pref_tts_engine_key, chosen.value)
      KarsaQuickSettingId.GESTURE_PROFILE ->
        GestureProfiles.select(context, prefs, chosen.value)
      KarsaQuickSettingId.SETTINGS_PROFILE ->
        SettingsProfiles.switchTo(context, chosen.value) {}
      else -> return false
    }
    return true
  }

  /**
   * Adjusts any setting by one step forward (swipe up) or backward (swipe down), matching VoiceOver
   * Quick Settings where every row is adjustable.
   */
  @JvmStatic
  fun step(
    context: Context,
    prefs: SharedPreferences,
    service: TalkBackService?,
    id: KarsaQuickSettingId,
    forward: Boolean,
  ): Boolean {
    if (disabledReason(context, prefs, service, id) != null) return false
    return when (id.kind) {
      KarsaQuickSettingId.Kind.TOGGLE -> toggle(context, prefs, service, id)
      KarsaQuickSettingId.Kind.SLIDER -> {
        if (id == KarsaQuickSettingId.SPEECH_RATE) {
          val range = sliderRange(context, prefs, id)
          val nextRate =
            SpeechRateAndPitchActor.steppedRate(prefs, range.value / 100f, forward)
          setSliderValue(context, prefs, id, (nextRate * 100f).roundToInt())
        } else {
          val range = sliderRange(context, prefs, id)
          val target = range.value + if (forward) range.step else -range.step
          setSliderValue(context, prefs, id, target)
        }
      }
      KarsaQuickSettingId.Kind.CHOICE -> {
        val options = choices(context, prefs, service, id)
        if (options.size <= 1) {
          false
        } else {
          val current = options.indexOfFirst { it.selected }.coerceAtLeast(0)
          val next = ValueSteps.step(current, options.size, forward)
          selectChoice(context, prefs, service, id, next)
        }
      }
    }
  }

  private fun putBoolean(
    prefs: SharedPreferences,
    context: Context,
    @StringRes keyRes: Int,
    value: Boolean,
  ): Boolean {
    prefs.edit { putBoolean(context.getString(keyRes), value) }
    return true
  }

  private fun putString(
    prefs: SharedPreferences,
    context: Context,
    @StringRes keyRes: Int,
    value: String,
  ) {
    prefs.edit { putString(context.getString(keyRes), value) }
  }

  private fun arrayChoices(
    prefs: SharedPreferences,
    context: Context,
    @StringRes keyRes: Int,
    @StringRes defaultRes: Int,
    entriesArrayRes: Int,
    valuesArrayRes: Int,
  ): List<KarsaQuickChoice> {
    val res = context.resources
    val current = SharedPreferencesUtils.getStringPref(prefs, res, keyRes, defaultRes).orEmpty()
    val entries = res.getStringArray(entriesArrayRes)
    val values = res.getStringArray(valuesArrayRes)
    val count = minOf(entries.size, values.size)
    return (0 until count).map { i ->
      KarsaQuickChoice(values[i], entries[i], values[i] == current)
    }
  }

  private fun keyboardEchoChoices(
    prefs: SharedPreferences,
    res: android.content.res.Resources,
    input: TypingInput,
  ): List<KarsaQuickChoice> {
    val current = KeyboardEchoSettings.read(prefs, res, input)
    val values = KeyboardEchoSettings.choices(res)
    return values.map { echo ->
      KarsaQuickChoice(echo.toString(), KeyboardEchoSettings.choiceName(res, echo), echo == current)
    }
  }
}
