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

package com.google.android.accessibility.talkback.recognition

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment

/** Dedicated settings screen for Live recognition, including headless mode and Ask defaults. */
class LiveRecognitionSettingsFragment : TalkbackBaseFragment(R.xml.live_recognition_preferences) {

  override fun getTitle(): CharSequence = getText(R.string.live_recognition_title)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val context = requireContext()

    findPreference<Preference>(KEY_OPEN)?.setOnPreferenceClickListener {
      startActivity(Intent(context, LiveRecognitionActivity::class.java))
      true
    }

    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) {
      findPreference<Preference>(LiveTorch.AUTO_PREF)?.isVisible = false
    }

    findPreference<EditTextPreference>(LiveRecognition.QUESTION_PREF)?.apply {
      updateQuestionSummary(this, text)
      setOnPreferenceChangeListener { pref, newValue ->
        val trimmed = (newValue as? String)?.trim().orEmpty()
        updateQuestionSummary(pref, trimmed)
        true
      }
    }
  }

  private fun updateQuestionSummary(preference: Preference, value: String?) {
    val trimmed = value?.trim().orEmpty()
    preference.summary =
      if (trimmed.isEmpty()) getString(R.string.live_recognition_ask_none) else trimmed
  }

  companion object {
    const val KEY_OPEN = "pref_live_recognition_open"
  }
}
