/*
 * Copyright 2026 SandFly contributors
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

package com.google.android.accessibility.utils.widget

import android.content.Context
import android.provider.Settings
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.appcompat.R
import com.google.android.accessibility.utils.StringBuilderUtils
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyboardSafeEditTextTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  private fun useKeyboard(packageName: String) {
    Settings.Secure.putString(
      context.contentResolver,
      Settings.Secure.DEFAULT_INPUT_METHOD,
      "$packageName/.Keyboard",
    )
  }

  private fun connectionIsWrapped(): Boolean {
    context.setTheme(R.style.Theme_AppCompat)
    val field = KeyboardSafeEditText(context)
    val connection = field.onCreateInputConnection(EditorInfo())!!
    return Proxy.isProxyClass(connection.javaClass)
  }

  @Test
  fun autofillIsOff() {
    context.setTheme(R.style.Theme_AppCompat)
    val field = KeyboardSafeEditText(context)
    assertEquals(View.AUTOFILL_TYPE_NONE, field.autofillType)
    assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, field.importantForAutofill)
  }

  @Test
  fun anotherAppsKeyboardGoesThroughKeyboardCalls() {
    useKeyboard("com.example.keyboard")
    assertFalse(KeyboardSafeEditText.isOwnKeyboard(context))
    assertTrue(connectionIsWrapped())
  }

  @Test
  fun theAppsOwnKeyboardGetsTheFieldsConnection() {
    useKeyboard(context.packageName)
    assertTrue(KeyboardSafeEditText.isOwnKeyboard(context))
    assertFalse(connectionIsWrapped())
  }

  @Test
  fun accessibilityNodeAndEventTextDoNotLeakTextWatchers() {
    context.setTheme(R.style.Theme_AppCompat)
    val field = KeyboardSafeEditText(context)
    field.setText("speech")
    val seen = mutableListOf<String>()
    field.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

        override fun afterTextChanged(s: Editable?) {
          seen += s?.toString().orEmpty()
        }
      }
    )

    val info = AccessibilityNodeInfo.obtain()
    field.onInitializeAccessibilityNodeInfo(info)
    SpannableStringBuilder().append(info.text).append(", edit box")

    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
    field.onPopulateAccessibilityEvent(event)
    val eventBuilder = SpannableStringBuilder()
    for (item in event.text) {
      eventBuilder.append(item)
    }
    eventBuilder.append(", edit box")

    assertEquals(emptyList<String>(), seen)
  }

  @Test
  fun stringBuilderUtilsDoesNotFirePlainEditTextWatchers() {
    context.setTheme(R.style.Theme_AppCompat)
    val field = EditText(context)
    field.setText("speech")
    val seen = mutableListOf<String>()
    field.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

        override fun afterTextChanged(s: Editable?) {
          seen += s?.toString().orEmpty()
        }
      }
    )

    val joined = StringBuilderUtils.appendWithSeparator(null, field.editableText, "edit box")
    assertEquals("speech, edit box", joined.toString())
    assertEquals(emptyList<String>(), seen)
  }
}
