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

import android.os.Bundle
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.actor.ImageCaptioner
import com.google.android.accessibility.talkback.camera.KarsaCameraEntry
import com.google.android.accessibility.talkback.distribution.Distribution
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.PreferenceSettingsUtils
import com.google.android.accessibility.utils.SettingsUtils

/** Sub-screen for commands, gestures, keyboard shortcuts, volume keys, voice commands, and macros. */
class CommandsHubFragment : TalkbackBaseFragment(R.xml.commands_hub_preferences) {
  override fun getTitle(): CharSequence = getText(R.string.title_pref_commands)
}

/** Sub-screen for reading controls, Karsa menu, and custom menus. */
class MenusAndControlsFragment : TalkbackBaseFragment(R.xml.menus_and_controls_preferences) {
  override fun getTitle(): CharSequence = getText(R.string.title_pref_menus_and_controls)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    if (FormFactorUtils.isAndroidWear()) {
      // Watches keep the toggle list directly instead of the menu editor.
      findPreference<Preference>(getString(R.string.pref_category_manage_context_menu_key))
        ?.fragment = ContextMenuFragment::class.java.name
    }
  }
}

/** Sub-screen for navigation, touch, display, quick settings, and overview. */
class NavigationAndTouchFragment : TalkbackBaseFragment(R.xml.navigation_and_touch_preferences) {
  override fun getTitle(): CharSequence = getText(R.string.title_pref_navigation_and_touch)
}

/** Sub-screen for image and screen descriptions, AI services, translation, and custom labels. */
class RecognitionAndAiFragment : TalkbackBaseFragment(R.xml.recognition_and_ai_preferences) {
  override fun getTitle(): CharSequence = getText(R.string.title_pref_recognition_and_ai)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val context = context ?: return
    if (!SettingsUtils.allowLinksOutOfSettings(context)) {
      PreferenceSettingsUtils.hidePreference(
        context,
        preferenceScreen,
        R.string.pref_manage_labels_key,
      )
    }
    if (!ImageCaptioner.supportsImageCaption(context)) {
      PreferenceSettingsUtils.hidePreference(
        context,
        preferenceScreen,
        R.string.pref_auto_image_captioning_key,
      )
    }
    if (!KarsaCameraEntry.isSupported(context)) {
      findPreference<Preference>("pref_karsa_camera_screen")?.isVisible = false
    }
  }
}

/** Sub-screen for pause, backup, scripts, remote, updates, Shizuku/root, and developer settings. */
class SystemAndAdvancedFragment : TalkbackBaseFragment(R.xml.system_and_advanced_preferences) {
  override fun getTitle(): CharSequence = getText(R.string.title_pref_system_and_advanced)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val context = context ?: return
    if (Distribution.IS_PLAY) {
      // Google Play handles updates and Play builds exclude root mode.
      findPreference<Preference>("pref_updates_screen")?.isVisible = false
      findPreference<Preference>("pref_shizuku_root_screen")?.isVisible = false
    }
    if (FormFactorUtils.isAndroidWear()) {
      PreferenceSettingsUtils.hidePreference(
        context,
        preferenceScreen,
        R.string.pref_remote_screen_key,
      )
    }
  }
}
