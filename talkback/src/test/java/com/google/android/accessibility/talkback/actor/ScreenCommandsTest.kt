package com.google.android.accessibility.talkback.actor

import android.graphics.Rect
import android.provider.Settings
import android.view.View
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.output.SpeechController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers.createNullProxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenCommandsTest {
  private val service = Robolectric.buildService(TalkBackService::class.java).get()

  @Before fun setUp() {
    FormFactorUtils.initialize(service)
  }

  @Test fun readingStartsWithoutWaitingForDialogDismissal() {
    val node = AccessibilityNodeInfoCompat.obtain(View(service)).apply {
      text = "Item"
      isVisibleToUser = true
      isFocusable = true
      isClickable = true
      setBoundsInScreen(Rect(0, 0, 100, 100))
    }
    shadowOf(service).setRootInActiveWindow(node.unwrap())
    val focus = object : AccessibilityFocusMonitor(service, null, null) {
      override fun getAccessibilityFocus(useInputFocusIfEmpty: Boolean) = node
    }
    val reader = FullScreenReadActor(focus, service, createNullProxy(SpeechController::class.java), null)
    var moves = 0
    reader.setPipeline {
      if (it.failovers().first().focus() != null) moves++
      true
    }
    reader.startReadingFromFocusedNode(null)
    assertTrue(reader.isActive)
    reader.interrupt()
    reader.startReadingFromBeginning(null)
    assertTrue(reader.isActive)
    reader.shutdown()
    assertEquals(2, moves)
    assertNull(ShadowDialog.getLatestDialog())
  }

  @Test fun hideIsImmediateAndStillAsksForBrightnessPermissionOnce() {
    val actor = DimScreenActor(service, {}, createNullProxy(DimScreenActor.DimScreenNotifier::class.java))
    actor.setPipeline { true }
    HiddenScreenBrightness.writePermission = { false }
    try {
      actor.enableDimming()
      assertTrue(actor.isScreenHidden)
      assertTrue(actor.isDimmingEnabled)
      assertNull(ShadowDialog.getLatestDialog())
      assertEquals(Settings.ACTION_MANAGE_WRITE_SETTINGS, shadowOf(service).nextStartedActivity?.action)
      actor.disableDimming()
      assertFalse(actor.isScreenHidden)
      actor.enableDimming()
      assertNull(shadowOf(service).nextStartedActivity)
      actor.disableDimming()
    } finally {
      actor.shutdown()
      HiddenScreenBrightness.writePermission = { Settings.System.canWrite(it) }
    }
  }
}
