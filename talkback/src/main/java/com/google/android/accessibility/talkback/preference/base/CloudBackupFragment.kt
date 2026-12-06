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
import android.text.InputType
import android.util.Log
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupPrefs
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupRepository
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Manages cloud backup upload, restore, slot deletion, and automatic daily sync settings. */
class CloudBackupFragment : TalkbackBaseFragment(R.xml.cloud_backup_preferences) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var busy = false

  override fun getTitle(): CharSequence = getText(R.string.title_pref_cloud_backup)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    bindListeners()
    refreshUi()
  }

  override fun onResume() {
    super.onResume()
    refreshUi()
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  private fun bindListeners() {
    findPref(R.string.pref_cloud_backup_now_key)?.setOnPreferenceClickListener {
      if (!busy) startManualBackup()
      true
    }
    findPref(R.string.pref_cloud_backup_restore_key)?.setOnPreferenceClickListener {
      if (!busy) fetchSlotsAndShowPicker(forDelete = false)
      true
    }
    findPref(R.string.pref_cloud_backup_manage_key)?.setOnPreferenceClickListener {
      if (!busy) fetchSlotsAndShowPicker(forDelete = true)
      true
    }
    findSwitch(R.string.pref_cloud_backup_auto_key)?.setOnPreferenceChangeListener { _, value ->
      val context = context ?: return@setOnPreferenceChangeListener false
      val enabled = value as? Boolean ?: return@setOnPreferenceChangeListener false
      CloudBackupPrefs.setAutoBackupEnabled(context, enabled)
      CloudBackupWorker.scheduleOrCancel(context)
      true
    }
    findSwitch(R.string.pref_cloud_backup_wifi_only_key)?.setOnPreferenceChangeListener { _, value ->
      val context = context ?: return@setOnPreferenceChangeListener false
      val wifiOnly = value as? Boolean ?: return@setOnPreferenceChangeListener false
      CloudBackupPrefs.setWifiOnly(context, wifiOnly)
      CloudBackupWorker.scheduleOrCancel(context)
      true
    }
    findSwitch(R.string.pref_cloud_backup_include_secrets_key)?.setOnPreferenceChangeListener { _, value ->
      val context = context ?: return@setOnPreferenceChangeListener false
      val include = value as? Boolean ?: return@setOnPreferenceChangeListener false
      CloudBackupPrefs.setIncludeSecrets(context, include)
      true
    }
  }

  private fun refreshUi() {
    val context = context ?: return
    val configured = CloudBackupRepository.isFirebaseConfigured(context)
    val user = if (configured) CloudBackupRepository.currentUser(context) else null
    val signedIn = user != null

    val accountPref = findPref(R.string.pref_cloud_backup_account_key)
    accountPref?.isEnabled = configured
    if (!configured) {
      accountPref?.summary = getString(R.string.cloud_backup_unavailable)
    } else if (signedIn) {
      val identity = user.email?.takeIf { it.isNotBlank() } ?: user.displayName ?: user.uid
      val lastSyncMs = CloudBackupPrefs.lastSyncedAtMs(context)
      val syncLine =
        if (lastSyncMs > 0L) {
          getString(R.string.cloud_backup_last_synced, CloudBackupDialogs.formatTimestamp(context, lastSyncMs))
        } else {
          getString(R.string.cloud_backup_not_synced_yet)
        }
      accountPref?.summary =
        getString(R.string.cloud_backup_account_entry_signed_in, identity, syncLine)
    } else {
      accountPref?.summary = getString(R.string.cloud_backup_account_entry_signed_out)
    }

    findPref(R.string.pref_cloud_backup_now_key)?.isVisible = signedIn
    findPref(R.string.pref_cloud_backup_restore_key)?.isVisible = signedIn
    findPref(R.string.pref_cloud_backup_manage_key)?.isVisible = signedIn

    val autoSwitch = findSwitch(R.string.pref_cloud_backup_auto_key)
    autoSwitch?.isVisible = signedIn
    autoSwitch?.isChecked = CloudBackupPrefs.isAutoBackupEnabled(context)

    val wifiSwitch = findSwitch(R.string.pref_cloud_backup_wifi_only_key)
    wifiSwitch?.isVisible = signedIn
    wifiSwitch?.isChecked = CloudBackupPrefs.isWifiOnly(context)

    val secretsSwitch = findSwitch(R.string.pref_cloud_backup_include_secrets_key)
    secretsSwitch?.isVisible = signedIn
    secretsSwitch?.isChecked = CloudBackupPrefs.includeSecrets(context)
  }

  private fun startManualBackup() {
    val context = context ?: return
    val user = CloudBackupRepository.currentUser(context) ?: return
    if (CloudBackupPrefs.includeSecrets(context)) {
      promptPassphraseForBackup(user.uid)
    } else {
      runUpload(user.uid, passphrase = null)
    }
  }

  private fun promptPassphraseForBackup(uid: String) {
    val context = context ?: return
    val layout = CloudBackupDialogs.dialogContainer(context)
    val passphraseInput =
      EditText(context).apply {
        hint = getString(R.string.cloud_backup_passphrase_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      }
    val confirmInput =
      EditText(context).apply {
        hint = getString(R.string.cloud_backup_passphrase_confirm_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      }
    layout.addView(passphraseInput)
    layout.addView(confirmInput)

    AlertDialog.Builder(context)
      .setTitle(R.string.cloud_backup_passphrase_backup_title)
      .setMessage(R.string.cloud_backup_passphrase_backup_message)
      .setView(layout)
      .setPositiveButton(R.string.title_pref_cloud_backup_now) { _, _ ->
        val first = passphraseInput.text?.toString().orEmpty()
        val second = confirmInput.text?.toString().orEmpty()
        if (first.length < 6) {
          toast(R.string.cloud_backup_passphrase_too_short)
          return@setPositiveButton
        }
        if (first != second) {
          toast(R.string.cloud_backup_passphrase_mismatch)
          return@setPositiveButton
        }
        runUpload(uid, passphrase = first.toCharArray())
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun runUpload(uid: String, passphrase: CharArray?) {
    val appContext = context?.applicationContext ?: return
    setBusy(true)
    toast(R.string.cloud_backup_uploading)
    scope.launch {
      val result =
        try {
          withContext(Dispatchers.IO) {
            CloudBackupRepository.uploadBackup(appContext, uid, passphrase = passphrase, force = true)
          }
        } finally {
          passphrase?.fill('\u0000')
        }
      setBusy(false)
      refreshUi()
      when (result) {
        is CloudBackupRepository.UploadResult.Uploaded -> {
          val msg =
            if (result.secretsIncluded) {
              R.string.cloud_backup_upload_done_with_secrets
            } else {
              R.string.cloud_backup_upload_done
            }
          toast(msg)
        }
        CloudBackupRepository.UploadResult.UpToDate -> toast(R.string.cloud_backup_up_to_date)
        is CloudBackupRepository.UploadResult.PayloadTooLarge ->
          toast(R.string.cloud_backup_payload_too_large)
        is CloudBackupRepository.UploadResult.Error -> toast(R.string.cloud_backup_upload_failed)
      }
    }
  }

  private fun fetchSlotsAndShowPicker(forDelete: Boolean) {
    val context = context ?: return
    val user = CloudBackupRepository.currentUser(context) ?: return
    setBusy(true)
    scope.launch {
      val slots =
        try {
          withContext(Dispatchers.IO) { CloudBackupRepository.listSlots(user.uid) }
        } catch (e: Throwable) {
          Log.e(TAG, "Failed to list cloud backups", e)
          setBusy(false)
          toast(R.string.cloud_backup_load_list_failed)
          return@launch
        }
      setBusy(false)
      if (!isAdded) return@launch
      if (slots.isEmpty()) {
        toast(R.string.cloud_backup_empty)
      } else {
        CloudBackupDialogs.showSlotPickerDialog(context, slots, forDelete) { selected ->
          if (forDelete) {
            confirmDeleteSlot(selected)
          } else {
            confirmAndRestoreSlot(selected)
          }
        }
      }
    }
  }

  private fun confirmAndRestoreSlot(slot: CloudBackupRepository.BackupSlot) {
    val context = context ?: return
    val user = CloudBackupRepository.currentUser(context) ?: return
    CloudBackupDialogs.showRestoreConfirmation(context, slot) { passphrase ->
      runRestore(user.uid, slot.slotId, passphrase)
    }
  }

  private fun runRestore(uid: String, slotId: String, passphrase: CharArray?) {
    val appContext = context?.applicationContext ?: return
    setBusy(true)
    toast(R.string.cloud_backup_restoring)
    scope.launch {
      val result =
        try {
          withContext(Dispatchers.IO) {
            CloudBackupRepository.downloadAndRestore(appContext, uid, slotId, passphrase)
          }
        } finally {
          passphrase?.fill('\u0000')
        }
      setBusy(false)
      refreshUi()
      when (result) {
        is CloudBackupRepository.RestoreResult.Success -> {
          val msg =
            if (result.secretsRestored) {
              R.string.cloud_backup_restore_done_with_secrets
            } else {
              R.string.cloud_backup_restore_done
            }
          toast(msg)
        }
        CloudBackupRepository.RestoreResult.WrongPassphrase ->
          toast(R.string.cloud_backup_wrong_passphrase)
        CloudBackupRepository.RestoreResult.NotFound -> toast(R.string.cloud_backup_empty)
        is CloudBackupRepository.RestoreResult.Error -> toast(R.string.cloud_backup_restore_failed)
      }
    }
  }

  private fun confirmDeleteSlot(slot: CloudBackupRepository.BackupSlot) {
    val context = context ?: return
    val user = CloudBackupRepository.currentUser(context) ?: return
    AlertDialog.Builder(context)
      .setTitle(R.string.cloud_backup_delete_confirm_title)
      .setMessage(getString(R.string.cloud_backup_delete_confirm_message, slot.deviceName))
      .setPositiveButton(R.string.cloud_backup_action_delete) { _, _ ->
        setBusy(true)
        scope.launch {
          try {
            withContext(Dispatchers.IO) { CloudBackupRepository.deleteSlot(user.uid, slot.slotId) }
            if (slot.slotId == CloudBackupPrefs.slotId(context)) {
              CloudBackupPrefs.clearSyncState(context)
            }
            toast(R.string.cloud_backup_delete_done)
          } catch (e: Throwable) {
            Log.e(TAG, "Failed to delete cloud backup slot", e)
            toast(R.string.cloud_backup_delete_failed)
          } finally {
            setBusy(false)
            refreshUi()
          }
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun setBusy(value: Boolean) {
    busy = value
    findPref(R.string.pref_cloud_backup_now_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_backup_restore_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_backup_manage_key)?.isEnabled = !value
  }

  private fun findPref(keyResId: Int): Preference? = findPreference(getString(keyResId))

  private fun findSwitch(keyResId: Int): SwitchPreferenceCompat? = findPreference(getString(keyResId))

  private fun toast(messageResId: Int) {
    val appContext = context?.applicationContext ?: return
    Toast.makeText(appContext, messageResId, Toast.LENGTH_LONG).show()
  }

  companion object {
    private const val TAG = "CloudBackupFragment"
  }
}
