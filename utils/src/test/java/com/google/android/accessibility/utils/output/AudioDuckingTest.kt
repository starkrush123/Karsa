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

import android.media.AudioManager
import android.os.Looper
import java.time.Duration
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34])
class AudioDuckingTest {
  private val app = RuntimeEnvironment.getApplication().apply {
    // The library test app lacks the receiver permission that AndroidX merges into the app.
    shadowOf(this).grantPermissions("$packageName.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  private val audio = shadowOf(app.getSystemService(AudioManager::class.java))
  private val speech = SpeechControllerImpl(app, null, null).apply { setUseAudioFocus(true) }

  private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

  @Test
  fun newSpeechCancelsReleaseAndRestartsTheHalfSecondWait() {
    speech.handleSpeechStarting()
    val request = audio.lastAudioFocusRequest
    assertNotNull(request)
    speech.handleSpeechCompleted(SpeechController.STATUS_SPOKEN)
    advance(499)
    assertNull(audio.lastAbandonedAudioFocusRequest)
    speech.handleSpeechStarting()
    advance(1)
    assertSame(request, audio.lastAudioFocusRequest)
    assertNull(audio.lastAbandonedAudioFocusRequest)
    speech.handleSpeechCompleted(SpeechController.STATUS_SPOKEN)
    advance(500)
    assertNotNull(audio.lastAbandonedAudioFocusRequest)
  }

  @Test
  fun disablingDuckingReleasesFocusImmediately() {
    speech.handleSpeechStarting()
    speech.handleSpeechCompleted(SpeechController.STATUS_SPOKEN)
    speech.setUseAudioFocus(false)
    assertNotNull(audio.lastAbandonedAudioFocusRequest)
  }

  @Test
  fun shutdownReleasesFocusImmediately() {
    speech.handleSpeechStarting()
    speech.handleSpeechCompleted(SpeechController.STATUS_SPOKEN)
    speech.shutdown()
    assertNotNull(audio.lastAbandonedAudioFocusRequest)
  }

  @Test
  fun deniedFocusIsNeverReleased() {
    audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
    speech.handleSpeechStarting()
    speech.handleSpeechCompleted(SpeechController.STATUS_SPOKEN)
    advance(500)
    assertNull(audio.lastAbandonedAudioFocusRequest)
  }
}
