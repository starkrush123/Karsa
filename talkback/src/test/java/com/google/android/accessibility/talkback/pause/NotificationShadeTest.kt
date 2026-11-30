/*
 * Copyright 2026 Backtalk contributors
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

package com.google.android.accessibility.talkback.pause

import android.graphics.Rect
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class NotificationShadeTest {

  @Test
  fun tallActiveSystemUiWindowIsThePanel() {
    assertTrue(
      isNotificationShadeOpen(
        listOf(window(Rect(0, 0, 1080, 2280), SYSTEM_UI, active = true)),
        keyguardLocked = false,
        displayWidth = DISPLAY_WIDTH,
        displayHeight = DISPLAY_HEIGHT,
      )
    )
  }

  @Test
  fun inactiveFullShadeWindowIsStillThePanel() {
    assertTrue(
      isNotificationShadeOpen(
        listOf(window(Rect(0, 0, 1080, 2280), SYSTEM_UI, active = false)),
        keyguardLocked = false,
        displayWidth = DISPLAY_WIDTH,
        displayHeight = DISPLAY_HEIGHT,
      )
    )
  }

  @Test
  fun statusBarIsNotThePanel() {
    assertFalse(
      isNotificationShadeOpen(
        listOf(window(Rect(0, 0, 1080, 80), SYSTEM_UI, active = true)),
        keyguardLocked = false,
        displayWidth = DISPLAY_WIDTH,
        displayHeight = DISPLAY_HEIGHT,
      )
    )
  }

  @Test
  fun landscapeNavigationBarIsNotThePanel() {
    assertFalse(
      isNotificationShadeOpen(
        listOf(window(Rect(2200, 0, 2340, 1080), SYSTEM_UI, active = true)),
        keyguardLocked = false,
        displayWidth = DISPLAY_HEIGHT,
        displayHeight = DISPLAY_WIDTH,
      )
    )
  }

  @Test
  fun nonSystemWindowIsNotThePanel() {
    assertFalse(
      isNotificationShadeOpen(
        listOf(
          window(
            Rect(0, 0, 1080, 2280),
            SYSTEM_UI,
            active = true,
            type = AccessibilityWindowInfo.TYPE_APPLICATION,
          )
        ),
        keyguardLocked = false,
        displayWidth = DISPLAY_WIDTH,
        displayHeight = DISPLAY_HEIGHT,
      )
    )
  }

  @Test
  fun anotherAppWindowIsNotThePanel() {
    assertFalse(
      isNotificationShadeOpen(
        listOf(window(Rect(0, 0, 1080, 2280), "com.example", active = true)),
        keyguardLocked = false,
        displayWidth = DISPLAY_WIDTH,
        displayHeight = DISPLAY_HEIGHT,
      )
    )
  }

  @Test
  fun lockScreenIsNotThePanel() {
    assertFalse(
      isNotificationShadeOpen(
        listOf(window(Rect(0, 0, 1080, 2280), SYSTEM_UI, active = true)),
        keyguardLocked = true,
        displayWidth = DISPLAY_WIDTH,
        displayHeight = DISPLAY_HEIGHT,
      )
    )
  }

  private fun window(
    bounds: Rect,
    rootPackage: String,
    active: Boolean,
    type: Int = AccessibilityWindowInfo.TYPE_SYSTEM,
  ): AccessibilityWindowInfo {
    val window = AccessibilityWindowInfo()
    val shadow = shadowOf(window)
    shadow.setType(type)
    shadow.setBoundsInScreen(bounds)
    shadow.setActive(active)
    shadow.setDisplayId(Display.DEFAULT_DISPLAY)
    shadow.setRoot(AccessibilityNodeInfo().apply { packageName = rootPackage })
    return window
  }

  companion object {
    private const val DISPLAY_WIDTH = 1080
    private const val DISPLAY_HEIGHT = 2340
    private const val SYSTEM_UI = "com.android.systemui"
  }
}
