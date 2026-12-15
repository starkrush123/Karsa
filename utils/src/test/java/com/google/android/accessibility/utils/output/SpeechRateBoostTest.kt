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
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
class SpeechRateBoostTest {

  private val context = RuntimeEnvironment.getApplication()
  private val prefs = context.getSharedPreferences("speech_rate_boost_test", Context.MODE_PRIVATE)

  @After
  fun tearDown() {
    prefs.edit().clear().commit()
  }

  @Test
  fun normalizeAndFormat_snapsToSupportedMultipliers() {
    assertEquals("1.0", SpeechRateBoost.normalizeValue(null))
    assertEquals("1.0", SpeechRateBoost.normalizeValue("bad"))
    assertEquals("1.0", SpeechRateBoost.normalizeValue("0.5"))
    assertEquals("1.0", SpeechRateBoost.normalizeValue("1.0"))
    assertEquals("1.25", SpeechRateBoost.normalizeValue("1.2"))
    assertEquals("2.0", SpeechRateBoost.normalizeValue("2.0"))
    assertEquals("6.0", SpeechRateBoost.normalizeValue("10.0"))

    assertEquals("Off", SpeechRateBoost.formatValue("1.0", "Off"))
    assertEquals("1.25x", SpeechRateBoost.formatValue("1.25", "Off"))
    assertEquals("2x", SpeechRateBoost.formatValue("2.0", "Off"))
    assertEquals("6x", SpeechRateBoost.formatValue("6.0", "Off"))
  }

  @Test
  fun stepValue_cyclesForwardAndBackward() {
    assertEquals("1.25", SpeechRateBoost.stepValue("1.0", isNext = true))
    assertEquals("6.0", SpeechRateBoost.stepValue("1.0", isNext = false))
    assertEquals("1.0", SpeechRateBoost.stepValue("6.0", isNext = true))
    assertEquals("5.0", SpeechRateBoost.stepValue("6.0", isNext = false))
  }

  @Test
  fun migrate_convertsLegacyBooleansToMultiplierStrings() {
    prefs.edit().putBoolean(SpeechRateBoost.PREF_DEFAULT, true).commit()
    val profileId =
      VoiceProfiles.create(prefs, "Fast", "com.example.tts", "100", "3.0", "1.0", false, "", true, "1.0")
    prefs.edit().putBoolean(VoiceProfiles.key(profileId, VoiceProfiles.RATE_BOOST), false).commit()

    SpeechRateBoost.migrate(prefs)

    assertEquals("2.0", prefs.getString(SpeechRateBoost.PREF_DEFAULT, null))
    assertEquals("1.0", prefs.getString(VoiceProfiles.key(profileId, VoiceProfiles.RATE_BOOST), null))
    assertEquals(2.0f, SpeechRateBoost.multiplier(prefs, ""), 0.0001f)
    assertEquals(1.0f, SpeechRateBoost.multiplier(prefs, profileId), 0.0001f)
  }

  @Test
  fun preferences_isolateDefaultAndVoiceProfiles_andCleanUpOnDelete() {
    assertFalse(SpeechRateBoost.isActive(prefs))
    assertEquals(1.0f, SpeechRateBoost.activeMultiplier(prefs), 0.0001f)

    SpeechRateBoost.setValue(prefs, "", "2.5")
    assertTrue(SpeechRateBoost.isActive(prefs))
    assertEquals(2.5f, SpeechRateBoost.activeMultiplier(prefs), 0.0001f)

    val profileId =
      VoiceProfiles.create(prefs, "Fast", "com.example.tts", "100", "3.0", "1.0", false, "", true, "1.0")
    assertEquals("1.0", SpeechRateBoost.prefValue(prefs, profileId))
    assertTrue(SpeechRateBoost.isKey(SpeechRateBoost.PREF_DEFAULT))
    assertTrue(SpeechRateBoost.isKey(SpeechRateBoost.key(profileId)))
    assertFalse(SpeechRateBoost.isKey("pref_other"))

    prefs.edit().putString(VoiceProfiles.PREF_ACTIVE, profileId).commit()
    assertFalse(SpeechRateBoost.isActive(prefs))
    SpeechRateBoost.setValue(prefs, profileId, "3.5")
    assertTrue(SpeechRateBoost.isActive(prefs))
    assertEquals(3.5f, SpeechRateBoost.activeMultiplier(prefs), 0.0001f)

    VoiceProfiles.delete(prefs, profileId)
    assertFalse(prefs.contains(SpeechRateBoost.key(profileId)))
  }

  @Test
  fun sonicTimeStretcher_delegatesToSpeedUpFnAndPassesThroughOnFailure() {
    var calls = 0
    val stretcher =
      SonicTimeStretcher(16_000, channels = 1, speed = 2.0f) { input, frames, _, _, _, _, out ->
        calls++
        val written = frames / 2
        for (i in 0 until written) {
          out[i] = input[i * 2]
        }
        (frames.toLong() shl 32) or (written.toLong() and 0xFFFFFFFFL)
      }
    val chunk = FloatArray(1000) { it.toFloat() }
    val out = stretcher.process(chunk)
    assertEquals(1, calls)
    assertEquals(500, out.size)

    val passthrough =
      SonicTimeStretcher(16_000, channels = 1, speed = 2.0f) { _, _, _, _, _, _, _ -> -1L }
    val shortInput = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)
    assertEquals(0, passthrough.process(shortInput).size)
    val flushed = passthrough.flush()
    assertArrayEquals(shortInput, flushed, 0.0001f)
  }
}
