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

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteKeyTranslatorTest {

  private fun nvdaKey(vk: Int, pressed: Boolean, extended: Boolean = false) =
    RemoteProtocol.Message.Key(
      vkCode = vk,
      scanCode = 0,
      extended = extended,
      pressed = pressed,
      androidKeyCode = null,
      unicodeChar = null,
      metaState = null,
      origin = 1,
    )

  @Test
  fun tracksModifiersAcrossStandardNvdaKeyFrames() {
    var now = 1_000L
    val translator = RemoteKeyTranslator { now }

    val altDown = translator.translate(nvdaKey(0xA4, pressed = true))!!
    assertEquals(KeyEvent.KEYCODE_ALT_LEFT, altDown.event.keyCode)
    assertEquals(KeyEvent.ACTION_DOWN, altDown.event.action)
    assertTrue(altDown.event.isAltPressed)
    assertNull(altDown.typedChar)

    now += 20L
    val rightDown = translator.translate(nvdaKey(0x27, pressed = true, extended = true))!!
    assertEquals(KeyEvent.KEYCODE_DPAD_RIGHT, rightDown.event.keyCode)
    assertTrue(rightDown.event.isAltPressed)
    assertNull(rightDown.typedChar)

    now += 20L
    val rightUp = translator.translate(nvdaKey(0x27, pressed = false, extended = true))!!
    assertEquals(KeyEvent.ACTION_UP, rightUp.event.action)
    assertEquals(1_020L, rightUp.event.downTime)

    now += 20L
    val altUp = translator.translate(nvdaKey(0xA4, pressed = false))!!
    assertEquals(KeyEvent.ACTION_UP, altUp.event.action)
    assertFalse(altUp.event.isAltPressed)
  }

  @Test
  fun distinguishesExtendedInsertFromNumpadInsertAndNumpadDigits() {
    val translator = RemoteKeyTranslator { 500L }

    val extInsert = translator.translate(nvdaKey(0x2D, pressed = true, extended = true))!!
    assertEquals(KeyEvent.KEYCODE_INSERT, extInsert.event.keyCode)

    val numpadInsert = translator.translate(nvdaKey(0x2D, pressed = true, extended = false))!!
    assertEquals(KeyEvent.KEYCODE_NUMPAD_0, numpadInsert.event.keyCode)
    assertFalse(numpadInsert.event.isNumLockOn)
    assertNull(numpadInsert.typedChar)

    val numpadZero = translator.translate(nvdaKey(0x60, pressed = true, extended = false))!!
    assertEquals(KeyEvent.KEYCODE_NUMPAD_0, numpadZero.event.keyCode)
    assertTrue(numpadZero.event.isNumLockOn)
    assertEquals('0', numpadZero.typedChar)
  }

  @Test
  fun resolvesTypedCharactersWithShiftCapsAndCtrl() {
    val translator = RemoteKeyTranslator { 100L }

    assertEquals('a', translator.translate(nvdaKey(0x41, pressed = true))!!.typedChar)
    translator.translate(nvdaKey(0x41, pressed = false))

    translator.translate(nvdaKey(0xA0, pressed = true))
    assertEquals('A', translator.translate(nvdaKey(0x41, pressed = true))!!.typedChar)
    assertEquals('!', translator.translate(nvdaKey(0x31, pressed = true))!!.typedChar)
    translator.translate(nvdaKey(0xA0, pressed = false))

    // Ctrl+C is a shortcut, not a printable character.
    translator.translate(nvdaKey(0xA2, pressed = true))
    val ctrlC = translator.translate(nvdaKey(0x43, pressed = true))!!
    assertTrue(ctrlC.event.isCtrlPressed)
    assertNull(ctrlC.typedChar)
    translator.translate(nvdaKey(0xA2, pressed = false))

    // Caps Lock uppercases letters but not digits.
    translator.translate(nvdaKey(0x14, pressed = true))
    translator.translate(nvdaKey(0x14, pressed = false))
    assertEquals('B', translator.translate(nvdaKey(0x42, pressed = true))!!.typedChar)
    assertEquals('1', translator.translate(nvdaKey(0x31, pressed = true))!!.typedChar)
  }

  @Test
  fun ignoresNvdaVkNoneAndReleasesAllHeldKeysSafely() {
    val translator = RemoteKeyTranslator { 200L }
    assertNull(translator.translate(nvdaKey(0xFF, pressed = true)))
    assertNull(translator.translate(nvdaKey(0xFF, pressed = false)))

    assertNotNull(translator.translate(nvdaKey(0x5B, pressed = true, extended = true)))
    assertNotNull(translator.translate(nvdaKey(0x48, pressed = true)))

    val releases = translator.releaseAll()
    assertEquals(2, releases.size)
    // Non-modifier H releases before Meta so combos never stay stuck.
    assertEquals(KeyEvent.KEYCODE_H, releases[0].keyCode)
    assertEquals(KeyEvent.ACTION_UP, releases[0].action)
    assertEquals(KeyEvent.KEYCODE_META_LEFT, releases[1].keyCode)
    assertEquals(KeyEvent.ACTION_UP, releases[1].action)
    assertFalse(releases[1].isMetaPressed)
    assertTrue(translator.releaseAll().isEmpty())
  }
}
