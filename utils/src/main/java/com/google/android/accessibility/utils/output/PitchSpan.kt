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

package com.google.android.accessibility.utils.output

import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils

/**
 * Marks a text segment to be spoken at a relative pitch multiplier (such as 0.85f for container
 * names and the default action label) when intonation pitch changes are enabled.
 */
class PitchSpan(@JvmField val pitch: Float) {
  companion object {
    /** Slightly lower pitch multiplier matching VoiceOver container and default-action cadence. */
    const val LOWER_PITCH = 0.85f

    /** Wraps non-empty [text] in a [PitchSpan] with [pitch], or returns it unchanged if empty. */
    @JvmStatic
    @JvmOverloads
    fun wrap(text: CharSequence?, pitch: Float = LOWER_PITCH): CharSequence {
      if (TextUtils.isEmpty(text)) {
        return text ?: ""
      }
      val spannable = SpannableString(text)
      spannable.setSpan(PitchSpan(pitch), 0, spannable.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      return spannable
    }
  }
}
