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
package com.google.android.accessibility.talkback.focusmanagement.interpreter

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.focusmanagement.action.TouchExplorationAction
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.monitor.InputModeTracker
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TouchExplorationInterpreterTest {
  private lateinit var context: Context
  private lateinit var interpreter: TouchExplorationInterpreter
  private val emptyActions = mutableListOf<Long>()

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    interpreter = TouchExplorationInterpreter(InputModeTracker(), context)
    emptyActions.clear()
    interpreter.addTouchExplorationActionListener { action, _ ->
      if (action.type == TouchExplorationAction.HOVER_ENTER && action.touchedFocusableNode == null) {
        emptyActions.add(SystemClock.uptimeMillis())
      }
      true
    }
  }

  private fun emptyNode(): AccessibilityNodeInfoCompat =
    AccessibilityNodeInfoCompat.wrap(
      AccessibilityNodeInfo.obtain().apply {
        isVisibleToUser = true
        isFocusable = false
        isClickable = false
        isScreenReaderFocusable = false
      }
    )

  private fun focusableNode(): AccessibilityNodeInfoCompat =
    AccessibilityNodeInfoCompat.wrap(
      AccessibilityNodeInfo.obtain().apply {
        isVisibleToUser = true
        isFocusable = true
        isClickable = true
        text = "Button"
      }
    )

  private fun send(eventType: Int) {
    val event =
      AccessibilityEvent.obtain(eventType).apply { eventTime = SystemClock.uptimeMillis() }
    interpreter.onAccessibilityEvent(event, EVENT_ID_UNTRACKED)
  }

  private fun advance(ms: Long) {
    shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
  }

  @Test
  fun emptyAreaFeedbackRepeatsUntilExplorationEnds() {
    send(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START)
    interpreter.onTouchExplorationStarted()
    interpreter.onNodeTouched(emptyNode(), EVENT_ID_UNTRACKED)

    advance(40)
    assertEquals(1, emptyActions.size)

    advance(450)
    assertEquals(4, emptyActions.size)
    emptyActions.zipWithNext().forEach { (before, after) ->
      assertEquals(150L, after - before)
    }

    interpreter.onTouchExplorationEnded()
    val countAfterEnd = emptyActions.size
    advance(500)
    assertEquals(countAfterEnd, emptyActions.size)
  }

  @Test
  fun emptyAreaFeedbackStopsWhenHoverEntersFocusableItem() {
    send(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START)
    interpreter.onTouchExplorationStarted()
    interpreter.onNodeTouched(emptyNode(), EVENT_ID_UNTRACKED)

    advance(190)
    assertTrue(emptyActions.size >= 2)

    interpreter.onNodeTouched(focusableNode(), EVENT_ID_UNTRACKED)
    val countOnItem = emptyActions.size
    advance(500)
    assertEquals(countOnItem, emptyActions.size)
  }

  @Test
  fun quickTapOnEmptyAreaPlaysOnceWithoutRepeating() {
    send(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START)
    interpreter.onTouchExplorationEnded()
    interpreter.onNodeTouched(emptyNode(), EVENT_ID_UNTRACKED)

    advance(500)
    assertEquals(1, emptyActions.size)
  }
}
