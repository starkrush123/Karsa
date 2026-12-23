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

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import com.google.android.accessibility.utils.SharedPreferencesUtils

/** Shooting modes offered by the adjustable mode switcher in Karsa Camera. */
internal enum class CameraMode {
  SELFIE_GROUP,
  PORTRAIT,
  OBJECT_SCENE,
  DOCUMENT_SCAN,
  PRO_MANUAL,
  VIDEO,
}

internal enum class AutoCaptureMode {
  COUNTDOWN,
  INSTANT_HOLD,
  OFF,
}

internal enum class VolumeKeyAction {
  SHUTTER,
  ZOOM,
  SYSTEM,
}

internal enum class ZoomStepMode {
  SMART_LENSES,
  PHYSICAL_ONLY,
  FINE,
}

internal enum class VideoQualityOption {
  FHD_1080P,
  UHD_4K,
}

internal enum class ProcessingModeOption {
  AUTO,
  HDR,
  NIGHT,
  BOKEH,
  FACE_RETOUCH,
  NONE,
}

internal enum class FlashOption {
  AUTO,
  ON,
  OFF,
  SCREEN_FLASH,
}

internal enum class TimerOption(val seconds: Int) {
  OFF(0),
  THREE(3),
  FIVE(5),
  TEN(10),
}

internal enum class AspectRatioOption {
  AUTO,
  RATIO_4_3,
  RATIO_16_9,
  RATIO_4_5,
  RATIO_1_1,
  RATIO_FULL,
}

internal enum class VideoRecordingGuidanceMode {
  ADAPTIVE,
  HAPTICS_ONLY,
  ALWAYS_SPOKEN,
  OFF,
}

/** SharedPreferences keys and typed accessors for Karsa Camera settings. */
internal object KarsaCameraPrefs {
  const val KEY_LAUNCHER_ICON = "pref_karsa_camera_launcher_icon"
  const val KEY_SPOKEN_GUIDANCE = "pref_karsa_camera_spoken_guidance"
  const val KEY_GUIDANCE_TONES = "pref_karsa_camera_guidance_tones"
  const val KEY_GUIDANCE_HAPTICS = "pref_karsa_camera_guidance_haptics"
  const val KEY_AUTO_CAPTURE = "pref_karsa_camera_auto_capture"
  const val KEY_CHECK_EYES_POSE = "pref_karsa_camera_check_eyes_pose"
  const val KEY_ULTRA_HDR = "pref_karsa_camera_ultra_hdr"
  const val KEY_AUTO_LEVEL = "pref_karsa_camera_auto_level"
  const val KEY_QUALITY_WARNINGS = "pref_karsa_camera_quality_warnings"
  const val KEY_SMART_ENHANCE = "pref_karsa_camera_smart_enhance"
  const val KEY_ZOOM_STEP_MODE = "pref_karsa_camera_zoom_step_mode"
  const val KEY_VOLUME_KEYS = "pref_karsa_camera_volume_keys"
  const val KEY_VISUAL_GRID = "pref_karsa_camera_visual_grid"
  const val KEY_VIDEO_QUALITY = "pref_karsa_camera_video_quality"
  const val KEY_VIDEO_RECORDING_GUIDANCE = "pref_karsa_camera_video_recording_guidance"
  const val KEY_VIDEO_AUTO_RECORD = "pref_karsa_camera_video_auto_record"
  const val KEY_LAST_MODE = "pref_karsa_camera_last_mode"
  const val KEY_LAST_FACING_FRONT = "pref_karsa_camera_last_facing_front"
  const val KEY_FLASH_OPTION = "pref_karsa_camera_flash"
  const val KEY_PROCESSING_MODE = "pref_karsa_camera_processing_mode"
  const val KEY_TIMER_OPTION = "pref_karsa_camera_timer"
  const val KEY_ASPECT_RATIO = "pref_karsa_camera_aspect_ratio"
  const val KEY_PRO_RAW_JPEG = "pref_karsa_camera_pro_raw_jpeg"
  const val KEY_OBJECT_TARGET = "pref_karsa_camera_object_target"
  const val KEY_MODEL_MANAGE = "pref_karsa_camera_model_manage"
  const val KEY_OPEN_CAMERA = "pref_karsa_camera_open"

  fun prefs(context: Context): SharedPreferences = SharedPreferencesUtils.getSharedPreferences(context)

  fun spokenGuidance(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_SPOKEN_GUIDANCE, true)

  fun guidanceTones(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_GUIDANCE_TONES, true)

  fun guidanceHaptics(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_GUIDANCE_HAPTICS, true)

  fun autoCapture(prefs: SharedPreferences): AutoCaptureMode =
    enumByName(prefs.getString(KEY_AUTO_CAPTURE, null), AutoCaptureMode.COUNTDOWN)

  fun checkEyesAndPose(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_CHECK_EYES_POSE, true)

  fun ultraHdr(prefs: SharedPreferences): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
      prefs.getBoolean(KEY_ULTRA_HDR, true)

  fun autoLevel(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_AUTO_LEVEL, true)

  fun qualityWarnings(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_QUALITY_WARNINGS, true)

  fun smartEnhance(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_SMART_ENHANCE, true)

  fun zoomStepMode(prefs: SharedPreferences): ZoomStepMode =
    enumByName(prefs.getString(KEY_ZOOM_STEP_MODE, null), ZoomStepMode.SMART_LENSES)

  fun volumeKeyAction(prefs: SharedPreferences): VolumeKeyAction =
    enumByName(prefs.getString(KEY_VOLUME_KEYS, null), VolumeKeyAction.SHUTTER)

  fun visualGrid(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_VISUAL_GRID, true)

  fun videoQuality(prefs: SharedPreferences): VideoQualityOption =
    enumByName(prefs.getString(KEY_VIDEO_QUALITY, null), VideoQualityOption.FHD_1080P)

  fun videoRecordingGuidance(prefs: SharedPreferences): VideoRecordingGuidanceMode =
    enumByName(prefs.getString(KEY_VIDEO_RECORDING_GUIDANCE, null), VideoRecordingGuidanceMode.ADAPTIVE)

  fun videoAutoRecord(prefs: SharedPreferences): AutoCaptureMode =
    enumByName(prefs.getString(KEY_VIDEO_AUTO_RECORD, null), AutoCaptureMode.OFF)

  fun lastMode(prefs: SharedPreferences): CameraMode =
    enumByName(prefs.getString(KEY_LAST_MODE, null), CameraMode.SELFIE_GROUP)

  fun setLastMode(prefs: SharedPreferences, mode: CameraMode) {
    prefs.edit { putString(KEY_LAST_MODE, mode.name) }
  }

  fun lastFacingFront(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_LAST_FACING_FRONT, false)

  fun setLastFacingFront(prefs: SharedPreferences, front: Boolean) {
    prefs.edit { putBoolean(KEY_LAST_FACING_FRONT, front) }
  }

  fun flashOption(prefs: SharedPreferences): FlashOption =
    enumByName(prefs.getString(KEY_FLASH_OPTION, null), FlashOption.AUTO)

  fun setFlashOption(prefs: SharedPreferences, option: FlashOption) {
    prefs.edit { putString(KEY_FLASH_OPTION, option.name) }
  }

  fun processingMode(prefs: SharedPreferences): ProcessingModeOption =
    enumByName(prefs.getString(KEY_PROCESSING_MODE, null), ProcessingModeOption.AUTO)

  fun setProcessingMode(prefs: SharedPreferences, mode: ProcessingModeOption) {
    prefs.edit { putString(KEY_PROCESSING_MODE, mode.name) }
  }

  fun timerOption(prefs: SharedPreferences): TimerOption =
    enumByName(prefs.getString(KEY_TIMER_OPTION, null), TimerOption.OFF)

  fun setTimerOption(prefs: SharedPreferences, option: TimerOption) {
    prefs.edit { putString(KEY_TIMER_OPTION, option.name) }
  }

  fun aspectRatio(prefs: SharedPreferences): AspectRatioOption =
    enumByName(prefs.getString(KEY_ASPECT_RATIO, null), AspectRatioOption.AUTO)

  fun setAspectRatio(prefs: SharedPreferences, option: AspectRatioOption) {
    prefs.edit { putString(KEY_ASPECT_RATIO, option.name) }
  }

  fun proRawJpeg(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_PRO_RAW_JPEG, false)

  fun setProRawJpeg(prefs: SharedPreferences, enabled: Boolean) {
    prefs.edit { putBoolean(KEY_PRO_RAW_JPEG, enabled) }
  }

  fun objectTarget(prefs: SharedPreferences): String? =
    prefs.getString(KEY_OBJECT_TARGET, null)?.takeIf { it.isNotBlank() }

  fun setObjectTarget(prefs: SharedPreferences, label: String?) {
    prefs.edit {
      if (label.isNullOrBlank()) remove(KEY_OBJECT_TARGET) else putString(KEY_OBJECT_TARGET, label)
    }
  }

  private inline fun <reified T : Enum<T>> enumByName(value: String?, fallback: T): T {
    if (value == null) return fallback
    return enumValues<T>().firstOrNull { it.name == value } ?: fallback
  }
}
