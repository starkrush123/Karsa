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
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.preference.PreferenceViewHolder
import com.google.android.accessibility.material.preference.AccessibilitySeekBarPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.output.LongNumberFormatter

/**
 * Slider for lowering speech rate on long numbers (0% = Off, 5% to 50% in 5% steps). Activating
 * the row opens a single-choice list with the same values.
 */
class NumberSpeechRatePreference
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null) :
  AccessibilitySeekBarPreference(context, attrs) {

  init {
    min = LongNumberFormatter.NUMBER_RATE_REDUCTION_MIN
    max = LongNumberFormatter.NUMBER_RATE_REDUCTION_MAX
    seekBarIncrement = LongNumberFormatter.NUMBER_RATE_REDUCTION_STEP
  }

  override fun isRowClickable(): Boolean = true

  override fun onBindViewHolder(holder: PreferenceViewHolder) {
    super.onBindViewHolder(holder)
    val seekBar = holder.findViewById(androidx.preference.R.id.seekbar) as? SeekBar ?: return
    describe(seekBar)
    ViewCompat.replaceAccessibilityAction(
      seekBar,
      AccessibilityActionCompat.ACTION_SCROLL_BACKWARD,
      null,
    ) { _, _ ->
      val current = LongNumberFormatter.snapRateReductionPercent(value)
      moveTo(seekBar, current - seekBarIncrement)
    }
    ViewCompat.replaceAccessibilityAction(
      seekBar,
      AccessibilityActionCompat.ACTION_SCROLL_FORWARD,
      null,
    ) { _, _ ->
      val current = LongNumberFormatter.snapRateReductionPercent(value)
      moveTo(seekBar, current + seekBarIncrement)
    }
  }

  override fun onRowClick() {
    val values = choiceValues()
    val entries = Array<CharSequence>(values.size) { index -> formatValue(context, values[index]) }
    val checkedIndex =
      values.indexOf(LongNumberFormatter.snapRateReductionPercent(value)).coerceAtLeast(0)
    AlertDialog.Builder(context)
      .setTitle(title)
      .setSingleChoiceItems(entries, checkedIndex) { dialog, which ->
        val chosen = values[which]
        if (chosen != value && callChangeListener(chosen)) {
          value = chosen
        }
        dialog.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun moveTo(seekBar: SeekBar, newValue: Int): Boolean {
    val snapped = LongNumberFormatter.snapRateReductionPercent(newValue)
    // Set via accessibility action so the preference persists the change and notifies listeners.
    val arguments = Bundle()
    arguments.putFloat(
      AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE,
      (snapped - min).toFloat(),
    )
    val moved =
      seekBar.performAccessibilityAction(android.R.id.accessibilityActionSetProgress, arguments)
    describe(seekBar)
    return moved
  }

  private fun describe(seekBar: SeekBar) {
    ViewCompat.setStateDescription(seekBar, formatValue(context, value))
  }

  companion object {
    @JvmStatic
    fun choiceValues(): IntArray {
      val min = LongNumberFormatter.NUMBER_RATE_REDUCTION_MIN
      val max = LongNumberFormatter.NUMBER_RATE_REDUCTION_MAX
      val step = LongNumberFormatter.NUMBER_RATE_REDUCTION_STEP
      return IntArray((max - min) / step + 1) { index -> min + index * step }
    }

    @JvmStatic
    fun formatValue(context: Context, percent: Int): String {
      val clamped = LongNumberFormatter.clampRateReductionPercent(percent)
      return if (clamped <= 0) {
        context.getString(R.string.value_off)
      } else {
        context.getString(R.string.tb_template_percent, clamped.toString())
      }
    }
  }
}
