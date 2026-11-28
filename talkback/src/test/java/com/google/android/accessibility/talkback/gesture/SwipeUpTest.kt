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

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SwipeUpTest {
  private val context = RuntimeEnvironment.getApplication()
  private var nextId = 1L

  @After
  fun clearAppGestures() {
    AppGestures.load(context.getSharedPreferences("swipe_up_test", Context.MODE_PRIVATE))
    AppGestures.onWindowShown(null)
    AppGestures.setFrontAppRefresh(null)
  }

  private inner class Node(
    className: String,
    viewId: String? = null,
    bounds: Rect = Rect(0, 0, 1080, 2400),
    visible: Boolean = true,
    vararg actions: AccessibilityAction,
  ) : AccessibilityNodeInfoCompat(info(className, viewId, bounds, visible, actions)) {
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

  private fun info(
    className: String,
    viewId: String?,
    bounds: Rect,
    visible: Boolean,
    actions: Array<out AccessibilityAction>,
  ) =
    AccessibilityNodeInfo.obtain().apply {
      ReflectionHelpers.setField(this, "mSourceNodeId", nextId++)
      this.className = className
      viewIdResourceName = viewId
      isVisibleToUser = visible
      setBoundsInScreen(bounds)
      actions.forEach { addAction(it) }
      isScrollable = actions.any { it.id != AccessibilityNodeInfo.ACTION_CLICK }
    }

  @Test
  fun launcherWorkspace_evenMultiPage_isHomeScreen() {
    val icon =
      Node(
        "android.widget.TextView",
        "com.google.android.apps.nexuslauncher:id/icon",
        Rect(100, 1500, 300, 1700),
        true,
        AccessibilityAction.ACTION_CLICK,
      )
    val workspace =
      Node(
          "android.widget.ScrollView",
          "com.google.android.apps.nexuslauncher:id/workspace",
          Rect(0, 100, 1080, 1950),
          true,
          AccessibilityAction.ACTION_SCROLL_FORWARD,
          AccessibilityAction.ACTION_PAGE_RIGHT,
        )
        .add(icon)
    val root = Node("android.widget.FrameLayout", "com.google.android.apps.nexuslauncher:id/launcher").add(workspace)

    assertTrue(SwipeUp.isHomeScreen(root, icon))
    assertTrue(SwipeUp.isHomeScreen(root, workspace))
    assertTrue(SwipeUp.isHomeScreen(root, null))
  }

  @Test
  fun launcherWorkspace_withFocusedScrollableWidget_isNotHomeScreen() {
    val widgetItem =
      Node(
        "android.widget.TextView",
        null,
        Rect(80, 400, 1000, 520),
        true,
        AccessibilityAction.ACTION_CLICK,
      )
    val widgetList =
      Node(
          "android.widget.ListView",
          "com.google.android.apps.nexuslauncher:id/widget_list",
          Rect(60, 300, 1020, 1200),
          true,
          AccessibilityAction.ACTION_SCROLL_FORWARD,
          AccessibilityAction.ACTION_SCROLL_DOWN,
        )
        .add(widgetItem)
    val workspace =
      Node(
          "android.widget.ScrollView",
          "com.google.android.apps.nexuslauncher:id/workspace",
          Rect(0, 100, 1080, 1950),
          true,
          AccessibilityAction.ACTION_SCROLL_FORWARD,
          AccessibilityAction.ACTION_PAGE_RIGHT,
        )
        .add(widgetList)
    val root = Node("android.widget.FrameLayout").add(workspace)

    assertFalse(SwipeUp.isHomeScreen(root, widgetItem))
  }

  @Test
  fun launcherWorkspace_withUnfocusedScrollableWidget_isHomeScreen() {
    val dockIcon =
      Node(
        "android.widget.TextView",
        "com.google.android.apps.nexuslauncher:id/icon",
        Rect(100, 2000, 300, 2200),
        true,
        AccessibilityAction.ACTION_CLICK,
      )
    val hotseat =
      Node(
          "android.view.ViewGroup",
          "com.google.android.apps.nexuslauncher:id/hotseat",
          Rect(0, 1960, 1080, 2240),
          true,
        )
        .add(dockIcon)
    val widgetList =
      Node(
        "android.widget.ListView",
        null,
        Rect(60, 300, 1020, 1900),
        true,
        AccessibilityAction.ACTION_SCROLL_FORWARD,
        AccessibilityAction.ACTION_SCROLL_DOWN,
      )
    val workspace =
      Node("android.widget.ScrollView", "com.google.android.apps.nexuslauncher:id/workspace")
        .add(widgetList)
    val root = Node("android.widget.FrameLayout").add(workspace, hotseat)

    assertTrue(SwipeUp.isHomeScreen(root, dockIcon))
  }

  @Test
  fun launcherAllApps_evenFocusedOnSearchBox_isNotHomeScreen() {
    val searchBox =
      Node(
        "android.widget.EditText",
        "org.lineageos.trebuchet:id/input",
        Rect(80, 150, 1000, 260),
        true,
        AccessibilityAction.ACTION_CLICK,
      )
    val appsList =
      Node(
        "androidx.recyclerview.widget.RecyclerView",
        "org.lineageos.trebuchet:id/apps_list_view",
        Rect(0, 280, 1080, 2300),
        true,
        AccessibilityAction.ACTION_SCROLL_FORWARD,
        AccessibilityAction.ACTION_SCROLL_DOWN,
      )
    val root = Node("android.widget.FrameLayout").add(searchBox, appsList)

    assertFalse(SwipeUp.isHomeScreen(root, searchBox))
    assertFalse(SwipeUp.isHomeScreen(root, null))
  }

  @Test
  fun thirdPartyAllApps_fullScreenVerticalListWithoutWorkspace_isNotHomeScreen() {
    val header = Node("android.widget.TextView", null, Rect(40, 100, 500, 180), true)
    val appsList =
      Node(
        "androidx.recyclerview.widget.RecyclerView",
        "com.example.launcher:id/custom_drawer",
        Rect(0, 200, 1080, 2300),
        true,
        AccessibilityAction.ACTION_SCROLL_FORWARD,
        AccessibilityAction.ACTION_SCROLL_DOWN,
      )
    val root = Node("android.widget.FrameLayout").add(header, appsList)

    assertFalse(SwipeUp.isHomeScreen(root, header))
  }

  @Test
  fun openFolder_isNotHomeScreen() {
    val appInFolder = Node("android.widget.TextView", null, Rect(200, 700, 400, 900), true)
    val folderContent =
      Node(
          "android.widget.ScrollView",
          "com.google.android.apps.nexuslauncher:id/folder_content",
          Rect(120, 600, 960, 1400),
          true,
          AccessibilityAction.ACTION_SCROLL_FORWARD,
          AccessibilityAction.ACTION_PAGE_RIGHT,
        )
        .add(appInFolder)
    val workspace = Node("android.widget.ScrollView", "com.google.android.apps.nexuslauncher:id/workspace")
    val root = Node("android.widget.FrameLayout").add(workspace, folderContent)

    assertFalse(SwipeUp.isHomeScreen(root, appInFolder))
  }

  @Test
  fun staleFocusFromAnotherWindow_doesNotBlockHomeScreen() {
    val workspace =
      Node("android.widget.ScrollView", "com.google.android.apps.nexuslauncher:id/workspace")
    val root = Node("android.widget.FrameLayout").add(workspace)
    val staleScroller =
      AccessibilityNodeInfoCompat.wrap(
        AccessibilityNodeInfo.obtain().apply {
          className = "androidx.recyclerview.widget.RecyclerView"
          isVisibleToUser = true
          isScrollable = true
          addAction(AccessibilityAction.ACTION_SCROLL_DOWN)
          ReflectionHelpers.setField(this, "mWindowId", 42)
        }
      )

    assertTrue(SwipeUp.isHomeScreen(root, staleScroller))
  }

  @Test
  fun isHomeScreenShown_refreshesFrontAppAfterReturningDirectlyFromApp() {
    val launcher = "com.google.android.apps.nexuslauncher"
    val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val resolveInfo =
      ResolveInfo().apply {
        activityInfo =
          ActivityInfo().apply {
            packageName = launcher
            name = "$launcher.NexusLauncherActivity"
          }
        priority = 0
      }
    Shadows.shadowOf(context.packageManager).addResolveInfoForIntent(homeIntent, resolveInfo)
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(65))

    val workspaceNode =
      AccessibilityNodeInfo.obtain().apply {
        className = "android.widget.FrameLayout"
        packageName = launcher
        viewIdResourceName = "$launcher:id/workspace"
        isVisibleToUser = true
      }
    val service = Robolectric.setupService(FakeHomeService::class.java)
    service.activeRoot = workspaceNode

    // Simulate returning directly from an app before any per-app gesture rules exist.
    AppGestures.load(context.getSharedPreferences("swipe_up_test", Context.MODE_PRIVATE))
    AppGestures.onWindowShown("com.example.previousapp")
    AppGestures.setFrontAppRefresh { AppGestures.onWindowShown(launcher) }

    assertTrue(SwipeUp(service).isHomeScreenShown())
  }

  private class FakeHomeService : AccessibilityService() {
    var activeRoot: AccessibilityNodeInfo? = null

    override fun getRootInActiveWindow(): AccessibilityNodeInfo? = activeRoot

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}
  }

  @Test
  fun chooseSwipeLine_avoidsScrollableWidgetBounds() {
    val defaultLine = SwipeUp.chooseSwipeLine(1080f, 2400f, emptyList())
    assertEquals(540f, defaultLine.first, 0.1f)
    assertEquals(1800f, defaultLine.second.first, 0.1f)

    // Center widget leaves side margin free.
    val centerWidget = listOf(Rect(250, 400, 830, 1900))
    val sideLine = SwipeUp.chooseSwipeLine(1080f, 2400f, centerWidget)
    assertEquals(1080f * 0.12f, sideLine.first, 0.1f)
    assertEquals(1800f, sideLine.second.first, 0.1f)

    // Full-width widget covering 0.75 * height moves start down to dock area.
    val fullWidthWidget = listOf(Rect(0, 400, 1080, 1900))
    val dockLine = SwipeUp.chooseSwipeLine(1080f, 2400f, fullWidthWidget)
    assertEquals(540f, dockLine.first, 0.1f)
    assertEquals(2400f * 0.83f, dockLine.second.first, 0.1f)
  }

  @Test
  fun gestureRouting_threeFingerScrollUpAndScrollForwardWorkWithoutTwoFingerHandling() {
    val scrollUp = context.getString(R.string.shortcut_value_scroll_up)
    val scrollForward = context.getString(R.string.shortcut_value_scroll_forward)
    val threeFingerUp = AccessibilityService.GESTURE_3_FINGER_SWIPE_UP
    val twoFingerUp = AccessibilityService.GESTURE_2_FINGER_SWIPE_UP
    val rightThenLeft = AccessibilityService.GESTURE_SWIPE_RIGHT_AND_LEFT

    assertTrue(
      GestureController.shouldSwipeUpForScroll(
        threeFingerUp,
        scrollForward,
        scrollUp,
        scrollForward,
        /* handlesTwoFingerSwipes= */ false,
      )
    )
    assertTrue(
      GestureController.shouldSwipeUpForScroll(
        threeFingerUp,
        scrollUp,
        scrollUp,
        scrollForward,
        /* handlesTwoFingerSwipes= */ false,
      )
    )
    assertFalse(
      GestureController.shouldSwipeUpForScroll(
        rightThenLeft,
        scrollForward,
        scrollUp,
        scrollForward,
        /* handlesTwoFingerSwipes= */ true,
      )
    )
    assertFalse(
      GestureController.shouldSwipeUpForScroll(
        twoFingerUp,
        scrollUp,
        scrollUp,
        scrollForward,
        /* handlesTwoFingerSwipes= */ false,
      )
    )
    assertTrue(
      GestureController.shouldSwipeUpForScroll(
        twoFingerUp,
        scrollUp,
        scrollUp,
        scrollForward,
        /* handlesTwoFingerSwipes= */ true,
      )
    )
  }
}
