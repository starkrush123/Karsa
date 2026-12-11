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

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent

/**
 * Translates incoming NVDA Remote key frames (Windows VK codes or Karsa Android keycodes) into
 * Android [KeyEvent]s while tracking pressed modifier and lock states across frames.
 */
class RemoteKeyTranslator(
  private val clock: () -> Long = SystemClock::uptimeMillis,
) {

  data class TranslatedKey(
    val event: KeyEvent,
    val typedChar: Char?,
  )

  private data class HeldKey(
    val downTime: Long,
    var repeatCount: Int,
  )

  private val heldKeys = LinkedHashMap<Int, HeldKey>()
  private var shiftLeft = false
  private var shiftRight = false
  private var ctrlLeft = false
  private var ctrlRight = false
  private var altLeft = false
  private var altRight = false
  private var metaLeft = false
  private var metaRight = false
  private var capsLockOn = false
  private var numLockOn = false

  fun translate(message: RemoteProtocol.Message.Key): TranslatedKey? {
    // NVDA 2025+ sends VK_NONE (0xFF) before releasing modifiers when returning to local control.
    if (message.androidKeyCode == null && (message.vkCode == 0 || message.vkCode == VK_NONE)) {
      return null
    }

    val keyCode =
      message.androidKeyCode ?: vkToAndroidKeyCode(message.vkCode, message.extended)
    if (keyCode == KeyEvent.KEYCODE_UNKNOWN) return null

    val now = clock()
    val action = if (message.pressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
    val existing = heldKeys[keyCode]
    val repeatCount: Int
    val downTime: Long

    if (message.pressed) {
      if (existing != null) {
        existing.repeatCount++
        repeatCount = existing.repeatCount
        downTime = existing.downTime
      } else {
        if (heldKeys.size >= MAX_HELD_KEYS) {
          val oldest = heldKeys.keys.firstOrNull()
          if (oldest != null) heldKeys.remove(oldest)
        }
        heldKeys[keyCode] = HeldKey(downTime = now, repeatCount = 0)
        repeatCount = 0
        downTime = now
      }
    } else {
      heldKeys.remove(keyCode)
      repeatCount = 0
      downTime = existing?.downTime ?: now
    }

    updateModifierAndLockState(keyCode, message.pressed, repeatCount)

    // Standard NVDA PC frames omit metaState; Karsa peers include it.
    var metaState = currentMetaState()
    if (message.metaState != null) {
      metaState = metaState or message.metaState
    }
    // Windows distinguishes Numpad 0 (VK_NUMPAD0) from Numpad Insert (VK_INSERT, !extended).
    if (message.androidKeyCode == null && message.vkCode in VK_NUMPAD0..VK_NUMPAD9) {
      metaState = metaState or KeyEvent.META_NUM_LOCK_ON
    } else if (message.androidKeyCode == null && message.vkCode == VK_INSERT && !message.extended) {
      metaState = metaState and KeyEvent.META_NUM_LOCK_ON.inv()
    }

    val event =
      KeyEvent(
        downTime,
        now,
        action,
        keyCode,
        repeatCount,
        metaState,
        KeyCharacterMap.VIRTUAL_KEYBOARD,
        message.scanCode,
        0,
        InputDevice.SOURCE_KEYBOARD,
      )

    val typedChar =
      if (message.pressed) {
        resolveTypedChar(keyCode, metaState, message.unicodeChar)
      } else {
        null
      }

    return TranslatedKey(event = event, typedChar = typedChar)
  }

  /** Builds synthetic key-up events for all held keys and resets modifier state on disconnect. */
  fun releaseAll(): List<KeyEvent> {
    if (heldKeys.isEmpty()) {
      resetModifiers()
      return emptyList()
    }
    val now = clock()
    val keysToRelease = heldKeys.entries.toList().asReversed()
    val events = ArrayList<KeyEvent>(keysToRelease.size)
    // Release non-modifier keys first so modifiers do not leave combos stuck open.
    val ordered =
      keysToRelease.sortedBy { if (KeyEvent.isModifierKey(it.key)) 1 else 0 }
    for ((keyCode, held) in ordered) {
      heldKeys.remove(keyCode)
      updateModifierAndLockState(keyCode, pressed = false, repeatCount = 0)
      events +=
        KeyEvent(
          held.downTime,
          now,
          KeyEvent.ACTION_UP,
          keyCode,
          0,
          currentMetaState(),
          KeyCharacterMap.VIRTUAL_KEYBOARD,
          0,
          0,
          InputDevice.SOURCE_KEYBOARD,
        )
    }
    resetModifiers()
    return events
  }

  fun reset() {
    heldKeys.clear()
    resetModifiers()
    capsLockOn = false
    numLockOn = false
  }

  private fun resetModifiers() {
    shiftLeft = false
    shiftRight = false
    ctrlLeft = false
    ctrlRight = false
    altLeft = false
    altRight = false
    metaLeft = false
    metaRight = false
  }

  private fun updateModifierAndLockState(keyCode: Int, pressed: Boolean, repeatCount: Int) {
    when (keyCode) {
      KeyEvent.KEYCODE_SHIFT_LEFT -> shiftLeft = pressed
      KeyEvent.KEYCODE_SHIFT_RIGHT -> shiftRight = pressed
      KeyEvent.KEYCODE_CTRL_LEFT -> ctrlLeft = pressed
      KeyEvent.KEYCODE_CTRL_RIGHT -> ctrlRight = pressed
      KeyEvent.KEYCODE_ALT_LEFT -> altLeft = pressed
      KeyEvent.KEYCODE_ALT_RIGHT -> altRight = pressed
      KeyEvent.KEYCODE_META_LEFT -> metaLeft = pressed
      KeyEvent.KEYCODE_META_RIGHT -> metaRight = pressed
      KeyEvent.KEYCODE_CAPS_LOCK -> if (pressed && repeatCount == 0) capsLockOn = !capsLockOn
      KeyEvent.KEYCODE_NUM_LOCK -> if (pressed && repeatCount == 0) numLockOn = !numLockOn
    }
  }

  private fun currentMetaState(): Int {
    var meta = 0
    if (shiftLeft) meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    if (shiftRight) meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_RIGHT_ON
    if (ctrlLeft) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    if (ctrlRight) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_RIGHT_ON
    if (altLeft) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
    if (altRight) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
    if (metaLeft) meta = meta or KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
    if (metaRight) meta = meta or KeyEvent.META_META_ON or KeyEvent.META_META_RIGHT_ON
    if (capsLockOn) meta = meta or KeyEvent.META_CAPS_LOCK_ON
    if (numLockOn) meta = meta or KeyEvent.META_NUM_LOCK_ON
    return meta
  }

  companion object {
    private const val MAX_HELD_KEYS = 32
    private const val VK_INSERT = 0x2D
    private const val VK_NUMPAD0 = 0x60
    private const val VK_NUMPAD9 = 0x69
    private const val VK_NONE = 0xFF

    /** Maps a Windows virtual key code and extended flag to an Android [KeyEvent] keycode. */
    fun vkToAndroidKeyCode(vkCode: Int, extended: Boolean = false): Int =
      when (vkCode) {
        0x08 -> KeyEvent.KEYCODE_DEL
        0x09 -> KeyEvent.KEYCODE_TAB
        0x0D -> if (extended) KeyEvent.KEYCODE_NUMPAD_ENTER else KeyEvent.KEYCODE_ENTER
        0x10, 0xA0 -> KeyEvent.KEYCODE_SHIFT_LEFT
        0xA1 -> KeyEvent.KEYCODE_SHIFT_RIGHT
        0x11, 0xA2 -> KeyEvent.KEYCODE_CTRL_LEFT
        0xA3 -> KeyEvent.KEYCODE_CTRL_RIGHT
        0x12, 0xA4 -> KeyEvent.KEYCODE_ALT_LEFT
        0xA5 -> KeyEvent.KEYCODE_ALT_RIGHT
        0x13 -> KeyEvent.KEYCODE_BREAK
        0x14 -> KeyEvent.KEYCODE_CAPS_LOCK
        0x1B -> KeyEvent.KEYCODE_ESCAPE
        0x20 -> KeyEvent.KEYCODE_SPACE
        0x21 -> KeyEvent.KEYCODE_PAGE_UP
        0x22 -> KeyEvent.KEYCODE_PAGE_DOWN
        0x23 -> KeyEvent.KEYCODE_MOVE_END
        0x24 -> KeyEvent.KEYCODE_MOVE_HOME
        0x25 -> KeyEvent.KEYCODE_DPAD_LEFT
        0x26 -> KeyEvent.KEYCODE_DPAD_UP
        0x27 -> KeyEvent.KEYCODE_DPAD_RIGHT
        0x28 -> KeyEvent.KEYCODE_DPAD_DOWN
        0x2C -> KeyEvent.KEYCODE_SYSRQ
        // Extended Insert is standard Insert; non-extended is Numpad 0 with Num Lock off.
        VK_INSERT -> if (extended) KeyEvent.KEYCODE_INSERT else KeyEvent.KEYCODE_NUMPAD_0
        0x2E -> KeyEvent.KEYCODE_FORWARD_DEL
        in 0x30..0x39 -> KeyEvent.KEYCODE_0 + (vkCode - 0x30)
        in 0x41..0x5A -> KeyEvent.KEYCODE_A + (vkCode - 0x41)
        0x5B -> KeyEvent.KEYCODE_META_LEFT
        0x5C -> KeyEvent.KEYCODE_META_RIGHT
        0x5D -> KeyEvent.KEYCODE_MENU
        in VK_NUMPAD0..VK_NUMPAD9 -> KeyEvent.KEYCODE_NUMPAD_0 + (vkCode - VK_NUMPAD0)
        0x6A -> KeyEvent.KEYCODE_NUMPAD_MULTIPLY
        0x6B -> KeyEvent.KEYCODE_NUMPAD_ADD
        0x6D -> KeyEvent.KEYCODE_NUMPAD_SUBTRACT
        0x6E -> KeyEvent.KEYCODE_NUMPAD_DOT
        0x6F -> KeyEvent.KEYCODE_NUMPAD_DIVIDE
        in 0x70..0x7B -> KeyEvent.KEYCODE_F1 + (vkCode - 0x70)
        0x90 -> KeyEvent.KEYCODE_NUM_LOCK
        0x91 -> KeyEvent.KEYCODE_SCROLL_LOCK
        0xA6 -> KeyEvent.KEYCODE_BACK
        0xA7 -> KeyEvent.KEYCODE_FORWARD
        0xAD -> KeyEvent.KEYCODE_VOLUME_MUTE
        0xAE -> KeyEvent.KEYCODE_VOLUME_DOWN
        0xAF -> KeyEvent.KEYCODE_VOLUME_UP
        0xB0 -> KeyEvent.KEYCODE_MEDIA_NEXT
        0xB1 -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        0xB2 -> KeyEvent.KEYCODE_MEDIA_STOP
        0xB3 -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        0xBA -> KeyEvent.KEYCODE_SEMICOLON
        0xBB -> KeyEvent.KEYCODE_EQUALS
        0xBC -> KeyEvent.KEYCODE_COMMA
        0xBD -> KeyEvent.KEYCODE_MINUS
        0xBE -> KeyEvent.KEYCODE_PERIOD
        0xBF -> KeyEvent.KEYCODE_SLASH
        0xC0 -> KeyEvent.KEYCODE_GRAVE
        0xDB -> KeyEvent.KEYCODE_LEFT_BRACKET
        0xDC, 0xE2 -> KeyEvent.KEYCODE_BACKSLASH
        0xDD -> KeyEvent.KEYCODE_RIGHT_BRACKET
        0xDE -> KeyEvent.KEYCODE_APOSTROPHE
        else -> KeyEvent.KEYCODE_UNKNOWN
      }

    /** Resolves a printable character from an explicit Unicode value or a US QWERTY keycode. */
    fun resolveTypedChar(keyCode: Int, metaState: Int, explicitUnicode: Int?): Char? {
      if (
        (metaState and (KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON or KeyEvent.META_META_ON)) != 0
      ) {
        return null
      }
      if (explicitUnicode != null && explicitUnicode >= 0x20) {
        return explicitUnicode.toChar()
      }
      val shift = (metaState and KeyEvent.META_SHIFT_ON) != 0
      val caps = (metaState and KeyEvent.META_CAPS_LOCK_ON) != 0
      val upper = shift xor caps
      return when (keyCode) {
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> {
          val base = if (upper) 'A' else 'a'
          (base.code + (keyCode - KeyEvent.KEYCODE_A)).toChar()
        }
        KeyEvent.KEYCODE_0 -> if (shift) ')' else '0'
        KeyEvent.KEYCODE_1 -> if (shift) '!' else '1'
        KeyEvent.KEYCODE_2 -> if (shift) '@' else '2'
        KeyEvent.KEYCODE_3 -> if (shift) '#' else '3'
        KeyEvent.KEYCODE_4 -> if (shift) '$' else '4'
        KeyEvent.KEYCODE_5 -> if (shift) '%' else '5'
        KeyEvent.KEYCODE_6 -> if (shift) '^' else '6'
        KeyEvent.KEYCODE_7 -> if (shift) '&' else '7'
        KeyEvent.KEYCODE_8 -> if (shift) '*' else '8'
        KeyEvent.KEYCODE_9 -> if (shift) '(' else '9'
        KeyEvent.KEYCODE_SPACE -> ' '
        KeyEvent.KEYCODE_MINUS -> if (shift) '_' else '-'
        KeyEvent.KEYCODE_EQUALS -> if (shift) '+' else '='
        KeyEvent.KEYCODE_LEFT_BRACKET -> if (shift) '{' else '['
        KeyEvent.KEYCODE_RIGHT_BRACKET -> if (shift) '}' else ']'
        KeyEvent.KEYCODE_BACKSLASH -> if (shift) '|' else '\\'
        KeyEvent.KEYCODE_SEMICOLON -> if (shift) ':' else ';'
        KeyEvent.KEYCODE_APOSTROPHE -> if (shift) '"' else '\''
        KeyEvent.KEYCODE_GRAVE -> if (shift) '~' else '`'
        KeyEvent.KEYCODE_COMMA -> if (shift) '<' else ','
        KeyEvent.KEYCODE_PERIOD -> if (shift) '>' else '.'
        KeyEvent.KEYCODE_SLASH -> if (shift) '?' else '/'
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> {
          if ((metaState and KeyEvent.META_NUM_LOCK_ON) != 0) {
            ('0'.code + (keyCode - KeyEvent.KEYCODE_NUMPAD_0)).toChar()
          } else {
            null
          }
        }
        KeyEvent.KEYCODE_NUMPAD_DIVIDE -> '/'
        KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> '*'
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> '-'
        KeyEvent.KEYCODE_NUMPAD_ADD -> '+'
        KeyEvent.KEYCODE_NUMPAD_DOT -> '.'
        else -> null
      }
    }
  }
}
