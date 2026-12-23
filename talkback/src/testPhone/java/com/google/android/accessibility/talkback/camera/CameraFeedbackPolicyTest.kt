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

package com.google.android.accessibility.talkback.camera

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraFeedbackPolicyTest {
  @Test
  fun audioAlwaysAllowedWhenNotRecording() {
    for (mode in VideoRecordingGuidanceMode.entries) {
      assertTrue(shouldAllowAudioOutput(isRecording = false, mode = mode, privateAudioConnected = false))
      assertTrue(shouldAllowAudioOutput(isRecording = false, mode = mode, privateAudioConnected = true))
    }
  }

  @Test
  fun adaptiveModeAllowsAudioOnlyWithPrivateOutput() {
    assertFalse(shouldAllowAudioOutput(isRecording = true, mode = VideoRecordingGuidanceMode.ADAPTIVE, privateAudioConnected = false))
    assertTrue(shouldAllowAudioOutput(isRecording = true, mode = VideoRecordingGuidanceMode.ADAPTIVE, privateAudioConnected = true))
  }

  @Test
  fun explicitRecordingAudioPoliciesAreHonored() {
    assertTrue(shouldAllowAudioOutput(isRecording = true, mode = VideoRecordingGuidanceMode.ALWAYS_SPOKEN, privateAudioConnected = false))
    assertFalse(shouldAllowAudioOutput(isRecording = true, mode = VideoRecordingGuidanceMode.HAPTICS_ONLY, privateAudioConnected = true))
    assertFalse(shouldAllowAudioOutput(isRecording = true, mode = VideoRecordingGuidanceMode.OFF, privateAudioConnected = true))
  }
}
