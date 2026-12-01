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

package com.google.android.accessibility.talkback.compositor

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.compositor.rule.EventTypeViewClickedFeedbackRule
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
class DeleteFeedbackTest {
  private lateinit var context: Context

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    DeleteFeedback.resetForTesting()
  }

  @Test
  fun deletedTextUsesLowerPitchWithoutDeletedWordWhenIntonationIsOn() {
    assertEquals("a", DeleteFeedback.formatDeletedText(context, "a", useIntonation = true).toString())
    assertEquals(DeleteFeedback.DELETED_PITCH, DeleteFeedback.deletedPitch(true), 0.001)
  }

  @Test
  fun deletedTextFallsBackToDeletedTemplateWhenIntonationIsOff() {
    assertEquals(
      context.getString(R.string.template_text_removed, "a"),
      DeleteFeedback.formatDeletedText(context, "a", useIntonation = false).toString(),
    )
    assertEquals(1.0, DeleteFeedback.deletedPitch(false), 0.001)
  }

  @Test
  fun detectsStartAndEndDeleteBoundaries() {
    val emptyField = editField(text = "", start = 0, end = 0)
    assertTrue(DeleteFeedback.isAtDeleteStartBoundary(emptyField))
    assertTrue(DeleteFeedback.isAtForwardDeleteEndBoundary(emptyField))

    val cursorAtStart = editField(text = "hello", start = 0, end = 0)
    assertTrue(DeleteFeedback.isAtDeleteStartBoundary(cursorAtStart))
    assertFalse(DeleteFeedback.isAtForwardDeleteEndBoundary(cursorAtStart))

    val cursorAtMiddle = editField(text = "hello", start = 2, end = 2)
    assertFalse(DeleteFeedback.isAtDeleteStartBoundary(cursorAtMiddle))
    assertFalse(DeleteFeedback.isAtForwardDeleteEndBoundary(cursorAtMiddle))

    val cursorAtEnd = editField(text = "hello", start = 5, end = 5)
    assertFalse(DeleteFeedback.isAtDeleteStartBoundary(cursorAtEnd))
    assertTrue(DeleteFeedback.isAtForwardDeleteEndBoundary(cursorAtEnd))

    val selectedFromStart = editField(text = "hello", start = 0, end = 3)
    assertFalse(DeleteFeedback.isAtDeleteStartBoundary(selectedFromStart))
    assertFalse(DeleteFeedback.isAtForwardDeleteEndBoundary(selectedFromStart))

    val hintField = editField(text = "Search", start = 0, end = 0, showingHint = true)
    assertTrue(DeleteFeedback.isAtDeleteStartBoundary(hintField))
  }

  @Test
  fun recentTextRemovalSuppressesFalseBoundaryForSameDeleteTap() {
    DeleteFeedback.recordTextRemoved(1000L)
    assertTrue(DeleteFeedback.wasTextRemovedNear(1020L))
    assertTrue(DeleteFeedback.wasTextRemovedNear(1200L))
    assertFalse(DeleteFeedback.wasTextRemovedNear(1300L))
  }

  @Test
  fun textEntryKeyIsSilentOnActivation() {
    val key = AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain())
    key.isTextEntryKey = true
    assertTrue(EventTypeViewClickedFeedbackRule.isSilentKeyboardKey(key, false, null))

    val regularButton = AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain())
    regularButton.className = "android.widget.Button"
    assertFalse(EventTypeViewClickedFeedbackRule.isSilentKeyboardKey(regularButton, false, null))
  }

  private fun editField(
    text: String,
    start: Int,
    end: Int,
    showingHint: Boolean = false,
  ): AccessibilityNodeInfoCompat {
    val node = AccessibilityNodeInfo.obtain()
    node.className = EditText::class.java.name
    node.isEditable = true
    node.text = text
    node.setTextSelection(start, end)
    node.isShowingHintText = showingHint
    return AccessibilityNodeInfoCompat.wrap(node)
  }
}
