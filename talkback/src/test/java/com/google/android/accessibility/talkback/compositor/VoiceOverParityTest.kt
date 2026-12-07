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

package com.google.android.accessibility.talkback.compositor

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.individualfeedback.IndividualFeedbackSettings
import com.google.android.accessibility.talkback.individualfeedback.SoundVibrations
import com.google.android.accessibility.talkback.soundthemes.SoundThemes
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
class VoiceOverParityTest {
  private lateinit var context: Context

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
  }

  @Test
  fun containerChangeSoundIsRegisteredLikeEveryOtherSound() {
    assertTrue(SoundThemes.SOUND_KEYS.contains(IndividualFeedbackSettings.CONTAINER_CHANGE))
    assertTrue(
      IndividualFeedbackSettings.SOUNDS.any {
        it.key == IndividualFeedbackSettings.CONTAINER_CHANGE
      }
    )
    assertTrue(
      IndividualFeedbackSettings.VIBRATIONS.any {
        it.key == "${IndividualFeedbackSettings.CONTAINER_CHANGE}_pattern"
      }
    )
    assertEquals(
      "${IndividualFeedbackSettings.CONTAINER_CHANGE}_pattern",
      SoundVibrations.PATTERNS[IndividualFeedbackSettings.CONTAINER_CHANGE],
    )
  }

  @Test
  fun findContainerTitlePrefersExplicitContainerTitleAndSkipsWindowDuplicate() {
    val parent = AccessibilityNodeInfo()
    parent.containerTitle = "Quick filters"
    val child = AccessibilityNodeInfo()
    child.text = "Unread"
    shadowOf(parent).addChild(child)

    assertEquals(
      "Quick filters",
      ContainerTransition.findContainerTitle(
        AccessibilityNodeInfoCompat.wrap(child),
        context,
        "Inbox",
      ).toString(),
    )

    val rootPane = AccessibilityNodeInfo()
    rootPane.paneTitle = "Inbox"
    val item = AccessibilityNodeInfo()
    item.text = "Hello"
    shadowOf(rootPane).addChild(item)

    assertEquals(
      "",
      ContainerTransition.findContainerTitle(
        AccessibilityNodeInfoCompat.wrap(item),
        context,
        "Inbox",
      ).toString(),
    )
  }

  @Test
  fun findContainerTitleResolvesToolbarAndTabBarFallbacks() {
    val toolbar = AccessibilityNodeInfo()
    toolbar.className = "androidx.appcompat.widget.Toolbar"
    val backButton = AccessibilityNodeInfo()
    backButton.contentDescription = "Navigate up"
    shadowOf(toolbar).addChild(backButton)

    assertEquals(
      context.getString(R.string.container_name_toolbar),
      ContainerTransition.findContainerTitle(
        AccessibilityNodeInfoCompat.wrap(backButton),
        context,
        "Settings",
      ).toString(),
    )

    val tabBar = AccessibilityNodeInfo()
    tabBar.className = "android.widget.TabWidget"
    val tabItem = AccessibilityNodeInfo()
    tabItem.text = "Chats"
    shadowOf(tabBar).addChild(tabItem)

    assertEquals(
      context.getString(R.string.container_name_tab_bar),
      ContainerTransition.findContainerTitle(
        AccessibilityNodeInfoCompat.wrap(tabItem),
        context,
        "Messenger",
      ).toString(),
    )
  }

  @Test
  fun findContainerTitleIgnoresPlainListContainers() {
    val list = AccessibilityNodeInfo()
    list.className = "androidx.recyclerview.widget.RecyclerView"
    val row = AccessibilityNodeInfo()
    row.text = "Message 1"
    shadowOf(list).addChild(row)

    assertEquals(
      "",
      ContainerTransition.findContainerTitle(
        AccessibilityNodeInfoCompat.wrap(row),
        context,
        "Inbox",
      ).toString(),
    )
  }
}
