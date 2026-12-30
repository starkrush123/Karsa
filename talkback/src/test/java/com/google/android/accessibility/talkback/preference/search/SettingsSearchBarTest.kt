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

package com.google.android.accessibility.talkback.preference.search

import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.compositor.CompositorUtils
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsSearchBarTest {

  @Test
  fun searchBarIgnoresSpanOnlyChangesAndFillsParentHeight() {
    val context = RuntimeEnvironment.getApplication()
    val listView = View(context)
    val calls = mutableListOf<String>()
    val bar =
      SettingsSearch.wrapWithSearchBar(
        context = context,
        listView = listView,
        hintRes = R.string.settings_search_hint,
        initialQuery = "",
        listener = { query, _ -> calls += query },
      )

    assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, bar.container.layoutParams.height)
    val field = findEditText(bar.container)!!
    assertTrue((field.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0)

    field.setText("speech")
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    assertEquals(listOf("speech"), calls)

    // Removing or adding a composing span without changing the string must not re-run search.
    val span = UnderlineSpan()
    field.text.setSpan(span, 0, field.text.length, Spanned.SPAN_COMPOSING)
    field.text.removeSpan(span)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    assertEquals(listOf("speech"), calls)

    // Appending the live Editable into a speech builder must not feed speech text back into search.
    val rawBuilder = SpannableStringBuilder()
    rawBuilder.append(field.editableText)
    rawBuilder.append(", edit box")
    CompositorUtils.joinCharSequences("Editing.", field.editableText, "edit box")
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    assertEquals(listOf("speech"), calls)
    assertEquals("speech", field.text.toString())

    bar.destroy()
  }

  @Test
  fun aiButtonVisibilityAndEmptySubmitWork() {
    val context = RuntimeEnvironment.getApplication()
    val asked = mutableListOf<String>()
    val bar =
      SettingsSearch.wrapWithSearchBar(
        context = context,
        listView = View(context),
        hintRes = R.string.settings_search_hint,
        initialQuery = "",
        listener = { _, _ -> },
        onAskAi = { asked += it },
        initialAiVisible = false,
        onEmptySubmit = { query ->
          asked += "submit:$query"
          true
        },
      )
    val aiButton = findAiButton(bar.container, context.getString(R.string.settings_assistant_ask_button))!!
    assertEquals(View.GONE, aiButton.visibility)

    bar.setAiButtonVisible(true)
    assertEquals(View.VISIBLE, aiButton.visibility)

    val field = findEditText(bar.container)!!
    field.setText("make speech slower")
    aiButton.performClick()
    assertEquals(listOf("make speech slower"), asked)

    field.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
    assertEquals(listOf("make speech slower", "submit:make speech slower"), asked)

    bar.destroy()
  }

  private fun findAiButton(view: View, description: String): ImageButton? {
    if (view is ImageButton && view.contentDescription == description) return view
    if (view is ViewGroup) {
      for (i in 0 until view.childCount) {
        findAiButton(view.getChildAt(i), description)?.let { return it }
      }
    }
    return null
  }

  private fun findEditText(view: View): EditText? {
    if (view is EditText) return view
    if (view is ViewGroup) {
      for (i in 0 until view.childCount) {
        findEditText(view.getChildAt(i))?.let { return it }
      }
    }
    return null
  }
}
