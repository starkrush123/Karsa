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

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.touchlock.TouchLock
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.gestures.GestureManifold

/**
 * Intercepts global remote shortcuts, volume-key failsafe, external keyboard events, recognized
 * gestures, and normalized touch-exploration/drag streams on the controlling device.
 */
object RemoteInputInterceptor {

  private const val EXPLORE_THROTTLE_MS = 65L
  private const val VOLUME_CHORD_WINDOW_MS = 450L

  private var volumeUpDownAt = 0L
  private var volumeDownDownAt = 0L
  private val swallowedKeyUps = mutableSetOf<Int>()

  private var lastExploreSentAt = 0L
  private var dragActive = false
  @Volatile private var executingRemoteGesture = false
  @Volatile private var dispatchingRemoteKey = false
  private var dragStartX = 0f
  private var dragStartY = 0f
  private var dragLastX = 0f
  private var dragLastY = 0f
  private var dragStartTimeMs = 0L

  @JvmStatic
  fun reset() {
    volumeUpDownAt = 0L
    volumeDownDownAt = 0L
    swallowedKeyUps.clear()
    lastExploreSentAt = 0L
    dragActive = false
  }

  @JvmStatic
  fun setExecutingRemoteGesture(executing: Boolean) {
    executingRemoteGesture = executing
  }

  @JvmStatic
  fun isExecutingRemoteGesture(): Boolean = executingRemoteGesture

  @JvmStatic
  fun setDispatchingRemoteKey(dispatching: Boolean) {
    dispatchingRemoteKey = dispatching
  }

  @JvmStatic
  fun isDispatchingRemoteKey(): Boolean = dispatchingRemoteKey

  /**
   * Returns whether [gestureId] should be matched by TouchInteractionMonitor for Karsa Remote:
   * true for global remote switch/connect actions (even when a profile remaps or clears them),
   * and true for standard non-delayed gestures while actively controlling a remote device.
   */
  @JvmStatic
  fun shouldMatchGesture(context: Context, gestureId: Int, baseAction: String?): Boolean {
    if (FormFactorUtils.isAndroidWear()) return false
    if (baseAction != null && isGlobalRemoteAction(context, baseAction)) {
      return true
    }
    if (RemoteSessionManager.isControllingRemote()) {
      // Avoid adding double-tap delay for unassigned 1-finger triple/quadruple taps.
      return gestureId != GestureManifold.GESTURE_TRIPLE_TAP &&
        gestureId != GestureManifold.GESTURE_QUADRUPLE_TAP
    }
    return false
  }

  private fun isGlobalRemoteAction(context: Context, action: String?): Boolean {
    if (action.isNullOrEmpty()) return false
    return action == context.getString(R.string.shortcut_value_remote_toggle_control) ||
      action == context.getString(R.string.shortcut_value_remote_toggle_connection)
  }

  /**
   * Intercepts gestures mapped to global remote actions above all Gesture Layouts, Gesture
   * Profiles, App Gestures, and Scripts, and forwards all other gestures while controlling remote.
   */
  @JvmStatic
  fun onGesture(
    context: Context,
    gestureId: Int,
    activeAction: String?,
    baseAction: String?,
  ): Boolean {
    if (executingRemoteGesture) return false
    if (FormFactorUtils.isAndroidWear()) return false

    val toggleConnection = context.getString(R.string.shortcut_value_remote_toggle_connection)
    val toggleControl = context.getString(R.string.shortcut_value_remote_toggle_control)

    // Global Connect/Disconnect stays local across all profiles and announces when Remote is off.
    if (activeAction == toggleConnection || baseAction == toggleConnection) {
      return RemoteSessionManager.toggleQuickConnection(context)
    }

    // Global Switch Remote/Local stays local across all profiles and announces when Remote is off.
    if (activeAction == toggleControl || baseAction == toggleControl) {
      RemoteSessionManager.toggleControlTarget(context)
      return true
    }

    if (RemoteSessionManager.isControllingRemote()) {
      RemoteSessionManager.sendGesture(gestureId)
      return true
    }
    return false
  }

  /**
   * Handles hardware keys: simultaneous Volume Up+Down failsafe, F11 local/remote toggle,
   * NVDA-style Alt+Meta+R/M/C shortcuts, and key forwarding while controlling the remote device.
   */
  @JvmStatic
  fun onKeyEvent(context: Context, event: KeyEvent): Boolean {
    if (dispatchingRemoteKey) return false
    if (FormFactorUtils.isAndroidWear()) return false

    val keyCode = event.keyCode
    val action = event.action

    if (action == KeyEvent.ACTION_UP && swallowedKeyUps.remove(keyCode)) {
      if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) volumeUpDownAt = 0L
      if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) volumeDownDownAt = 0L
      return true
    }

    // Alt+Meta/Ctrl+R announces when Karsa Remote is disabled, matching NVDA Remote behavior.
    if (action == KeyEvent.ACTION_DOWN &&
      event.repeatCount == 0 &&
      event.isAltPressed &&
      (event.isMetaPressed || event.isCtrlPressed) &&
      keyCode == KeyEvent.KEYCODE_R
    ) {
      swallowedKeyUps.add(keyCode)
      RemoteSessionManager.toggleQuickConnection(context)
      return true
    }

    if (!RemotePrefs.isEnabled(context)) return false

    // Volume Up + Volume Down short simultaneous press acts as a universal local/remote failsafe.
    if (!TouchLock.isLocked() &&
      RemoteSessionManager.isSessionActive() &&
      RemoteSessionManager.getSnapshot().isLeader &&
      (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
    ) {
      val now = SystemClock.uptimeMillis()
      if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) volumeUpDownAt = now else volumeDownDownAt = now
        val other = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) volumeDownDownAt else volumeUpDownAt
        if (other > 0L && now - other <= VOLUME_CHORD_WINDOW_MS) {
          swallowedKeyUps.add(KeyEvent.KEYCODE_VOLUME_UP)
          swallowedKeyUps.add(KeyEvent.KEYCODE_VOLUME_DOWN)
          volumeUpDownAt = 0L
          volumeDownDownAt = 0L
          RemoteSessionManager.toggleControlTarget(context)
          return true
        }
      } else if (action == KeyEvent.ACTION_UP) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) volumeUpDownAt = 0L
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) volumeDownDownAt = 0L
      }
      return false
    }

    // External keyboard shortcuts matching NVDA Remote defaults.
    if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
      if (keyCode == KeyEvent.KEYCODE_F11 &&
        RemoteSessionManager.isSessionActive() &&
        RemoteSessionManager.getSnapshot().isLeader
      ) {
        swallowedKeyUps.add(keyCode)
        RemoteSessionManager.toggleControlTarget(context)
        return true
      }
      val hasNvdaAltMod = event.isAltPressed && (event.isMetaPressed || event.isCtrlPressed)
      if (hasNvdaAltMod) {
        when (keyCode) {
          KeyEvent.KEYCODE_R -> {
            swallowedKeyUps.add(keyCode)
            RemoteSessionManager.toggleQuickConnection(context)
            return true
          }
          KeyEvent.KEYCODE_M -> {
            if (RemoteSessionManager.isSessionActive() && RemoteSessionManager.getSnapshot().isLeader) {
              swallowedKeyUps.add(keyCode)
              RemoteSessionManager.toggleMuteRemote(context)
              return true
            }
          }
          KeyEvent.KEYCODE_C -> {
            if (RemoteSessionManager.getSnapshot().state == RemoteSessionManager.ConnectionState.CONNECTED) {
              swallowedKeyUps.add(keyCode)
              RemoteSessionManager.pushClipboard(context)
              return true
            }
          }
        }
      }
    }

    // Forward remaining external keyboard keys when actively controlling the remote device.
    if (RemoteSessionManager.isControllingRemote() && !isSystemReservedKey(keyCode)) {
      if (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP) {
        val vk = androidKeyCodeToVk(keyCode)
        RemoteSessionManager.sendKey(
          vkCode = vk,
          scanCode = event.scanCode,
          extended = isExtendedKey(keyCode),
          pressed = action == KeyEvent.ACTION_DOWN,
          androidKeyCode = keyCode,
          unicodeChar = event.unicodeChar,
          metaState = event.metaState,
        )
        return true
      }
    }

    return false
  }

  /** Whether local explore-by-touch and 2-finger dragging should be redirected to the remote peer. */
  @JvmStatic
  fun shouldInterceptLocalTouch(context: Context): Boolean =
    !FormFactorUtils.isAndroidWear() &&
      RemoteSessionManager.isControllingRemote() &&
      RemotePrefs.isForwardExploreEnabled(context)

  /** Forwards a throttled normalized explore-by-touch point (0.0..1.0) to the remote device. */
  @JvmStatic
  fun onExplorePoint(x: Float, y: Float, screenWidth: Int, screenHeight: Int, force: Boolean = false) {
    if (screenWidth <= 0 || screenHeight <= 0) return
    val now = SystemClock.uptimeMillis()
    if (!force && now - lastExploreSentAt < EXPLORE_THROTTLE_MS) return
    lastExploreSentAt = now
    val nx = (x / screenWidth).coerceIn(0f, 1f)
    val ny = (y / screenHeight).coerceIn(0f, 1f)
    RemoteSessionManager.sendTouch("explore", listOf(RemoteProtocol.TouchPoint(nx, ny)), 0L)
  }

  @JvmStatic
  fun beginRemoteDrag(x: Float, y: Float, screenWidth: Int, screenHeight: Int) {
    if (screenWidth <= 0 || screenHeight <= 0) return
    dragActive = true
    dragStartX = (x / screenWidth).coerceIn(0f, 1f)
    dragStartY = (y / screenHeight).coerceIn(0f, 1f)
    dragLastX = dragStartX
    dragLastY = dragStartY
    dragStartTimeMs = SystemClock.uptimeMillis()
  }

  @JvmStatic
  fun updateRemoteDrag(event: MotionEvent, screenWidth: Int, screenHeight: Int): Boolean {
    if (!dragActive || screenWidth <= 0 || screenHeight <= 0) return false
    val action = event.actionMasked
    if (event.pointerCount > 0) {
      dragLastX = (event.getX(0) / screenWidth).coerceIn(0f, 1f)
      dragLastY = (event.getY(0) / screenHeight).coerceIn(0f, 1f)
    }
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      dragActive = false
      if (action == MotionEvent.ACTION_UP) {
        val duration = (SystemClock.uptimeMillis() - dragStartTimeMs).coerceIn(80L, 1_500L)
        RemoteSessionManager.sendTouch(
          mode = "drag",
          points =
            listOf(
              RemoteProtocol.TouchPoint(dragStartX, dragStartY),
              RemoteProtocol.TouchPoint(dragLastX, dragLastY),
            ),
          durationMs = duration,
        )
      }
      return true
    }
    return true
  }

  private fun isSystemReservedKey(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
      keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
      keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
      keyCode == KeyEvent.KEYCODE_POWER

  private fun isExtendedKey(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_DPAD_UP ||
      keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
      keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
      keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
      keyCode == KeyEvent.KEYCODE_MOVE_HOME ||
      keyCode == KeyEvent.KEYCODE_MOVE_END ||
      keyCode == KeyEvent.KEYCODE_PAGE_UP ||
      keyCode == KeyEvent.KEYCODE_PAGE_DOWN ||
      keyCode == KeyEvent.KEYCODE_INSERT ||
      keyCode == KeyEvent.KEYCODE_FORWARD_DEL

  /** Maps common Android keycodes to Windows VK codes for basic NVDA PC interoperability. */
  @JvmStatic
  fun androidKeyCodeToVk(keyCode: Int): Int =
    when (keyCode) {
      KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 0x0D
      KeyEvent.KEYCODE_DEL -> 0x08
      KeyEvent.KEYCODE_TAB -> 0x09
      KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK -> 0x1B
      KeyEvent.KEYCODE_SPACE -> 0x20
      KeyEvent.KEYCODE_PAGE_UP -> 0x21
      KeyEvent.KEYCODE_PAGE_DOWN -> 0x22
      KeyEvent.KEYCODE_MOVE_END -> 0x23
      KeyEvent.KEYCODE_MOVE_HOME -> 0x24
      KeyEvent.KEYCODE_DPAD_LEFT -> 0x25
      KeyEvent.KEYCODE_DPAD_UP -> 0x26
      KeyEvent.KEYCODE_DPAD_RIGHT -> 0x27
      KeyEvent.KEYCODE_DPAD_DOWN -> 0x28
      KeyEvent.KEYCODE_INSERT -> 0x2D
      KeyEvent.KEYCODE_FORWARD_DEL -> 0x2E
      KeyEvent.KEYCODE_SHIFT_LEFT -> 0xA0
      KeyEvent.KEYCODE_SHIFT_RIGHT -> 0xA1
      KeyEvent.KEYCODE_CTRL_LEFT -> 0xA2
      KeyEvent.KEYCODE_CTRL_RIGHT -> 0xA3
      KeyEvent.KEYCODE_ALT_LEFT -> 0xA4
      KeyEvent.KEYCODE_ALT_RIGHT -> 0xA5
      KeyEvent.KEYCODE_META_LEFT -> 0x5B
      KeyEvent.KEYCODE_META_RIGHT -> 0x5C
      KeyEvent.KEYCODE_CAPS_LOCK -> 0x14
      KeyEvent.KEYCODE_NUM_LOCK -> 0x90
      KeyEvent.KEYCODE_SEMICOLON -> 0xBA
      KeyEvent.KEYCODE_EQUALS -> 0xBB
      KeyEvent.KEYCODE_COMMA -> 0xBC
      KeyEvent.KEYCODE_MINUS -> 0xBD
      KeyEvent.KEYCODE_PERIOD -> 0xBE
      KeyEvent.KEYCODE_SLASH -> 0xBF
      KeyEvent.KEYCODE_GRAVE -> 0xC0
      KeyEvent.KEYCODE_LEFT_BRACKET -> 0xDB
      KeyEvent.KEYCODE_BACKSLASH -> 0xDC
      KeyEvent.KEYCODE_RIGHT_BRACKET -> 0xDD
      KeyEvent.KEYCODE_APOSTROPHE -> 0xDE
      in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> 0x30 + (keyCode - KeyEvent.KEYCODE_0)
      in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> 0x41 + (keyCode - KeyEvent.KEYCODE_A)
      in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> 0x70 + (keyCode - KeyEvent.KEYCODE_F1)
      else -> 0
    }
}
