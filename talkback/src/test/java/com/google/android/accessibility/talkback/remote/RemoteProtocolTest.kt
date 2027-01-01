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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteProtocolTest {

  @Test
  fun brailleFramesPreserveDotsAndRejectMalformedCombinations() {
    val state = RemoteProtocol.Message.BrailleState(42, 8, null)
    assertEquals(state, RemoteProtocol.decode(RemoteProtocol.encodeBrailleState(42, 8)))
    assertNull(RemoteProtocol.decode(RemoteProtocol.encodeBrailleState(42, 7)))
    val cell = RemoteProtocol.Message.BrailleInput(42, 1, 255, "", 0, null)
    val swipe = cell.copy(mask = 0, direction = "LEFT", fingers = 2)
    for (input in listOf(cell, swipe, swipe.copy(mask = 3))) {
      assertEquals(input, RemoteProtocol.decode(RemoteProtocol.encodeBrailleInput(input)))
    }
    for (bad in listOf(cell.copy(mask = 256), cell.copy(mask = 0), cell.copy(sequence = 0),
        swipe.copy(direction = "BACK"), swipe.copy(fingers = 0), swipe.copy(mask = 255))) {
      assertNull(RemoteProtocol.decode(RemoteProtocol.encodeBrailleInput(bad)))
    }
  }

  @Test
  fun encodeAndDecodeSpeakWithLanguage() {
    val frame = RemoteProtocol.encodeSpeak("Hello world", priority = 2, language = "en-US")
    val decoded = RemoteProtocol.decode(frame) as? RemoteProtocol.Message.Speak
    assertNotNull(decoded)
    assertEquals("Hello world", decoded!!.text)
    assertEquals(2, decoded.priority)
    assertEquals("en-US", decoded.language)
  }

  @Test
  fun decodeChannelJoinedWithPeers() {
    val raw =
      """{"type":"channel_joined","channel":"secret12","origin":3,"clients":[{"id":1,"connection_type":"slave"}]}"""
    val msg = RemoteProtocol.decode(raw) as? RemoteProtocol.Message.ChannelJoined
    assertNotNull(msg)
    assertEquals("secret12", msg!!.channel)
    assertEquals(3, msg.origin)
    assertEquals(1, msg.peers.size)
    assertEquals(1, msg.peers[0].id)
    assertEquals(RemotePrefs.Role.FOLLOWER, msg.peers[0].role)
  }

  @Test
  fun encodeAndDecodeKarsaExtensions() {
    val gesture = RemoteProtocol.decode(RemoteProtocol.encodeKarsaGesture(17)) as? RemoteProtocol.Message.KarsaGesture
    assertNotNull(gesture)
    assertEquals(17, gesture!!.gestureId)

    val touch =
      RemoteProtocol.decode(
        RemoteProtocol.encodeKarsaTouch(
          mode = "drag",
          points = listOf(RemoteProtocol.TouchPoint(0.2f, 0.8f), RemoteProtocol.TouchPoint(0.2f, 0.2f)),
          durationMs = 240L,
        )
      ) as? RemoteProtocol.Message.KarsaTouch
    assertNotNull(touch)
    assertEquals("drag", touch!!.mode)
    assertEquals(2, touch.points.size)
    assertEquals(240L, touch.durationMs)

    val earcon = RemoteProtocol.decode(RemoteProtocol.encodeKarsaEarcon("focus", 1.1f, 0.8f)) as? RemoteProtocol.Message.KarsaEarcon
    assertNotNull(earcon)
    assertEquals("focus", earcon!!.soundName)

    val text = RemoteProtocol.decode(RemoteProtocol.encodeKarsaText("halo", replace = true, submit = true)) as? RemoteProtocol.Message.KarsaText
    assertNotNull(text)
    assertEquals("halo", text!!.text)
    assertTrue(text.replace)
    assertTrue(text.submit)
  }

  @Test
  fun rejectInvalidAndOversizeFrames() {
    assertNull(RemoteProtocol.decode(""))
    assertNull(RemoteProtocol.decode("{not-json"))
    assertNull(RemoteProtocol.decode("""{"no_type":1}"""))
    val huge = """{"type":"speak","sequence":["${"a".repeat(RemoteProtocol.MAX_FRAME_BYTES)}"]}"""
    assertNull(RemoteProtocol.decode(huge))
  }

  @Test
  fun decodeChannelJoinedWithUserIdsFallbackAndZeroOrigin() {
    val raw = """{"type":"channel_joined","channel":"room1","origin":0,"user_ids":[0,1]}"""
    val msg = RemoteProtocol.decode(raw) as? RemoteProtocol.Message.ChannelJoined
    assertNotNull(msg)
    assertEquals(0, msg!!.origin)
    assertEquals(1, msg.peers.size)
    assertEquals(1, msg.peers[0].id)
  }

  @Test
  fun encodeAndDecodeNegativeKarsaGestureId() {
    val frame = RemoteProtocol.encodeKarsaGesture(-196)
    val decoded = RemoteProtocol.decode(frame) as? RemoteProtocol.Message.KarsaGesture
    assertNotNull(decoded)
    assertEquals(-196, decoded!!.gestureId)
  }

  @Test
  fun encodeAndDecodeClipboardAndKey() {
    val clip = RemoteProtocol.decode(RemoteProtocol.encodeSetClipboardText("copied")) as? RemoteProtocol.Message.SetClipboardText
    assertNotNull(clip)
    assertEquals("copied", clip!!.text)

    val key =
      RemoteProtocol.decode(
        RemoteProtocol.encodeKey(
          vkCode = 0x0D,
          scanCode = 28,
          extended = false,
          pressed = true,
          androidKeyCode = 66,
          unicodeChar = 10,
          metaState = 0,
        )
      ) as? RemoteProtocol.Message.Key
    assertNotNull(key)
    assertEquals(0x0D, key!!.vkCode)
    assertEquals(66, key.androidKeyCode)
    assertTrue(key.pressed)
    assertFalse(key.extended)
  }
}
