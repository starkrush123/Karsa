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

package com.google.android.accessibility.talkback.quicksettings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MobileDataStateTest {

  @Test
  fun defaultDataSimEnabledWinsEvenWhenDefaultTelephonyManagerIsFalse() {
    val enabled =
      QuickControls.resolveMobileDataEnabled(
        defaultDataSubId = 2,
        activeDataSubId = 2,
        activeSubIds = listOf(1, 2),
        readForSubId = { subId -> subId == 2 },
        readDefault = { false },
        readGlobal = { 0 },
        hasActiveCellularNetwork = { false },
      )
    assertEquals(true, enabled)
  }

  @Test
  fun autoSwitchedActiveDataSimCountsAsEnabled() {
    val enabled =
      QuickControls.resolveMobileDataEnabled(
        defaultDataSubId = 1,
        activeDataSubId = 2,
        activeSubIds = listOf(1, 2),
        readForSubId = { subId -> subId == 2 },
        readDefault = { false },
        readGlobal = { null },
        hasActiveCellularNetwork = { false },
      )
    assertEquals(true, enabled)
  }

  @Test
  fun globalKeyForDefaultDataSubIdOverridesStaleFalse() {
    val enabled =
      QuickControls.resolveMobileDataEnabled(
        defaultDataSubId = 2,
        activeDataSubId = 2,
        activeSubIds = listOf(1, 2),
        readForSubId = { false },
        readDefault = { false },
        readGlobal = { key -> if (key == "mobile_data2") 1 else 0 },
        hasActiveCellularNetwork = { false },
      )
    assertEquals(true, enabled)
  }

  @Test
  fun fallsBackToSubIdGlobalKeyWhenTelephonyThrows() {
    val enabled =
      QuickControls.resolveMobileDataEnabled(
        defaultDataSubId = 3,
        activeDataSubId = null,
        activeSubIds = emptyList(),
        readForSubId = { null },
        readDefault = { null },
        readGlobal = { key ->
          when (key) {
            "mobile_data3" -> 1
            "mobile_data" -> 0
            else -> null
          }
        },
        hasActiveCellularNetwork = { false },
      )
    assertEquals(true, enabled)
  }

  @Test
  fun fallsBackToActiveCellularNetworkWhenAllOtherReadsUnavailable() {
    val enabled =
      QuickControls.resolveMobileDataEnabled(
        defaultDataSubId = null,
        activeDataSubId = null,
        activeSubIds = emptyList(),
        readForSubId = { null },
        readDefault = { null },
        readGlobal = { null },
        hasActiveCellularNetwork = { true },
      )
    assertEquals(true, enabled)

    val unknown =
      QuickControls.resolveMobileDataEnabled(
        defaultDataSubId = null,
        activeDataSubId = null,
        activeSubIds = emptyList(),
        readForSubId = { null },
        readDefault = { null },
        readGlobal = { null },
        hasActiveCellularNetwork = { false },
      )
    assertNull(unknown)
  }

  @Test
  fun returnsFalseWhenDefaultDataSimAndGlobalSettingsAreOff() {
    val enabled =
      QuickControls.resolveMobileDataEnabled(
        defaultDataSubId = 2,
        activeDataSubId = 2,
        activeSubIds = listOf(1, 2),
        readForSubId = { false },
        readDefault = { false },
        readGlobal = { 0 },
        hasActiveCellularNetwork = { false },
      )
    assertEquals(false, enabled)
  }

  @Test
  fun overlayClosesOnlyForDifferentAppWindow() {
    val own = "io.github.starkrush123.karsa"
    val tiktok = "com.zhiliaoapp.musically"
    assertFalse(QuickSettingsOverlay.closesFor(own, tiktok, own))
    assertFalse(QuickSettingsOverlay.closesFor("com.android.systemui", tiktok, own))
    assertFalse(QuickSettingsOverlay.closesFor(tiktok, tiktok, own))
    assertFalse(QuickSettingsOverlay.closesFor(null, tiktok, own))
    assertTrue(QuickSettingsOverlay.closesFor("com.android.settings", tiktok, own))
  }
}
