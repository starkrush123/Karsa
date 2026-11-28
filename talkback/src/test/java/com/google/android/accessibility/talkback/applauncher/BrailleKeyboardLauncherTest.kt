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
package com.google.android.accessibility.talkback.applauncher

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.google.android.accessibility.talkback.ActorState
import com.google.android.accessibility.talkback.ActorStateWritable
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.applauncher.BrailleKeyboardLauncher.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrailleKeyboardLauncherTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  @Test
  fun decide_prioritizesOverlayAndActiveKeyboard() {
    assertEquals(
      Action.SWITCH_FROM_OVERLAY,
      BrailleKeyboardLauncher.decide(
        overlayShowing = true,
        brailleKeyboardShown = false,
        softKeyboardActive = true,
        launcherScreen = true,
      ),
    )
    assertEquals(
      Action.ALREADY_OPEN,
      BrailleKeyboardLauncher.decide(
        overlayShowing = false,
        brailleKeyboardShown = true,
        softKeyboardActive = true,
        launcherScreen = true,
      ),
    )
    assertEquals(
      Action.SWITCH_TO_BRAILLE_KEYBOARD,
      BrailleKeyboardLauncher.decide(
        overlayShowing = false,
        brailleKeyboardShown = false,
        softKeyboardActive = true,
        launcherScreen = true,
      ),
    )
    assertEquals(
      Action.OPEN_LAUNCHER,
      BrailleKeyboardLauncher.decide(
        overlayShowing = false,
        brailleKeyboardShown = false,
        softKeyboardActive = false,
        launcherScreen = true,
      ),
    )
    assertEquals(
      Action.NO_KEYBOARD_OPEN,
      BrailleKeyboardLauncher.decide(
        overlayShowing = false,
        brailleKeyboardShown = false,
        softKeyboardActive = false,
        launcherScreen = false,
      ),
    )
  }

  @Test
  fun run_whenOutsideHomeWithNoKeyboardOpen_speaksNoKeyboardIsOpen() {
    val service = Robolectric.setupService(DummyAccessibilityService::class.java)
    val screenInput = dummyScreenInput(service)
    val spoken = mutableListOf<String>()
    assertTrue(
      BrailleKeyboardLauncher.run(
        service,
        screenInput,
        isBrailleKeyboardShown = false,
        speak = spoken::add,
      )
    )
    assertEquals(listOf(context.getString(R.string.braille_keyboard_no_keyboard_open)), spoken)
  }

  @Test
  fun run_whenBrailleKeyboardAlreadyOpen_doesNotSpeakError() {
    val service = Robolectric.setupService(DummyAccessibilityService::class.java)
    val screenInput = dummyScreenInput(service)
    val spoken = mutableListOf<String>()
    assertTrue(
      BrailleKeyboardLauncher.run(
        service,
        screenInput,
        isBrailleKeyboardShown = true,
        speak = spoken::add,
      )
    )
    assertTrue(spoken.isEmpty())
  }

  @Test
  @Config(sdk = [32])
  fun switchToBrailleKeyboard_belowAndroid13WhenDisabled_speaksAndOpensImeSettings() {
    val service = Robolectric.setupService(DummyAccessibilityService::class.java)
    val spoken = mutableListOf<String>()
    assertFalse(BrailleKeyboardLauncher.switchToBrailleKeyboard(service, spoken::add))
    assertEquals(listOf(context.getString(R.string.switch_to_braille_keyboard_failure_msg)), spoken)
    val started = Shadows.shadowOf(service).nextStartedActivity
    assertNotNull(started)
    assertEquals(Settings.ACTION_INPUT_METHOD_SETTINGS, started.action)
    assertTrue((started.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
  }

  @Test
  fun defaultTopAndBottomGestureRunsSwitchToBrailleKeyboard() {
    assertEquals(
      context.getString(R.string.shortcut_value_braille_keyboard),
      context.getString(R.string.pref_shortcut_2finger_2tap_top_bottom_default),
    )
  }

  private fun dummyScreenInput(service: AccessibilityService): BrailleScreenInput {
    val pipeline = Pipeline.FeedbackReturner { true }
    val actorState =
      ActorState(
        ActorStateWritable(
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
        )
      )
    val host =
      object : BrailleScreenInputHost {
        override fun runCommand(value: String) {}

        override fun canType(): Boolean = false

        override fun isBrailleKeyboardShown(): Boolean = false

        override fun switchToBrailleKeyboard(): Boolean = false

        override fun findText(
          text: String,
          forward: Boolean,
          wrap: Boolean,
          onWrap: Runnable,
        ): Boolean = false
      }
    return BrailleScreenInput(service, pipeline, actorState, host)
  }

  private class DummyAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {}

    override fun onInterrupt() {}
  }
}
