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

package com.google.android.accessibility.talkback.notifications

import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.notifications.NotificationReader.Readout
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationBurstTest {
  private val spoken = mutableListOf<String>()
  private val burst = NotificationReader.Burst(Handler(Looper.getMainLooper()), ::deliver)

  private fun deliver(item: Readout) {
    spoken += burst.speechText(item).toString()
  }

  private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

  private fun message(app: String, body: String, priority: Boolean = false): Readout {
    val info = NotificationInfo(app, app, text = body)
    val settings = NotificationSettings()
    val decision = NotificationDecider().decide(info, settings, DeviceState(), 1000L, now = "Sekarang")
    return Readout(info, decision.copy(priority = priority), decision.text, settings, recorded = false)
  }

  @Test
  fun groupsByFirstAppearanceWithoutExtendingTheDeadline() {
    burst.add(message("Chat", "Satu"))
    advance(500)
    burst.add(message("Mail", "Halo"))
    burst.add(message("Chat", "Dua, tiga"))
    advance(99)
    assertTrue(spoken.isEmpty())
    advance(1)
    assertEquals(listOf("Chat, Sekarang, Satu", "Dua, tiga", "Mail, Sekarang, Halo"), spoken)
  }

  @Test
  fun oneChimeUntilTheBurstEnds() {
    burst.add(message("Chat", "One"))
    advance(600)
    assertTrue(burst.takeSound())
    assertFalse(burst.takeSound())
    advance(500)
    burst.add(message("Chat", "Two"))
    advance(600)
    assertFalse(burst.takeSound())
    assertEquals("Two", spoken.last())
    advance(600)
    assertTrue(burst.takeSound())
  }

  @Test
  fun prioritySkipsTheWaitAndDismissedMessagesLeaveNoHeader() {
    val first = message("Chat", "First")
    burst.add(first)
    burst.add(message("Chat", "Second"))
    burst.remove({ it === first }, Outcome.CANCELLED)
    burst.add(message("Mail", "Urgent", priority = true))
    assertEquals(listOf("Mail, Sekarang, Urgent"), spoken)
    advance(600)
    assertEquals("Chat, Sekarang, Second", spoken.last())
    burst.add(message("Chat", "Stopped"))
    burst.clear()
    advance(600)
    assertEquals(2, spoken.size)
  }

  @Test
  fun modifiedTextIsNeverSlicedAndFullBatchesFlushImmediately() {
    burst.add(message("Chat", "Start"))
    burst.add(message("Chat", "Original").also { it.text = "OK" })
    repeat(18) { burst.add(message("Chat", "Item $it")) }
    assertEquals(20, spoken.size)
    assertEquals("OK", spoken[1])
    assertEquals("Chat, Sekarang, Item 0", spoken[2])
    advance(600)
    assertEquals(20, spoken.size)
  }
}
