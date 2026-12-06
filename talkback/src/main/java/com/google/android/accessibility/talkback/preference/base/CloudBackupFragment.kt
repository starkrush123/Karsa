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

import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.text.format.DateFormat
import android.text.format.Formatter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupPrefs
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupRepository
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupRepository.awaitTask
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupWorker
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.GoogleAuthProvider
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Manages Firebase cloud backup sign-in, manual/auto sync, and cross-device restore. */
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
    findPref(R.string.pref_cloud_backup_account_key)?.setOnPreferenceClickListener {
      val context = context ?: return@setOnPreferenceClickListener true
      if (CloudBackupRepository.currentUser(context) != null && !busy) {
        confirmSignOut()
      }
      true
    }
    findPref(R.string.pref_cloud_backup_google_signin_key)?.setOnPreferenceClickListener {
      if (!busy) startGoogleSignIn()
      true
    }
    findPref(R.string.pref_cloud_backup_email_signin_key)?.setOnPreferenceClickListener {
      if (!busy) showEmailSignInDialog()
      true
    }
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
    if (!configured) {
      accountPref?.summary = getString(R.string.cloud_backup_unavailable)
    } else if (signedIn) {
      val identity = user.email?.takeIf { it.isNotBlank() } ?: user.displayName ?: user.uid
      val lastSyncMs = CloudBackupPrefs.lastSyncedAtMs(context)
      val syncLine =
        if (lastSyncMs > 0L) {
          getString(R.string.cloud_backup_last_synced, formatTimestamp(context, lastSyncMs))
        } else {
          getString(R.string.cloud_backup_not_synced_yet)
        }
      accountPref?.summary =
        getString(R.string.cloud_backup_signed_in_summary, identity, syncLine)
    } else {
      accountPref?.summary = getString(R.string.cloud_backup_signed_out_summary)
    }

    findPref(R.string.pref_cloud_backup_google_signin_key)?.isVisible = configured && !signedIn
    findPref(R.string.pref_cloud_backup_email_signin_key)?.isVisible = configured && !signedIn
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

  private fun startGoogleSignIn() {
    val activity = activity ?: return
    val webClientId = resolveWebClientId(activity)
    if (webClientId.isNullOrBlank()) {
      toast(R.string.cloud_backup_google_signin_unavailable)
      return
    }
    setBusy(true)
    scope.launch {
      try {
        val option =
          GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val credentialManager = CredentialManager.create(activity)
        val result = credentialManager.getCredential(activity, request)
        val credential = result.credential
        if (
          credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
          val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
          val authResult =
            withContext(Dispatchers.IO) {
              FirebaseAuth.getInstance()
                .signInWithCredential(GoogleAuthProvider.getCredential(token, null))
                .awaitTask()
            }
          val uid = authResult.user?.uid
          onSignedIn(uid)
        } else {
          toast(R.string.cloud_backup_signin_failed)
        }
      } catch (_: GetCredentialCancellationException) {
        // User dismissed the Google account sheet.
      } catch (_: Throwable) {
        toast(R.string.cloud_backup_signin_failed)
      } finally {
        setBusy(false)
      }
    }
  }

  private fun showEmailSignInDialog() {
    val context = context ?: return
    val layout = dialogContainer(context)
    val emailInput =
      EditText(context).apply {
        hint = getString(R.string.cloud_backup_email_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
      }
    val passwordInput =
      EditText(context).apply {
        hint = getString(R.string.cloud_backup_password_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      }
    layout.addView(emailInput)
    layout.addView(passwordInput)

    AlertDialog.Builder(context)
      .setTitle(R.string.title_pref_cloud_backup_email_signin)
      .setView(layout)
      .setPositiveButton(R.string.cloud_backup_action_sign_in) { _, _ ->
        val email = emailInput.text?.toString()?.trim().orEmpty()
        val password = passwordInput.text?.toString().orEmpty()
        performEmailAuth(email, password, createAccount = false)
      }
      .setNeutralButton(R.string.cloud_backup_action_create_account) { _, _ ->
        val email = emailInput.text?.toString()?.trim().orEmpty()
        val password = passwordInput.text?.toString().orEmpty()
        performEmailAuth(email, password, createAccount = true)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun performEmailAuth(email: String, password: String, createAccount: Boolean) {
    if (email.isEmpty() || password.length < 6) {
      toast(R.string.cloud_backup_email_invalid_input)
      return
    }
    setBusy(true)
    scope.launch {
      try {
        val auth = FirebaseAuth.getInstance()
        val result =
          withContext(Dispatchers.IO) {
            if (createAccount) {
              auth.createUserWithEmailAndPassword(email, password).awaitTask()
            } else {
              auth.signInWithEmailAndPassword(email, password).awaitTask()
            }
          }
        onSignedIn(result.user?.uid)
      } catch (e: FirebaseAuthUserCollisionException) {
        toast(R.string.cloud_backup_email_already_exists)
      } catch (e: FirebaseAuthInvalidCredentialsException) {
        toast(R.string.cloud_backup_email_wrong_credentials)
      } catch (e: FirebaseAuthInvalidUserException) {
        toast(R.string.cloud_backup_email_wrong_credentials)
      } catch (_: Throwable) {
        toast(R.string.cloud_backup_signin_failed)
      } finally {
        setBusy(false)
      }
    }
  }

  /** Schedules daily sync and checks for existing cloud backups to offer immediate restore. */
  private suspend fun onSignedIn(uid: String?) {
    val context = context ?: return
    CloudBackupWorker.scheduleOrCancel(context)
    refreshUi()
    toast(R.string.cloud_backup_signed_in)
    if (uid.isNullOrBlank()) return

    val slots =
      try {
        withContext(Dispatchers.IO) { CloudBackupRepository.listSlots(uid) }
      } catch (_: Throwable) {
        emptyList()
      }
    if (slots.isNotEmpty() && isAdded) {
      showRestorePromptAfterSignIn(slots)
    }
  }

  private fun showRestorePromptAfterSignIn(slots: List<CloudBackupRepository.BackupSlot>) {
    val context = context ?: return
    if (slots.size == 1) {
      val slot = slots.first()
      val message =
        getString(
          R.string.cloud_backup_found_single_message,
          slot.deviceName,
          formatTimestamp(context, slot.updatedAtMs),
        )
      AlertDialog.Builder(context)
        .setTitle(R.string.cloud_backup_found_title)
        .setMessage(message)
        .setPositiveButton(R.string.cloud_backup_action_restore) { _, _ ->
          confirmAndRestoreSlot(slot)
        }
        .setNegativeButton(R.string.cloud_backup_action_not_now, null)
        .show()
    } else {
      AlertDialog.Builder(context)
        .setTitle(R.string.cloud_backup_found_title)
        .setMessage(getString(R.string.cloud_backup_found_multiple_message, slots.size))
        .setPositiveButton(R.string.cloud_backup_action_choose_backup) { _, _ ->
          showSlotPickerDialog(slots, forDelete = false)
        }
        .setNegativeButton(R.string.cloud_backup_action_not_now, null)
        .show()
    }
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
    val layout = dialogContainer(context)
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
        val chars = first.toCharArray()
        runUpload(uid, passphrase = chars)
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
        } catch (_: Throwable) {
          setBusy(false)
          toast(R.string.cloud_backup_load_list_failed)
          return@launch
        }
      setBusy(false)
      if (!isAdded) return@launch
      if (slots.isEmpty()) {
        toast(R.string.cloud_backup_empty)
      } else {
        showSlotPickerDialog(slots, forDelete)
      }
    }
  }

  private fun showSlotPickerDialog(
    slots: List<CloudBackupRepository.BackupSlot>,
    forDelete: Boolean,
  ) {
    val context = context ?: return
    val labels =
      slots
        .map { slot ->
          val date = formatTimestamp(context, slot.updatedAtMs)
          val size = Formatter.formatShortFileSize(context, slot.sizeBytes)
          if (slot.hasEncryptedSecrets) {
            getString(R.string.cloud_backup_slot_label_with_secrets, slot.deviceName, date, size)
          } else {
            getString(R.string.cloud_backup_slot_label, slot.deviceName, date, size)
          }
        }
        .toTypedArray()

    val titleRes =
      if (forDelete) R.string.title_pref_cloud_backup_manage else R.string.title_pref_cloud_backup_restore
    AlertDialog.Builder(context)
      .setTitle(titleRes)
      .setItems(labels) { _, which ->
        val selected = slots[which]
        if (forDelete) {
          confirmDeleteSlot(selected)
        } else {
          confirmAndRestoreSlot(selected)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun confirmAndRestoreSlot(slot: CloudBackupRepository.BackupSlot) {
    val context = context ?: return
    val user = CloudBackupRepository.currentUser(context) ?: return
    if (slot.hasEncryptedSecrets) {
      val layout = dialogContainer(context)
      val passphraseInput =
        EditText(context).apply {
          hint = getString(R.string.cloud_backup_passphrase_optional_hint)
          inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
      layout.addView(passphraseInput)
      AlertDialog.Builder(context)
        .setTitle(R.string.cloud_backup_restore_confirm_title)
        .setMessage(
          getString(
            R.string.cloud_backup_restore_confirm_secrets_message,
            slot.deviceName,
            formatTimestamp(context, slot.updatedAtMs),
          )
        )
        .setView(layout)
        .setPositiveButton(R.string.cloud_backup_action_restore) { _, _ ->
          val text = passphraseInput.text?.toString().orEmpty()
          val chars = if (text.isNotEmpty()) text.toCharArray() else null
          runRestore(user.uid, slot.slotId, chars)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    } else {
      AlertDialog.Builder(context)
        .setTitle(R.string.cloud_backup_restore_confirm_title)
        .setMessage(
          getString(
            R.string.cloud_backup_restore_confirm_message,
            slot.deviceName,
            formatTimestamp(context, slot.updatedAtMs),
          )
        )
        .setPositiveButton(R.string.cloud_backup_action_restore) { _, _ ->
          runRestore(user.uid, slot.slotId, passphrase = null)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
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
          } catch (_: Throwable) {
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

  private fun confirmSignOut() {
    val context = context ?: return
    AlertDialog.Builder(context)
      .setTitle(R.string.cloud_backup_signout_title)
      .setMessage(R.string.cloud_backup_signout_message)
      .setPositiveButton(R.string.cloud_backup_action_sign_out) { _, _ ->
        CloudBackupRepository.signOut(context)
        refreshUi()
        toast(R.string.cloud_backup_signed_out)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun resolveWebClientId(context: Context): String? {
    @Suppress("DiscouragedApi")
    val id = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
    return if (id != 0) context.getString(id) else null
  }

  private fun dialogContainer(context: Context): LinearLayout {
    val padding = (20 * context.resources.displayMetrics.density).toInt()
    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(padding, padding / 2, padding, 0)
    }
  }

  private fun formatTimestamp(context: Context, timeMs: Long): String {
    if (timeMs <= 0L) return ""
    val date = Date(timeMs)
    return "${DateFormat.getMediumDateFormat(context).format(date)} ${DateFormat.getTimeFormat(context).format(date)}"
  }

  private fun setBusy(value: Boolean) {
    busy = value
    findPref(R.string.pref_cloud_backup_now_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_backup_restore_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_backup_manage_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_backup_google_signin_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_backup_email_signin_key)?.isEnabled = !value
  }

  private fun findPref(keyResId: Int): Preference? = findPreference(getString(keyResId))

  private fun findSwitch(keyResId: Int): SwitchPreferenceCompat? = findPreference(getString(keyResId))

  private fun toast(messageResId: Int) {
    val appContext = context?.applicationContext ?: return
    Toast.makeText(appContext, messageResId, Toast.LENGTH_LONG).show()
  }
}
