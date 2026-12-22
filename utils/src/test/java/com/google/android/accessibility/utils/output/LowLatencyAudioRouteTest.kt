/*
 * Copyright 2026 Backtalk contributors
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

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
import android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
import android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
import android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
import android.media.AudioManager.MODE_IN_CALL
import android.media.AudioManager.MODE_IN_COMMUNICATION
import android.media.AudioManager.MODE_NORMAL
import com.google.android.accessibility.utils.output.LowLatencyAudio.Companion.sendToMedia
import com.google.android.accessibility.utils.AudioModes
import com.google.android.accessibility.utils.SharedPreferencesUtils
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
class LowLatencyAudioRouteTest {
  @Test
  fun selectedEarpiece_respectsCallsAndHeadsets() {
    val builtIn = listOf(TYPE_BUILTIN_EARPIECE, TYPE_BUILTIN_SPEAKER)
    assertTrue(LowLatencyAudio.shouldPreferEarpiece(MODE_NORMAL, builtIn))
    assertFalse(LowLatencyAudio.shouldPreferEarpiece(MODE_IN_CALL, builtIn))
    assertFalse(LowLatencyAudio.shouldPreferEarpiece(MODE_IN_COMMUNICATION, builtIn))
    assertFalse(LowLatencyAudio.shouldPreferEarpiece(MODE_NORMAL, listOf(TYPE_BUILTIN_SPEAKER)))
    for (headset in listOf(TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_WIRED_HEADSET)) {
      assertFalse(LowLatencyAudio.shouldPreferEarpiece(MODE_NORMAL, builtIn + headset))
    }
  }

  @Test
  @Config(sdk = [26, 34])
  fun deviceEffects_applyToAccessibilityAndMedia() {
    val context = RuntimeEnvironment.getApplication()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    fun mode(usage: Int) = FailoverTextToSpeech.playbackMode(context, usage)
    val outputs = listOf(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY, AudioAttributes.USAGE_MEDIA)
    for (usage in outputs) assertEquals(AudioTrack.PERFORMANCE_MODE_NONE, mode(usage))
    assertEquals(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, mode(AudioAttributes.USAGE_VOICE_COMMUNICATION))
    assertEquals(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, mode(AudioAttributes.USAGE_NOTIFICATION_RINGTONE))
    prefs.edit().putBoolean(FailoverTextToSpeech.PREF_DEVICE_EFFECTS, false).apply()
    for (usage in outputs) assertEquals(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, mode(usage))
    prefs.edit().putBoolean(FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY, false).apply()
    for (usage in outputs) assertEquals(AudioTrack.PERFORMANCE_MODE_NONE, mode(usage))
  }

  @Test
  fun earpieceAfterCallWithEarbuds_goesToEarbuds() {
    assertTrue(sendToMedia(MODE_NORMAL, TYPE_BUILTIN_EARPIECE, null, TYPE_BLUETOOTH_A2DP, false))
  }

  @Test
  fun earpieceAfterCallWithoutEarbuds_goesToSpeaker() {
    assertTrue(sendToMedia(MODE_NORMAL, TYPE_BUILTIN_EARPIECE, null, TYPE_BUILTIN_SPEAKER, false))
  }

  @Test
  fun trackOnEarpieceWhileAndroidReportsEarbuds_goesToEarbuds() {
    assertTrue(sendToMedia(MODE_NORMAL, TYPE_BLUETOOTH_A2DP, TYPE_BUILTIN_EARPIECE, TYPE_BLUETOOTH_A2DP, false))
  }

  @Test
  fun keptAfterTrackLeftTheEarpiece_whileSticky() {
    assertTrue(sendToMedia(MODE_NORMAL, TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_A2DP, true))
  }

  @Test
  fun keptWhileOtherAudioTakesAccessibilityAudioToMedia() {
    assertTrue(
      sendToMedia(MODE_NORMAL, TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_A2DP, false, true)
    )
  }

  @Test
  fun detouredButAndroidRoutesElsewhere_leftAlone() {
    assertFalse(
      sendToMedia(MODE_NORMAL, TYPE_BUILTIN_SPEAKER, TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_A2DP, false, true)
    )
  }

  @Test
  fun androidRoutesToMedia_leftAlone() {
    assertFalse(sendToMedia(MODE_NORMAL, TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_A2DP, false))
    assertFalse(sendToMedia(MODE_NORMAL, TYPE_BUILTIN_SPEAKER, null, TYPE_BUILTIN_SPEAKER, false))
  }

  @Test
  fun duringCall_leftAlone() {
    assertFalse(sendToMedia(MODE_IN_CALL, TYPE_BUILTIN_EARPIECE, TYPE_BUILTIN_EARPIECE, TYPE_BLUETOOTH_A2DP, true))
    assertFalse(sendToMedia(MODE_IN_COMMUNICATION, TYPE_BLUETOOTH_SCO, null, TYPE_BLUETOOTH_A2DP, false))
  }

  @Test
  fun mediaOnEarpieceOrUnknown_leftAlone() {
    assertFalse(sendToMedia(MODE_NORMAL, TYPE_BUILTIN_EARPIECE, null, TYPE_BUILTIN_EARPIECE, false))
    assertFalse(sendToMedia(MODE_NORMAL, TYPE_BUILTIN_EARPIECE, null, null, true))
  }

  @Test
  fun playsOnCast_whenAccessibilityAudioOrTheTrackIsOnAWifiDisplay() {
    assertTrue(LowLatencyAudio.playsOnCast(AudioDeviceInfo.TYPE_REMOTE_SUBMIX, null))
    assertTrue(
      LowLatencyAudio.playsOnCast(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
      )
    )
    assertFalse(
      LowLatencyAudio.playsOnCast(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
      )
    )
  }

  @Test
  fun validAudioProperties_rejectZeroNegativeAndInvalidValues() {
    assertEquals(48_000, LowLatencyAudio.validSampleRate("0"))
    assertEquals(48_000, LowLatencyAudio.validSampleRate("-44100"))
    assertEquals(48_000, LowLatencyAudio.validSampleRate("bad"))
    assertEquals(48_000, LowLatencyAudio.validSampleRate(null))
    assertEquals(44_100, LowLatencyAudio.validSampleRate("44100"))

    assertEquals(192, LowLatencyAudio.validBurstFrames("0"))
    assertEquals(192, LowLatencyAudio.validBurstFrames("-64"))
    assertEquals(192, LowLatencyAudio.validBurstFrames("bad"))
    assertEquals(192, LowLatencyAudio.validBurstFrames(null))
    assertEquals(256, LowLatencyAudio.validBurstFrames("256"))
  }

  @Test
  fun feedbackControllerWithNullVibrator_doesNotThrow() {
    val context = RuntimeEnvironment.getApplication()
    val controller = FeedbackController(context, null, null)
    assertFalse(controller.playHaptic(0, null))
    controller.interrupt()
  }

  @Test
  fun audioModesWithNullManager_returnsNormal() {
    assertEquals(MODE_NORMAL, AudioModes.current(null))
  }
}
