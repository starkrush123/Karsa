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

import android.content.Context
import android.util.Pair
import com.google.android.accessibility.braille.common.BrailleImeAction
import com.google.android.accessibility.braille.common.BrailleUserPreferences
import com.google.android.accessibility.braille.interfaces.BrailleCharacter
import com.google.android.accessibility.brailleime.input.DotHoldSwipe
import com.google.android.accessibility.brailleime.input.Swipe
import com.google.android.accessibility.brailleime.input.Swipe.Direction
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.applauncher.BrailleScreenInput.AppsAction
import com.google.android.accessibility.talkback.applauncher.BrailleScreenInput.Mode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrailleScreenInputTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  @After
  fun resetGestures() {
    BrailleUserPreferences.resetAllGestureActionMap(context)
  }

  @Test
  fun defaultNewLineGestureLaunchesAndTwoFingerSwipeUpDoesNot() {
    val defaultNewLine = Swipe(Direction.RIGHT, /* touchCount= */ 2)
    val oldLaunch = Swipe(Direction.UP, /* touchCount= */ 2)
    assertTrue(BrailleScreenInput.isNewLineGesture(context, defaultNewLine))
    assertFalse(BrailleScreenInput.isNewLineGesture(context, oldLaunch))
    assertEquals(
      AppsAction.LAUNCH,
      BrailleScreenInput.appsActionForGesture(defaultNewLine, isNewLine = true),
    )
    assertNull(BrailleScreenInput.appsActionForGesture(oldLaunch, isNewLine = false))
  }

  @Test
  fun customizedNewLineGestureMatchesBothSwipeAndDotHoldSwipe() {
    val customSwipe = Swipe(Direction.UP, /* touchCount= */ 2)
    val customDotHold =
      DotHoldSwipe(Swipe(Direction.RIGHT, /* touchCount= */ 2), BrailleCharacter.DOT4)
    BrailleUserPreferences.writeGestureAction(
      context,
      Pair.create(BrailleImeAction.ADD_NEWLINE, listOf(customSwipe.id, customDotHold.id)),
    )
    assertTrue(BrailleScreenInput.isNewLineGesture(context, customSwipe))
    assertTrue(BrailleScreenInput.isNewLineGesture(context, customDotHold))
    assertFalse(
      BrailleScreenInput.isNewLineGesture(context, Swipe(Direction.RIGHT, /* touchCount= */ 2))
    )
    assertEquals(
      AppsAction.LAUNCH,
      BrailleScreenInput.appsActionForGesture(
        customDotHold,
        isNewLine = BrailleScreenInput.isNewLineGesture(context, customDotHold),
      ),
    )
  }

  @Test
  fun swipesNavigateAppsDeleteClearAndSplitLaunch() {
    assertEquals(
      AppsAction.PREVIOUS_APP,
      BrailleScreenInput.appsActionForGesture(Swipe(Direction.UP, 1), isNewLine = false),
    )
    assertEquals(
      AppsAction.NEXT_APP,
      BrailleScreenInput.appsActionForGesture(Swipe(Direction.DOWN, 1), isNewLine = false),
    )
    assertEquals(
      AppsAction.DELETE_CELL,
      BrailleScreenInput.appsActionForGesture(Swipe(Direction.LEFT, 1), isNewLine = false),
    )
    assertEquals(
      AppsAction.CLEAR,
      BrailleScreenInput.appsActionForGesture(Swipe(Direction.LEFT, 2), isNewLine = false),
    )
    assertEquals(
      AppsAction.LAUNCH_SPLIT,
      BrailleScreenInput.appsActionForGesture(Swipe(Direction.UP, 3), isNewLine = false),
    )
  }

  @Test
  fun launcherModeUsesBrailleKeyboardOpenAndCloseSoundsWhileOtherModesUseChimes() {
    assertEquals(
      com.google.android.accessibility.braille.common.R.raw.braille_keyboard_opened,
      BrailleScreenInput.openSoundFor(Mode.APPS),
    )
    assertEquals(
      com.google.android.accessibility.braille.common.R.raw.braille_keyboard_closed,
      BrailleScreenInput.closeSoundFor(Mode.APPS),
    )
    for (mode in listOf(Mode.COMMANDS, Mode.FIND, Mode.RECORD)) {
      assertEquals(R.raw.chime_up, BrailleScreenInput.openSoundFor(mode))
      assertEquals(R.raw.chime_down, BrailleScreenInput.closeSoundFor(mode))
    }
  }
}
