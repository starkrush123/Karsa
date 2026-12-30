/*
 * Copyright 2026 Backtalk contributors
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

package com.google.android.accessibility.talkback.soundthemes

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.output.FeedbackController
import com.google.android.libraries.accessibility.utils.device.ScreenUtils

object SpatialAudio {
  // New boolean key avoids ClassCastException against legacy string values under PREF_3D.
  const val PREF_3D = "pref_spatial_audio_3d_enabled"
  const val LEGACY_PREF_3D = "pref_control_sounds_3d"
  const val PREF_3D_MIGRATED_OFF = "pref_spatial_audio_3d_migrated_off"

  @JvmStatic
  fun isEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_3D, false)

  @JvmStatic
  fun spatialMode(prefs: SharedPreferences): Int =
    if (isEnabled(prefs)) FeedbackController.SPATIAL_3D else FeedbackController.SPATIAL_OFF

  /** Forces 3D audio off once on update and drops the legacy per-theme list key. */
  @JvmStatic
  fun migrateDefaultOff(prefs: SharedPreferences) {
    if (prefs.getBoolean(PREF_3D_MIGRATED_OFF, false)) return
    prefs
      .edit()
      .remove(LEGACY_PREF_3D)
      .putBoolean(PREF_3D, false)
      .putBoolean(PREF_3D_MIGRATED_OFF, true)
      .apply()
  }

  /**
   * Returns where the middle of [node] is, as fractions of the screen from its left and top
   * edges, or null if the node has no place on the screen.
   */
  @JvmStatic
  fun screenPosition(node: AccessibilityNodeInfoCompat, context: Context): FloatArray? {
    val bounds = Rect()
    node.getBoundsInScreen(bounds)
    val screen = ScreenUtils.getRealScreenSize(context)
    if (bounds.isEmpty || screen.x <= 0 || screen.y <= 0) return null
    return floatArrayOf(
      (bounds.exactCenterX() / screen.x).coerceIn(0f, 1f),
      (bounds.exactCenterY() / screen.y).coerceIn(0f, 1f),
    )
  }
}
