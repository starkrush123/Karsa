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

package com.google.android.accessibility.talkback.screenrecognition

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles
import com.google.android.accessibility.talkback.preference.base.AdvancedSettingFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils

/** Settings screen for Screen Recognition modes, downloadable ONNX models, and enabled apps. */
class ScreenRecognitionFragment :
  AdvancedSettingFragment(R.xml.screen_recognition_preferences, R.string.screen_recognition_title) {

  private lateinit var modelManager: ScreenRecognitionModelManager
  private val modelListener: () -> Unit = { if (isAdded) refreshDynamicSections() }

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    modelManager = ScreenRecognitionModelManager.get(requireContext())
    refreshDynamicSections()
  }

  override fun onStart() {
    super.onStart()
    modelManager.addListener(modelListener)
    refreshDynamicSections()
  }

  override fun onStop() {
    modelManager.removeListener(modelListener)
    super.onStop()
  }

  private fun refreshDynamicSections() {
    val modelsCategory = findPreference<PreferenceCategory>("pref_screen_recognition_models_cat")
    if (modelsCategory != null) {
      populateModels(modelsCategory)
    }
    val appsCategory = findPreference<PreferenceCategory>("pref_screen_recognition_apps_cat")
    if (appsCategory != null) {
      populateApps(appsCategory)
    }
  }

  private fun populateModels(category: PreferenceCategory) {
    category.removeAll()
    val context = requireContext()
    val state = modelManager.state
    for (model in ScreenRecognitionModel.all) {
      val installed = modelManager.store.isInstalled(model)
      val titleRes =
        when (model.id) {
          ScreenRecognitionModel.ID_AETHER_OMEGA -> R.string.screen_recognition_model_omega
          ScreenRecognitionModel.ID_AETHER_FAST -> R.string.screen_recognition_model_fast
          else -> R.string.screen_recognition_model_dekho
        }
      val sizeMb = (model.displaySizeBytes / (1024.0 * 1024.0)).toInt().coerceAtLeast(1)
      val summary =
        when {
          state is ScreenRecognitionModelManager.State.Downloading && state.model == model -> {
            val pct =
              if (state.totalBytes > 0) (state.bytesDownloaded * 100 / state.totalBytes).toInt()
              else 0
            getString(R.string.screen_recognition_model_downloading, pct)
          }
          state is ScreenRecognitionModelManager.State.Failed && state.model == model -> {
            failureText(state.failure)
          }
          installed -> getString(R.string.screen_recognition_model_installed, sizeMb)
          else -> getString(R.string.screen_recognition_model_not_installed, sizeMb)
        }
      category.addPreference(
        Preference(context).apply {
          key = "sr_model_${model.id}"
          setTitle(titleRes)
          this.summary = summary
          isPersistent = false
          isIconSpaceReserved = false
          setOnPreferenceClickListener {
            val cur = modelManager.state
            when {
              cur is ScreenRecognitionModelManager.State.Downloading && cur.model == model ->
                modelManager.cancel()
              modelManager.store.isInstalled(model) -> modelManager.delete(model)
              else -> modelManager.download(model)
            }
            true
          }
        }
      )
    }
  }

  private fun populateApps(category: PreferenceCategory) {
    category.removeAll()
    val context = requireContext()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val apps = ScreenRecognitionSettings.enabledApps(prefs).sorted()
    if (apps.isEmpty()) {
      category.addPreference(
        Preference(context).apply {
          key = "sr_apps_empty"
          setTitle(R.string.screen_recognition_apps_empty)
          isPersistent = false
          isSelectable = false
          isIconSpaceReserved = false
        }
      )
      return
    }
    for (pkg in apps) {
      category.addPreference(
        SwitchPreferenceCompat(context).apply {
          key = "sr_app_$pkg"
          title = appLabel(pkg)
          summary = pkg
          isPersistent = false
          isChecked = true
          isIconSpaceReserved = false
          setOnPreferenceChangeListener { _, newValue ->
            ScreenRecognitionSettings.setEnabledForApp(prefs, pkg, newValue == true)
            refreshDynamicSections()
            true
          }
        }
      )
    }
  }

  private fun failureText(failure: ModelFiles.Failure): String =
    when (failure) {
      ModelFiles.Failure.LOW_SPACE -> getString(R.string.screen_recognition_error_low_space)
      ModelFiles.Failure.HASH_MISMATCH,
      ModelFiles.Failure.SIZE_MISMATCH -> getString(R.string.screen_recognition_error_verify)
      ModelFiles.Failure.STORAGE -> getString(R.string.screen_recognition_error_storage)
      else -> getString(R.string.screen_recognition_error_network)
    }

  private fun appLabel(pkg: String): String {
    val pm = requireContext().packageManager
    return try {
      val info =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        } else {
          @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, 0)
        }
      pm.getApplicationLabel(info).toString()
    } catch (_: Throwable) {
      pkg
    }
  }
}
