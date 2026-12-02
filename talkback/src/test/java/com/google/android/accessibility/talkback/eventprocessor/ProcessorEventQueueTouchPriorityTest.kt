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

package com.google.android.accessibility.talkback.eventprocessor

import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.talkback.PerformanceProfile
import com.google.android.accessibility.utils.Performance
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProcessorEventQueueTouchPriorityTest {

  private fun contentChange(types: Int, label: String): AccessibilityEvent =
    AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
      contentChangeTypes = types
      contentDescription = label
    }

  @Test
  fun eventQueue_boundsWindowContentChangedAndPrefersKeepingStateDescriptions() {
    val queue = EventQueue()
    queue.enqueue(contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION, "state"))
    val extra = EventQueue.MAX_WINDOW_CONTENT_CHANGED_EVENTS + 10
    for (i in 1..extra) {
      queue.enqueue(contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE, "subtree-$i"))
    }

    val drained = mutableListOf<String>()
    while (!queue.isEmpty()) {
      drained += queue.dequeue().contentDescription.toString()
    }

    assertEquals(EventQueue.MAX_WINDOW_CONTENT_CHANGED_EVENTS, drained.size)
    assertTrue(drained.contains("state"))
    assertEquals("subtree-$extra", drained.last())
  }

  @Test
  fun contentChanges_deferWhileFingerDownAndDrainOnLiftOrCap() {
    var fingerDown = true
    val processed = mutableListOf<Int>()
    val queue = ProcessorEventQueue { event, _ -> processed += event.eventType }
    queue.setFingerDownSupplier { fingerDown }

    queue.onAccessibilityEvent(
      contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE, "anim"),
      Performance.EVENT_ID_UNTRACKED,
    )
    shadowOf(Looper.getMainLooper()).runToNextTask()
    assertTrue("Content change should defer while finger is down", processed.isEmpty())

    // Lifting the finger lets the deferred event drain at the next tick.
    fingerDown = false
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ProcessorEventQueue.TOUCH_DEFER_STEP_MS))
    assertEquals(listOf(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED), processed)
  }

  @Test
  fun urgentEvents_areNotBlockedBehindDeferredContentChanges() {
    val processed = mutableListOf<Int>()
    val queue = ProcessorEventQueue { event, _ -> processed += event.eventType }
    queue.setFingerDownSupplier { true }

    queue.onAccessibilityEvent(
      contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE, "anim"),
      Performance.EVENT_ID_UNTRACKED,
    )
    shadowOf(Looper.getMainLooper()).runToNextTask()
    assertTrue(processed.isEmpty())

    queue.onAccessibilityEvent(
      AccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT),
      Performance.EVENT_ID_UNTRACKED,
    )
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(
      listOf(
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        AccessibilityEvent.TYPE_ANNOUNCEMENT,
      ),
      processed,
    )
  }

  @Test
  fun eventQueue_coalescesIdenticalContentChangesAndPreservesDistinctOnes() {
    val queue = EventQueue()
    fun windowContent(windowId: Int, types: Int, desc: String?): AccessibilityEvent =
      AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
        shadowOf(this).setWindowId(windowId)
        packageName = "com.example.heavy"
        className = "android.widget.FrameLayout"
        contentChangeTypes = types
        contentDescription = desc
      }

    for (i in 1..6) {
      queue.enqueue(windowContent(42, AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE, null))
    }
    queue.enqueue(windowContent(42, AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION, null))
    queue.enqueue(windowContent(42, AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION, null))
    queue.enqueue(windowContent(42, AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE, "item-a"))
    queue.enqueue(windowContent(42, AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE, "item-b"))

    val drained = mutableListOf<AccessibilityEvent>()
    while (!queue.isEmpty()) {
      drained += queue.dequeue()
    }

    assertEquals(5, drained.size)
    assertEquals(
      listOf(null, null, null, "item-a", "item-b"),
      drained.map { it.contentDescription?.toString() },
    )
  }

  @Test
  fun slowIpcEvent_yieldsBackToLooperBeforeDrainingRemainingQueue() {
    val processed = mutableListOf<String>()
    val queue = ProcessorEventQueue { event, _ ->
      processed += event.contentDescription?.toString().orEmpty()
      if (processed.size == 1) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(10))
      }
    }

    queue.onAccessibilityEvent(
      contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE, "first"),
      Performance.EVENT_ID_UNTRACKED,
    )
    queue.onAccessibilityEvent(
      contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT, "second"),
      Performance.EVENT_ID_UNTRACKED,
    )

    shadowOf(Looper.getMainLooper()).runOneTask()
    assertEquals(listOf("first"), processed)

    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf("first", "second"), processed)
  }

  @Test
  fun lightweightMode_prioritizesInteractiveEventsAheadOfContentChangeBacklog() {
    PerformanceProfile.setUserLightweightMode(true)
    try {
      val processed = mutableListOf<Int>()
      val queue = ProcessorEventQueue { event, _ -> processed += event.eventType }

      for (i in 1..4) {
        queue.onAccessibilityEvent(
          contentChange(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE, "anim-$i"),
          Performance.EVENT_ID_UNTRACKED,
        )
      }
      queue.onAccessibilityEvent(
        AccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED),
        Performance.EVENT_ID_UNTRACKED,
      )
      queue.onAccessibilityEvent(
        AccessibilityEvent(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER),
        Performance.EVENT_ID_UNTRACKED,
      )

      shadowOf(Looper.getMainLooper()).idle()

      assertEquals(AccessibilityEvent.TYPE_VIEW_SCROLLED, processed[0])
      assertEquals(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, processed[1])
    } finally {
      PerformanceProfile.resetForTesting()
    }
  }
}
