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
import android.view.Display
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
import org.robolectric.shadows.ShadowDisplay

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteSessionManagerTest {

  private lateinit var context: Context
  private val spoken = mutableListOf<String>()
  private val playedSounds = mutableListOf<Int>()
  private val keyboardModeEvents = mutableListOf<Boolean>()
  private var releasedKeyCount = 0
  private var receivedKeyCount = 0
  private val brailleStates = mutableListOf<Int>()
  private val cells = mutableListOf<Int>()
  private var dots = 6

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
    playedSounds.clear()
    keyboardModeEvents.clear()
    releasedKeyCount = 0
    receivedKeyCount = 0
    RemotePrefs.setEnabled(context, true)
    RemotePrefs.setKeyboardModeEnabled(context, true)
    RemoteSessionManager.start(testHost())
  }

  @After
  fun tearDown() {
    RemoteSessionManager.connectHook = null
    RemoteSessionManager.networkCheckOverride = null
    RemoteSessionManager.stop()
  }

  @Test
  fun brailleKeyboardFollowsControlAndClosesWhenAnotherPeerJoins() {
    fun receive(message: RemoteProtocol.Message) =
      RemoteSessionManager.handleInboundMessage(leaderConfig, message)
    val other = RemoteProtocol.PeerInfo(2, RemotePrefs.Role.FOLLOWER)
    receive(RemoteProtocol.Message.ChannelJoined("room1234", 1, listOf(other)))
    val state = RemoteProtocol.Message.BrailleState(1, 8, 2)
    receive(state)
    assertTrue(brailleStates.isEmpty())
    receive(RemoteProtocol.Message.KarsaHello("1", 35, true, true, 2, true))
    receive(state.copy(origin = 3))
    receive(state)
    RemoteSessionManager.toggleControlTarget(context)
    RemoteSessionManager.toggleControlTarget(context)
    receive(RemoteProtocol.Message.ClientJoined(other.copy(id = 3)))
    receive(state)
    assertEquals(listOf(8, 0, 8, 0), brailleStates)
  }

  @Test
  fun brailleInputIsBoundToPeerFieldAndDotCount() {
    fun receive(message: RemoteProtocol.Message) =
      RemoteSessionManager.handleInboundMessage(followerConfig, message)
    val other = RemoteProtocol.PeerInfo(2, RemotePrefs.Role.LEADER)
    receive(RemoteProtocol.Message.ChannelJoined("room1234", 1, listOf(other)))
    receive(RemoteProtocol.Message.KarsaHello("1", 35, true, true, 2, true))
    val cell = RemoteProtocol.Message.BrailleInput(RemoteSessionManager.brailleSession, 1, 5, "", 0, 2)
    receive(cell.copy(origin = 3))
    receive(cell)
    receive(cell)
    RemoteSessionManager.refreshBrailleState()
    receive(cell.copy(sequence = 2))
    receive(cell.copy(session = RemoteSessionManager.brailleSession, mask = 64))
    dots = 8
    RemoteSessionManager.refreshBrailleState()
    receive(cell.copy(session = RemoteSessionManager.brailleSession, mask = 128))
    dots = 0
    receive(cell.copy(session = RemoteSessionManager.brailleSession, sequence = 2))
    assertEquals(listOf(5, 128), cells)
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

  @Test
  fun autoConnectKeepsRetryingPastSixFailuresPausesOfflineAndResumesOnNetworkOrWake() {
    RemoteSessionManager.stop()
    var online = true
    var connectAttempts = 0
    RemoteSessionManager.networkCheckOverride = { online }
    RemoteSessionManager.connectHook = { _, _ -> connectAttempts++ }

    RemotePrefs.setAutoConnectEnabled(context, true)
    RemotePrefs.setAutoConnectRole(context, RemotePrefs.Role.FOLLOWER)
    RemotePrefs.setAutoConnectServerType(context, RemotePrefs.ServerType.EXTERNAL)
    RemotePrefs.setAutoConnectHostRaw(context, "nvdaremote.com")
    RemotePrefs.setAutoConnectKey(context, "room1234")
    RemoteSessionManager.start(testHost())
    assertEquals(1, connectAttempts)

    // Keep retrying past the manual 6-attempt cap without entering ERROR or spamming speech.
    spoken.clear()
    repeat(10) {
      RemoteSessionManager.handleTransportDisconnected(followerConfig, "relay restart", unexpected = true)
      val snap = RemoteSessionManager.getSnapshot()
      assertEquals(RemoteSessionManager.ConnectionState.CONNECTING, snap.state)
      assertTrue(snap.reconnecting)
      assertFalse(snap.waitingForNetwork)
      shadowOf(Looper.getMainLooper()).idleFor(310, TimeUnit.SECONDS)
    }
    assertEquals(11, connectAttempts)
    assertTrue(spoken.isEmpty())

    // Losing connectivity pauses all timers with zero further attempts until network returns.
    online = false
    RemoteSessionManager.handleTransportDisconnected(followerConfig, "network lost", unexpected = true)
    assertTrue(RemoteSessionManager.getSnapshot().waitingForNetwork)
    shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MINUTES)
    assertEquals(11, connectAttempts)

    // Network returning reconnects immediately without waiting for backoff.
    online = true
    RemoteSessionManager.handleNetworkAvailable(null)
    assertEquals(12, connectAttempts)
    assertFalse(RemoteSessionManager.getSnapshot().waitingForNetwork)

    // Screen-on / Doze-exit wake triggers immediate reconnect while waiting in backoff.
    RemoteSessionManager.handleTransportDisconnected(followerConfig, "doze socket drop", unexpected = true)
    assertTrue(RemoteSessionManager.getSnapshot().reconnecting)
    RemoteSessionManager.handleWakeOpportunity()
    assertEquals(13, connectAttempts)

    // Disabling Auto-Connect stops background retries cleanly.
    RemoteSessionManager.handleTransportDisconnected(followerConfig, "retry pending", unexpected = true)
    RemotePrefs.setAutoConnectEnabled(context, false)
    RemoteSessionManager.onAutoConnectSettingChanged(context, false)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(RemoteSessionManager.ConnectionState.DISCONNECTED, RemoteSessionManager.getSnapshot().state)
    shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MINUTES)
    assertEquals(13, connectAttempts)
  }

  @Test
  fun playsConnectedSoundOnRelayJoinAndDisconnectedSoundOnSessionExit() {
    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.ChannelJoined("room1234", origin = 1, peers = emptyList()),
    )
    assertEquals(listOf(R.raw.remote_connected), playedSounds)

    // Peer join/leave does not replay relay session sounds.
    val peer = RemoteProtocol.PeerInfo(id = 2, role = RemotePrefs.Role.LEADER)
    RemoteSessionManager.handleInboundMessage(followerConfig, RemoteProtocol.Message.ClientJoined(peer))
    RemoteSessionManager.handleInboundMessage(followerConfig, RemoteProtocol.Message.ClientLeft(peer))
    assertEquals(listOf(R.raw.remote_connected), playedSounds)

    RemoteSessionManager.disconnect(context, announce = true)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(R.raw.remote_connected, R.raw.remote_disconnected), playedSounds)

    // Calling disconnect again when already disconnected does not replay the sound.
    RemoteSessionManager.disconnect(context, announce = true)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(R.raw.remote_connected, R.raw.remote_disconnected), playedSounds)
  }

  @Test
  fun screenOffKeepsConnectionSoundsAndKeyboardChangesWithoutSpeech() {
    val display = shadowOf(ShadowDisplay.getDefaultDisplay())
    display.setState(Display.STATE_OFF)
    val peer = RemoteProtocol.PeerInfo(id = 2, role = RemotePrefs.Role.LEADER)
    RemoteSessionManager.handleInboundMessage(
      followerConfig,
      RemoteProtocol.Message.ChannelJoined("room1234", origin = 1, peers = emptyList()),
    )
    RemoteSessionManager.handleInboundMessage(followerConfig, RemoteProtocol.Message.ClientJoined(peer))
    shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
    RemoteSessionManager.handleInboundMessage(followerConfig, RemoteProtocol.Message.ClientLeft(peer))
    RemoteSessionManager.disconnect(context, announce = true)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(true, false), keyboardModeEvents)
    assertTrue(spoken.isEmpty())
    assertEquals(
      listOf(R.raw.remote_connected, R.raw.remote_connected, R.raw.remote_disconnected, R.raw.remote_disconnected),
      playedSounds,
    )

    display.setState(Display.STATE_ON)
    RemoteSessionManager.handleInboundMessage(
      leaderConfig,
      RemoteProtocol.Message.ChannelJoined("room1234", origin = 1, peers = emptyList()),
    )
    assertEquals(listOf(context.getString(R.string.remote_waiting_for_peer)), spoken)
  }

  @Test
  fun backoffCapsCleanlyForAutoConnectAndManualSessions() {
    assertEquals(3_000L, RemoteSessionManager.computeReconnectDelayMs(1, persistent = true, jitterUnit = 0.0))
    assertEquals(6_000L, RemoteSessionManager.computeReconnectDelayMs(2, persistent = true, jitterUnit = 0.0))
    assertEquals(300_000L, RemoteSessionManager.computeReconnectDelayMs(50, persistent = true, jitterUnit = 0.0))
    assertEquals(60_000L, RemoteSessionManager.computeReconnectDelayMs(50, persistent = false, jitterUnit = 0.0))
  }

  private fun testHost(): RemoteSessionManager.Host =
    object : RemoteSessionManager.Host {
      override fun context(): Context = context

      override fun speakLocal(text: CharSequence, interrupt: Boolean) {
        spoken += text.toString()
      }

      override fun playLocalSound(resId: Int) {
        playedSounds += resId
      }

      override fun speakRemote(text: String, priority: Int, language: String?) {}

      override fun cancelRemoteSpeech() {}

      override fun playRemoteEarcon(soundName: String, rate: Float, volume: Float) {}

      override fun playRemoteTone(hz: Int, lengthMs: Int, leftVolume: Int, rightVolume: Int) {}

      override fun localBrailleDots() = dots

      override fun onRemoteBrailleState(dots: Int) {
        brailleStates.add(dots)
      }

      override fun onRemoteBrailleInput(input: RemoteProtocol.Message.BrailleInput) {
        cells.add(input.mask)
      }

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
