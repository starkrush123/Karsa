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
import android.content.Context
import android.text.TextUtils
import androidx.annotation.MainThread
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.gestures.GestureManifold
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Inline gesture help mode, modeled on VoiceOver Help: while active, touches, gestures, and
 * physical keyboard input do not reach apps or run commands. Each gesture or key announces its
 * name and assigned action for the active gesture layout and profile until an exit gesture or
 * Escape stops help.
 */
object GestureHelpMode {
  private const val TAG = "GestureHelpMode"

  interface Host {
    fun context(): Context

    fun speak(text: CharSequence)

    fun gestureMapping(): GestureShortcutMapping?

    fun setKeyPracticeActive(active: Boolean)
  }

  private var host: Host? = null
  @Volatile private var active = false

  @JvmStatic fun isActive(): Boolean = active

  @JvmStatic
  @MainThread
  fun start(host: Host) {
    this.host = host
    active = false
  }

  @JvmStatic
  @MainThread
  fun stop() {
    if (active) {
      active = false
      host?.setKeyPracticeActive(false)
    }
    host = null
  }

  @JvmStatic
  @MainThread
  fun onScreenChanged(isInteractive: Boolean) {
    // Exit silently when the screen turns off so the user is never locked out.
    if (!isInteractive && active) {
      active = false
      host?.setKeyPracticeActive(false)
      LogUtils.i(TAG, "Gesture help stopped because the screen turned off")
    }
  }

  @JvmStatic
  @MainThread
  fun toggle() {
    if (active) {
      exitWithSummary(summary = null)
    } else {
      enter()
    }
  }

  @JvmStatic
  @MainThread
  fun enter() {
    val currentHost = host ?: return
    val ctx = currentHost.context()
    active = true
    currentHost.setKeyPracticeActive(true)
    val exitNames = activeExitGestureNames(ctx, currentHost.gestureMapping())
    val announcement =
      if (exitNames.isEmpty()) {
        ctx.getString(R.string.gesture_help_started_no_gesture)
      } else {
        ctx.getString(R.string.gesture_help_started, joinOr(ctx, exitNames))
      }
    LogUtils.i(TAG, "Gesture help started")
    currentHost.speak(announcement)
  }

  /** Announces a single tap without passing touch exploration to the app underneath. */
  @JvmStatic
  @MainThread
  fun onSingleTap(): Boolean {
    if (!active) return false
    val currentHost = host ?: return false
    val ctx = currentHost.context()
    val summary =
      ctx.getString(
        R.string.karsa_tutorial_practice_gesture,
        ctx.getString(R.string.gesture_help_single_tap),
        ctx.getString(R.string.gesture_help_select_item),
      )
    currentHost.speak(summary)
    return true
  }

  /** Captures a touch gesture, announcing its name and action, or exiting on an exit gesture. */
  @JvmStatic
  @MainThread
  fun onGesture(gestureId: Int, actionKey: String?): Boolean {
    if (!active) return false
    val currentHost = host ?: return false
    val ctx = currentHost.context()
    val gestureName = GestureShortcutMapping.getGestureString(ctx, gestureId)
    val label = actionLabel(ctx, gestureId, actionKey)
    val summary = formatSummary(ctx, gestureName, label)
    if (isExitGesture(ctx, currentHost.gestureMapping(), gestureId, actionKey)) {
      exitWithSummary(summary)
      return true
    }
    currentHost.speak(summary)
    return true
  }

  /** Captures a fingerprint gesture while help is active. */
  @JvmStatic
  @MainThread
  fun onFingerprintGesture(fingerprintGestureId: Int, actionKey: String?): Boolean {
    if (!active) return false
    val currentHost = host ?: return false
    val ctx = currentHost.context()
    val gestureName = GestureShortcutMapping.getFingerprintGestureString(ctx, fingerprintGestureId)
    val label = actionLabel(ctx, gestureId = -1, actionKey = actionKey)
    val summary = formatSummary(ctx, gestureName, label)
    val practiceAction = ctx.getString(R.string.shortcut_value_practice_gestures)
    val backAction = ctx.getString(R.string.shortcut_value_back)
    if (actionKey == practiceAction || actionKey == backAction) {
      exitWithSummary(summary)
      return true
    }
    currentHost.speak(summary)
    return true
  }

  /** Captures an edge menu selection while help is active. */
  @JvmStatic
  @MainThread
  fun onEdgeMenuCommand(command: String?): Boolean {
    if (!active) return false
    val currentHost = host ?: return false
    val ctx = currentHost.context()
    if (command.isNullOrEmpty()) return true
    val label = actionLabel(ctx, gestureId = -1, actionKey = command)
    val practiceAction = ctx.getString(R.string.shortcut_value_practice_gestures)
    val backAction = ctx.getString(R.string.shortcut_value_back)
    if (command == practiceAction || command == backAction) {
      exitWithSummary(label)
      return true
    }
    currentHost.speak(label)
    return true
  }

  /** Stops gesture help when Escape, Back, or a help shortcut is pressed on a physical keyboard. */
  @JvmStatic
  @MainThread
  fun onKeyPracticeExit(keys: String?, commandName: String?) {
    if (!active) return
    val currentHost = host ?: return
    val ctx = currentHost.context()
    val summary =
      when {
        !keys.isNullOrEmpty() && !commandName.isNullOrEmpty() ->
          ctx.getString(R.string.karsa_tutorial_practice_gesture, keys, commandName)
        !keys.isNullOrEmpty() -> keys
        !commandName.isNullOrEmpty() -> commandName
        else -> null
      }
    exitWithSummary(summary)
  }

  private fun exitWithSummary(summary: String?) {
    val currentHost = host
    active = false
    currentHost?.setKeyPracticeActive(false)
    LogUtils.i(TAG, "Gesture help stopped")
    if (currentHost == null) return
    val ctx = currentHost.context()
    val text =
      if (summary.isNullOrEmpty()) {
        ctx.getString(R.string.gesture_help_stopped)
      } else {
        ctx.getString(R.string.gesture_help_stopped_with_input, summary)
      }
    currentHost.speak(text)
  }

  private fun isExitGesture(
    ctx: Context,
    mapping: GestureShortcutMapping?,
    gestureId: Int,
    actionKey: String?,
  ): Boolean {
    val practiceAction = ctx.getString(R.string.shortcut_value_practice_gestures)
    val backAction = ctx.getString(R.string.shortcut_value_back)
    val unassigned = ctx.getString(R.string.shortcut_value_unassigned)
    if (actionKey == practiceAction || actionKey == backAction) {
      return true
    }
    if (gestureId == GestureManifold.GESTURE_2_FINGER_SCRUB) {
      return true
    }
    // Keep 4-finger double tap as an exit fallback when practice gestures has no assigned gesture.
    return gestureId == AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP &&
      (actionKey.isNullOrEmpty() || actionKey == unassigned) &&
      findAssignedGestureId(mapping, practiceAction) == null
  }

  private fun activeExitGestureNames(
    ctx: Context,
    mapping: GestureShortcutMapping?,
  ): List<String> {
    val result = ArrayList<String>(3)
    val seen = HashSet<String>(3)
    fun addUnique(name: String?) {
      if (!name.isNullOrEmpty() && seen.add(name)) {
        result.add(name)
      }
    }
    val practiceAction = ctx.getString(R.string.shortcut_value_practice_gestures)
    val backAction = ctx.getString(R.string.shortcut_value_back)
    addUnique(
      gestureNameForAction(
        ctx,
        mapping,
        practiceAction,
        preferGestureId = AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP,
        avoidGestureId = -1,
      )
    )
    addUnique(
      gestureNameForAction(
        ctx,
        mapping,
        backAction,
        preferGestureId = AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT,
        avoidGestureId = GestureManifold.GESTURE_2_FINGER_SCRUB,
      )
    )
    addUnique(GestureShortcutMapping.getGestureString(ctx, GestureManifold.GESTURE_2_FINGER_SCRUB))
    return result
  }

  private fun gestureNameForAction(
    ctx: Context,
    mapping: GestureShortcutMapping?,
    actionKey: String,
    preferGestureId: Int,
    avoidGestureId: Int,
  ): String? {
    val id = findAssignedGestureId(mapping, actionKey, preferGestureId, avoidGestureId) ?: return null
    val name = GestureShortcutMapping.getGestureString(ctx, id)
    return if (TextUtils.isEmpty(name)) null else name
  }

  private fun findAssignedGestureId(
    mapping: GestureShortcutMapping?,
    actionKey: String,
    preferGestureId: Int = -1,
    avoidGestureId: Int = -1,
  ): Int? {
    if (mapping == null) return null
    var match: Int? = null
    var avoidedMatch: Int? = null
    for (gestureId in mapping.getGestureActions().keys) {
      if (!mapping.isSupportedGesture(gestureId)) continue
      if (mapping.getActionKeyFromGestureId(gestureId) != actionKey) continue
      if (gestureId == preferGestureId) return gestureId
      if (gestureId == avoidGestureId) {
        avoidedMatch = gestureId
      } else if (match == null || gestureId < match) {
        match = gestureId
      }
    }
    return match ?: avoidedMatch
  }

  private fun actionLabel(ctx: Context, gestureId: Int, actionKey: String?): String {
    val unassigned = ctx.getString(R.string.shortcut_value_unassigned)
    if (actionKey.isNullOrEmpty() || actionKey == unassigned) {
      return when (gestureId) {
        AccessibilityService.GESTURE_DOUBLE_TAP ->
          ctx.getString(R.string.shortcut_perform_click_action)
        AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD ->
          ctx.getString(R.string.shortcut_perform_long_click_action)
        else -> ctx.getString(R.string.shortcut_unassigned)
      }
    }
    if (actionKey == ctx.getString(R.string.shortcut_value_action_setting_activate_current_action)) {
      return ctx.getString(R.string.shortcut_perform_click_action)
    }
    return GestureShortcutMapping.getActionString(ctx, actionKey)
  }

  private fun formatSummary(ctx: Context, gestureName: String?, actionLabel: String): String {
    if (gestureName.isNullOrEmpty()) return actionLabel
    return ctx.getString(R.string.karsa_tutorial_practice_gesture, gestureName, actionLabel)
  }

  private fun joinOr(ctx: Context, items: List<String>): String =
    when (items.size) {
      0 -> ""
      1 -> items[0]
      2 -> ctx.getString(R.string.gesture_help_or_pair, items[0], items[1])
      else ->
        ctx.getString(
          R.string.gesture_help_or_list,
          items.subList(0, items.size - 1).joinToString(", "),
          items.last(),
        )
    }
}
