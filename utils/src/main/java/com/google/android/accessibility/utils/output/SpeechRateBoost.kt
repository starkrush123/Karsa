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

/**
 * Hybrid speech rate boost settings and rate splitting.
 *
 * When enabled on Android 11+ with Low-latency audio, Karsa doubles the effective speech rate,
 * caps the rate sent to the TTS engine at [ENGINE_RATE_CAP] (150%), and applies Sonic
 * pitch-preserving time-stretching for the remaining speedup (up to 1200% total).
 */
object SpeechRateBoost {
  /** Whether Karsa default uses rate boost. */
  const val PREF_DEFAULT = "pref_speech_rate_boost"

  /** Speed multiplier applied when rate boost is enabled. */
  const val BOOST_MULTIPLIER = 2.0f

  /** Maximum speech rate sent to the TTS engine while rate boost is active. */
  const val ENGINE_RATE_CAP = 1.5f

  /** Upper bound for the Sonic speedup factor. */
  const val MAX_SONIC_SPEED = 20.0f

  /** Engine rate and Sonic speedup factor derived from a requested effective speech rate. */
  data class SplitRate(val engineRate: Float, val sonicSpeed: Float)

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

  /** Whether rate boost is enabled for [profileId], or Karsa default if empty. */
  @JvmStatic
  fun isOn(prefs: SharedPreferences, profileId: String): Boolean =
    try {
      prefs.getBoolean(key(profileId), false)
    } catch (_: ClassCastException) {
      false
    }

  /** Whether rate boost is enabled for the active voice profile or Karsa default. */
  @JvmStatic
  fun isActiveOn(prefs: SharedPreferences): Boolean = isOn(prefs, VoiceProfiles.activeId(prefs))

  /** Sets rate boost for [profileId], or Karsa default if empty. */
  @JvmStatic
  fun setOn(prefs: SharedPreferences, profileId: String, on: Boolean) {
    prefs.edit { putBoolean(key(profileId), on) }
  }

  /**
   * Doubles [effectiveRate] when [rateBoostOn] is active, then splits the result between the TTS
   * engine (capped at [ENGINE_RATE_CAP]) and Sonic.
   */
  @JvmStatic
  fun split(effectiveRate: Float, rateBoostOn: Boolean): SplitRate {
    if (!rateBoostOn || !effectiveRate.isFinite()) {
      return SplitRate(effectiveRate, 1f)
    }
    val targetRate = (effectiveRate * BOOST_MULTIPLIER).coerceAtLeast(0.1f)
    if (targetRate <= ENGINE_RATE_CAP) {
      return SplitRate(targetRate, 1f)
    }
    val sonicSpeed = (targetRate / ENGINE_RATE_CAP).coerceIn(1f, MAX_SONIC_SPEED)
    return SplitRate(ENGINE_RATE_CAP, sonicSpeed)
  }
}
