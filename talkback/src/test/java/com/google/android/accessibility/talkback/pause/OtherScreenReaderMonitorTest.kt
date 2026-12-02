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

package com.google.android.accessibility.talkback.pause

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.DialogInterface
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.keyboard.KeyComboManager
import com.google.android.accessibility.talkback.training.TutorialOfferDialog
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.ServiceStateListener
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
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
@Config(sdk = [34])
class OtherScreenReaderMonitorTest {

  private var activeMonitor: OtherScreenReaderMonitor? = null
  private var activePauseController: PauseController? = null

  @After
  fun tearDown() {
    activeMonitor?.stop()
    activePauseController?.shutdown()
    ReflectionHelpers.setStaticField(TalkBackService::class.java, "instance", null)
  }

  @Test
  fun detection_matchesOnlyOtherServicesHoldingTouchExploration() {
    val own = ComponentName("io.github.starkrush123.karsa", "com.google.android.marvin.talkback.TalkBackService")
    val ownInfo = serviceInfo(own, AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE)
    val talkBack =
      serviceInfo(
        ComponentName("com.google.android.marvin.talkback", "com.google.android.marvin.talkback.TalkBackService"),
        AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE,
      )
    val pausedScreenReader =
      serviceInfo(
        ComponentName("com.example.other", "com.example.other.ReaderService"),
        AccessibilityServiceInfo.DEFAULT,
      )

    assertFalse(OtherScreenReaderMonitor.isConflictingScreenReader(ownInfo, own))
    assertTrue(OtherScreenReaderMonitor.isConflictingScreenReader(talkBack, own))
    assertFalse(OtherScreenReaderMonitor.isConflictingScreenReader(pausedScreenReader, own))
  }

  @Test
  fun fastPath_skipsServiceQueryWhenOnlyKarsaIsEnabled() {
    val service = createService()
    val own = ComponentName(service, service.javaClass)
    var queryCount = 0
    val monitor =
      OtherScreenReaderMonitor(
        service = service,
        host = noOpHost(),
        sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        enabledServicesSettingProvider = { own.flattenToString() },
        enabledServiceInfosProvider = {
          queryCount++
          emptyList()
        },
        labelProvider = { null },
      )
    activeMonitor = monitor

    assertTrue(monitor.start().isEmpty())
    monitor.onStateChanged()
    assertEquals(0, queryCount)
  }

  @Test
  fun startupConflict_waitsSettleDelayBeforeClearingAndCancelsIfConflictReturns() {
    val service = createService()
    val own = ComponentName(service, service.javaClass)
    val talkBack =
      ComponentName("com.google.android.marvin.talkback", "com.google.android.marvin.talkback.TalkBackService")
    var setting = "${own.flattenToString()}:${talkBack.flattenToString()}"
    var infos = listOf(serviceInfo(talkBack, AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE))
    var clearedCount = 0

    val monitor =
      OtherScreenReaderMonitor(
        service = service,
        host =
          object : OtherScreenReaderMonitor.Host {
            override fun onConflictDetected(names: List<String>) {}

            override fun onConflictUpdated(names: List<String>) {}

            override fun onConflictCleared() {
              clearedCount++
            }
          },
        sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        enabledServicesSettingProvider = { setting },
        enabledServiceInfosProvider = { infos },
        labelProvider = { "TalkBack" },
      )
    activeMonitor = monitor

    assertEquals(listOf("TalkBack"), monitor.start())

    // Conflict clears, starting the settle timer.
    setting = own.flattenToString()
    infos = emptyList()
    monitor.onStateChanged()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    assertEquals(0, clearedCount)

    // Conflict returns before the 500 ms settle window expires.
    setting = "${own.flattenToString()}:${talkBack.flattenToString()}"
    infos = listOf(serviceInfo(talkBack, AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE))
    monitor.onStateChanged()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    assertEquals(0, clearedCount)

    // Conflict clears for good; callback fires after the settle window.
    setting = own.flattenToString()
    infos = emptyList()
    monitor.onStateChanged()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(OtherScreenReaderMonitor.SETTLE_DELAY_MS))
    assertEquals(1, clearedCount)
  }

  @Test
  fun midSessionConflict_notifiesDetectedThenClearedAfterSettleDelay() {
    val service = createService()
    val own = ComponentName(service, service.javaClass)
    val other = ComponentName("com.example.reader", "com.example.reader.Service")
    var setting = own.flattenToString()
    var infos = emptyList<AccessibilityServiceInfo>()
    val detected = mutableListOf<List<String>>()
    var clearedCount = 0

    val monitor =
      OtherScreenReaderMonitor(
        service = service,
        host =
          object : OtherScreenReaderMonitor.Host {
            override fun onConflictDetected(names: List<String>) {
              detected.add(names)
            }

            override fun onConflictUpdated(names: List<String>) {}

            override fun onConflictCleared() {
              clearedCount++
            }
          },
        sdkInt = Build.VERSION_CODES.S,
        enabledServicesSettingProvider = { setting },
        enabledServiceInfosProvider = { infos },
        labelProvider = { "Other Reader" },
      )
    activeMonitor = monitor

    assertTrue(monitor.start().isEmpty())

    setting = "${own.flattenToString()}:${other.flattenToString()}"
    infos = listOf(serviceInfo(other, AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE))
    monitor.onStateChanged()
    assertEquals(listOf(listOf("Other Reader")), detected)

    // Pausing the other screen reader clears FLAG_REQUEST_TOUCH_EXPLORATION_MODE while staying enabled.
    infos = listOf(serviceInfo(other, AccessibilityServiceInfo.DEFAULT))
    monitor.onStateChanged()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(OtherScreenReaderMonitor.SETTLE_DELAY_MS))
    assertEquals(1, clearedCount)
  }

  @Test
  fun pauseController_blocksManualResumeWhileWaitingForOtherScreenReader() {
    val service = createService()
    val hostPauseStates = mutableListOf<Boolean>()
    val pauseController =
      PauseController(
        service = service,
        feedback = Pipeline.FeedbackReturner { true },
        keyComboManager = KeyComboManager.create(service),
        host =
          object : PauseController.Host {
            override fun stopForPause() {}

            override fun onPausedChanged(paused: Boolean) {
              hostPauseStates.add(paused)
            }

            override fun onResumeAnnounced() {}
          },
      )
    activePauseController = pauseController

    pauseController.pauseForOtherScreenReader(listOf("TalkBack"), stopActiveService = false)
    assertTrue(PauseController.isPaused())
    assertTrue(PauseController.isPausedForOtherScreenReader())

    // Manual resume paths must stay blocked while waiting for the other screen reader.
    pauseController.resume()
    pauseController.toggle()
    assertFalse(pauseController.resumeForShade(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    repeat(3) { i ->
      val down = KeyEvent(i * 100L, i * 100L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN, 0)
      assertEquals(false, pauseController.onKeyEvent(down))
    }
    assertTrue(PauseController.isPaused())
    assertTrue(PauseController.isPausedForOtherScreenReader())

    pauseController.resumeFromOtherScreenReader(announceResume = false)
    assertFalse(PauseController.isPaused())
    assertFalse(PauseController.isPausedForOtherScreenReader())
    assertEquals(listOf(false), hostPauseStates)
  }

  @Test
  fun tutorialOfferDialog_routesStartSkipDismissAndShutdownCleanly() {
    val service = createService()

    var started = 0
    var skipped = 0
    val startDialog = TutorialOfferDialog(service, { started++ }, { skipped++ })
    startDialog.handleDialogClick(DialogInterface.BUTTON_POSITIVE)
    startDialog.handleDialogDismiss()
    assertEquals(1, started)
    assertEquals(0, skipped)

    started = 0
    skipped = 0
    val skipDialog = TutorialOfferDialog(service, { started++ }, { skipped++ })
    skipDialog.handleDialogClick(DialogInterface.BUTTON_NEGATIVE)
    skipDialog.handleDialogDismiss()
    assertEquals(0, started)
    assertEquals(1, skipped)

    started = 0
    skipped = 0
    val dismissedDialog = TutorialOfferDialog(service, { started++ }, { skipped++ })
    dismissedDialog.handleDialogDismiss()
    assertEquals(0, started)
    assertEquals(1, skipped)

    started = 0
    skipped = 0
    val shutdownDialog = TutorialOfferDialog(service, { started++ }, { skipped++ })
    shutdownDialog.dismissForShutdown()
    shutdownDialog.handleDialogDismiss()
    assertEquals(0, started)
    assertEquals(0, skipped)
  }

  private fun createService(): AccessibilityService =
    Robolectric.buildService(TalkBackService::class.java).create().get().apply {
      FormFactorUtils.initialize(this)
      ReflectionHelpers.setField(this, "serviceState", ServiceStateListener.SERVICE_STATE_ACTIVE)
    }

  private fun serviceInfo(component: ComponentName, flags: Int): AccessibilityServiceInfo =
    AccessibilityServiceInfo().apply {
      this.flags = flags
      val resolved =
        ResolveInfo().apply {
          serviceInfo =
            ServiceInfo().apply {
              packageName = component.packageName
              name = component.className
            }
        }
      ReflectionHelpers.setField(this, "mResolveInfo", resolved)
    }

  private fun noOpHost() =
    object : OtherScreenReaderMonitor.Host {
      override fun onConflictDetected(names: List<String>) {}

      override fun onConflictUpdated(names: List<String>) {}

      override fun onConflictCleared() {}
    }
}
