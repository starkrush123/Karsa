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

package com.google.android.accessibility.talkback.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.MainThread
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.gesture.GestureController
import com.google.android.accessibility.talkback.gesture.SubmitText
import com.google.android.accessibility.talkback.gesture.SyntheticTouches
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED

/**
 * Executes incoming remote commands on the controlled device (Follower): raw gestures, normalized
 * explore-by-touch focus lookup, synthetic drags/taps, text input, and hardware key actions.
 */
class RemoteActionExecutor(
  private val service: AccessibilityService,
  private val gestureController: GestureController,
) {

  private var lastExploredBounds = Rect()
  private var lastExploredText: String? = null

  @MainThread
  fun executeGesture(gestureId: Int) {
    // Karsa custom gestures use negative IDs; only 0 (GESTURE_UNKNOWN) is invalid.
    if (gestureId == 0) return
    RemoteInputInterceptor.setExecutingRemoteGesture(true)
    try {
      gestureController.onGesture(gestureId, EVENT_ID_UNTRACKED)
    } finally {
      RemoteInputInterceptor.setExecutingRemoteGesture(false)
    }
  }

  @MainThread
  fun executeTouch(mode: String, points: List<RemoteProtocol.TouchPoint>, durationMs: Long) {
    if (points.isEmpty()) return
    val metrics = service.resources.displayMetrics
    val width = metrics.widthPixels
    val height = metrics.heightPixels
    if (width <= 0 || height <= 0) return

    when (mode) {
      "explore" -> {
        val pt = points.first()
        val px = (pt.x * width).toInt().coerceIn(0, width - 1)
        val py = (pt.y * height).toInt().coerceIn(0, height - 1)
        focusNodeAt(px, py)
      }
      "drag", "tap" -> {
        val path = Path()
        val first = points.first()
        path.moveTo(first.x * width, first.y * height)
        for (i in 1 until points.size) {
          path.lineTo(points[i].x * width, points[i].y * height)
        }
        val clampedDuration = durationMs.coerceIn(50L, 1_500L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        if (SyntheticTouches.isAvailable()) {
          SyntheticTouches.dispatch(service, gesture, clampedDuration)
        } else {
          service.dispatchGesture(gesture, /* callback= */ null, /* handler= */ null)
        }
      }
    }
  }

  @MainThread
  fun executeText(text: String, replace: Boolean, submit: Boolean) {
    val field = findEditableField() ?: return
    val existing =
      if (replace || field.isShowingHintText) {
        ""
      } else {
        field.text?.toString().orEmpty()
      }
    val updated = existing + text
    val args = Bundle().apply {
      putCharSequence(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
    }
    field.performAction(AccessibilityNodeInfoCompat.ACTION_SET_TEXT, args)
    if (submit) {
      SubmitText.submit(service)
    }
  }

  @MainThread
  fun executeKey(message: RemoteProtocol.Message.Key) {
    if (!message.pressed) return
    val keyCode = message.androidKeyCode ?: vkToAndroidKeyCode(message.vkCode)
    when (keyCode) {
      KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        return
      }
      KeyEvent.KEYCODE_HOME -> {
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        return
      }
      KeyEvent.KEYCODE_APP_SWITCH -> {
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
        return
      }
      KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_TAB -> {
        gestureController.onGesture(AccessibilityService.GESTURE_SWIPE_RIGHT, EVENT_ID_UNTRACKED)
        return
      }
      KeyEvent.KEYCODE_DPAD_LEFT -> {
        gestureController.onGesture(AccessibilityService.GESTURE_SWIPE_LEFT, EVENT_ID_UNTRACKED)
        return
      }
      KeyEvent.KEYCODE_DPAD_DOWN -> {
        gestureController.onGesture(AccessibilityService.GESTURE_SWIPE_DOWN, EVENT_ID_UNTRACKED)
        return
      }
      KeyEvent.KEYCODE_DPAD_UP -> {
        gestureController.onGesture(AccessibilityService.GESTURE_SWIPE_UP, EVENT_ID_UNTRACKED)
        return
      }
      KeyEvent.KEYCODE_DPAD_CENTER -> {
        gestureController.onGesture(AccessibilityService.GESTURE_DOUBLE_TAP, EVENT_ID_UNTRACKED)
        return
      }
      KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
        if (!SubmitText.submit(service)) {
          gestureController.onGesture(AccessibilityService.GESTURE_DOUBLE_TAP, EVENT_ID_UNTRACKED)
        }
        return
      }
      KeyEvent.KEYCODE_DEL -> {
        val field = findEditableField() ?: return
        if (!field.isShowingHintText) {
          val cur = field.text?.toString().orEmpty()
          if (cur.isNotEmpty()) {
            val args = Bundle().apply {
              putCharSequence(
                AccessibilityNodeInfoCompat.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                cur.dropLast(1),
              )
            }
            field.performAction(AccessibilityNodeInfoCompat.ACTION_SET_TEXT, args)
          }
        }
        return
      }
    }

    val unicode = message.unicodeChar ?: 0
    if (unicode >= 0x20) {
      executeText(unicode.toChar().toString(), replace = false, submit = false)
    }
  }

  /** Finds the smallest visible speakable node containing (px, py) and moves accessibility focus. */
  private fun focusNodeAt(px: Int, py: Int) {
    val windows = runCatching { service.windows }.getOrNull() ?: return
    var bestNode: AccessibilityNodeInfoCompat? = null
    var bestArea = Long.MAX_VALUE
    var visited = 0

    // Walk top-most windows first so overlays and keyboards win over underlying app windows.
    val sorted = windows.sortedByDescending { it.layer }
    for (window in sorted) {
      val root = window.root ?: continue
      val windowBounds = Rect()
      window.getBoundsInScreen(windowBounds)
      if (!windowBounds.contains(px, py)) continue

      val queue = ArrayDeque<AccessibilityNodeInfo>()
      queue.addLast(root)
      while (queue.isNotEmpty() && visited < MAX_HIT_TEST_NODES) {
        val raw = queue.removeFirst()
        visited++
        if (!raw.isVisibleToUser) continue
        val bounds = Rect()
        raw.getBoundsInScreen(bounds)
        if (!bounds.contains(px, py)) continue

        val compat = AccessibilityNodeInfoCompat.wrap(raw)
        if (AccessibilityNodeInfoUtils.shouldFocusNode(compat)) {
          val area = bounds.width().toLong() * bounds.height().toLong()
          if (area in 1 until bestArea) {
            bestArea = area
            bestNode = compat
          }
        }
        for (i in 0 until raw.childCount) {
          raw.getChild(i)?.let { queue.addLast(it) }
        }
      }
      if (bestNode != null) break
    }

    val target = bestNode ?: return
    val targetBounds = Rect()
    target.getBoundsInScreen(targetBounds)
    val targetText = AccessibilityNodeInfoUtils.getNodeText(target)?.toString()
    if (targetBounds == lastExploredBounds && targetText == lastExploredText) {
      return
    }
    lastExploredBounds = targetBounds
    lastExploredText = targetText
    target.performAction(AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS)
  }

  private fun findEditableField(): AccessibilityNodeInfoCompat? {
    val input =
      service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { AccessibilityNodeInfoCompat.wrap(it) }
    if (input != null && input.isEditable) return input
    val a11y =
      service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.let {
        AccessibilityNodeInfoCompat.wrap(it)
      }
    if (a11y != null && a11y.isEditable) return a11y
    return null
  }

  private fun vkToAndroidKeyCode(vkCode: Int): Int =
    when (vkCode) {
      0x08 -> KeyEvent.KEYCODE_DEL
      0x09 -> KeyEvent.KEYCODE_TAB
      0x0D -> KeyEvent.KEYCODE_ENTER
      0x1B -> KeyEvent.KEYCODE_ESCAPE
      0x20 -> KeyEvent.KEYCODE_SPACE
      0x25 -> KeyEvent.KEYCODE_DPAD_LEFT
      0x26 -> KeyEvent.KEYCODE_DPAD_UP
      0x27 -> KeyEvent.KEYCODE_DPAD_RIGHT
      0x28 -> KeyEvent.KEYCODE_DPAD_DOWN
      else -> KeyEvent.KEYCODE_UNKNOWN
    }

  companion object {
    private const val MAX_HIT_TEST_NODES = 600
  }
}
