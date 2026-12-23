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

package com.google.android.accessibility.talkback.camera

import android.app.AlertDialog
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment

/** Settings screen for Karsa Camera features, feedback, image processing, and object model. */
class KarsaCameraSettingsFragment : TalkbackBaseFragment(R.xml.karsa_camera_preferences) {
  private val handler = Handler(Looper.getMainLooper())

  override fun getTitle(): CharSequence = getText(R.string.karsa_camera_title)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val ctx = context ?: return

    findPreference<Preference>(KarsaCameraPrefs.KEY_OPEN_CAMERA)?.setOnPreferenceClickListener {
      KarsaCameraEntry.open(ctx)
      true
    }

    findPreference<SwitchPreferenceCompat>(KarsaCameraPrefs.KEY_LAUNCHER_ICON)?.let { pref ->
      pref.isChecked = KarsaCameraEntry.isLauncherIconEnabled(ctx)
      pref.setOnPreferenceChangeListener { _, newValue ->
        val enabled = newValue as? Boolean ?: return@setOnPreferenceChangeListener false
        KarsaCameraEntry.setLauncherIconEnabled(ctx, enabled)
        true
      }
    }

    // Ultra HDR output requires Android 14 (API 34) or higher.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      findPreference<Preference>(KarsaCameraPrefs.KEY_ULTRA_HDR)?.isVisible = false
    }

    updateModelPreference()
  }

  override fun onResume() {
    super.onResume()
    updateModelPreference()
  }

  override fun onDestroy() {
    handler.removeCallbacksAndMessages(null)
    super.onDestroy()
  }

  private fun updateModelPreference() {
    val ctx = context ?: return
    val pref = findPreference<Preference>(KarsaCameraPrefs.KEY_MODEL_MANAGE) ?: return
    val downloaded = ObjectModelManager.isDownloaded(ctx)
    pref.summary =
      when {
        ObjectModelManager.isDownloading() -> getString(R.string.karsa_camera_model_downloading, 0)
        downloaded -> getString(R.string.karsa_camera_model_ready)
        else -> getString(R.string.karsa_camera_model_not_downloaded)
      }
    pref.setOnPreferenceClickListener {
      if (ObjectModelManager.isDownloading()) return@setOnPreferenceClickListener true
      if (ObjectModelManager.isDownloaded(ctx)) {
        AlertDialog.Builder(ctx)
          .setTitle(R.string.karsa_camera_pref_model_title)
          .setMessage(R.string.karsa_camera_model_delete_confirm)
          .setPositiveButton(R.string.karsa_camera_viewer_delete) { _, _ ->
            ObjectModelManager.deleteModel(ctx)
            updateModelPreference()
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      } else {
        pref.summary = getString(R.string.karsa_camera_model_downloading, 0)
        ObjectModelManager.download(
          ctx,
          onProgress = { pct ->
            handler.post {
              if (isAdded) pref.summary = getString(R.string.karsa_camera_model_downloading, pct)
            }
          },
          onResult = { result ->
            handler.post {
              if (!isAdded) return@post
              pref.summary =
                if (result.isSuccess) getString(R.string.karsa_camera_model_ready)
                else getString(R.string.karsa_camera_model_download_failed)
            }
          },
        )
      }
      true
    }
  }
}
