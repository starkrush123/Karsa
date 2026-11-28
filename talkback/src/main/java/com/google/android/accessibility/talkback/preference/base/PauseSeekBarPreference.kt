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

package com.google.android.accessibility.talkback.preference.base

import android.content.Context
import android.os.Bundle
import android.util.AttributeSet
import android.widget.SeekBar
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.preference.PreferenceViewHolder
import com.google.android.accessibility.material.preference.AccessibilitySeekBarPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.output.FailoverTextToSpeech

/**
 * A millisecond pause slider from 0 to 100 ms in 10 ms steps. Speaks "Off" at 0 ms and the
 * duration in milliseconds otherwise.
 */
class PauseSeekBarPreference
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null) :
  AccessibilitySeekBarPreference(context, attrs) {

  init {
    min = FailoverTextToSpeech.ITEM_PAUSE_MS_MIN
    max = FailoverTextToSpeech.ITEM_PAUSE_MS_MAX
    seekBarIncrement = FailoverTextToSpeech.ITEM_PAUSE_MS_STEP
  }

  override fun onBindViewHolder(holder: PreferenceViewHolder) {
    super.onBindViewHolder(holder)
    val seekBar = holder.findViewById(androidx.preference.R.id.seekbar) as? SeekBar ?: return
    describe(seekBar)
    ViewCompat.replaceAccessibilityAction(
      seekBar,
      AccessibilityActionCompat.ACTION_SCROLL_BACKWARD,
      null,
    ) { _, _ ->
      moveTo(seekBar, value - seekBarIncrement)
    }
    ViewCompat.replaceAccessibilityAction(
      seekBar,
      AccessibilityActionCompat.ACTION_SCROLL_FORWARD,
      null,
    ) { _, _ ->
      moveTo(seekBar, value + seekBarIncrement)
    }
  }

  private fun moveTo(seekBar: SeekBar, newValue: Int): Boolean {
    // Set via accessibility action so the preference persists the change and notifies listeners.
    val arguments = Bundle()
    arguments.putFloat(
      AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE,
      (newValue.coerceIn(min, max) - min).toFloat(),
    )
    val moved =
      seekBar.performAccessibilityAction(android.R.id.accessibilityActionSetProgress, arguments)
    describe(seekBar)
    return moved
  }

  private fun describe(seekBar: SeekBar) {
    val label =
      if (value <= 0) {
        context.getString(R.string.value_item_pause_off)
      } else {
        context.getString(R.string.template_milliseconds, value)
      }
    ViewCompat.setStateDescription(seekBar, label)
  }
}
