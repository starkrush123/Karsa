package com.google.android.accessibility.talkback.actor

import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NumberAdjustorTest {
  private val service = Robolectric.buildService(TalkBackService::class.java).get()
  private val node = AccessibilityNodeInfoCompat(AccessibilityNodeInfo.obtain()).apply {
    className = "android.widget.SeekBar"
    addAction(AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD)
    addAction(AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD)
  }
  private val monitor = object : AccessibilityFocusMonitor(service, null, null) {
    override fun getSupportedAdjustableNode() = node
  }
  private val parts = mutableListOf<Feedback.Part>()
  private val adjustor = NumberAdjustor(service, monitor).apply {
    setPipeline(Pipeline.FeedbackReturner { parts.add(it.failovers().single()) })
  }

  @Test fun repeatAtBothEndsAndKeepUnits() {
    node.rangeInfo = RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_PERCENT, 0f, 100f, 100f)
    assertBoundary(false, "100%")
    node.rangeInfo = RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_INT, -5f, 15f, 15f)
    assertBoundary(false, "15")
    node.rangeInfo = RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_FLOAT, -5.5f, 15f, -5.5f)
    assertBoundary(true, "-5.5")
    node.stateDescription = "-5.5 dB"
    assertBoundary(true, "-5.5 dB")
    assertTrue(adjustor.adjustValue(false))
    assertTrue(parts.single().nodeAction() != null)
  }

  @Test fun wrappingPickerKeepsMoving() {
    node.className = "android.widget.NumberPicker"
    node.rangeInfo = RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_INT, 1f, 12f, 12f)
    assertTrue(adjustor.adjustValue(false))
    assertTrue(parts.single().nodeAction() != null)
  }

  private fun assertBoundary(decrease: Boolean, value: String) {
    assertTrue(adjustor.adjustValue(decrease))
    assertEquals(2, parts.size)
    assertEquals(R.raw.complete, parts[0].sound()?.resourceId())
    assertEquals(value, parts[1].speech()?.text().toString())
    parts.clear()
  }
}
