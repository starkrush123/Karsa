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

import android.content.Context
import android.text.TextUtils
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.compositor.CompositorUtils
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.output.SpeechCleanupUtils

/** Formats VoiceOver-style editing and insertion point announcements for text fields. */
object InsertionPoint {
  private const val MAX_WORD_LENGTH = 64

  /** Returns "Is editing" joined with the cursor's insertion point description when available. */
  @JvmStatic
  fun editingState(context: Context, node: AccessibilityNodeInfoCompat): CharSequence {
    val parts = ArrayList<CharSequence>(2)
    parts.add(context.getString(R.string.value_edit_box_editing))
    val position = describe(context, node)
    if (!TextUtils.isEmpty(position)) {
      parts.add(position)
    }
    return CompositorUtils.joinCharSequences(parts, CompositorUtils.getSeparator(), true)
  }

  /**
   * Describes the cursor position in [node] as start, end, before the next word or character, or
   * character position for password fields. Returns empty when selection is unknown on non-empty
   * text.
   */
  @JvmStatic
  fun describe(context: Context, node: AccessibilityNodeInfoCompat): CharSequence {
    val text = node.text
    val hintText = node.hintText
    // Some custom text fields expose placeholder text without setting isShowingHintText.
    if (
      TextUtils.isEmpty(text) ||
        node.isShowingHintText ||
        (!TextUtils.isEmpty(hintText) && TextUtils.equals(text, hintText))
    ) {
      return context.getString(R.string.value_insertion_point_at_start)
    }
    val start = node.textSelectionStart
    val end = node.textSelectionEnd
    if (start < 0 || end < 0) {
      // Empty fields omit ACTION_SET_SELECTION even when placeholder text is exposed in node.text.
      return if (AccessibilityNodeInfoUtils.isEmptyEditTextRegardlessOfHint(node)) {
        context.getString(R.string.value_insertion_point_at_start)
      } else {
        ""
      }
    }
    val length = text!!.length
    val offset = end.coerceIn(0, length)
    if (offset == 0) {
      return context.getString(R.string.value_insertion_point_at_start)
    }
    if (offset >= length) {
      return context.getString(R.string.value_insertion_point_at_end)
    }
    if (node.isPassword) {
      // Never speak characters from a password field.
      return context.getString(R.string.template_insertion_point_at_character, offset + 1, length)
    }
    val target = targetAt(context, text, offset)
    return if (TextUtils.isEmpty(target)) {
      ""
    } else {
      context.getString(R.string.template_insertion_point_before, target)
    }
  }

  private fun targetAt(context: Context, text: CharSequence, offset: Int): CharSequence {
    val current = text[offset]
    if (Character.isLetterOrDigit(current) && !Character.isLetterOrDigit(text[offset - 1])) {
      var wordEnd = offset + 1
      val limit = minOf(text.length, offset + MAX_WORD_LENGTH)
      while (wordEnd < limit && Character.isLetterOrDigit(text[wordEnd])) {
        wordEnd++
      }
      return text.subSequence(offset, wordEnd)
    }
    val codePoint = Character.codePointAt(text, offset)
    val end = minOf(text.length, offset + Character.charCount(codePoint))
    val raw = text.subSequence(offset, end)
    val cleaned = SpeechCleanupUtils.cleanUp(context, raw)
    return if (TextUtils.isEmpty(cleaned)) raw else cleaned
  }
}
