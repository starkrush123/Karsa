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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemotePrefsTest {

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    RemotePrefs.clearTrustedFingerprints(context)
  }

  @Test
  fun parseHostAndPortHandlesStandardAndIpv6() {
    assertEquals("nvdaremote.com" to 6837, RemotePrefs.parseHostAndPort("nvdaremote.com"))
    assertEquals("relay.example.com" to 7000, RemotePrefs.parseHostAndPort("relay.example.com:7000"))
    assertEquals("192.168.1.5" to 6837, RemotePrefs.parseHostAndPort("192.168.1.5"))
    assertEquals("::1" to 9000, RemotePrefs.parseHostAndPort("[::1]:9000"))
  }

  @Test
  fun buildConnectionLinkUsesOppositeRole() {
    val leaderCfg =
      RemotePrefs.ConnectionConfig(
        role = RemotePrefs.Role.LEADER,
        serverType = RemotePrefs.ServerType.EXTERNAL,
        host = "nvdaremote.com",
        port = 6837,
        channelKey = "abc12345",
      )
    val link = RemotePrefs.buildConnectionLink(leaderCfg)
    assertNotNull(link)
    assertTrue(link!!.contains("nvdaremote://nvdaremote.com"))
    assertTrue(link.contains("key=abc12345"))
    assertTrue(link.contains("mode=slave"))
  }

  @Test
  fun trustedFingerprintsEnforceSizeBound() {
    for (i in 0 until RemotePrefs.MAX_TRUSTED_FINGERPRINTS + 10) {
      RemotePrefs.trustFingerprint(context, "host$i:6837", "%064x".format(i))
    }
    val stored = RemotePrefs.getTrustedFingerprints(context)
    assertEquals(RemotePrefs.MAX_TRUSTED_FINGERPRINTS, stored.size)
    assertNull(stored["host0:6837"])
    assertNotNull(stored["host${RemotePrefs.MAX_TRUSTED_FINGERPRINTS + 9}:6837"])
  }

  @Test
  fun quickConnectPrefersEnabledAutoConnectThenLastManual() {
    val manual =
      RemotePrefs.ConnectionConfig(
        role = RemotePrefs.Role.LEADER,
        serverType = RemotePrefs.ServerType.EXTERNAL,
        host = "manual.example.com",
        port = 6837,
        channelKey = "mkey1234",
      )
    RemotePrefs.saveLastManualConfig(context, manual)
    RemotePrefs.setAutoConnectEnabled(context, false)
    assertEquals("manual.example.com", RemotePrefs.getQuickConnectConfig(context)?.host)

    RemotePrefs.setAutoConnectEnabled(context, true)
    RemotePrefs.setAutoConnectServerType(context, RemotePrefs.ServerType.EXTERNAL)
    RemotePrefs.setAutoConnectHostRaw(context, "auto.example.com:7777")
    RemotePrefs.setAutoConnectKey(context, "akey5678")
    val resolved = RemotePrefs.getQuickConnectConfig(context)
    assertEquals("auto.example.com", resolved?.host)
    assertEquals(7777, resolved?.port)
    assertEquals("akey5678", resolved?.channelKey)
  }
}
