/*
 * Copyright 2026 SandFly contributors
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
package com.google.android.accessibility.talkback.keyboard

import android.os.SystemClock
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.utils.output.SpeechController
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The Karsa keyboard's suggestion said right after the keyboard echo of a key. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SuggestionSpeechTest {
  private val spoken = mutableListOf<Pair<String, Int>>()
  private var stops = 0

  @Before
  fun setUp() {
    KarsaKeyboardHost.resetSuggestionSpeech()
    ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
    KarsaKeyboardHost.feedback = { feedback: Feedback ->
      val speech = feedback.failovers().first().speech()
      if (speech != null) {
        spoken += speech.text().toString() to speech.options()!!.mQueueMode
      }
      true
    }
    KarsaKeyboardHost.suggestionStopper = { stops++ }
  }

  @After
  fun tearDown() {
    KarsaKeyboardHost.resetSuggestionSpeech()
    KarsaKeyboardHost.feedback = null
    KarsaKeyboardHost.suggestionStopper = null
  }

  @Test
  fun waitsForTheTextChangeOfItsKey() {
    val keyTime = SystemClock.uptimeMillis()
    KarsaKeyboardHost.speakSuggestionAfterEcho("receive", keyTime)
    assertTrue(spoken.isEmpty())
    KarsaKeyboardHost.onTextChangeHandled()
    assertEquals(listOf("receive" to SpeechController.QUEUE_MODE_QUEUE), spoken)
  }

  @Test
  fun spokenAtOnceAfterTheTextChangeWasHandled() {
    val keyTime = SystemClock.uptimeMillis()
    ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
    KarsaKeyboardHost.onTextChangeHandled()
    KarsaKeyboardHost.speakSuggestionAfterEcho("receive", keyTime)
    assertEquals(listOf("receive" to SpeechController.QUEUE_MODE_QUEUE), spoken)
  }

  @Test
  fun spokenWhenNoTextChangeComes() {
    ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
    KarsaKeyboardHost.speakSuggestionAfterEcho("receive", SystemClock.uptimeMillis())
    ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
    assertEquals(listOf("receive" to SpeechController.QUEUE_MODE_QUEUE), spoken)
  }

  @Test
  fun nextKeyStopsIt() {
    ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
    KarsaKeyboardHost.speakSuggestionAfterEcho("receive", SystemClock.uptimeMillis())
    KarsaKeyboardHost.stopSuggestion()
    KarsaKeyboardHost.onTextChangeHandled()
    ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
    assertTrue(spoken.isEmpty())
    KarsaKeyboardHost.speakSuggestion("keyboard")
    KarsaKeyboardHost.stopSuggestion()
    assertEquals(1, stops)
  }
}
