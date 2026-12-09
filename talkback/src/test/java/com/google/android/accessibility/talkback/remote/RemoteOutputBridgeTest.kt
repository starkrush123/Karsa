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

package com.google.android.accessibility.talkback.remote

import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteOutputBridgeTest {

  @Test
  fun buildSpeakOptionsForcesSpeechThroughMediaMicAndCalls() {
    val options = RemoteOutputBridge.buildSpeakOptions(priority = 0, language = null)

    assertEquals(SpeechController.QUEUE_MODE_QUEUE, options.mQueueMode)
    assertTrue((options.mFlags and FeedbackItem.FLAG_NO_HISTORY) != 0)
    assertTrue((options.mFlags and FeedbackItem.FLAG_FORCE_FEEDBACK) != 0)
    assertTrue((options.mFlags and FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE) != 0)
    assertTrue((options.mFlags and FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_MICROPHONE_ACTIVE) != 0)
    assertTrue((options.mFlags and FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_SSB_ACTIVE) != 0)
    assertTrue((options.mFlags and FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_PHONE_CALL_ACTIVE) != 0)
    assertNull(options.mSpeechParams)
  }

  @Test
  fun buildSpeakOptionsHighPriorityFlushesAndPreservesLanguage() {
    val options = RemoteOutputBridge.buildSpeakOptions(priority = 2, language = "id_ID")

    assertEquals(SpeechController.QUEUE_MODE_FLUSH_ALL, options.mQueueMode)
    assertEquals("id_ID", options.mSpeechParams?.getString("language"))
    assertTrue((options.mFlags and FeedbackItem.FLAG_FORCE_FEEDBACK_ALL) == FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)
  }
}
