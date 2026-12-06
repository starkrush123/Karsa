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

package com.google.android.accessibility.talkback.backup.cloud

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

/**
 * Local-only state for cloud backup. Kept in a separate preference file listed in
 * [com.google.android.accessibility.talkback.backup.SettingsBackup.SKIPPED_FILES] so restoring a
 * backup from another device does not overwrite this phone's slot ID or sync metadata.
 */
object CloudBackupPrefs {
  const val PREFS_NAME = "karsa_cloud_backup"

  private const val KEY_SLOT_ID = "slot_id"
  private const val KEY_AUTO_BACKUP = "auto_backup_enabled"
  private const val KEY_WIFI_ONLY = "wifi_only"
  private const val KEY_INCLUDE_SECRETS = "include_secrets"
  private const val KEY_LAST_HASH = "last_synced_hash"
  private const val KEY_LAST_SYNC_MS = "last_synced_at_ms"
  private const val KEY_LAST_UID = "last_synced_uid"

  private fun prefs(context: Context): SharedPreferences =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  /** Stable Firestore document ID for this installation's backup slot. */
  fun slotId(context: Context): String {
    val store = prefs(context)
    val existing = store.getString(KEY_SLOT_ID, null)
    if (!existing.isNullOrBlank()) return existing
    val created = "dev_" + UUID.randomUUID().toString().replace("-", "").take(20)
    store.edit().putString(KEY_SLOT_ID, created).apply()
    return created
  }

  fun isAutoBackupEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_BACKUP, true)

  fun setAutoBackupEnabled(context: Context, enabled: Boolean) {
    prefs(context).edit().putBoolean(KEY_AUTO_BACKUP, enabled).apply()
  }

  fun isWifiOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_WIFI_ONLY, false)

  fun setWifiOnly(context: Context, wifiOnly: Boolean) {
    prefs(context).edit().putBoolean(KEY_WIFI_ONLY, wifiOnly).apply()
  }

  fun includeSecrets(context: Context): Boolean = prefs(context).getBoolean(KEY_INCLUDE_SECRETS, false)

  fun setIncludeSecrets(context: Context, include: Boolean) {
    prefs(context).edit().putBoolean(KEY_INCLUDE_SECRETS, include).apply()
  }

  fun lastSyncedHash(context: Context): String? = prefs(context).getString(KEY_LAST_HASH, null)

  fun lastSyncedAtMs(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC_MS, 0L)

  fun lastSyncedUid(context: Context): String? = prefs(context).getString(KEY_LAST_UID, null)

  fun recordSync(context: Context, uid: String, hash: String, timestampMs: Long) {
    prefs(context)
      .edit()
      .putString(KEY_LAST_UID, uid)
      .putString(KEY_LAST_HASH, hash)
      .putLong(KEY_LAST_SYNC_MS, timestampMs)
      .apply()
  }

  fun clearSyncState(context: Context) {
    prefs(context)
      .edit()
      .remove(KEY_LAST_HASH)
      .remove(KEY_LAST_SYNC_MS)
      .remove(KEY_LAST_UID)
      .apply()
  }
}
