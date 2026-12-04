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

package com.google.android.accessibility.talkback.compositor

import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.compositor.Compositor.EVENT_TYPE_INPUT_TEXT_PASSWORD_ADD
import com.google.android.accessibility.talkback.compositor.Compositor.EVENT_TYPE_INPUT_TEXT_PASSWORD_REMOVE
import com.google.android.accessibility.talkback.compositor.Compositor.HandleEventOptions
import com.google.android.accessibility.talkback.compositor.rule.InputTextPasswordFeedbackRules
import com.google.android.accessibility.utils.OwnKeyboards
import com.google.android.accessibility.utils.monitor.CollectionState
import com.google.android.accessibility.utils.monitor.InputModeTracker
import java.util.function.Function
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InputTextPasswordFeedbackRulesTest {
  private lateinit var service: TalkBackService
  private lateinit var globalVariables: GlobalVariables
  private lateinit var rules: MutableMap<Int, Function<HandleEventOptions, EventFeedback>>

  @Before
  fun setUp() {
    service = Robolectric.buildService(TalkBackService::class.java).get()
    OwnKeyboards.resetBrailleTypingSoundForTesting()
    globalVariables = GlobalVariables(service, InputModeTracker(), CollectionState(), null)
    rules = HashMap()
    InputTextPasswordFeedbackRules.addFeedbackRules(rules, service, globalVariables)
  }

  @After
  fun tearDown() {
    OwnKeyboards.resetBrailleTypingSoundForTesting()
  }

  @Test
  fun typingInPasswordFieldPlaysSoundWithoutBulletSpeech() {
    globalVariables.setPasswordTypingSoundWillPlay { true }

    val feedback = rules.getValue(EVENT_TYPE_INPUT_TEXT_PASSWORD_ADD).apply(passwordEvent())

    assertEquals(R.raw.password_typing, feedback.earcon())
    assertFalse(feedback.ttsOutput().isPresent)
  }

  @Test
  fun typingInPasswordFieldFallsBackToBulletWhenSoundDisabled() {
    globalVariables.setPasswordTypingSoundWillPlay { false }

    val feedback = rules.getValue(EVENT_TYPE_INPUT_TEXT_PASSWORD_ADD).apply(passwordEvent())

    assertEquals(-1, feedback.earcon())
    assertTrue(feedback.ttsOutput().isPresent)
    assertEquals(service.getString(R.string.symbol_bullet), feedback.ttsOutput().get().toString())
  }

  @Test
  fun typingInPasswordFieldDoesNotCollideWithRecentBrailleTypingSound() {
    globalVariables.setPasswordTypingSoundWillPlay { true }
    OwnKeyboards.markBrailleTypingSound()

    val feedback = rules.getValue(EVENT_TYPE_INPUT_TEXT_PASSWORD_ADD).apply(passwordEvent())

    assertEquals(-1, feedback.earcon())
    assertFalse(feedback.ttsOutput().isPresent)
  }

  @Test
  fun deletingInPasswordFieldStillSpeaksBulletDeletion() {
    globalVariables.setPasswordTypingSoundWillPlay { true }

    val feedback = rules.getValue(EVENT_TYPE_INPUT_TEXT_PASSWORD_REMOVE).apply(passwordEvent())

    assertEquals(-1, feedback.earcon())
    assertTrue(feedback.ttsOutput().isPresent)
    assertTrue(
      feedback.ttsOutput().get().toString().contains(service.getString(R.string.symbol_bullet))
    )
  }

  private fun passwordEvent(): HandleEventOptions {
    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)
    event.eventTime = SystemClock.uptimeMillis()
    event.isPassword = true
    return HandleEventOptions().`object`(event)
  }
}
