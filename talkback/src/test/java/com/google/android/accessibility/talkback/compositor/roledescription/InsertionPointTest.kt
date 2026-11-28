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

package com.google.android.accessibility.talkback.compositor.roledescription

import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.compositor.Compositor
import com.google.android.accessibility.talkback.compositor.Compositor.HandleEventOptions
import com.google.android.accessibility.talkback.compositor.EventFeedback
import com.google.android.accessibility.talkback.compositor.GlobalVariables
import com.google.android.accessibility.talkback.compositor.rule.EventTypeViewClickedFeedbackRule
import com.google.android.accessibility.talkback.compositor.rule.EventTypeViewFocusedFeedbackRule
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.monitor.CollectionState
import com.google.android.accessibility.utils.monitor.InputModeTracker
import java.util.HashMap
import java.util.function.Function
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InsertionPointTest {
  private lateinit var service: TalkBackService
  private lateinit var globalVariables: GlobalVariables

  @Before
  fun setUp() {
    service = Robolectric.buildService(TalkBackService::class.java).get()
    FormFactorUtils.initialize(service)
    globalVariables = GlobalVariables(service, InputModeTracker(), CollectionState(), null)
  }

  private fun editField(configure: AccessibilityNodeInfoCompat.() -> Unit = {}) =
    AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain()).apply {
      className = "android.widget.EditText"
      isEditable = true
      isFocusable = true
      isVisibleToUser = true
      configure()
    }

  @Test
  fun describeEmptyAndHintFieldsReportStart() {
    val empty = editField { text = "" }
    assertEquals("Insertion point at start", InsertionPoint.describe(service, empty).toString())

    val hintOnly = editField {
      text = "Search"
      isShowingHintText = true
      setTextSelection(6, 6)
    }
    assertEquals("Insertion point at start", InsertionPoint.describe(service, hintOnly).toString())

    val matchingHintWithoutFlag = editField {
      text = "Message"
      hintText = "Message"
      setTextSelection(-1, -1)
    }
    assertEquals(
      "Insertion point at start",
      InsertionPoint.describe(service, matchingHintWithoutFlag).toString(),
    )

    val placeholderWithoutHintOrSelectionAction = editField {
      text = "Message"
      setTextSelection(-1, -1)
    }
    assertEquals(
      "Insertion point at start",
      InsertionPoint.describe(service, placeholderWithoutHintOrSelectionAction).toString(),
    )
  }

  @Test
  fun describeStartEndWordAndCharacterPositions() {
    val atStart = editField {
      text = "Hello world"
      setTextSelection(0, 0)
    }
    assertEquals("Insertion point at start", InsertionPoint.describe(service, atStart).toString())

    val atEnd = editField {
      text = "Hello world"
      setTextSelection(11, 11)
    }
    assertEquals("Insertion point at end", InsertionPoint.describe(service, atEnd).toString())

    val beforeWord = editField {
      text = "Hello world"
      setTextSelection(6, 6)
    }
    assertEquals(
      "Insertion point before world",
      InsertionPoint.describe(service, beforeWord).toString(),
    )

    val midWord = editField {
      text = "Hello"
      setTextSelection(2, 2)
    }
    assertEquals("Insertion point before l", InsertionPoint.describe(service, midWord).toString())

    val beforeSpace = editField {
      text = "Hello world"
      setTextSelection(5, 5)
    }
    assertEquals(
      "Insertion point before Space",
      InsertionPoint.describe(service, beforeSpace).toString(),
    )
  }

  @Test
  fun describePasswordNeverRevealsCharacters() {
    val midPassword = editField {
      text = "x9z!q2"
      isPassword = true
      setTextSelection(2, 2)
    }
    val spoken = InsertionPoint.describe(service, midPassword).toString()
    assertEquals("Insertion point at character 3 of 6", spoken)
    assertFalse(spoken.contains("z"))

    val endPassword = editField {
      text = "secret"
      isPassword = true
      setTextSelection(6, 6)
    }
    assertEquals("Insertion point at end", InsertionPoint.describe(service, endPassword).toString())
  }

  @Test
  fun unknownSelectionOnNonEmptyTextSpeaksEditingOnly() {
    val unknown = editField {
      text = "Hello"
      addAction(AccessibilityNodeInfoCompat.ACTION_SET_SELECTION)
      setTextSelection(-1, -1)
    }
    assertEquals("", InsertionPoint.describe(service, unknown).toString())
    assertEquals("Is editing", InsertionPoint.editingState(service, unknown).toString())
  }

  @Test
  fun editTextStateDescriptionIncludesEditingAndInsertionPointWhenKeyboardActive() {
    val field = editField {
      text = "Hello world"
      isFocused = true
      setTextSelection(6, 6)
    }
    val editingGlobals =
      object : GlobalVariables(service, InputModeTracker(), CollectionState(), null) {
        override fun isKeyBoardActive(): Boolean = true
      }
    assertEquals(
      "Is editing, Insertion point before world",
      EditTextDescription.stateDescription(field, service, editingGlobals).toString(),
    )
  }

  @Test
  fun clickRuleSpeaksEditingAndInsertionPointWithoutSkippingDuplicate() {
    val rules = HashMap<Int, Function<HandleEventOptions, EventFeedback>>()
    EventTypeViewClickedFeedbackRule.addFeedbackRule(rules, service, globalVariables)
    val field = editField {
      text = "Hello"
      isFocused = true
      setTextSelection(5, 5)
    }
    val feedback = rules[Compositor.EVENT_TYPE_VIEW_CLICKED]!!.apply(HandleEventOptions().source(field))
    assertEquals("Is editing, Insertion point at end", feedback.ttsOutput().get().toString())
    assertFalse(feedback.ttsSkipDuplicate())
  }

  @Test
  fun viewFocusedRuleSuppressesSpeechForAccessibilityFocusedEditField() {
    val rules = HashMap<Int, Function<HandleEventOptions, EventFeedback>>()
    EventTypeViewFocusedFeedbackRule.addFeedbackRule(rules, globalVariables)
    val field = editField {
      text = "Hello"
      isFocused = true
      isAccessibilityFocused = true
    }
    val event =
      AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_FOCUSED).apply {
        text.add("Hello")
        shadowOf(this).setSourceNode(field.unwrap())
      }
    val feedback =
      rules[Compositor.EVENT_TYPE_VIEW_FOCUSED]!!.apply(
        HandleEventOptions().source(field).`object`(event)
      )
    assertEquals("", feedback.ttsOutput().get().toString())
  }
}
