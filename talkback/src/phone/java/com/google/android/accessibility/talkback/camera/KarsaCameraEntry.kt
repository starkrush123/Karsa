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

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.google.android.accessibility.utils.FormFactorUtils

/** Bridges shared Karsa code (menu, gestures, settings hub) to the phone-only Karsa Camera. */
object KarsaCameraEntry {
  private const val LAUNCHER_ALIAS = "com.google.android.accessibility.talkback.camera.KarsaCameraLauncher"

  @JvmStatic
  fun isSupported(context: Context): Boolean {
    if (FormFactorUtils.isAndroidWear() || FormFactorUtils.isAndroidTv()) return false
    val pm = context.packageManager
    return pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) ||
      pm.hasSystemFeature(PackageManager.FEATURE_CAMERA)
  }

  @JvmStatic
  fun open(context: Context) {
    if (!isSupported(context)) return
    context.startActivity(
      Intent(context, KarsaCameraActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    )
  }

  @JvmStatic
  fun isLauncherIconEnabled(context: Context): Boolean {
    val component = ComponentName(context, LAUNCHER_ALIAS)
    return when (context.packageManager.getComponentEnabledSetting(component)) {
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> false
      else -> true
    }
  }

  @JvmStatic
  fun setLauncherIconEnabled(context: Context, enabled: Boolean) {
    val component = ComponentName(context, LAUNCHER_ALIAS)
    val state =
      if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
      else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    context.packageManager.setComponentEnabledSetting(
      component,
      state,
      PackageManager.DONT_KILL_APP,
    )
  }

  @JvmStatic fun settingsFragmentClassName(): String = KarsaCameraSettingsFragment::class.java.name
}
