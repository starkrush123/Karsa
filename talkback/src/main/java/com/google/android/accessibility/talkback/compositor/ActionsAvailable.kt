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

package com.google.android.accessibility.talkback.compositor

import android.content.SharedPreferences
import android.text.TextUtils
import androidx.core.content.edit
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.Role

/**
 * The Actions available sound and speech, for items with actions of their app beyond the standard
 * ones, such as Reply and Forward on a chat message.
 */
object ActionsAvailable {
  /** When the sound plays: [TIMING_OFF], [TIMING_FOCUS] or [TIMING_AFTER_SPEECH]. */
  const val PREF_SOUND_TIMING = "pref_actions_available_sound_timing"
  const val TIMING_OFF = "off"
  const val TIMING_FOCUS = "focus"
  const val TIMING_AFTER_SPEECH = "after_speech"

  /** Whether "Actions available" is spoken after the item. On by default. */
  const val PREF_SPEAK = "pref_speak_actions_available"

  /** Set once [migrateSpeakDefault] has run. */
  const val PREF_SPEAK_DEFAULT_ON = "pref_speak_actions_available_default_on"

  /** Set once [migrateSoundDefault] has run. */
  const val PREF_SOUND_DEFAULT_OFF = "pref_actions_available_sound_default_off"

  /**
   * Whether "Actions available" is spoken inline with the item instead of after the hint delay.
   * Off by default.
   */
  const val PREF_SPEAK_WITHOUT_PAUSE = "pref_speak_actions_available_without_pause"

  /** Whether the Actions available sound plays at all. */
  @JvmStatic
  fun isSoundOn(prefs: SharedPreferences): Boolean =
    prefs.getString(PREF_SOUND_TIMING, TIMING_OFF) != TIMING_OFF

  @JvmStatic
  fun isSoundAfterSpeech(prefs: SharedPreferences): Boolean =
    prefs.getString(PREF_SOUND_TIMING, TIMING_OFF) == TIMING_AFTER_SPEECH

  @JvmStatic fun isSpoken(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_SPEAK, true)

  /**
   * Speak Actions available became on by default. Drops a previously saved off value once so the
   * new default applies for existing users, while preserving future changes.
   */
  @JvmStatic
  fun migrateSpeakDefault(prefs: SharedPreferences) {
    if (prefs.getBoolean(PREF_SPEAK_DEFAULT_ON, false)) return
    prefs.edit {
      if (prefs.contains(PREF_SPEAK) && !prefs.getBoolean(PREF_SPEAK, true)) {
        remove(PREF_SPEAK)
      }
      putBoolean(PREF_SPEAK_DEFAULT_ON, true)
    }
  }

  /**
   * Actions available sound became off by default. Drops a previously saved focus value once so
   * the new default applies for existing users, while preserving after-speech and future changes.
   */
  @JvmStatic
  fun migrateSoundDefault(prefs: SharedPreferences) {
    if (prefs.getBoolean(PREF_SOUND_DEFAULT_OFF, false)) return
    prefs.edit {
      if (prefs.getString(PREF_SOUND_TIMING, null) == TIMING_FOCUS) {
        remove(PREF_SOUND_TIMING)
      }
      putBoolean(PREF_SOUND_DEFAULT_OFF, true)
    }
  }

  @JvmStatic
  fun isSpokenWithoutPause(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(PREF_SPEAK_WITHOUT_PAUSE, false)

  /**
   * Whether [node] has actions of its app: custom actions, whose IDs are not Android's, with a
   * label. Android's actions, such as click, long click, scroll, focus, select, expand, collapse,
   * dismiss and drag, don't count, even with a label of the app's, so a plain button has none. Keys
   * of on-screen keyboards don't count.
   */
  @JvmStatic
  fun has(node: AccessibilityNodeInfoCompat?): Boolean {
    if (node == null || !hasCustomAction(node.actionList)) {
      return false
    }
    val role = Role.getRole(node)
    return role != Role.ROLE_TEXT_ENTRY_KEY && role != Role.ROLE_KEYBOARD_KEY
  }

  /** Whether [actions] has a custom action with a label. */
  @JvmStatic
  fun hasCustomAction(actions: List<AccessibilityActionCompat>?): Boolean =
    actions != null &&
      actions.any { AccessibilityNodeInfoUtils.isCustomAction(it) && !TextUtils.isEmpty(it.label) }
}
