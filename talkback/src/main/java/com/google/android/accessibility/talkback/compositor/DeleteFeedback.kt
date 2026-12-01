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
import android.os.Bundle
import android.text.TextUtils
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.utils.VerbosityPreferences
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.SpannableUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech.SpeechParam
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import java.util.Locale

/**
 * Shared text-deletion speech and boundary helpers: speaks deleted text at a lower pitch without
 * saying "deleted" when pitch changes are enabled, and detects when nothing remains to delete.
 */
object DeleteFeedback {

  /** Pitch multiplier for deleted characters and words when pitch changes are enabled. */
  const val DELETED_PITCH = 0.75
  const val DELETED_PITCH_FLOAT = 0.75f

  // Gboard emits TYPE_VIEW_TEXT_CHANGED and TYPE_VIEW_CLICKED for the same Delete tap within a
  // few milliseconds; skip the boundary cue if a deletion event arrived for that tap.
  private const val RECENT_DELETE_WINDOW_MS = 250L

  @Volatile private var lastTextRemovedEventTimeMs: Long = Long.MIN_VALUE

  /** Records the event timestamp of an actual text deletion. */
  @JvmStatic
  fun recordTextRemoved(eventTimeMs: Long) {
    if (eventTimeMs > 0L) {
      lastTextRemovedEventTimeMs = eventTimeMs
    }
  }

  /** Returns whether a text deletion occurred for the same key press as [clickEventTimeMs]. */
  @JvmStatic
  fun wasTextRemovedNear(clickEventTimeMs: Long): Boolean {
    val last = lastTextRemovedEventTimeMs
    if (last == Long.MIN_VALUE || clickEventTimeMs <= 0L) {
      return false
    }
    val delta = clickEventTimeMs - last
    return delta in -50L..RECENT_DELETE_WINDOW_MS
  }

  /** Resets recorded deletion timestamps; intended for unit tests. */
  @JvmStatic
  fun resetForTesting() {
    lastTextRemovedEventTimeMs = Long.MIN_VALUE
  }

  private val DELETE_ID_EXACT_SUFFIXES =
    listOf(
      ":id/key_pos_del",
      ":id/key_delete",
      ":id/key_backspace",
      ":id/delete",
      ":id/backspace",
      ":id/del",
    )

  private val DELETE_ID_PARTS = listOf("key_pos_del", "delete_key", "backspace_key")

  /** Returns whether the user enabled pitch changes for deleted text. */
  @JvmStatic
  fun usesPitchChanges(context: Context): Boolean {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val res = context.resources
    return VerbosityPreferences.getPreferenceValueBool(
      prefs,
      res,
      res.getString(R.string.pref_intonation_key),
      res.getBoolean(R.bool.pref_intonation_default),
    )
  }

  /**
   * Returns [text] directly when [useIntonation] is true (relying on the lower pitch), or formats
   * it with the "deleted" template when pitch changes are off.
   */
  @JvmStatic
  fun formatDeletedText(
    context: Context,
    text: CharSequence,
    useIntonation: Boolean,
  ): CharSequence =
    if (useIntonation) {
      text
    } else {
      SpannableUtils.getSpannedFormattedString(context.getString(R.string.template_text_removed), text)
    }

  /** Returns the speech pitch multiplier for deleted text. */
  @JvmStatic
  fun deletedPitch(useIntonation: Boolean): Double = if (useIntonation) DELETED_PITCH else 1.0

  /** Builds speech feedback for deleted [text] with lower pitch when pitch changes are enabled. */
  @JvmStatic
  fun speechFeedback(context: Context, text: CharSequence, flags: Int): Feedback.Part.Builder {
    val useIntonation = usesPitchChanges(context)
    val spoken = formatDeletedText(context, text, useIntonation)
    val options =
      SpeakOptions.create()
        .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
        .setFlags(flags)
    if (useIntonation) {
      val params = Bundle()
      params.putFloat(SpeechParam.PITCH, DELETED_PITCH_FLOAT)
      options.setSpeechParams(params)
    }
    return Feedback.speech(spoken, options)
  }

  /**
   * Returns true when pressing Backspace in [node] cannot delete anything because the field is
   * empty or the cursor is already at index 0 with no selection.
   */
  @JvmStatic
  fun isAtDeleteStartBoundary(node: AccessibilityNodeInfoCompat?): Boolean {
    if (node == null || !AccessibilityNodeInfoUtils.isEditField(node)) {
      return false
    }
    if (node.isShowingHintText) {
      return true
    }
    val start = node.textSelectionStart
    val end = node.textSelectionEnd
    if (start == 0 && end == 0) {
      return true
    }
    if (start >= 0 && end >= 0 && (start > 0 || end > start)) {
      return false
    }
    val text = AccessibilityNodeInfoUtils.getNodeText(node)
    // Android can hide password text from accessibility; only treat it as empty if selection is 0.
    return !node.isPassword && TextUtils.isEmpty(text)
  }

  /**
   * Returns true when pressing Forward Delete in [node] cannot delete anything because the field is
   * empty or the cursor is already at the end of the text with no selection.
   */
  @JvmStatic
  fun isAtForwardDeleteEndBoundary(node: AccessibilityNodeInfoCompat?): Boolean {
    if (node == null || !AccessibilityNodeInfoUtils.isEditField(node)) {
      return false
    }
    if (node.isShowingHintText) {
      return true
    }
    val text = AccessibilityNodeInfoUtils.getNodeText(node)
    val start = node.textSelectionStart
    val end = node.textSelectionEnd
    if (TextUtils.isEmpty(text)) {
      return !node.isPassword || (start == 0 && end == 0)
    }
    return start >= 0 && start == end && end >= text!!.length
  }

  /** Returns whether [node] looks like the Backspace / Delete key of an on-screen keyboard. */
  @JvmStatic
  fun isSoftDeleteKey(context: Context, node: AccessibilityNodeInfoCompat?): Boolean {
    if (node == null || !AccessibilityNodeInfoUtils.isKeyboard(node)) {
      return false
    }
    val viewId = node.viewIdResourceName?.lowercase(Locale.ROOT)
    if (viewId != null) {
      if (DELETE_ID_EXACT_SUFFIXES.any { viewId.endsWith(it) }) {
        return true
      }
      if (DELETE_ID_PARTS.any { viewId.contains(it) }) {
        return true
      }
    }
    val label =
      (node.contentDescription ?: node.text)?.toString()?.trim()?.lowercase(Locale.ROOT)
        ?: return false
    if (label.isEmpty()) {
      return false
    }
    val localizedBackspace =
      context.getString(R.string.keycombo_key_backspace).trim().lowercase(Locale.ROOT)
    return label == "delete" ||
      label == "backspace" ||
      label == "hapus" ||
      label == localizedBackspace
  }
}
