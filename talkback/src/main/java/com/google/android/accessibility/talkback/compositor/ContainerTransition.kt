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
import android.content.SharedPreferences
import android.text.TextUtils
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.focusmanagement.TraversalTreeCache
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.Role
import com.google.android.accessibility.utils.WebInterfaceUtils

/**
 * Resolves the enclosing in-app container name for a focused node so Karsa can play the transition
 * sound and speak the container name before the item in VoiceOver style.
 */
object ContainerTransition {
  const val PREF_SPEAK_CONTAINER_NAMES = "pref_speak_container_names"

  private const val MAX_ANCESTOR_DEPTH = 32

  private val TAB_BAR_ID =
    Regex("(?:^|_)(?:tab_bar|tab_layout|tabs)$|(?<=[a-z])(?:TabBar|TabLayout|Tabs)$")
  private val NAV_BAR_ID =
    Regex(
      "(?:^|_)(?:bottom_nav|bottom_navigation|navigation_bar|nav_bar)$" +
        "|(?<=[a-z])(?:BottomNav|BottomNavigation|NavigationBar|NavBar)$"
    )
  private val SEARCH_BAR_ID = Regex("(?:^|_)search_bar$|(?<=[a-z])SearchBar$")

  @JvmStatic
  fun isSpeakContainerNamesEnabled(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(PREF_SPEAK_CONTAINER_NAMES, true)

  /**
   * Returns the display name of the nearest enclosing in-app container for [node], or empty string
   * when none applies. Checks explicit containerTitle (API 34+) and paneTitle (API 28+) via compat
   * APIs, plus app bars and landmarks (toolbar, tab bar, navigation bar, search bar, drawer).
   */
  @JvmStatic
  fun findContainerTitle(
    node: AccessibilityNodeInfoCompat?,
    context: Context,
    windowTitle: CharSequence?,
  ): CharSequence {
    if (node == null) return ""
    val isWeb = WebInterfaceUtils.supportsWebActions(node)
    val ownTitle = explicitContainerTitle(node, windowTitle, isSelf = true)
    if (ownTitle.isNotEmpty()) return ownTitle
    if (isWeb && Role.getRole(node) == Role.ROLE_WEB_VIEW) return ""
    val parent = if (isWeb) WebInterfaceUtils.getParentPrefetching(node) else node.parent
    if (parent == null) return ""
    if (isWeb) return ancestorTitle(parent, context, windowTitle, true)
    return TraversalTreeCache.containerTitle(parent, windowTitle) {
      ancestorTitle(parent, context, windowTitle, false)
    }
  }

  private fun ancestorTitle(
    parent: AccessibilityNodeInfoCompat,
    context: Context,
    windowTitle: CharSequence?,
    isWeb: Boolean,
  ): CharSequence {
    var current: AccessibilityNodeInfoCompat? = parent
    var depth = 1
    while (current != null && depth < MAX_ANCESTOR_DEPTH) {
      val explicit = explicitContainerTitle(current, windowTitle, isSelf = false)
      if (explicit.isNotEmpty()) return explicit
      val barOrDrawer = barOrLandmarkTitle(current, context, windowTitle)
      if (barOrDrawer.isNotEmpty()) return barOrDrawer
      if (isWeb && Role.getRole(current) == Role.ROLE_WEB_VIEW) {
        return ""
      }
      current = if (isWeb) WebInterfaceUtils.getParentPrefetching(current) else current.parent
      depth++
    }
    return ""
  }

  private fun explicitContainerTitle(
    node: AccessibilityNodeInfoCompat,
    windowTitle: CharSequence?,
    isSelf: Boolean,
  ): CharSequence {
    // AccessibilityNodeInfoCompat handles API 34+ containerTitle and API 28+ paneTitle safely.
    val containerTitle = cleanTitle(node.containerTitle, windowTitle)
    if (!TextUtils.isEmpty(containerTitle) && (!isSelf || !matchesOwnLabel(node, containerTitle))) {
      return containerTitle
    }
    val paneTitle = cleanTitle(node.paneTitle, windowTitle)
    if (!TextUtils.isEmpty(paneTitle) && (!isSelf || !matchesOwnLabel(node, paneTitle))) {
      return paneTitle
    }
    return ""
  }

  private fun barOrLandmarkTitle(
    node: AccessibilityNodeInfoCompat,
    context: Context,
    windowTitle: CharSequence?,
  ): CharSequence {
    val role = Role.getRole(node)
    val isDrawer = role == Role.ROLE_DRAWER_LAYOUT || role == Role.ROLE_SLIDING_DRAWER
    if (!isDrawer && !AccessibilityNodeInfoUtils.FILTER_BAR.accept(node)) {
      return ""
    }
    val contentDesc = cleanTitle(node.contentDescription, windowTitle)
    if (!TextUtils.isEmpty(contentDesc)) {
      return contentDesc
    }
    val roleDesc = cleanTitle(node.roleDescription, windowTitle)
    if (!TextUtils.isEmpty(roleDesc)) {
      return roleDesc
    }
    return fallbackBarName(node, role, context)
  }

  private fun fallbackBarName(
    node: AccessibilityNodeInfoCompat,
    role: Int,
    context: Context,
  ): CharSequence {
    val idName = localViewId(node.viewIdResourceName)
    val className = node.className?.toString().orEmpty()
    return when {
      role == Role.ROLE_TAB_BAR || TAB_BAR_ID.containsMatchIn(idName) ->
        context.getString(R.string.container_name_tab_bar)
      role == Role.ROLE_NAVIGATION || NAV_BAR_ID.containsMatchIn(idName) ->
        context.getString(R.string.container_name_navigation)
      role == Role.ROLE_SEARCH ||
        className.endsWith("SearchBar") ||
        SEARCH_BAR_ID.containsMatchIn(idName) -> context.getString(R.string.container_name_search)
      role == Role.ROLE_DRAWER_LAYOUT || role == Role.ROLE_SLIDING_DRAWER ->
        context.getString(R.string.container_name_drawer)
      else -> context.getString(R.string.container_name_toolbar)
    }
  }

  private fun localViewId(viewId: String?): String {
    if (viewId.isNullOrEmpty()) return ""
    val slash = viewId.lastIndexOf('/')
    return if (slash >= 0) viewId.substring(slash + 1) else viewId
  }

  private fun cleanTitle(raw: CharSequence?, windowTitle: CharSequence?): CharSequence {
    if (TextUtils.isEmpty(raw)) return ""
    val trimmed = raw.toString().trim()
    if (trimmed.isEmpty()) return ""
    if (sameIgnoreCase(trimmed, windowTitle)) return ""
    return trimmed
  }

  private fun matchesOwnLabel(node: AccessibilityNodeInfoCompat, title: CharSequence): Boolean =
    sameIgnoreCase(title, node.text) || sameIgnoreCase(title, node.contentDescription)

  @JvmStatic
  fun sameIgnoreCase(a: CharSequence?, b: CharSequence?): Boolean {
    if (TextUtils.isEmpty(a) || TextUtils.isEmpty(b)) return false
    return a.toString().trim().equals(b.toString().trim(), ignoreCase = true)
  }
}
