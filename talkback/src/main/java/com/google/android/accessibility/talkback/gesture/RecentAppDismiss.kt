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
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.res.Resources
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor
import com.google.android.accessibility.talkback.focusmanagement.HomeScreenPages
import com.google.android.accessibility.talkback.overview.SystemOverviewRedirect
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.Role
import com.google.android.accessibility.utils.monitor.ScreenMonitor
import java.util.ArrayDeque
import java.util.Locale

/**
 * Dismisses the focused app card in the system's Recent Apps screen on upward scroll commands,
 * matching VoiceOver's three-finger swipe up without altering normal scrolling elsewhere.
 */
class RecentAppDismiss(
  private val service: AccessibilityService,
  private val pipeline: Pipeline.FeedbackReturner,
  private val focusMonitor: AccessibilityFocusMonitor,
) {
  private val handler = Handler(Looper.getMainLooper())
  private var pendingSwipe: Runnable? = null

  /** Dismisses the focused recent task if system Recents is active. Returns whether it handled it. */
  fun dismissIfFocused(eventId: EventId?): Boolean {
    cancel()
    if (ScreenMonitor.isDeviceLocked(service)) return false
    val focus = focusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false) ?: return false
    val root =
      AccessibilityNodeInfoUtils.getRoot(focus)
        ?: service.rootInActiveWindow?.let { AccessibilityNodeInfoCompat.wrap(it) }
        ?: return false
    val rootPkg = root.packageName?.toString() ?: return false
    // Leave Karsa's own OverviewActivity to scroll normally.
    if (rootPkg == service.packageName) return false
    if (!isSystemRecentsWindow(service, root, rootPkg)) return false
    if (isOverviewActionButton(focus)) return false

    val closeResources = resolveCloseResources(service, rootPkg)
    val card = findTaskCard(focus)

    // Prefer the launcher's native dismiss or close accessibility action (works on API 26+).
    val actionTarget = findDismissAction(focus, closeResources)
    if (actionTarget != null) {
      val (targetNode, actionId) = actionTarget
      if (pipeline.returnFeedback(eventId, Feedback.nodeAction(targetNode, actionId))) {
        return true
      }
    }

    // Fall back to an explicit close button inside the focused card (e.g. tablet headers or Android 8).
    if (card != null) {
      val closeButton = findCardCloseButton(card)
      if (
        closeButton != null &&
          pipeline.returnFeedback(
            eventId,
            Feedback.nodeAction(closeButton, AccessibilityNodeInfoCompat.ACTION_CLICK),
          )
      ) {
        return true
      }
    }

    // Launchers without an accessibility close action rely on an upward fling over the card.
    if (!SyntheticTouches.isAvailable()) return false
    val swipeTarget = card ?: findFallbackCardNode(focus, screenRect()) ?: return false
    if (isInsidePureVerticalRecentsList(swipeTarget)) return false
    val cardBounds = Rect().also { swipeTarget.getBoundsInScreen(it) }
    val line = computeDismissSwipeLine(cardBounds, screenRect()) ?: return false
    return dispatchUpwardFling(eventId, line)
  }

  /** Cancels any queued dismiss swipe when the user interacts or the service stops. */
  fun cancel() {
    pendingSwipe?.let {
      handler.removeCallbacks(it)
      pendingSwipe = null
    }
  }

  private fun screenRect(): Rect {
    val metrics = service.resources.displayMetrics
    return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
  }

  private fun dispatchUpwardFling(eventId: EventId?, line: FloatArray): Boolean {
    val path =
      Path().apply {
        moveTo(line[0], line[1])
        lineTo(line[0], line[2])
      }
    val gesture =
      GestureDescription.Builder()
        .addStroke(GestureDescription.StrokeDescription(path, 0, DISMISS_SWIPE_DURATION_MS))
        .build()
    // Wait briefly so the user's own three-finger gesture ends before injecting the swipe.
    val send = Runnable {
      pendingSwipe = null
      SyntheticTouches.dispatch(service, gesture, DISMISS_SWIPE_DURATION_MS)
    }
    pendingSwipe = send
    handler.postDelayed(send, GESTURE_END_WAIT_MS)
    pipeline.returnFeedback(eventId, Feedback.sound(R.raw.scroll_tone))
    return true
  }

  internal data class CloseResources(val actionIds: Set<Int>, val labels: Set<String>)

  companion object {
    private const val SYSTEM_UI = "com.android.systemui"
    private const val MIN_CUSTOM_ACTION_ID = 0x01000000
    private const val MAX_ANCESTOR_DEPTH = 12
    private const val MAX_SCAN_NODES = 120
    private const val MAX_CARD_CHILDREN = 20
    private const val MAX_CACHE_ENTRIES = 8
    private const val DISMISS_SWIPE_DURATION_MS = 180L
    private const val GESTURE_END_WAIT_MS = 150L
    private const val EDGE_MARGIN_FRACTION = 0.08f
    private const val TOP_MARGIN_FRACTION = 0.05f
    private const val BOTTOM_MARGIN_FRACTION = 0.12f
    private const val MIN_CARD_FRACTION = 0.22f
    private const val MIN_VISIBLE_FRACTION = 0.15f
    private const val SWIPE_START_IN_CARD = 0.72f
    private const val MAX_SWIPE_START_SCREEN = 0.82f
    private const val MIN_SWIPE_END_SCREEN = 0.06f
    private const val SWIPE_OVERSHOOT_CARD = 0.30f
    private const val MIN_SWIPE_TRAVEL_SCREEN = 0.25f

    private val OVERVIEW_VIEW_IDS =
      setOf(
        "overview_panel",
        "overview_actions_view",
        "clear_all",
        "clear_all_button",
        "clearAnimView",
        "recents_activity_root_view",
        "recents_empty_text",
        "recents_view",
        "recents_container",
        "task_view_thumbnail",
        "task_view_bar",
        "dismiss_task",
      )

    private val OVERVIEW_TITLE_RESOURCES =
      listOf(
        "accessibility_recent_apps",
        "samsung_accessibility_recent",
        "recents_app_name",
        "recent_apps",
        "recents_title",
        "overview_title",
      )

    private val OVERVIEW_ACTION_BUTTON_IDS =
      setOf(
        "clear_all",
        "clear_all_button",
        "clearAnimView",
        "action_screenshot",
        "action_select",
        "action_split",
        "o_action_screenshot",
        "o_action_select",
        "screenshot",
        "select",
      )

    private val TASK_CARD_IDS =
      setOf(
        "task_view",
        "task_view_single",
        "task_view_grouped",
        "task_container",
        "task_view_thumbnail",
        "snapshot",
        "oplus_task_view",
      )

    private val CARD_CLOSE_BUTTON_IDS =
      setOf("dismiss_task", "close_button", "task_dismiss_button", "btn_close")

    private val CLOSE_ID_RESOURCES =
      listOf("action_close", "action_dismiss", "action_remove_task", "dismiss_task")

    private val CLOSE_STRING_RESOURCES =
      listOf(
        "accessibility_close",
        "accessibility_close_task",
        "accessibility_dismiss",
        "accessibility_close_app",
        "recent_task_option_remove_task",
        "recents_dismiss_task",
        "close_app",
      )

    private val FALLBACK_CLOSE_LABELS =
      setOf("close", "dismiss", "remove", "close app", "dismiss app", "tutup", "tutup aplikasi", "hapus")

    private val EXCLUDED_LABEL_TOKENS = listOf("all", "semua")

    private var recentsComponentRead = false
    private var recentsPackageName: String? = null

    private val closeResourceCache =
      object : LinkedHashMap<Pair<String, Locale>, CloseResources>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Locale>, CloseResources>) =
          size > MAX_CACHE_ENTRIES
      }

    private val overviewTitleCache =
      object : LinkedHashMap<Pair<String, Locale>, Set<String>>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Locale>, Set<String>>) =
          size > MAX_CACHE_ENTRIES
      }

    /** Returns whether [root] belongs to the system Recent Apps screen of any launcher. */
    @JvmStatic
    fun isSystemRecentsWindow(
      service: AccessibilityService,
      root: AccessibilityNodeInfoCompat?,
      rootPkg: String? = root?.packageName?.toString(),
    ): Boolean {
      if (root == null || rootPkg.isNullOrEmpty() || rootPkg == service.packageName) return false
      val recentsPkg = configuredRecentsPackage()
      val isCandidatePkg =
        rootPkg == recentsPkg ||
          HomeScreenPages.isLauncherPackage(service, rootPkg) ||
          (Build.VERSION.SDK_INT < Build.VERSION_CODES.P && rootPkg == SYSTEM_UI)
      if (!isCandidatePkg) return false
      if (SystemOverviewRedirect.isShowingSystemOverview(service)) return true
      val activeTitle =
        AccessibilityServiceCompatUtils.getWindows(service)
          .firstOrNull { it != null && it.isActive }
          ?.title
          ?.toString()
      if (activeTitle != null && activeTitle in resolveOverviewTitles(service, rootPkg)) {
        return true
      }
      return hasOverviewViewId(root)
    }

    /**
     * Finds the best dismiss or close accessibility action on [focus] or its task-card ancestor,
     * stopping before the scrollable recents container.
     */
    @VisibleForTesting
    internal fun findDismissAction(
      focus: AccessibilityNodeInfoCompat,
      closeResources: CloseResources,
    ): Pair<AccessibilityNodeInfoCompat, Int>? {
      var current: AccessibilityNodeInfoCompat? = focus
      var depth = 0
      while (current != null && depth < MAX_ANCESTOR_DEPTH) {
        if (isRecentsContainer(current)) break
        if (AccessibilityNodeInfoUtils.supportsAction(current, AccessibilityNodeInfoCompat.ACTION_DISMISS)) {
          return current to AccessibilityNodeInfoCompat.ACTION_DISMISS
        }
        val customActionId = matchCustomCloseAction(current, closeResources)
        if (customActionId != null) {
          return current to customActionId
        }
        current = current.parent
        depth++
      }
      return null
    }

    /** Matches a custom close-task action on [node] using launcher resource IDs or safe labels. */
    @VisibleForTesting
    internal fun matchCustomCloseAction(
      node: AccessibilityNodeInfoCompat,
      closeResources: CloseResources,
    ): Int? {
      for (action in node.actionList) {
        val id = action.id
        if (id in closeResources.actionIds) {
          return id
        }
        if (id < MIN_CUSTOM_ACTION_ID) continue
        val label = action.label?.toString()?.trim()?.lowercase(Locale.ROOT) ?: continue
        if (label.isEmpty() || EXCLUDED_LABEL_TOKENS.any { token -> hasWord(label, token) }) {
          continue
        }
        if (label in closeResources.labels || label in FALLBACK_CLOSE_LABELS) {
          return id
        }
      }
      return null
    }

    /** Computes an upward fling `[x, startY, endY]` over [cardBounds] inside [screen], or null. */
    @VisibleForTesting
    internal fun computeDismissSwipeLine(cardBounds: Rect, screen: Rect): FloatArray? {
      if (cardBounds.isEmpty || screen.isEmpty) return null
      val marginX = (screen.width() * EDGE_MARGIN_FRACTION).toInt()
      val safeArea =
        Rect(
          screen.left + marginX,
          screen.top + (screen.height() * TOP_MARGIN_FRACTION).toInt(),
          screen.right - marginX,
          screen.bottom - (screen.height() * BOTTOM_MARGIN_FRACTION).toInt(),
        )
      if (safeArea.isEmpty) return null
      val visible = Rect(cardBounds)
      if (!visible.intersect(safeArea)) return null
      if (
        visible.width() < screen.width() * MIN_VISIBLE_FRACTION ||
          visible.height() < screen.height() * MIN_VISIBLE_FRACTION
      ) {
        return null
      }
      val x = visible.exactCenterX()
      val startY = minOf(visible.top + visible.height() * SWIPE_START_IN_CARD, screen.height() * MAX_SWIPE_START_SCREEN)
      val endY = maxOf(screen.height() * MIN_SWIPE_END_SCREEN, visible.top - visible.height() * SWIPE_OVERSHOOT_CARD)
      if (startY - endY < screen.height() * MIN_SWIPE_TRAVEL_SCREEN) return null
      return floatArrayOf(x, startY, endY)
    }

    /** Finds the task-card node holding [focus], stopping before the scrollable recents container. */
    @VisibleForTesting
    internal fun findTaskCard(focus: AccessibilityNodeInfoCompat): AccessibilityNodeInfoCompat? {
      var current: AccessibilityNodeInfoCompat? = focus
      var depth = 0
      while (current != null && depth < MAX_ANCESTOR_DEPTH) {
        if (isRecentsContainer(current)) return null
        val id = resourceIdName(current)
        if (id in TASK_CARD_IDS || current.collectionItemInfo != null) {
          return current
        }
        val parent = current.parent
        if (parent != null && isRecentsContainer(parent) && !isOverviewActionButton(current)) {
          return current
        }
        current = parent
        depth++
      }
      return null
    }

    /** Finds a non-button card-sized node when a launcher strips view IDs and collection metadata. */
    @VisibleForTesting
    internal fun findFallbackCardNode(
      focus: AccessibilityNodeInfoCompat,
      screen: Rect,
    ): AccessibilityNodeInfoCompat? {
      if (screen.isEmpty) return null
      val role = Role.getRole(focus)
      if (role == Role.ROLE_BUTTON || role == Role.ROLE_EDIT_TEXT) return null
      val bounds = Rect()
      var current: AccessibilityNodeInfoCompat? = focus
      var depth = 0
      while (current != null && depth < MAX_ANCESTOR_DEPTH) {
        if (isRecentsContainer(current)) return null
        current.getBoundsInScreen(bounds)
        if (
          bounds.width() >= screen.width() * MIN_CARD_FRACTION &&
            bounds.height() >= screen.height() * MIN_CARD_FRACTION &&
            bounds.height() < screen.height() * 0.95f
        ) {
          return current
        }
        current = current.parent
        depth++
      }
      return null
    }

    @VisibleForTesting
    internal fun isOverviewActionButton(node: AccessibilityNodeInfoCompat): Boolean {
      var current: AccessibilityNodeInfoCompat? = node
      var depth = 0
      while (current != null && depth < 4) {
        val id = resourceIdName(current)
        if (id in OVERVIEW_ACTION_BUTTON_IDS || id == "overview_actions_view") return true
        if (id in TASK_CARD_IDS || current.collectionItemInfo != null) return false
        current = current.parent
        depth++
      }
      return false
    }

    private fun isRecentsContainer(node: AccessibilityNodeInfoCompat): Boolean {
      if (node.parent == null) return true
      val id = resourceIdName(node)
      if (id == "overview_panel" || id == "recents_view" || id == "recents_container") return true
      return AccessibilityNodeInfoUtils.isScrollable(node) && node.collectionInfo != null
    }

    private fun isInsidePureVerticalRecentsList(node: AccessibilityNodeInfoCompat): Boolean {
      var parent = node.parent
      var depth = 0
      while (parent != null && depth < MAX_ANCESTOR_DEPTH) {
        if (AccessibilityNodeInfoUtils.isScrollable(parent)) {
          val actions = parent.actionList
          val vertical =
            actions.contains(AccessibilityActionCompat.ACTION_SCROLL_UP) ||
              actions.contains(AccessibilityActionCompat.ACTION_SCROLL_DOWN)
          val horizontal =
            actions.contains(AccessibilityActionCompat.ACTION_SCROLL_LEFT) ||
              actions.contains(AccessibilityActionCompat.ACTION_SCROLL_RIGHT) ||
              actions.contains(AccessibilityActionCompat.ACTION_PAGE_LEFT) ||
              actions.contains(AccessibilityActionCompat.ACTION_PAGE_RIGHT)
          return vertical && !horizontal
        }
        parent = parent.parent
        depth++
      }
      return false
    }

    private fun findCardCloseButton(card: AccessibilityNodeInfoCompat): AccessibilityNodeInfoCompat? {
      val queue = ArrayDeque<AccessibilityNodeInfoCompat>()
      queue.add(card)
      var visited = 0
      while (queue.isNotEmpty() && visited < MAX_CARD_CHILDREN) {
        val node = queue.removeFirst()
        visited++
        if (!node.isVisibleToUser) continue
        val id = resourceIdName(node)
        if (
          id in CARD_CLOSE_BUTTON_IDS &&
            AccessibilityNodeInfoUtils.supportsAction(node, AccessibilityNodeInfoCompat.ACTION_CLICK)
        ) {
          return node
        }
        val childCount = minOf(node.childCount, MAX_CARD_CHILDREN - visited - queue.size)
        for (i in 0 until childCount) {
          node.getChild(i)?.let { queue.addLast(it) }
        }
      }
      return null
    }

    private fun hasOverviewViewId(root: AccessibilityNodeInfoCompat): Boolean {
      val queue = ArrayDeque<AccessibilityNodeInfoCompat>()
      queue.add(root)
      var visited = 0
      while (queue.isNotEmpty() && visited < MAX_SCAN_NODES) {
        val node = queue.removeFirst()
        visited++
        if (!node.isVisibleToUser) continue
        if (resourceIdName(node) in OVERVIEW_VIEW_IDS) return true
        val childCount = minOf(node.childCount, MAX_SCAN_NODES - visited - queue.size)
        for (i in 0 until childCount) {
          node.getChild(i)?.let { queue.addLast(it) }
        }
      }
      return false
    }

    private fun configuredRecentsPackage(): String? {
      if (!recentsComponentRead) {
        recentsComponentRead = true
        val system = Resources.getSystem()
        val id = system.getIdentifier("config_recentsComponentName", "string", "android")
        recentsPackageName =
          if (id != 0) ComponentName.unflattenFromString(system.getString(id))?.packageName else null
      }
      return recentsPackageName
    }

    private fun resolveCloseResources(service: AccessibilityService, packageName: String): CloseResources {
      val locale = service.resources.configuration.locales[0]
      val key = packageName to locale
      closeResourceCache[key]?.let { return it }
      val ids = HashSet<Int>()
      val labels = HashSet<String>()
      runCatching {
        val res = service.packageManager.getResourcesForApplication(packageName)
        for (name in CLOSE_ID_RESOURCES) {
          val id = res.getIdentifier(name, "id", packageName)
          if (id != 0) ids += id
        }
        for (name in CLOSE_STRING_RESOURCES) {
          val id = res.getIdentifier(name, "string", packageName)
          if (id != 0) {
            ids += id
            val text = res.getString(id).trim().lowercase(Locale.ROOT)
            if (text.isNotEmpty() && EXCLUDED_LABEL_TOKENS.none { hasWord(text, it) }) {
              labels += text
            }
          }
        }
      }
      return CloseResources(ids, labels).also { closeResourceCache[key] = it }
    }

    private fun resolveOverviewTitles(service: AccessibilityService, packageName: String): Set<String> {
      val locale = service.resources.configuration.locales[0]
      val key = packageName to locale
      overviewTitleCache[key]?.let { return it }
      val resolved =
        runCatching {
            val res = service.packageManager.getResourcesForApplication(packageName)
            OVERVIEW_TITLE_RESOURCES.mapNotNull { name ->
                res.getIdentifier(name, "string", packageName).takeIf { it != 0 }?.let { res.getString(it) }
              }
              .toSet()
          }
          .getOrDefault(emptySet())
      return resolved.also { overviewTitleCache[key] = it }
    }

    private fun hasWord(text: String, word: String): Boolean =
      text == word || text.startsWith("$word ") || text.endsWith(" $word") || text.contains(" $word ")

    private fun resourceIdName(node: AccessibilityNodeInfoCompat): String? =
      node.viewIdResourceName?.substringAfter(":id/")
  }
}
