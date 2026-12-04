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

package com.google.android.accessibility.talkback.gesture

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionItemInfoCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecentAppDismissTest {

  private var nextId = 1L
  private val emptyResources = RecentAppDismiss.CloseResources(emptySet(), emptySet())
  private val screen = Rect(0, 0, 1080, 2400)

  private inner class Node(
    viewId: String? = null,
    className: String = "android.widget.FrameLayout",
    scrollable: Boolean = false,
    bounds: Rect = Rect(0, 0, 1080, 2400),
    actions: List<AccessibilityActionCompat> = emptyList(),
    collectionInfo: CollectionInfoCompat? = null,
    collectionItemInfo: CollectionItemInfoCompat? = null,
  ) :
    AccessibilityNodeInfoCompat(
      info(viewId, className, scrollable, bounds, actions, collectionInfo, collectionItemInfo)
    ) {
    var parentNode: Node? = null
    val children = mutableListOf<Node>()

    override fun getParent(): AccessibilityNodeInfoCompat? = parentNode

    override fun getChildCount(): Int = children.size

    override fun getChild(index: Int): AccessibilityNodeInfoCompat? = children[index]

    fun add(vararg nodes: Node): Node {
      nodes.forEach {
        it.parentNode = this
        children.add(it)
      }
      return this
    }
  }

  @Suppress("DEPRECATION")
  private fun info(
    viewId: String?,
    className: String,
    scrollable: Boolean,
    bounds: Rect,
    actions: List<AccessibilityActionCompat>,
    collectionInfo: CollectionInfoCompat?,
    collectionItemInfo: CollectionItemInfoCompat?,
  ): AccessibilityNodeInfo =
    AccessibilityNodeInfo.obtain().apply {
      ReflectionHelpers.setField(this, "mSourceNodeId", nextId++)
      this.viewIdResourceName = viewId
      this.className = className
      this.isScrollable = scrollable
      this.isVisibleToUser = true
      setBoundsInParent(bounds)
      setBoundsInScreen(bounds)
      for (action in actions) {
        addAction(AccessibilityNodeInfo.AccessibilityAction(action.id, action.label))
      }
      collectionInfo?.let {
        this.collectionInfo =
          AccessibilityNodeInfo.CollectionInfo.obtain(it.rowCount, it.columnCount, it.isHierarchical)
      }
      collectionItemInfo?.let {
        this.collectionItemInfo =
          AccessibilityNodeInfo.CollectionItemInfo.obtain(
            it.rowIndex,
            it.rowSpan,
            it.columnIndex,
            it.columnSpan,
            it.isHeading,
          )
      }
    }

  @Test
  fun findDismissAction_prefersStandardDismissOnCardAncestor() {
    val container = Node(viewId = "com.launcher:id/overview_panel", scrollable = true)
    val card =
      Node(
        viewId = "com.launcher:id/task_view",
        actions = listOf(AccessibilityActionCompat.ACTION_DISMISS),
      )
    val thumbnail = Node(viewId = "com.launcher:id/snapshot")
    container.add(card.add(thumbnail))

    val match = RecentAppDismiss.findDismissAction(thumbnail, emptyResources)

    assertNotNull(match)
    assertEquals(card, match!!.first)
    assertEquals(AccessibilityNodeInfoCompat.ACTION_DISMISS, match.second)
  }

  @Test
  fun findDismissAction_matchesLauncherCloseActionId() {
    val closeId = 0x7f0a0123
    val container = Node(viewId = "com.launcher:id/overview_panel", scrollable = true)
    val card =
      Node(
        viewId = "com.launcher:id/task_view",
        actions = listOf(AccessibilityActionCompat(closeId, "Close")),
      )
    container.add(card)
    val resources = RecentAppDismiss.CloseResources(setOf(closeId), emptySet())

    val match = RecentAppDismiss.findDismissAction(card, resources)

    assertNotNull(match)
    assertEquals(closeId, match!!.second)
  }

  @Test
  fun matchCustomCloseAction_acceptsLocalizedCloseAndRejectsCloseAll() {
    val closeAllId = 0x01000010
    val closeOneId = 0x01000011
    val closeAllNode = Node(actions = listOf(AccessibilityActionCompat(closeAllId, "Close all")))
    val tutupSemuaNode = Node(actions = listOf(AccessibilityActionCompat(closeAllId, "Tutup semua")))
    val closeOneNode = Node(actions = listOf(AccessibilityActionCompat(closeOneId, "Tutup")))

    assertNull(RecentAppDismiss.matchCustomCloseAction(closeAllNode, emptyResources))
    assertNull(RecentAppDismiss.matchCustomCloseAction(tutupSemuaNode, emptyResources))
    assertEquals(closeOneId, RecentAppDismiss.matchCustomCloseAction(closeOneNode, emptyResources))
  }

  @Test
  fun isOverviewActionButton_identifiesToolbarButtonsNotCards() {
    val root = Node(viewId = "com.launcher:id/root")
    val clearAll = Node(viewId = "com.launcher:id/clear_all")
    val actionsBar = Node(viewId = "com.launcher:id/overview_actions_view")
    val screenshot = Node(viewId = "com.launcher:id/action_screenshot")
    val card = Node(viewId = "com.launcher:id/task_view")
    root.add(clearAll, actionsBar.add(screenshot), card)

    assertTrue(RecentAppDismiss.isOverviewActionButton(clearAll))
    assertTrue(RecentAppDismiss.isOverviewActionButton(screenshot))
    assertFalse(RecentAppDismiss.isOverviewActionButton(card))
  }

  @Test
  fun findTaskCard_climbsFromChildToCollectionItemCard() {
    val recents =
      Node(
        viewId = "com.oem.launcher:id/recents_view",
        scrollable = true,
        collectionInfo = CollectionInfoCompat.obtain(1, 3, false),
      )
    val card = Node(collectionItemInfo = CollectionItemInfoCompat.obtain(0, 1, 0, 1, false))
    val child = Node()
    recents.add(card.add(child))

    assertEquals(card, RecentAppDismiss.findTaskCard(child))
  }

  @Test
  fun findFallbackCardNode_rejectsButtonsAndAcceptsCardBounds() {
    val root = Node(viewId = "com.oem.launcher:id/root")
    val button =
      Node(className = "android.widget.Button", bounds = Rect(100, 1900, 500, 2050))
    val card =
      Node(className = "android.widget.FrameLayout", bounds = Rect(180, 420, 900, 1820))
    root.add(button, card)

    assertNull(RecentAppDismiss.findFallbackCardNode(button, screen))
    assertEquals(card, RecentAppDismiss.findFallbackCardNode(card, screen))
  }

  @Test
  fun computeDismissSwipeLine_targetsCardCenterAndStaysInsideSafeArea() {
    val cardBounds = Rect(180, 420, 900, 1820)

    val line = RecentAppDismiss.computeDismissSwipeLine(cardBounds, screen)

    assertNotNull(line)
    val x = line!![0]
    val startY = line[1]
    val endY = line[2]
    assertEquals(540f, x, 1f)
    assertTrue("Swipe must move upward", startY > endY)
    assertTrue("Swipe must start above system navigation bar", startY <= screen.height() * 0.82f)
    assertTrue("Swipe must cover enough distance to fling", startY - endY >= screen.height() * 0.25f)
  }

  @Test
  fun computeDismissSwipeLine_rejectsPeekingOffscreenCard() {
    val peekingCard = Rect(1020, 420, 1600, 1820)

    assertNull(RecentAppDismiss.computeDismissSwipeLine(peekingCard, screen))
  }
}
