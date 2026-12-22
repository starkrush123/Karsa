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
import android.os.Build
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
 * explore-by-touch focus lookup, synthetic drags/taps, text input, and hardware keyboard events.
 */
class RemoteActionExecutor(
  private val service: AccessibilityService,
  private val gestureController: GestureController,
  private val dispatchKeyEvent: (KeyEvent) -> Boolean,
) {

  private val keyTranslator = RemoteKeyTranslator()
  private val sentToInputConnection = mutableSetOf<Int>()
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
    setEditableFieldText(field, updated, updated.length)
    if (submit) {
      SubmitText.submit(service)
    }
  }

  @MainThread
  fun executeKey(message: RemoteProtocol.Message.Key) {
    val translated = keyTranslator.translate(message) ?: return
    val event = translated.event
    val consumed = dispatchThroughService(event)
    if (consumed) {
      if (event.action == KeyEvent.ACTION_UP && sentToInputConnection.remove(event.keyCode)) {
        sendUpToInputConnection(event)
      }
      return
    }
    if (KeyEvent.isModifierKey(event.keyCode)) return
    deliverUnconsumedKey(event, translated.typedChar)
  }

  /** Releases any held remote keys through the service key pipeline so modifiers never stick. */
  @MainThread
  fun releaseAllKeys() {
    val releases = keyTranslator.releaseAll()
    for (event in releases) {
      dispatchThroughService(event)
      if (sentToInputConnection.remove(event.keyCode)) {
        sendUpToInputConnection(event)
      }
    }
    sentToInputConnection.clear()
  }

  private fun dispatchThroughService(event: KeyEvent): Boolean {
    RemoteInputInterceptor.setDispatchingRemoteKey(true)
    return try {
      dispatchKeyEvent(event)
    } finally {
      RemoteInputInterceptor.setDispatchingRemoteKey(false)
    }
  }

  private fun sendUpToInputConnection(event: KeyEvent) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val ic = service.inputMethod?.currentInputConnection ?: return
    ic.sendKeyEvent(event)
  }

  private fun deliverUnconsumedKey(event: KeyEvent, typedChar: Char?) {
    val keyCode = event.keyCode
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val ic = service.inputMethod?.currentInputConnection
      if (ic != null) {
        if (event.action == KeyEvent.ACTION_UP) {
          if (sentToInputConnection.remove(keyCode)) {
            ic.sendKeyEvent(event)
          }
          return
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
          if (event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed) {
            val contextAction =
              when (keyCode) {
                KeyEvent.KEYCODE_A -> android.R.id.selectAll
                KeyEvent.KEYCODE_C -> android.R.id.copy
                KeyEvent.KEYCODE_X -> android.R.id.cut
                KeyEvent.KEYCODE_V -> android.R.id.paste
                else -> 0
              }
            if (contextAction != 0) {
              ic.performContextMenuAction(contextAction)
              return
            }
          }
          if (typedChar != null) {
            ic.commitText(typedChar.toString(), 1, null)
            return
          }
          if (isEditorKey(keyCode)) {
            if (sentToInputConnection.size < MAX_TRACKED_IC_KEYS) {
              sentToInputConnection.add(keyCode)
            }
            ic.sendKeyEvent(event)
            return
          }
        }
      }
    }

    if (event.action != KeyEvent.ACTION_DOWN) {
      sentToInputConnection.remove(keyCode)
      return
    }

    val field = findEditableField()
    if (field != null && handleEditableFieldFallback(field, event, typedChar)) {
      return
    }

    when (keyCode) {
      KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE ->
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
      KeyEvent.KEYCODE_HOME ->
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
      KeyEvent.KEYCODE_APP_SWITCH ->
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
      KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER ->
        gestureController.onGesture(AccessibilityService.GESTURE_DOUBLE_TAP, EVENT_ID_UNTRACKED)
    }
  }

  private fun handleEditableFieldFallback(
    field: AccessibilityNodeInfoCompat,
    event: KeyEvent,
    typedChar: Char?,
  ): Boolean {
    val keyCode = event.keyCode
    if (event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed) {
      return when (keyCode) {
        KeyEvent.KEYCODE_C -> field.performAction(AccessibilityNodeInfoCompat.ACTION_COPY)
        KeyEvent.KEYCODE_X -> field.performAction(AccessibilityNodeInfoCompat.ACTION_CUT)
        KeyEvent.KEYCODE_V -> field.performAction(AccessibilityNodeInfoCompat.ACTION_PASTE)
        KeyEvent.KEYCODE_A -> {
          val len = if (field.isShowingHintText) 0 else field.text?.length ?: 0
          setSelection(field, 0, len)
        }
        else -> false
      }
    }

    if (typedChar != null) {
      insertAtSelection(field, typedChar.toString())
      return true
    }

    return when (keyCode) {
      KeyEvent.KEYCODE_DEL -> {
        deleteAtSelection(field, forward = false)
        true
      }
      KeyEvent.KEYCODE_FORWARD_DEL -> {
        deleteAtSelection(field, forward = true)
        true
      }
      KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
        if (!SubmitText.submit(service)) {
          gestureController.onGesture(AccessibilityService.GESTURE_DOUBLE_TAP, EVENT_ID_UNTRACKED)
        }
        true
      }
      else -> false
    }
  }

  private fun insertAtSelection(field: AccessibilityNodeInfoCompat, insertion: String) {
    val current = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
    val (start, end) = normalizedSelection(field, current.length)
    val updated = current.substring(0, start) + insertion + current.substring(end)
    setEditableFieldText(field, updated, start + insertion.length)
  }

  private fun deleteAtSelection(field: AccessibilityNodeInfoCompat, forward: Boolean) {
    if (field.isShowingHintText) return
    val current = field.text?.toString().orEmpty()
    if (current.isEmpty()) return
    val (start, end) = normalizedSelection(field, current.length)
    val deleteStart: Int
    val deleteEnd: Int
    if (start != end) {
      deleteStart = start
      deleteEnd = end
    } else if (!forward && start > 0) {
      deleteStart = start - 1
      deleteEnd = start
    } else if (forward && end < current.length) {
      deleteStart = end
      deleteEnd = end + 1
    } else {
      return
    }
    val updated = current.substring(0, deleteStart) + current.substring(deleteEnd)
    setEditableFieldText(field, updated, deleteStart)
  }

  private fun normalizedSelection(field: AccessibilityNodeInfoCompat, length: Int): Pair<Int, Int> {
    val rawStart = field.textSelectionStart
    val rawEnd = field.textSelectionEnd
    if (rawStart < 0 || rawEnd < 0) return length to length
    val a = rawStart.coerceIn(0, length)
    val b = rawEnd.coerceIn(0, length)
    return minOf(a, b) to maxOf(a, b)
  }

  private fun setEditableFieldText(
    field: AccessibilityNodeInfoCompat,
    text: String,
    cursorPos: Int,
  ) {
    val args = Bundle().apply {
      putCharSequence(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
    }
    field.performAction(AccessibilityNodeInfoCompat.ACTION_SET_TEXT, args)
    setSelection(field, cursorPos, cursorPos)
  }

  private fun setSelection(field: AccessibilityNodeInfoCompat, start: Int, end: Int): Boolean {
    val args = Bundle().apply {
      putInt(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_SELECTION_START_INT, start)
      putInt(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_SELECTION_END_INT, end)
    }
    return field.performAction(AccessibilityNodeInfoCompat.ACTION_SET_SELECTION, args)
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
      val root = runCatching { window.root }.getOrNull() ?: continue
      val windowBounds = Rect()
      try {
        window.getBoundsInScreen(windowBounds)
      } catch (_: RuntimeException) {
        continue
      }
      if (!windowBounds.contains(px, py)) continue

      val queue = ArrayDeque<AccessibilityNodeInfo>()
      queue.addLast(root)
      while (queue.isNotEmpty() && visited < MAX_HIT_TEST_NODES) {
        val raw = queue.removeFirst()
        visited++
        try {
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
        } catch (_: RuntimeException) {
          continue
        }
      }
      if (bestNode != null) break
    }

    val target = bestNode ?: return
    val targetBounds = Rect()
    try {
      target.getBoundsInScreen(targetBounds)
      val targetText = AccessibilityNodeInfoUtils.getNodeText(target)?.toString()
      if (targetBounds == lastExploredBounds && targetText == lastExploredText) {
        return
      }
      lastExploredBounds = targetBounds
      lastExploredText = targetText
      target.performAction(AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS)
    } catch (_: RuntimeException) {
      // Target window or node may have closed during focus move.
    }
  }

  private fun findEditableField(): AccessibilityNodeInfoCompat? {
    val input =
      runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
        .getOrNull()
        ?.let { AccessibilityNodeInfoCompat.wrap(it) }
    if (input != null && input.isEditable) return input
    val a11y =
      runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) }
        .getOrNull()
        ?.let { AccessibilityNodeInfoCompat.wrap(it) }
    if (a11y != null && a11y.isEditable) return a11y
    return null
  }

  private fun isEditorKey(keyCode: Int): Boolean =
    when (keyCode) {
      KeyEvent.KEYCODE_DEL,
      KeyEvent.KEYCODE_FORWARD_DEL,
      KeyEvent.KEYCODE_ENTER,
      KeyEvent.KEYCODE_NUMPAD_ENTER,
      KeyEvent.KEYCODE_TAB,
      KeyEvent.KEYCODE_DPAD_LEFT,
      KeyEvent.KEYCODE_DPAD_RIGHT,
      KeyEvent.KEYCODE_DPAD_UP,
      KeyEvent.KEYCODE_DPAD_DOWN,
      KeyEvent.KEYCODE_MOVE_HOME,
      KeyEvent.KEYCODE_MOVE_END,
      KeyEvent.KEYCODE_PAGE_UP,
      KeyEvent.KEYCODE_PAGE_DOWN,
      KeyEvent.KEYCODE_Z -> true
      else -> false
    }

  companion object {
    private const val MAX_HIT_TEST_NODES = 600
    private const val MAX_TRACKED_IC_KEYS = 32
  }
}
