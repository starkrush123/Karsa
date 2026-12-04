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

package com.google.android.accessibility.talkback.gesture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.android.accessibility.talkback.focusmanagement.HomeScreenPages
import com.google.android.accessibility.talkback.overview.SystemOverviewRedirect
import com.google.android.accessibility.talkback.selector.VerticalNavigation
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.Role
import com.google.android.accessibility.utils.monitor.ScreenMonitor
import java.util.ArrayDeque

/**
 * Sends Karsa's own swipe up straight to the window in front; see [SyntheticTouches]. Two fingers
 * unlock the lock screen or show its PIN/pattern prompt. One finger opens the launcher apps list
 * when a scroll-up or three-finger scroll gesture runs on the home screen.
 */
class SwipeUp(private val service: AccessibilityService) {
  private val handler = Handler(Looper.getMainLooper())
  private var pending: Runnable? = null

  /** Returns whether the lock screen is in front: the device is locked and System UI is active. */
  fun isLockScreenShown(): Boolean {
    if (!ScreenMonitor.isDeviceLocked(service)) return false
    val root = service.rootInActiveWindow ?: return false
    return root.packageName?.toString() == SYSTEM_UI
  }

  /**
   * Returns whether the launcher home workspace is active and ready to open the apps list: not
   * covered by System UI, not already in All Apps, a folder, or search, and [focus] is not inside
   * a vertically scrollable widget.
   */
  @JvmOverloads
  fun isHomeScreenShown(focus: AccessibilityNodeInfoCompat? = null): Boolean {
    val frontApp = AppGestures.appForGestures()
    if (frontApp.isNotEmpty() && !HomeScreenPages.isLauncherPackage(service, frontApp)) {
      return false
    }
    val rootNode = service.rootInActiveWindow ?: return false
    if (!HomeScreenPages.isLauncherPackage(service, rootNode.packageName)) return false
    val wrappedRoot = AccessibilityNodeInfoCompat.wrap(rootNode)
    if (
      SystemOverviewRedirect.isShowingSystemOverview(service) ||
        RecentAppDismiss.isSystemRecentsWindow(service, wrappedRoot, rootNode.packageName?.toString())
    ) {
      return false
    }
    return isHomeScreen(wrappedRoot, focus)
  }

  /**
   * Swipes up with [fingers] fingers, one or two, avoiding vertically scrollable home widgets for
   * one-finger swipes. Returns whether the swipe was queued.
   */
  fun swipeUp(fingers: Int): Boolean {
    if (!SyntheticTouches.isAvailable() || pending != null) return false
    val metrics = service.resources.displayMetrics
    val width = metrics.widthPixels.toFloat()
    val height = metrics.heightPixels.toFloat()
    if (width <= 0f || height <= 0f) return false
    val scrollerBounds =
      if (fingers == 1) {
        service.rootInActiveWindow?.let { collectVerticalScrollerBounds(AccessibilityNodeInfoCompat.wrap(it)) }
          .orEmpty()
      } else {
        emptyList()
      }
    val (singleX, yRange) =
      if (fingers == 1) chooseSwipeLine(width, height, scrollerBounds)
      else (width / 2) to (height * START_FRACTION to height * END_FRACTION)
    val builder = GestureDescription.Builder()
    val xs =
      if (fingers >= 2) listOf(width * LEFT_FINGER_FRACTION, width * RIGHT_FINGER_FRACTION)
      else listOf(singleX)
    for (x in xs) {
      val path =
        Path().apply {
          moveTo(x, yRange.first)
          lineTo(x, yRange.second)
        }
      builder.addStroke(GestureDescription.StrokeDescription(path, 0, SWIPE_DURATION_MS))
    }
    val gesture = builder.build()
    // Wait briefly so the user's own gesture finishes before injecting touches.
    val send = Runnable {
      pending = null
      SyntheticTouches.dispatch(service, gesture, SWIPE_DURATION_MS)
    }
    pending = send
    handler.postDelayed(send, GESTURE_END_WAIT_MS)
    return true
  }

  fun cancel() {
    pending?.let {
      handler.removeCallbacks(it)
      pending = null
    }
  }

  companion object {
    private const val SYSTEM_UI = "com.android.systemui"
    private const val START_FRACTION = 0.75f
    private const val END_FRACTION = 0.3f
    private const val DOCK_START_FRACTION = 0.83f
    private const val DOCK_END_FRACTION = 0.35f
    private const val LEFT_FINGER_FRACTION = 0.4f
    private const val RIGHT_FINGER_FRACTION = 0.6f
    private const val SWIPE_DURATION_MS = 300L
    private const val GESTURE_END_WAIT_MS = 150L
    private const val MAX_ANCESTOR_DEPTH = 30
    private const val MAX_SCAN_NODES = 150
    private const val MAX_SCROLLER_RECTS = 16
    private val SAFE_X_FRACTIONS = floatArrayOf(0.5f, 0.12f, 0.88f)
    private val WORKSPACE_IDS = setOf("workspace", "hotseat")
    private val HORIZONTAL_PAGER_IDS = setOf("workspace", "folder_content")
    private val ALL_APPS_OR_FOLDER_IDS =
      setOf(
        "apps_list_view",
        "apps_list_view_work",
        "search_results_list_view",
        "search_container_all_apps",
        "folder_content",
        "folder_name",
        "folder",
      )

    /** Returns whether [root] shows a home workspace rather than All Apps, a folder, or a scrolled widget. */
    @VisibleForTesting
    internal fun isHomeScreen(
      root: AccessibilityNodeInfoCompat?,
      focus: AccessibilityNodeInfoCompat?,
    ): Boolean {
      if (root == null) return false
      if (focus != null && focus.windowId == root.windowId) {
        if (Role.getRole(focus) == Role.ROLE_EDIT_TEXT) return false
        if (isInsideVerticalScrollerOrDrawer(focus)) return false
      }
      return !hasAllAppsOrFolder(root)
    }

    /** Picks a swipe line that avoids [scrollerBounds] so home widgets are not scrolled instead. */
    @VisibleForTesting
    internal fun chooseSwipeLine(
      width: Float,
      height: Float,
      scrollerBounds: List<Rect>,
    ): Pair<Float, Pair<Float, Float>> {
      val defaultY = height * START_FRACTION to height * END_FRACTION
      val defaultX = width / 2
      if (scrollerBounds.isEmpty()) return defaultX to defaultY
      for (xFraction in SAFE_X_FRACTIONS) {
        val x = width * xFraction
        if (!hitsAny(x, defaultY.first, scrollerBounds)) return x to defaultY
      }
      val dockY = height * DOCK_START_FRACTION to height * DOCK_END_FRACTION
      if (!hitsAny(defaultX, dockY.first, scrollerBounds)) return defaultX to dockY
      return defaultX to defaultY
    }

    private fun hitsAny(x: Float, y: Float, rects: List<Rect>): Boolean {
      val xi = x.toInt()
      val yi = y.toInt()
      return rects.any { it.contains(xi, yi) }
    }

    private fun isInsideVerticalScrollerOrDrawer(focus: AccessibilityNodeInfoCompat): Boolean {
      var current: AccessibilityNodeInfoCompat? = focus
      var depth = 0
      while (current != null && depth < MAX_ANCESTOR_DEPTH) {
        val id = resourceIdName(current)
        if (id in ALL_APPS_OR_FOLDER_IDS) return true
        if (isVerticalScroller(current)) return true
        current = current.parent
        depth++
      }
      return false
    }

    private fun hasAllAppsOrFolder(root: AccessibilityNodeInfoCompat): Boolean {
      val rootBounds = Rect().also { root.getBoundsInScreen(it) }
      val queue = ArrayDeque<AccessibilityNodeInfoCompat>()
      queue.add(root)
      var visited = 0
      var hasWorkspace = false
      var hasLargeVerticalScroller = false
      val bounds = Rect()
      while (queue.isNotEmpty() && visited < MAX_SCAN_NODES) {
        val node = queue.removeFirst()
        visited++
        if (!node.isVisibleToUser) continue
        val id = resourceIdName(node)
        if (id in ALL_APPS_OR_FOLDER_IDS) return true
        if (id in WORKSPACE_IDS) hasWorkspace = true
        if (isVerticalScroller(node)) {
          node.getBoundsInScreen(bounds)
          if (rootBounds.height() > 0 && bounds.height() * 2 >= rootBounds.height()) {
            hasLargeVerticalScroller = true
          }
        }
        val childCount = minOf(node.childCount, MAX_SCAN_NODES - visited - queue.size)
        for (i in 0 until childCount) {
          node.getChild(i)?.let { queue.addLast(it) }
        }
      }
      return !hasWorkspace && hasLargeVerticalScroller
    }

    private fun collectVerticalScrollerBounds(root: AccessibilityNodeInfoCompat): List<Rect> {
      val rects = mutableListOf<Rect>()
      val queue = ArrayDeque<AccessibilityNodeInfoCompat>()
      queue.add(root)
      var visited = 0
      while (queue.isNotEmpty() && visited < MAX_SCAN_NODES && rects.size < MAX_SCROLLER_RECTS) {
        val node = queue.removeFirst()
        visited++
        if (!node.isVisibleToUser) continue
        if (isVerticalScroller(node)) {
          val rect = Rect()
          node.getBoundsInScreen(rect)
          if (!rect.isEmpty) rects.add(rect)
        }
        val childCount = minOf(node.childCount, MAX_SCAN_NODES - visited - queue.size)
        for (i in 0 until childCount) {
          node.getChild(i)?.let { queue.addLast(it) }
        }
      }
      return rects
    }

    /** Returns whether [node] scrolls vertically, excluding Launcher3 horizontal pagers. */
    @VisibleForTesting
    internal fun isVerticalScroller(node: AccessibilityNodeInfoCompat): Boolean {
      val id = resourceIdName(node)
      if (id in HORIZONTAL_PAGER_IDS || id == "hotseat") return false
      if (!node.isVisibleToUser || !AccessibilityNodeInfoUtils.isScrollable(node)) return false
      val actions = node.actionList
      if (
        actions.contains(AccessibilityActionCompat.ACTION_SCROLL_UP) ||
          actions.contains(AccessibilityActionCompat.ACTION_SCROLL_DOWN)
      ) {
        return true
      }
      // Launcher3 PagedView reports ScrollView class name with page-left/right actions.
      if (
        actions.contains(AccessibilityActionCompat.ACTION_PAGE_LEFT) ||
          actions.contains(AccessibilityActionCompat.ACTION_PAGE_RIGHT) ||
          actions.contains(AccessibilityActionCompat.ACTION_SCROLL_LEFT) ||
          actions.contains(AccessibilityActionCompat.ACTION_SCROLL_RIGHT)
      ) {
        return false
      }
      return VerticalNavigation.scrollsVertically(node)
    }

    private fun resourceIdName(node: AccessibilityNodeInfoCompat): String? =
      node.viewIdResourceName?.substringAfter(":id/")
  }
}
