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

package com.google.android.accessibility.talkback.audio

import com.google.android.accessibility.talkback.audio.AccessibilityAudioOutput.TargetSpec
import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilityAudioOutputTest {

  @Test
  fun parseSpec_handlesDefaultAndSpeaker() {
    assertEquals(TargetSpec.Clear, AccessibilityAudioOutput.parseSpec(""))
    assertEquals(TargetSpec.Clear, AccessibilityAudioOutput.parseSpec("  "))
    assertEquals(TargetSpec.Clear, AccessibilityAudioOutput.parseSpec("default"))
    assertEquals(TargetSpec.Speaker, AccessibilityAudioOutput.parseSpec("speaker"))
  }

  @Test
  fun parseSpec_handlesNamedDevicesAndColons() {
    assertEquals(
      TargetSpec.Device(8, "Pixel Buds"),
      AccessibilityAudioOutput.parseSpec("device:8:Pixel Buds"),
    )
    assertEquals(
      TargetSpec.Device(26, "Earbuds: Pro"),
      AccessibilityAudioOutput.parseSpec("device:26:Earbuds: Pro"),
    )
    assertEquals(
      TargetSpec.Device(0, "Legacy Headset"),
      AccessibilityAudioOutput.parseSpec("device:Legacy Headset"),
    )
  }

  @Test
  fun parseSpec_fallsBackToClearOnMalformedInput() {
    assertEquals(TargetSpec.Clear, AccessibilityAudioOutput.parseSpec("device:"))
    assertEquals(TargetSpec.Clear, AccessibilityAudioOutput.parseSpec("device:8:"))
    assertEquals(TargetSpec.Clear, AccessibilityAudioOutput.parseSpec("unknown"))
  }
}
