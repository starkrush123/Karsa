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

import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent

/**
 * Decides which accessibility events and framework node-cache state Karsa needs across active,
 * paused, and screen-off states without dropping spoken features or incoming call announcements.
 */
object ServicePowerPolicy {
  private const val CLASS_DIALER = "com.android.incallui.InCallActivity"

  private const val PAUSED_SCREEN_ON_EVENTS =
    AccessibilityEvent.TYPE_WINDOWS_CHANGED or
      AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
      AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
      AccessibilityEvent.TYPE_VIEW_SCROLLED or
      AccessibilityEvent.TYPE_TOUCH_INTERACTION_END

  private const val PAUSED_SCREEN_OFF_EVENTS =
    AccessibilityEvent.TYPE_WINDOWS_CHANGED or AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

  // Keep TYPE_WINDOW_STATE_CHANGED non-zero so AMS preserves touch-exploration state across screen off.
  private const val SCREEN_OFF_BASE_EVENTS =
    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_SPEECH_STATE_CHANGE

  private const val INTERACTIVE_AUDIO_CHECK_EVENTS =
    AccessibilityEvent.TYPE_TOUCH_INTERACTION_START or
      AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED or
      AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
      AccessibilityEvent.TYPE_VIEW_CLICKED

  @JvmStatic
  @JvmOverloads
  fun desiredEventTypes(
    paused: Boolean,
    screenInteractiveOrDisplayOn: Boolean,
    speakWhenScreenOff: Boolean,
    phoneRinging: Boolean,
    waitingForOtherScreenReader: Boolean = false,
  ): Int {
    if (paused) {
      if (waitingForOtherScreenReader) {
        return 0
      }
      return if (screenInteractiveOrDisplayOn) PAUSED_SCREEN_ON_EVENTS else PAUSED_SCREEN_OFF_EVENTS
    }
    if (screenInteractiveOrDisplayOn || phoneRinging) {
      return AccessibilityEvent.TYPES_ALL_MASK
    }
    return if (speakWhenScreenOff) {
      SCREEN_OFF_BASE_EVENTS or AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
    } else {
      SCREEN_OFF_BASE_EVENTS
    }
  }

  @JvmStatic
  fun desiredCacheEnabled(
    paused: Boolean,
    screenInteractiveOrDisplayOn: Boolean,
    phoneRinging: Boolean,
  ): Boolean = !paused && (screenInteractiveOrDisplayOn || phoneRinging)

  @JvmStatic
  fun shouldDropScreenOffEventEarly(
    eventType: Int,
    className: CharSequence?,
    speakWhenScreenOff: Boolean,
    phoneRinging: Boolean,
  ): Boolean {
    if (phoneRinging || eventType == AccessibilityEvent.TYPE_SPEECH_STATE_CHANGE) {
      return false
    }
    if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && TextUtils.equals(CLASS_DIALER, className)) {
      return false
    }
    return !(speakWhenScreenOff && eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED)
  }

  @JvmStatic
  fun shouldEnsureAudioRoutingOnEvent(eventType: Int): Boolean =
    (eventType and INTERACTIVE_AUDIO_CHECK_EVENTS) != 0
}
