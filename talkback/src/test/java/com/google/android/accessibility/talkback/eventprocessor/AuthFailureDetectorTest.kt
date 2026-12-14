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

package com.google.android.accessibility.talkback.eventprocessor

import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthFailureDetectorTest {

  @Test
  fun matchesEnglishAndIndonesianLockScreenAndBiometricFailures() {
    val lockScreenFailures =
      listOf(
        "Wrong PIN",
        "Wrong password",
        "Wrong pattern",
        "Incorrect PIN. Try again.",
        "Fingerprint not recognized",
        "Face not recognized",
        "Too many attempts. Try again in 30 seconds.",
        "Authentication failed",
        "PIN salah",
        "Sandi salah",
        "Pola salah",
        "Sidik jari tidak dikenali",
        "Wajah tidak dikenali",
        "Autentikasi gagal",
        "Verifikasi gagal",
        "Terlalu banyak percobaan. Coba lagi nanti.",
      )
    for (msg in lockScreenFailures) {
      assertTrue("Expected failure match for: $msg", AuthFailureDetector.isFailureMessage(msg))
    }
  }

  @Test
  fun ignoresSuccessAndNeutralSystemMessages() {
    val nonFailures =
      listOf(
        "",
        "Enter PIN",
        "Device unlocked",
        "Fingerprint recognized",
        "Authenticated",
        "Charging rapidly",
        "Perangkat tidak terkunci",
        "Mengisi daya",
      )
    for (msg in nonFailures) {
      assertFalse("Unexpected failure match for: $msg", AuthFailureDetector.isFailureMessage(msg))
    }
  }

  @Test
  fun unlockedContextRequiresStrictBiometricFailurePhrases() {
    val detector = AuthFailureDetector()
    assertFalse(detector.shouldTrigger("Try again", inAuthUiContext = false, nowUptimeMs = 1000L))
    assertFalse(detector.shouldTrigger("Coba lagi", inAuthUiContext = false, nowUptimeMs = 2000L))
    assertTrue(
      detector.shouldTrigger(
        "Fingerprint not recognized",
        inAuthUiContext = false,
        nowUptimeMs = 3000L,
      )
    )
    assertTrue(
      detector.shouldTrigger(
        "Sidik jari tidak dikenali",
        inAuthUiContext = false,
        nowUptimeMs = 4000L,
      )
    )
  }

  @Test
  fun deduplicatesBackToBackEventsWithinCooldown() {
    val detector = AuthFailureDetector()
    assertTrue(detector.shouldTrigger("Wrong PIN", inAuthUiContext = true, nowUptimeMs = 1000L))
    assertFalse(detector.shouldTrigger("Wrong PIN", inAuthUiContext = true, nowUptimeMs = 1200L))
    assertTrue(detector.shouldTrigger("Wrong PIN", inAuthUiContext = true, nowUptimeMs = 1900L))
  }

  @Suppress("DEPRECATION")
  @Test
  fun supportsLegacyAnnouncementsAndModernLiveRegionEvents() {
    assertTrue(AuthFailureDetector.isSupportedEventType(AccessibilityEvent.TYPE_ANNOUNCEMENT))
    assertTrue(
      AuthFailureDetector.isSupportedEventType(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    )
    assertTrue(AuthFailureDetector.isSupportedEventType(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED))
    assertFalse(AuthFailureDetector.isSupportedEventType(AccessibilityEvent.TYPE_VIEW_CLICKED))
    assertTrue(AuthFailureDetector.isAuthPackage("com.android.systemui"))
    assertTrue(AuthFailureDetector.isAuthPackage("com.samsung.android.biometrics.app.setting"))
    assertFalse(AuthFailureDetector.isAuthPackage("com.android.settings"))
  }
}
