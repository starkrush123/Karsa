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
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import com.google.android.accessibility.utils.ValueSteps
import kotlin.math.abs

/**
 * Independent Sonic speech rate boost multiplier settings.
 *
 * When set above 1.0x on Android 11+ with Low-latency audio, Karsa accelerates the synthesized
 * speech PCM stream in the native Rust Sonic DSP without altering the TTS engine's own rate.
 */
object SpeechRateBoost {
  /** Whether Karsa default uses rate boost, stored as a multiplier string. */
  const val PREF_DEFAULT = "pref_speech_rate_boost"

  /** Multiplier when rate boost is off. */
  const val OFF = 1.0f

  /** Preference value when rate boost is off. */
  const val VALUE_OFF = "1.0"

  /** Maximum selectable Sonic multiplier. */
  const val MAX_MULTIPLIER = 6.0f

  /** Selectable rate boost multipliers in ascending order. */
  @JvmField
  val MULTIPLIERS = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f, 3.5f, 4.0f, 5.0f, 6.0f)

  /** Preference string values matching [MULTIPLIERS]. */
  @JvmField
  val VALUES = arrayOf("1.0", "1.25", "1.5", "2.0", "2.5", "3.0", "3.5", "4.0", "5.0", "6.0")

  /** Whether this device and Android version can capture TTS PCM audio for rate boost. */
  @JvmStatic
  fun isDeviceSupported(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
      !context.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)

  /** Whether Low-latency audio is currently enabled in preferences. */
  @JvmStatic
  fun isLowLatencyEnabled(context: Context, prefs: SharedPreferences): Boolean =
    prefs.getBoolean(
      FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY,
      FailoverTextToSpeech.lowLatencyAudioDefault(context),
    )

  /** Preference key for [profileId], or [PREF_DEFAULT] for Karsa default. */
  @JvmStatic
  fun key(profileId: String): String =
    if (profileId.isEmpty()) PREF_DEFAULT else VoiceProfiles.key(profileId, VoiceProfiles.RATE_BOOST)

  /** Whether [key] is the default or a voice profile rate boost preference. */
  @JvmStatic
  fun isKey(key: String?): Boolean =
    key != null &&
      (key == PREF_DEFAULT ||
        (key.startsWith(VoiceProfiles.PREF_PREFIX + "_") &&
          key.endsWith("_" + VoiceProfiles.RATE_BOOST) &&
          VoiceProfiles.isProfileKey(key)))

  /** Snaps [raw] to the nearest supported multiplier value, or [VALUE_OFF] if invalid or <= 1x. */
  @JvmStatic
  fun normalizeValue(raw: String?): String {
    val parsed = raw?.toFloatOrNull() ?: return VALUE_OFF
    if (!parsed.isFinite() || parsed <= 1.0001f) return VALUE_OFF
    var bestIndex = 1
    var bestDiff = abs(MULTIPLIERS[1] - parsed)
    for (i in 2 until MULTIPLIERS.size) {
      val diff = abs(MULTIPLIERS[i] - parsed)
      if (diff < bestDiff) {
        bestDiff = diff
        bestIndex = i
      }
    }
    return VALUES[bestIndex]
  }

  /**
   * Migrates a legacy boolean rate boost preference at [prefKey] to a multiplier string before a
   * ListPreference binds to it.
   */
  @JvmStatic
  fun migrateKey(prefs: SharedPreferences, prefKey: String) {
    val raw = prefs.all[prefKey] ?: return
    if (raw is Boolean) {
      prefs.edit { putString(prefKey, if (raw) "2.0" else VALUE_OFF) }
    }
  }

  /** Migrates all legacy boolean rate boost preferences (default and voice profiles). */
  @JvmStatic
  fun migrate(prefs: SharedPreferences) {
    migrateKey(prefs, PREF_DEFAULT)
    for (profileId in VoiceProfiles.ids(prefs)) {
      migrateKey(prefs, VoiceProfiles.key(profileId, VoiceProfiles.RATE_BOOST))
    }
  }

  /** Normalized preference value for [profileId], or [VALUE_OFF] if unset. */
  @JvmStatic
  fun prefValue(prefs: SharedPreferences, profileId: String): String {
    val raw = prefs.all[key(profileId)] ?: return VALUE_OFF
    return when (raw) {
      is String -> normalizeValue(raw)
      is Boolean -> if (raw) "2.0" else VALUE_OFF
      is Number -> normalizeValue(raw.toString())
      else -> VALUE_OFF
    }
  }

  /** Multiplier for [profileId], or [OFF] if unset. */
  @JvmStatic
  fun multiplier(prefs: SharedPreferences, profileId: String): Float =
    prefValue(prefs, profileId).toFloatOrNull() ?: OFF

  /** Multiplier for the active voice profile or Karsa default. */
  @JvmStatic
  fun activeMultiplier(prefs: SharedPreferences): Float =
    multiplier(prefs, VoiceProfiles.activeId(prefs))

  /** Normalized preference value for the active voice profile or Karsa default. */
  @JvmStatic
  fun activeValue(prefs: SharedPreferences): String =
    prefValue(prefs, VoiceProfiles.activeId(prefs))

  /** Whether rate boost is active (> 1x) for the active voice profile or Karsa default. */
  @JvmStatic
  fun isActive(prefs: SharedPreferences): Boolean = activeMultiplier(prefs) > 1.0001f

  /** Sets rate boost multiplier value for [profileId], or Karsa default if empty. */
  @JvmStatic
  fun setValue(prefs: SharedPreferences, profileId: String, value: String) {
    prefs.edit { putString(key(profileId), normalizeValue(value)) }
  }

  /** Cycles [currentValue] to the next or previous selectable multiplier value. */
  @JvmStatic
  fun stepValue(currentValue: String, isNext: Boolean): String {
    val normalized = normalizeValue(currentValue)
    val index = VALUES.indexOf(normalized).coerceAtLeast(0)
    return VALUES[ValueSteps.step(index, VALUES.size, isNext)]
  }

  /** Formats [multiplier] for display and speech, returning [offLabel] when <= 1x. */
  @JvmStatic
  fun formatMultiplier(multiplier: Float, offLabel: String): String {
    if (!multiplier.isFinite() || multiplier <= 1.0001f) return offLabel
    val rounded = multiplier.toInt()
    return if (abs(multiplier - rounded) < 0.001f) {
      "${rounded}x"
    } else {
      val index = MULTIPLIERS.indices.minByOrNull { abs(MULTIPLIERS[it] - multiplier) } ?: 0
      if (index == 0) offLabel else "${VALUES[index]}x"
    }
  }

  /** Formats a preference [value] for display and speech. */
  @JvmStatic
  fun formatValue(value: String, offLabel: String): String =
    formatMultiplier(normalizeValue(value).toFloatOrNull() ?: OFF, offLabel)

  /** Entry labels matching [VALUES] for preference lists. */
  @JvmStatic
  fun labels(offLabel: String): Array<CharSequence> =
    Array(VALUES.size) { i -> formatValue(VALUES[i], offLabel) }
}
