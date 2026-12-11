package com.google.android.accessibility.talkback.feedbackpolicy

import com.google.android.accessibility.utils.WebInterfaceUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Verifies web dialog announcement deduplication and fast web focus toggle state. */
@RunWith(JUnit4::class)
class WebDialogFeedbackTest {

  @Test
  fun trackerSuppressesRepeatedOpenWhileFocusStaysInsideDialog() {
    val tracker = ScreenFeedbackManager.WebDialogTracker()

    assertFalse(tracker.isDuplicate(7, "id:dlg1", false, 1_000L))
    tracker.markAnnounced(7, "id:dlg1", 1_000L)

    // Immediate burst duplicate before focus moves inside the dialog.
    assertTrue(tracker.isDuplicate(7, "id:dlg1", false, 1_400L))

    // Later duplicate caused by focus/control changes inside the same open dialog.
    assertTrue(tracker.isDuplicate(7, "id:dlg1", true, 20_000L))

    // Different dialog or window is announced.
    assertFalse(tracker.isDuplicate(7, "id:dlg2", true, 20_100L))
    assertFalse(tracker.isDuplicate(8, "id:dlg1", true, 20_100L))

    // Closing and reopening the same dialog announces again.
    tracker.clear()
    assertFalse(tracker.isDuplicate(7, "id:dlg1", false, 20_200L))
  }

  @Test
  fun fastWebFocusToggleUpdatesState() {
    val previous = WebInterfaceUtils.isFastWebFocusEnabled()
    try {
      WebInterfaceUtils.setFastWebFocusEnabled(false)
      assertFalse(WebInterfaceUtils.isFastWebFocusEnabled())
      WebInterfaceUtils.setFastWebFocusEnabled(true)
      assertTrue(WebInterfaceUtils.isFastWebFocusEnabled())
    } finally {
      WebInterfaceUtils.setFastWebFocusEnabled(previous)
    }
  }
}
