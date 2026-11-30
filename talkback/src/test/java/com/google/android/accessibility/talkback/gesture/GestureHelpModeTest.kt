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
package com.google.android.accessibility.talkback.gesture

import android.accessibilityservice.AccessibilityService
import android.content.Context
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.gestures.GestureManifold
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GestureHelpModeTest {
  private lateinit var context: Context
  private lateinit var mapping: GestureShortcutMapping
  private val spoken = mutableListOf<String>()
  private var keyPracticeActive = false

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    FormFactorUtils.initialize(context)
    spoken.clear()
    keyPracticeActive = false
    SharedPreferencesUtils.getSharedPreferences(context).edit().clear().commit()
    GestureProfiles.load(SharedPreferencesUtils.getSharedPreferences(context))
    mapping = GestureShortcutMapping(context)
    GestureHelpMode.start(
      object : GestureHelpMode.Host {
        override fun context() = context

        override fun speak(text: CharSequence) {
          spoken.add(text.toString())
        }

        override fun gestureMapping() = mapping

        override fun setKeyPracticeActive(active: Boolean) {
          keyPracticeActive = active
        }
      }
    )
  }

  @After
  fun tearDown() {
    GestureHelpMode.stop()
    SharedPreferencesUtils.getSharedPreferences(context).edit().clear().commit()
    GestureProfiles.load(SharedPreferencesUtils.getSharedPreferences(context))
  }

  @Test
  fun voiceOverLayoutAnnouncesActiveExitGesturesAndStopsOnFourFingerDoubleTap() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    GestureLayout.select(prefs, GestureLayout.VOICEOVER)
    mapping = GestureShortcutMapping(context)

    GestureHelpMode.enter()
    assertTrue(GestureHelpMode.isActive())
    assertTrue(keyPracticeActive)
    val startSpeech = spoken.last()
    val fourFingerDoubleTap =
      GestureShortcutMapping.getGestureString(
        context,
        AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP,
      )!!
    val twoFingerScrub =
      GestureShortcutMapping.getGestureString(context, GestureManifold.GESTURE_2_FINGER_SCRUB)!!
    assertTrue("Expected 4-finger double tap in: $startSpeech", startSpeech.contains(fourFingerDoubleTap))
    assertTrue("Expected 2-finger scrub in: $startSpeech", startSpeech.contains(twoFingerScrub))

    val nextAction = context.getString(R.string.shortcut_value_next)
    assertTrue(GestureHelpMode.onGesture(AccessibilityService.GESTURE_SWIPE_RIGHT, nextAction))
    assertTrue(GestureHelpMode.isActive())
    assertTrue(spoken.last().contains(GestureShortcutMapping.getActionString(context, nextAction)))

    val practiceAction = context.getString(R.string.shortcut_value_practice_gestures)
    assertTrue(
      GestureHelpMode.onGesture(AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP, practiceAction)
    )
    assertFalse(GestureHelpMode.isActive())
    assertFalse(keyPracticeActive)
    assertTrue(spoken.last().contains(context.getString(R.string.gesture_help_stopped)))
  }

  @Test
  fun activeBackGestureAndScrubFallbackExitHelpMode() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    GestureLayout.select(prefs, GestureLayout.KARSA)
    mapping = GestureShortcutMapping(context)

    GestureHelpMode.enter()
    val startSpeech = spoken.last()
    val backName =
      GestureShortcutMapping.getGestureString(
        context,
        AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT,
      )!!
    assertTrue("Expected Karsa Back gesture in: $startSpeech", startSpeech.contains(backName))

    // Back gesture exits help mode.
    val backAction = context.getString(R.string.shortcut_value_back)
    assertTrue(
      GestureHelpMode.onGesture(AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT, backAction)
    )
    assertFalse(GestureHelpMode.isActive())

    // Two-finger scrub always exits even when unassigned in Karsa layout.
    GestureHelpMode.enter()
    assertTrue(GestureHelpMode.isActive())
    assertTrue(
      GestureHelpMode.onGesture(
        GestureManifold.GESTURE_2_FINGER_SCRUB,
        context.getString(R.string.shortcut_value_unassigned),
      )
    )
    assertFalse(GestureHelpMode.isActive())
  }

  @Test
  fun screenOffAndEscapeExitHelpMode() {
    GestureHelpMode.enter()
    assertTrue(GestureHelpMode.isActive())
    GestureHelpMode.onKeyPracticeExit("Escape", null)
    assertFalse(GestureHelpMode.isActive())
    assertFalse(keyPracticeActive)
    assertTrue(spoken.last().contains("Escape"))

    GestureHelpMode.enter()
    val beforeScreenOff = spoken.size
    GestureHelpMode.onScreenChanged(isInteractive = false)
    assertFalse(GestureHelpMode.isActive())
    assertFalse(keyPracticeActive)
    assertTrue(spoken.size == beforeScreenOff)
  }
}
