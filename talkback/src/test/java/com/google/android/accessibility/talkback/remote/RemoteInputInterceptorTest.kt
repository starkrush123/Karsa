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
import android.view.KeyEvent
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FormFactorUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteInputInterceptorTest {

  private lateinit var context: Context
  private val spoken = mutableListOf<String>()
  private var connectDialogOpened = 0

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    FormFactorUtils.initialize(context)
    spoken.clear()
    connectDialogOpened = 0
    RemoteInputInterceptor.reset()
    RemoteInputInterceptor.setExecutingRemoteGesture(false)
    RemotePrefs.setEnabled(context, false)
    RemotePrefs.setQuickConnectEnabled(context, false)
    RemoteSessionManager.start(testHost())
  }

  @After
  fun tearDown() {
    RemoteSessionManager.stop()
  }

  @Test
  fun globalRemoteGestureAnnouncesWhenDisabled() {
    val toggleConn = context.getString(R.string.shortcut_value_remote_toggle_connection)
    val toggleCtrl = context.getString(R.string.shortcut_value_remote_toggle_control)

    assertTrue(RemoteInputInterceptor.onGesture(context, -196, toggleConn, toggleConn))
    assertTrue(RemoteInputInterceptor.onGesture(context, 43, toggleCtrl, toggleCtrl))
    assertEquals(2, spoken.size)
    assertEquals(context.getString(R.string.remote_error_disabled), spoken[0])
    assertEquals(context.getString(R.string.remote_error_disabled), spoken[1])
  }

  @Test
  fun connectGestureOpensDialogWhenQuickConnectIsOff() {
    RemotePrefs.setEnabled(context, true)
    RemotePrefs.setQuickConnectEnabled(context, false)
    RemotePrefs.saveLastManualConfig(
      context,
      RemotePrefs.ConnectionConfig(
        role = RemotePrefs.Role.LEADER,
        serverType = RemotePrefs.ServerType.EXTERNAL,
        host = "nvdaremote.com",
        port = 6837,
        channelKey = "savedkey",
      ),
    )
    val toggleConn = context.getString(R.string.shortcut_value_remote_toggle_connection)
    assertTrue(RemoteInputInterceptor.onGesture(context, -196, "UNASSIGNED", toggleConn))
    assertEquals(1, connectDialogOpened)
  }

  @Test
  fun executingRemoteGestureGuardPreventsReinterception() {
    RemotePrefs.setEnabled(context, true)
    val toggleConn = context.getString(R.string.shortcut_value_remote_toggle_connection)
    RemoteInputInterceptor.setExecutingRemoteGesture(true)
    try {
      assertFalse(RemoteInputInterceptor.onGesture(context, -196, toggleConn, toggleConn))
    } finally {
      RemoteInputInterceptor.setExecutingRemoteGesture(false)
    }
  }

  @Test
  fun androidKeyCodeToVkMapsStandardKeys() {
    assertEquals(0x0D, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_ENTER))
    assertEquals(0x08, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_DEL))
    assertEquals(0x26, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_DPAD_UP))
    assertEquals(0x41, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_A))
    assertEquals(0x7A, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_F11))
    assertTrue(RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_9) == 0x39)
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

      override fun onRemoteKey(message: RemoteProtocol.Message.Key) {}

      override fun openConnectDialog() {
        connectDialogOpened++
      }

      override fun openSendTextDialog() {}

      override fun openTrustCertificateDialog(pending: RemoteSessionManager.PendingCertificate) {}

      override fun openConfirmDisconnectDialog() {}
    }
}
