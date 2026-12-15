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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.After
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
  fun split_disabled_sendsFullRateToEngine() {
    assertEquals(SpeechRateBoost.SplitRate(3.0f, 1f), SpeechRateBoost.split(3.0f, false))
    assertEquals(SpeechRateBoost.SplitRate(1.0f, 1f), SpeechRateBoost.split(1.0f, false))
  }

  @Test
  fun split_enabled_doublesRateCapsEngineAt150AndRoutesRemainderToSonic() {
    val at50 = SpeechRateBoost.split(0.5f, true)
    assertEquals(1.0f, at50.engineRate, 0.0001f)
    assertEquals(1.0f, at50.sonicSpeed, 0.0001f)

    val at100 = SpeechRateBoost.split(1.0f, true)
    assertEquals(1.5f, at100.engineRate, 0.0001f)
    assertEquals(2.0f / 1.5f, at100.sonicSpeed, 0.0001f)

    val at150 = SpeechRateBoost.split(1.5f, true)
    assertEquals(1.5f, at150.engineRate, 0.0001f)
    assertEquals(2.0f, at150.sonicSpeed, 0.0001f)

    val at300 = SpeechRateBoost.split(3.0f, true)
    assertEquals(1.5f, at300.engineRate, 0.0001f)
    assertEquals(4.0f, at300.sonicSpeed, 0.0001f)

    val at600 = SpeechRateBoost.split(6.0f, true)
    assertEquals(1.5f, at600.engineRate, 0.0001f)
    assertEquals(8.0f, at600.sonicSpeed, 0.0001f)
  }

  @Test
  fun preferences_isolateDefaultAndVoiceProfiles_andCleanUpOnDelete() {
    assertFalse(SpeechRateBoost.isOn(prefs, ""))
    SpeechRateBoost.setOn(prefs, "", true)
    assertTrue(SpeechRateBoost.isActiveOn(prefs))

    val profileId =
      VoiceProfiles.create(prefs, "Fast", "com.example.tts", "100", "3.0", "1.0", false, "", true, false)
    assertFalse(SpeechRateBoost.isOn(prefs, profileId))
    assertTrue(SpeechRateBoost.isKey(SpeechRateBoost.PREF_DEFAULT))
    assertTrue(SpeechRateBoost.isKey(SpeechRateBoost.key(profileId)))
    assertFalse(SpeechRateBoost.isKey("pref_other"))

    prefs.edit().putString(VoiceProfiles.PREF_ACTIVE, profileId).commit()
    assertFalse(SpeechRateBoost.isActiveOn(prefs))
    SpeechRateBoost.setOn(prefs, profileId, true)
    assertTrue(SpeechRateBoost.isActiveOn(prefs))

    VoiceProfiles.delete(prefs, profileId)
    assertFalse(prefs.contains(SpeechRateBoost.key(profileId)))
  }

  @Test
  fun sonicTimeStretcher_scalesDurationAndPreservesPitchAcrossChunks() {
    val sampleRate = 24_000
    val totalFrames = sampleRate // 1 second
    val freqHz = 180.0
    val source =
      FloatArray(totalFrames) { i ->
        (sin(2.0 * PI * freqHz * i / sampleRate) * 0.8).toFloat()
      }

    for (speed in floatArrayOf(1.5f, 2.0f, 3.0f, 4.0f, 8.0f)) {
      val stretcher = SonicTimeStretcher(sampleRate, channels = 1, speed = speed)
      val outChunks = ArrayList<FloatArray>()
      var offset = 0
      val chunkSize = 1024
      while (offset < source.size) {
        val end = minOf(source.size, offset + chunkSize)
        val piece = stretcher.process(source.copyOfRange(offset, end))
        if (piece.isNotEmpty()) outChunks.add(piece)
        offset = end
      }
      val tail = stretcher.flush()
      if (tail.isNotEmpty()) outChunks.add(tail)

      val output = FloatArray(outChunks.sumOf { it.size })
      var pos = 0
      for (chunk in outChunks) {
        chunk.copyInto(output, pos)
        pos += chunk.size
      }

      val actualRatio = totalFrames.toFloat() / output.size.toFloat()
      assertTrue(
        "speed $speed produced ratio $actualRatio",
        abs(actualRatio - speed) / speed < 0.08f,
      )
      val estimatedHz = estimateFrequency(output, sampleRate)
      assertTrue(
        "speed $speed shifted pitch to $estimatedHz Hz",
        abs(estimatedHz - freqHz) < 12.0,
      )
    }
  }

  @Test
  fun sonicTimeStretcher_flushesShortUtteranceAndHandlesStereoSilence() {
    val shortStretcher = SonicTimeStretcher(16_000, channels = 1, speed = 2.0f)
    val shortInput = FloatArray(200) { i -> sin(2.0 * PI * 200.0 * i / 16_000).toFloat() * 0.5f }
    assertEquals(0, shortStretcher.process(shortInput).size)
    val flushed = shortStretcher.flush()
    assertTrue("short utterance flush should produce audio", flushed.isNotEmpty())
    assertTrue("short utterance flush should stay bounded", flushed.size <= 120)

    val stereoStretcher = SonicTimeStretcher(16_000, channels = 2, speed = 2.5f)
    val silence = FloatArray(8_000 * 2)
    val out = stereoStretcher.process(silence)
    assertTrue(out.isNotEmpty())
    assertTrue(out.all { it == 0f })
  }

  private fun estimateFrequency(samples: FloatArray, sampleRate: Int): Double {
    var crossings = 0
    var first = -1
    var last = -1
    for (i in 1 until samples.size) {
      if (samples[i - 1] <= 0f && samples[i] > 0f) {
        if (first < 0) first = i
        last = i
        crossings++
      }
    }
    if (crossings < 2 || last <= first) return 0.0
    return (crossings - 1).toDouble() * sampleRate / (last - first)
  }
}
