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

package com.google.android.accessibility.talkback.backup

import android.content.Context
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Compatibility layer so backups, item files, and local preferences from upstream SandFly import
 * into Karsa without losing settings.
 */
object LegacySettingsCompat {
  const val LEGACY_SETTINGS_FORMAT = "sandfly-settings"
  const val LEGACY_ITEMS_FORMAT = "sandfly-items"
  const val LEGACY_PRO_PREFS = "sandfly_ai"
  const val LEGACY_KEYMAP_KEY_FIELD = "sandFlyKey"

  private const val MIGRATION_FLAG = "pref_karsa_legacy_keys_migrated"
  private const val LEGACY_TURN_OFF_COMMAND = "TURN_OFF_SANDFLY"
  private const val KARSA_TURN_OFF_COMMAND = "TURN_OFF_KARSA"

  private val LEGACY_KEY_RE = Regex("sandfly", RegexOption.IGNORE_CASE)
  private val LEGACY_KEY_MODIFIER_RE = Regex("(?i)\\bsandfly\\+")

  private val LAYOUT_OR_KEYMAP_KEYS =
    setOf("pref_gesture_layout", "pref_select_keymap_key", "pref_keymap")

  private val STRUCTURED_COMMAND_KEYS =
    setOf(
      "pref_karsa_menu_tree",
      "pref_karsa_menu_order",
      "pref_gesture_profiles",
      "pref_app_gestures",
      "pref_macros",
      "pref_custom_menus",
    )

  /** Returns whether [format] is a Karsa or legacy SandFly settings backup format. */
  fun isSettingsFormat(format: String): Boolean =
    format == SettingsBackup.FORMAT || format == LEGACY_SETTINGS_FORMAT

  /** Returns whether [format] is a Karsa or legacy SandFly items file format. */
  fun isItemsFormat(format: String): Boolean =
    format == ItemFiles.FORMAT || format == LEGACY_ITEMS_FORMAT

  /** Maps a legacy SandFly preference key to its Karsa key. */
  fun normalizePrefKey(key: String): String {
    if (!LEGACY_KEY_RE.containsMatchIn(key)) return key
    return key
      .replace("SANDFLY", "KARSA")
      .replace("SandFly", "Karsa")
      .replace("Sandfly", "Karsa")
      .replace("sandFly", "karsa")
      .replace("sandfly", "karsa")
  }

  /** Maps a legacy SandFly command value to its Karsa equivalent. */
  fun normalizeCommand(value: String): String =
    if (value == LEGACY_TURN_OFF_COMMAND) KARSA_TURN_OFF_COMMAND else value

  /** Maps a legacy SandFly modifier prefix in keyboard shortcut text to Karsa. */
  fun normalizeKeyText(keysText: String): String =
    LEGACY_KEY_MODIFIER_RE.replace(keysText, "Karsa+")

  /** Maps known legacy SandFly preference values to Karsa values for [normalizedKey]. */
  fun normalizePrefValue(normalizedKey: String, value: Any): Any =
    when (value) {
      is String -> normalizeStringValue(normalizedKey, value)
      is Set<*> -> value.map { item -> if (item is String) normalizeStringValue(normalizedKey, item) else item }.toSet()
      else -> value
    }

  private fun normalizeStringValue(normalizedKey: String, value: String): String {
    if (value == LEGACY_TURN_OFF_COMMAND) return KARSA_TURN_OFF_COMMAND
    if (value == "sandfly" && (normalizedKey in LAYOUT_OR_KEYMAP_KEYS || normalizedKey.endsWith("_menu"))) {
      return "karsa"
    }
    if (value == "sandfly_notification") return "karsa_notification"
    if (value == "sandfly_notification_pattern") return "karsa_notification_pattern"
    if (normalizedKey in STRUCTURED_COMMAND_KEYS) {
      return value
        .replace(LEGACY_TURN_OFF_COMMAND, KARSA_TURN_OFF_COMMAND)
        .replace("turn_off_sandfly", "turn_off_karsa")
    }
    return value
  }

  /**
   * Migrates any pre-rebrand SandFly preference keys already stored in this app's default
   * preferences, once, without overwriting keys Karsa has already written.
   */
  @JvmStatic
  fun migrateLocalPrefsIfNeeded(context: Context) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    if (prefs.getBoolean(MIGRATION_FLAG, false)) return
    val all = prefs.all
    val editor = prefs.edit()
    for ((rawKey, rawValue) in all) {
      if (rawValue == null) continue
      val targetKey = normalizePrefKey(rawKey)
      val targetValue = normalizePrefValue(targetKey, rawValue)
      if (targetKey == rawKey && targetValue == rawValue) continue
      if (targetKey != rawKey && all.containsKey(targetKey)) {
        editor.remove(rawKey)
        continue
      }
      @Suppress("UNCHECKED_CAST")
      when (targetValue) {
        is Boolean -> editor.putBoolean(targetKey, targetValue)
        is Int -> editor.putInt(targetKey, targetValue)
        is Long -> editor.putLong(targetKey, targetValue)
        is Float -> editor.putFloat(targetKey, targetValue)
        is String -> editor.putString(targetKey, targetValue)
        is Set<*> -> editor.putStringSet(targetKey, targetValue as Set<String>)
      }
      if (targetKey != rawKey) {
        editor.remove(rawKey)
      }
    }
    editor.putBoolean(MIGRATION_FLAG, true).apply()
  }
}
