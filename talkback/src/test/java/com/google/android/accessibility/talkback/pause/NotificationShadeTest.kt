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

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.keyboard.KeyComboManager
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.ServiceStateListener
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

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

  @Test
  fun resumeForShade_waitsForDragToSettleBeforeEnablingTouchExploration() {
    val service = Robolectric.buildService(TestAccessibilityService::class.java).create().get()
    FormFactorUtils.initialize(service)
    var pausedState = false
    val host =
      object : PauseController.Host {
        override fun stopForPause() {}

        override fun onPausedChanged(paused: Boolean) {
          pausedState = paused
        }

        override fun onResumeAnnounced() {}
      }
    var currentWindows: List<AccessibilityWindowInfo?> = emptyList()
    var nowMs = 1_000L
    val controller =
      PauseController(
          service,
          Pipeline.FeedbackReturner { true },
          KeyComboManager.create(service),
          host,
        )
        .apply {
          clock = { nowMs }
          windowsProvider = { currentWindows }
        }
    val previousInstance = TalkBackService.getInstance()
    val activeService =
      TalkBackService().apply {
        ReflectionHelpers.setField(this, "serviceState", ServiceStateListener.SERVICE_STATE_ACTIVE)
      }
    ReflectionHelpers.setStaticField(TalkBackService::class.java, "instance", activeService)
    try {
      controller.pause()
      assertTrue(PauseController.isPaused())
      assertTrue(pausedState)

      // Mid-drag: shade crosses half height while finger is still dragging.
      currentWindows = listOf(window(Rect(0, 0, 1080, 1500), SYSTEM_UI, active = false))
      assertFalse(controller.resumeForShade(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
      assertTrue(PauseController.isPaused())

      // Bounds keep growing as the user drags further down; still must not resume mid-drag.
      nowMs += 100L
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
      currentWindows = listOf(window(Rect(0, 0, 1080, 2280), SYSTEM_UI, active = false))
      assertFalse(controller.resumeForShade(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
      assertTrue(PauseController.isPaused())

      // Progress-bar content updates while bounds stay steady must not starve resume.
      nowMs += 100L
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
      assertFalse(controller.resumeForShade(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
      assertTrue(PauseController.isPaused())

      // Once SHADE_SETTLE_MS elapses after bounds stabilized, Karsa resumes cleanly.
      nowMs += PauseController.SHADE_SETTLE_MS
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PauseController.SHADE_SETTLE_MS))
      assertFalse(PauseController.isPaused())
      assertFalse(pausedState)
    } finally {
      controller.shutdown()
      ReflectionHelpers.setStaticField(TalkBackService::class.java, "instance", previousInstance)
    }
  }

  private class TestAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}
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
