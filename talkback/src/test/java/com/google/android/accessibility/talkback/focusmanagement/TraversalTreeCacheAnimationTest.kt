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

package com.google.android.accessibility.talkback.focusmanagement

import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.traversal.OrderedTraversalStrategy
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TraversalTreeCacheAnimationTest {
  private val windowId = 12
  private var nowMs = 10_000L

  @Before
  fun setUp() {
    TraversalTreeCache.clock = { nowMs }
    TraversalTreeCache.clear("test")
  }

  @After
  fun tearDown() {
    TraversalTreeCache.clear("test")
    TraversalTreeCache.clock = SystemClock::uptimeMillis
  }

  private fun contentChange(changes: Int, winId: Int = windowId): AccessibilityEvent {
    val event = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    event.contentChangeTypes = changes
    shadowOf(event).setWindowId(winId)
    return event
  }

  private fun rootNode(winId: Int = windowId): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfo.obtain()
    ReflectionHelpers.setField(info, "mSourceNodeId", 1L)
    ReflectionHelpers.setField(info, "mWindowId", winId)
    info.isVisibleToUser = true
    return AccessibilityNodeInfoCompat.wrap(info)
  }

  @Test
  fun prediction_requiresSameOrderDirectionAndUnchangedContent() {
    val root = rootNode()
    val order = OrderedTraversalStrategy(root)
    TraversalTreeCache.put(root, order)
    TraversalTreeCache.rememberPrediction(root, 1, root)
    assertNotNull(TraversalTreeCache.predictedTarget(order, root, 1))
    assertNull(TraversalTreeCache.predictedTarget(order, root, 2))
    TraversalTreeCache.onAccessibilityEvent(contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT))
    assertNull(TraversalTreeCache.predictedTarget(order, root, 1))
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    assertNull(TraversalTreeCache.predictedTarget(order, root, 1))
  }

  @Test
  fun propertyOnlyContentChanges_keepOrderButMarkStaleForSpeech() {
    val root = rootNode()
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    assertTrue(TraversalTreeCache.holdsCurrent(root))

    val propertyChanges =
      listOf(
        AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION,
        AccessibilityEvent.CONTENT_CHANGE_TYPE_ENABLED,
        AccessibilityEvent.CONTENT_CHANGE_TYPE_ERROR,
        AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_INVALID,
      )
    for (flag in propertyChanges) {
      TraversalTreeCache.onAccessibilityEvent(contentChange(flag))
      assertNotNull(TraversalTreeCache.get(root, root))
      assertFalse(TraversalTreeCache.holdsCurrent(root))
    }
  }

  @Test
  fun isolatedSubtreeChanges_clearCacheImmediately() {
    val root = rootNode()
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))

    TraversalTreeCache.onAccessibilityEvent(
      contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
    )
    assertNull(TraversalTreeCache.get(root, root))
  }

  @Test
  fun continuousAnimationStorm_retainsRebuiltOrderWithinAgeLimit() {
    val root = rootNode()
    // Trigger storm detection with rapid subtree bursts on the same window.
    repeat(TraversalTreeCache.STORM_EVENT_THRESHOLD) {
      nowMs += 100L
      TraversalTreeCache.onAccessibilityEvent(
        contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
      )
    }

    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    assertTrue(TraversalTreeCache.holdsCurrent(root))

    // Subsequent animation frames keep the order alive while requiring single-node refresh.
    nowMs += 100L
    TraversalTreeCache.onAccessibilityEvent(
      contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
    )
    assertNotNull(TraversalTreeCache.get(root, root))
    assertFalse(TraversalTreeCache.holdsCurrent(root))

    // Expires cleanly after MAX_AGE_AFTER_TEXT_CHANGE_MS so new content is eventually picked up.
    nowMs += TraversalTreeCache.MAX_AGE_AFTER_TEXT_CHANGE_MS + 1L
    assertNull(TraversalTreeCache.get(root, root))
  }

  @Test
  fun paneChangesScrollAndActions_alwaysHardClearDuringStorm() {
    val root = rootNode()
    repeat(TraversalTreeCache.STORM_EVENT_THRESHOLD) {
      nowMs += 100L
      TraversalTreeCache.onAccessibilityEvent(
        contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
      )
    }
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))

    // Pane appearing must always clear immediately.
    nowMs += 50L
    TraversalTreeCache.onAccessibilityEvent(
      contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED)
    )
    assertNull(TraversalTreeCache.get(root, root))

    // Scroll event must clear immediately and reset storm mode.
    repeat(TraversalTreeCache.STORM_EVENT_THRESHOLD) {
      nowMs += 100L
      TraversalTreeCache.onAccessibilityEvent(
        contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
      )
    }
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    val scroll = AccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
    shadowOf(scroll).setWindowId(windowId)
    TraversalTreeCache.onAccessibilityEvent(scroll)
    assertNull(TraversalTreeCache.get(root, root))

    // Clicking a node must clear immediately and reset storm mode.
    repeat(TraversalTreeCache.STORM_EVENT_THRESHOLD) {
      nowMs += 100L
      TraversalTreeCache.onAccessibilityEvent(
        contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
      )
    }
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    TraversalTreeCache.onNodeAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
    assertNull(TraversalTreeCache.get(root, root))
  }
}
