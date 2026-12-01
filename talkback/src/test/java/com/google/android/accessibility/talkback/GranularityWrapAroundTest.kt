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

import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
import com.google.android.accessibility.talkback.compositor.GlobalVariables
import com.google.android.accessibility.talkback.eventprocessor.ProcessorPhoneticLetters
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.input.CursorGranularity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GranularityWrapAroundTest {
  private lateinit var manager: CursorGranularityManager

  @Before
  fun setUp() {
    FocusProcessorForLogicalNavigation.setWrapAround(true)
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    FormFactorUtils.initialize(service)
    val focusMonitor = AccessibilityFocusMonitor(service, null, null)
    val globalVariables = GlobalVariables(service, null, null, null)
    val phoneticLetters =
      object : ProcessorPhoneticLetters(service, globalVariables) {
        override fun speakPhoneticLetterForTraversedText(
          isTalkbackPackage: Boolean,
          letter: String?,
          eventId: com.google.android.accessibility.utils.Performance.EventId?,
        ) {}
      }
    manager = CursorGranularityManager(globalVariables, focusMonitor, phoneticLetters, service)
    manager.setPipelineFeedbackReturner { false }
  }

  @After
  fun tearDown() {
    FocusProcessorForLogicalNavigation.setWrapAround(true)
  }

  private fun textNode(text: String): AccessibilityNodeInfoCompat =
    AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain()).apply {
      className = "android.widget.TextView"
      packageName = "example.app"
      this.text = text
      isVisibleToUser = true
      isEnabled = true
    }

  @Test
  fun wrapAroundOff_stopsAtEndAndStartOfItemForCharacters() {
    FocusProcessorForLogicalNavigation.setWrapAround(false)
    val node = textNode("ab")
    manager.setGranularityAt(node, CursorGranularity.CHARACTER, EVENT_ID_UNTRACKED)

    assertEquals(
      CursorGranularityManager.SUCCESS,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.SUCCESS,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.HIT_EDGE,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.HIT_EDGE,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )

    // Reversing direction immediately steps backward through the same item until the start edge.
    assertEquals(
      CursorGranularityManager.SUCCESS,
      manager.navigate(ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.SUCCESS,
      manager.navigate(ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.HIT_EDGE,
      manager.navigate(ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.HIT_EDGE,
      manager.navigate(ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
  }

  @Test
  fun wrapAroundOn_preHitsEdgeThenAllowsLeavingItem() {
    FocusProcessorForLogicalNavigation.setWrapAround(true)
    val node = textNode("a")
    manager.setGranularityAt(node, CursorGranularity.CHARACTER, EVENT_ID_UNTRACKED)

    assertEquals(
      CursorGranularityManager.SUCCESS,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.PRE_HIT_EDGE,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      -1,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
  }

  @Test
  fun wrapAroundOff_stopsAtEndForWordsAndSentences() {
    FocusProcessorForLogicalNavigation.setWrapAround(false)
    val node = textNode("Hello world.")
    manager.setGranularityAt(node, CursorGranularity.WORD, EVENT_ID_UNTRACKED)

    assertEquals(
      CursorGranularityManager.SUCCESS,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.SUCCESS,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.HIT_EDGE,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )

    manager.setGranularityAt(node, CursorGranularity.SENTENCE, EVENT_ID_UNTRACKED)
    assertEquals(
      CursorGranularityManager.SUCCESS,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
    assertEquals(
      CursorGranularityManager.HIT_EDGE,
      manager.navigate(ACTION_NEXT_AT_MOVEMENT_GRANULARITY, EVENT_ID_UNTRACKED),
    )
  }
}
