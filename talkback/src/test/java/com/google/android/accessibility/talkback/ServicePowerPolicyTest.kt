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

package com.google.android.accessibility.talkback

import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServicePowerPolicyTest {

  @Test
  fun activeScreenOn_subscribesAllEventsAndEnablesCache() {
    assertEquals(
      AccessibilityEvent.TYPES_ALL_MASK,
      ServicePowerPolicy.desiredEventTypes(
        paused = false,
        screenInteractiveOrDisplayOn = true,
        speakWhenScreenOff = false,
        phoneRinging = false,
      ),
    )
    assertTrue(
      ServicePowerPolicy.desiredCacheEnabled(
        paused = false,
        screenInteractiveOrDisplayOn = true,
        phoneRinging = false,
      )
    )
  }

  @Test
  fun screenOffWithoutSpeech_dropsContentAndScrollAndDisablesCache() {
    val mask =
      ServicePowerPolicy.desiredEventTypes(
        paused = false,
        screenInteractiveOrDisplayOn = false,
        speakWhenScreenOff = false,
        phoneRinging = false,
      )
    // Keep non-zero mask so AMS keeps touch-exploration setup intact.
    assertNotEquals(0, mask)
    assertEquals(0, mask and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    assertEquals(0, mask and AccessibilityEvent.TYPE_VIEW_SCROLLED)
    assertEquals(0, mask and AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED)
    assertNotEquals(0, mask and AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    assertFalse(
      ServicePowerPolicy.desiredCacheEnabled(
        paused = false,
        screenInteractiveOrDisplayOn = false,
        phoneRinging = false,
      )
    )
  }

  @Test
  fun screenOffWithSpeakWhenScreenOff_keepsNotificationsOnlyExtra() {
    val mask =
      ServicePowerPolicy.desiredEventTypes(
        paused = false,
        screenInteractiveOrDisplayOn = false,
        speakWhenScreenOff = true,
        phoneRinging = false,
      )
    assertNotEquals(0, mask and AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED)
    assertEquals(0, mask and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
  }

  @Test
  fun phoneRingingWhileScreenOff_restoresFullEventMaskAndCache() {
    assertEquals(
      AccessibilityEvent.TYPES_ALL_MASK,
      ServicePowerPolicy.desiredEventTypes(
        paused = false,
        screenInteractiveOrDisplayOn = false,
        speakWhenScreenOff = false,
        phoneRinging = true,
      ),
    )
    assertTrue(
      ServicePowerPolicy.desiredCacheEnabled(
        paused = false,
        screenInteractiveOrDisplayOn = false,
        phoneRinging = true,
      )
    )
  }

  @Test
  fun paused_narrowsEventsAndDisablesCacheWhilePreservingShadeAndTouchEnd() {
    val screenOnMask =
      ServicePowerPolicy.desiredEventTypes(
        paused = true,
        screenInteractiveOrDisplayOn = true,
        speakWhenScreenOff = true,
        phoneRinging = false,
      )
    assertNotEquals(0, screenOnMask and AccessibilityEvent.TYPE_WINDOWS_CHANGED)
    assertNotEquals(0, screenOnMask and AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    assertNotEquals(0, screenOnMask and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    assertNotEquals(0, screenOnMask and AccessibilityEvent.TYPE_VIEW_SCROLLED)
    assertNotEquals(0, screenOnMask and AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertEquals(0, screenOnMask and AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)

    val screenOffMask =
      ServicePowerPolicy.desiredEventTypes(
        paused = true,
        screenInteractiveOrDisplayOn = false,
        speakWhenScreenOff = true,
        phoneRinging = false,
      )
    assertEquals(0, screenOffMask and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    assertEquals(0, screenOffMask and AccessibilityEvent.TYPE_VIEW_SCROLLED)
    assertFalse(
      ServicePowerPolicy.desiredCacheEnabled(
        paused = true,
        screenInteractiveOrDisplayOn = true,
        phoneRinging = false,
      )
    )
  }

  @Test
  fun pausedWaitingForOtherScreenReader_subscribesNoEventsAndDisablesCache() {
    assertEquals(
      0,
      ServicePowerPolicy.desiredEventTypes(
        paused = true,
        screenInteractiveOrDisplayOn = true,
        speakWhenScreenOff = true,
        phoneRinging = true,
        waitingForOtherScreenReader = true,
      ),
    )
    assertFalse(
      ServicePowerPolicy.desiredCacheEnabled(
        paused = true,
        screenInteractiveOrDisplayOn = true,
        phoneRinging = true,
      )
    )
  }

  @Test
  fun earlyScreenOffDrop_allowsDialerSpeechStateAndEnabledNotifications() {
    assertTrue(
      ServicePowerPolicy.shouldDropScreenOffEventEarly(
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        "android.widget.FrameLayout",
        speakWhenScreenOff = true,
        phoneRinging = false,
      )
    )
    assertFalse(
      ServicePowerPolicy.shouldDropScreenOffEventEarly(
        AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED,
        null,
        speakWhenScreenOff = true,
        phoneRinging = false,
      )
    )
    assertTrue(
      ServicePowerPolicy.shouldDropScreenOffEventEarly(
        AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED,
        null,
        speakWhenScreenOff = false,
        phoneRinging = false,
      )
    )
    assertFalse(
      ServicePowerPolicy.shouldDropScreenOffEventEarly(
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        "com.android.incallui.InCallActivity",
        speakWhenScreenOff = false,
        phoneRinging = false,
      )
    )
    assertFalse(
      ServicePowerPolicy.shouldDropScreenOffEventEarly(
        AccessibilityEvent.TYPE_SPEECH_STATE_CHANGE,
        null,
        speakWhenScreenOff = false,
        phoneRinging = false,
      )
    )
  }
}
