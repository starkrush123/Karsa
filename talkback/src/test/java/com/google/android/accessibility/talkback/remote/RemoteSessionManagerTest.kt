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
import android.os.Looper
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FormFactorUtils
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteSessionManagerTest {

  private lateinit var context: Context
  private val spoken = mutableListOf<String>()
  private val keyboardModeEvents = mutableListOf<Boolean>()
  private var releasedKeyCount = 0
  private var receivedKeyCount = 0

  private val followerConfig =
    RemotePrefs.ConnectionConfig(
      role = RemotePrefs.Role.FOLLOWER,
      serverType = RemotePrefs.ServerType.EXTERNAL,
      host = "nvdaremote.com",
      port = 6837,
      channelKey = "room1234",
    )

  private val leaderConfig = followerConfig.copy(role = RemotePrefs.Role.LEADER)

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    FormFactorUtils.initialize(context)
    spoken.clear()
    keyboardModeEvents.clear()
    releasedKeyCount = 0
    receivedKeyCount = 0
    RemotePrefs.setEnabled(context, true)
    RemotePrefs.setKeyboardModeEnabled(context, true)
    RemoteSessionManager.start(testHost())
  }

  @After
  fun tearDown() {
    RemoteSessionManager.stop()
  }

  @Test
  fun followerAutoEntersKeyboardModeForNonKarsaPeerAndExitsOnPeerLeft() {
    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.ChannelJoined("room1234", origin = 1, peers = emptyList()),
    )
    spoken.clear()

    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.ClientJoined(RemoteProtocol.PeerInfo(id = 2, role = RemotePrefs.Role.LEADER)),
    )
    assertEquals(listOf(context.getString(R.string.remote_peer_connected_follower)), spoken)

    shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
    assertTrue(RemoteSessionManager.isRemoteKeyboardModeActive())
    assertEquals(listOf(true), keyboardModeEvents)
    assertEquals(context.getString(R.string.remote_keyboard_mode_enabled), spoken.last())

    spoken.clear()
    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.ClientLeft(RemoteProtocol.PeerInfo(id = 2, role = RemotePrefs.Role.LEADER)),
    )
    assertFalse(RemoteSessionManager.isRemoteKeyboardModeActive())
    assertEquals(1, releasedKeyCount)
    assertEquals(listOf(true, false), keyboardModeEvents)
    assertEquals(
      listOf(
        context.getString(R.string.remote_peer_disconnected_follower),
        context.getString(R.string.remote_keyboard_mode_disabled),
      ),
      spoken,
    )
  }

  @Test
  fun followerKeepsTouchModeForKarsaPeerUntilKeyArrives() {
    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.ChannelJoined(
        "room1234",
        origin = 1,
        peers = listOf(RemoteProtocol.PeerInfo(id = 2, role = RemotePrefs.Role.LEADER)),
      ),
    )
    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.KarsaHello("1.0", 35, true, true, origin = 2),
    )

    shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
    assertFalse(RemoteSessionManager.isRemoteKeyboardModeActive())
    assertTrue(keyboardModeEvents.isEmpty())

    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.Key(0x27, 0, true, true, null, null, null, origin = 2),
    )
    assertTrue(RemoteSessionManager.isRemoteKeyboardModeActive())
    assertEquals(1, receivedKeyCount)
    assertEquals(listOf(true), keyboardModeEvents)
  }

  @Test
  fun followerRespectsDisabledKeyboardModeSetting() {
    RemotePrefs.setKeyboardModeEnabled(context, false)
    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.ChannelJoined(
        "room1234",
        origin = 1,
        peers = listOf(RemoteProtocol.PeerInfo(id = 2, role = RemotePrefs.Role.LEADER)),
      ),
    )
    shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.Key(0x27, 0, true, true, null, null, null, origin = 2),
    )

    assertFalse(RemoteSessionManager.isRemoteKeyboardModeActive())
    assertTrue(keyboardModeEvents.isEmpty())
    assertEquals(1, receivedKeyCount)
  }

  @Test
  fun leaderOnlyAnnouncesReturnedToLocalWhenControllingRemote() {
    RemoteSessionManager.handleInboundMessage(
      leaderConfig,
      RemoteProtocol.Message.ChannelJoined(
        "room1234",
        origin = 1,
        peers = listOf(RemoteProtocol.PeerInfo(id = 2, role = RemotePrefs.Role.FOLLOWER)),
      ),
    )
    assertTrue(RemoteSessionManager.isControllingRemote())
    spoken.clear()

    // While controlling remote, losing the peer returns control to local.
    RemoteSessionManager.handleInboundMessage(
      leaderConfig,
      RemoteProtocol.Message.ClientLeft(RemoteProtocol.PeerInfo(id = 2, role = RemotePrefs.Role.FOLLOWER)),
    )
    assertEquals(
      listOf(context.getString(R.string.remote_peer_disconnected_returned_local)),
      spoken,
    )

    // Rejoin peer, switch control to local, then lose peer: do not announce returned to local.
    RemoteSessionManager.handleInboundMessage(
      leaderConfig,
      RemoteProtocol.Message.ClientJoined(RemoteProtocol.PeerInfo(id = 3, role = RemotePrefs.Role.FOLLOWER)),
    )
    assertTrue(RemoteSessionManager.isControllingRemote())
    RemoteSessionManager.toggleControlTarget(context)
    assertFalse(RemoteSessionManager.isControllingRemote())
    spoken.clear()

    RemoteSessionManager.handleInboundMessage(
      leaderConfig,
      RemoteProtocol.Message.ClientLeft(RemoteProtocol.PeerInfo(id = 3, role = RemotePrefs.Role.FOLLOWER)),
    )
    assertEquals(listOf(context.getString(R.string.remote_peer_disconnected)), spoken)

    // Unknown peer ID leaves silently without spurious speech.
    spoken.clear()
    RemoteSessionManager.handleInboundMessage(
      leaderConfig,
      RemoteProtocol.Message.ClientLeft(RemoteProtocol.PeerInfo(id = 999, role = RemotePrefs.Role.FOLLOWER)),
    )
    assertTrue(spoken.isEmpty())
  }

  private fun testHost(): RemoteSessionManager.Host =
    object : RemoteSessionManager.Host {
      override fun context(): Context = context

      override fun speakLocal(text: CharSequence, interrupt: Boolean) {
        spoken += text.toString()
      }

      override fun speakRemote(text: String, priority: Int, language: String?) {}

      override fun cancelRemoteSpeech() {}

      override fun playRemoteEarcon(soundName: String, rate: Float, volume: Float) {}

      override fun playRemoteTone(hz: Int, lengthMs: Int, leftVolume: Int, rightVolume: Int) {}

      override fun onRemoteGesture(gestureId: Int) {}

      override fun onRemoteTouch(mode: String, points: List<RemoteProtocol.TouchPoint>, durationMs: Long) {}

      override fun onRemoteText(text: String, replace: Boolean, submit: Boolean) {}

      override fun onRemoteKey(message: RemoteProtocol.Message.Key) {
        receivedKeyCount++
      }

      override fun onRemoteKeyboardModeChanged(active: Boolean) {
        keyboardModeEvents += active
      }

      override fun onReleaseRemoteKeys() {
        releasedKeyCount++
      }

      override fun openConnectDialog() {}

      override fun openSendTextDialog() {}

      override fun openTrustCertificateDialog(pending: RemoteSessionManager.PendingCertificate) {}

      override fun openConfirmDisconnectDialog() {}
    }
}
