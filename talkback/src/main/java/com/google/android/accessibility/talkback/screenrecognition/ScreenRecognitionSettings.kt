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

import android.content.SharedPreferences

/** Preferences and per-app enable state for Screen Recognition. */
object ScreenRecognitionSettings {
  const val PREF_ENABLED_APPS = "pref_screen_recognition_apps"
  const val PREF_MODE = "pref_screen_recognition_mode"
  const val PREF_MODEL_ID = "pref_screen_recognition_model"
  const val PREF_ICON_CLASSIFIER = "pref_screen_recognition_icon_classifier"
  const val PREF_PERIODIC_REFRESH = "pref_screen_recognition_periodic_refresh"
  const val PREF_DEBUG_OUTLINES = "pref_screen_recognition_debug_outlines"
  const val PREF_SLIDER_STEP = "pref_screen_recognition_slider_step"
  const val PREF_HINT_SHOWN = "pref_screen_recognition_model_hint_shown"

  const val MODE_FULL_VISUAL = "full_visual"
  const val MODE_HYBRID = "hybrid"

  const val STEP_FINE = "fine"
  const val STEP_NORMAL = "normal"
  const val STEP_COARSE = "coarse"

  const val STEP_FINE_PERCENT = 2f
  const val STEP_NORMAL_PERCENT = 8f
  const val STEP_COARSE_PERCENT = 20f

  @JvmStatic
  fun enabledApps(prefs: SharedPreferences): Set<String> =
    prefs.getStringSet(PREF_ENABLED_APPS, emptySet()).orEmpty().toSet()

  @JvmStatic
  fun isEnabledForApp(prefs: SharedPreferences, packageName: CharSequence?): Boolean =
    packageName != null && packageName.toString() in enabledApps(prefs)

  @JvmStatic
  fun setEnabledForApp(prefs: SharedPreferences, packageName: String, enabled: Boolean) {
    val current = enabledApps(prefs)
    val next = if (enabled) current + packageName else current - packageName
    prefs.edit().putStringSet(PREF_ENABLED_APPS, next).apply()
  }

  @JvmStatic
  fun toggleForApp(prefs: SharedPreferences, packageName: String): Boolean {
    val next = !isEnabledForApp(prefs, packageName)
    setEnabledForApp(prefs, packageName, next)
    return next
  }

  @JvmStatic
  fun mode(prefs: SharedPreferences): String =
    prefs.getString(PREF_MODE, MODE_FULL_VISUAL) ?: MODE_FULL_VISUAL

  @JvmStatic
  fun isHybrid(prefs: SharedPreferences): Boolean = mode(prefs) == MODE_HYBRID

  @JvmStatic
  fun modelId(prefs: SharedPreferences): String =
    prefs.getString(PREF_MODEL_ID, ScreenRecognitionModel.ID_AETHER_OMEGA)
      ?: ScreenRecognitionModel.ID_AETHER_OMEGA

  @JvmStatic
  fun useIconClassifier(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(PREF_ICON_CLASSIFIER, true)

  @JvmStatic
  fun periodicRefresh(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(PREF_PERIODIC_REFRESH, true)

  @JvmStatic
  fun debugOutlines(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(PREF_DEBUG_OUTLINES, false)

  @JvmStatic
  fun sliderStep(prefs: SharedPreferences): String =
    prefs.getString(PREF_SLIDER_STEP, STEP_NORMAL) ?: STEP_NORMAL

  @JvmStatic
  fun sliderStepPercent(step: String): Float =
    when (step) {
      STEP_FINE -> STEP_FINE_PERCENT
      STEP_COARSE -> STEP_COARSE_PERCENT
      else -> STEP_NORMAL_PERCENT
    }

  @JvmStatic
  fun nextSliderStep(current: String): String =
    when (current) {
      STEP_FINE -> STEP_NORMAL
      STEP_NORMAL -> STEP_COARSE
      else -> STEP_FINE
    }

  @JvmStatic
  fun setSliderStep(prefs: SharedPreferences, step: String) {
    prefs.edit().putString(PREF_SLIDER_STEP, step).apply()
  }
}
