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
import android.content.MutableContextWrapper
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupPrefs
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupRepository
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupRepository.awaitTask
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupWorker
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Dedicated cloud account management screen: sign in, sign up, password reset, sign out, delete. */
class CloudAccountFragment : TalkbackBaseFragment(R.xml.cloud_account_preferences) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var busy = false

  override fun getTitle(): CharSequence = getText(R.string.title_pref_cloud_backup_account)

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
    findPref(R.string.pref_cloud_backup_google_signin_key)?.setOnPreferenceClickListener {
      if (!busy) startGoogleSignIn()
      true
    }
    findPref(R.string.pref_cloud_backup_email_signin_key)?.setOnPreferenceClickListener {
      if (!busy) showEmailSignInDialog()
      true
    }
    findPref(R.string.pref_cloud_account_email_signup_key)?.setOnPreferenceClickListener {
      if (!busy) showEmailSignUpDialog()
      true
    }
    findPref(R.string.pref_cloud_account_reset_password_key)?.setOnPreferenceClickListener {
      if (!busy) confirmSendPasswordReset()
      true
    }
    findPref(R.string.pref_cloud_account_sign_out_key)?.setOnPreferenceClickListener {
      if (!busy) confirmSignOut()
      true
    }
    findPref(R.string.pref_cloud_account_delete_key)?.setOnPreferenceClickListener {
      if (!busy) confirmDeleteAccount()
      true
    }
  }

  private fun refreshUi() {
    val context = context ?: return
    val configured = CloudBackupRepository.isFirebaseConfigured(context)
    val user = if (configured) CloudBackupRepository.currentUser(context) else null
    val signedIn = user != null

    val statusPref = findPref(R.string.pref_cloud_account_status_key)
    if (!configured) {
      statusPref?.summary = getString(R.string.cloud_backup_unavailable)
    } else if (signedIn) {
      val identity = user.email?.takeIf { it.isNotBlank() } ?: user.displayName ?: user.uid
      val providerLabel =
        when {
          CloudBackupRepository.isGoogleProvider(user) -> getString(R.string.cloud_account_provider_google)
          CloudBackupRepository.isPasswordProvider(user) -> getString(R.string.cloud_account_provider_email)
          else -> getString(R.string.cloud_account_provider_other)
        }
      val lastSyncMs = CloudBackupPrefs.lastSyncedAtMs(context)
      val syncLine =
        if (lastSyncMs > 0L) {
          getString(R.string.cloud_backup_last_synced, CloudBackupDialogs.formatTimestamp(context, lastSyncMs))
        } else {
          getString(R.string.cloud_backup_not_synced_yet)
        }
      statusPref?.summary =
        getString(R.string.cloud_account_signed_in_details, identity, providerLabel, syncLine)
    } else {
      statusPref?.summary = getString(R.string.cloud_backup_signed_out_summary)
    }

    findPref(R.string.pref_cloud_backup_google_signin_key)?.isVisible = configured && !signedIn
    findPref(R.string.pref_cloud_backup_email_signin_key)?.isVisible = configured && !signedIn
    findPref(R.string.pref_cloud_account_email_signup_key)?.isVisible = configured && !signedIn
    findPref(R.string.pref_cloud_account_reset_password_key)?.isVisible =
      signedIn && CloudBackupRepository.isPasswordProvider(user) && !user.email.isNullOrBlank()
    findPref(R.string.pref_cloud_account_sign_out_key)?.isVisible = signedIn
    findPref(R.string.pref_cloud_account_delete_key)?.isVisible = signedIn
  }

  private fun startGoogleSignIn() {
    val activity = activity ?: return
    val webClientId = CloudBackupRepository.resolveWebClientId(activity)
    if (webClientId == null) {
      Log.e(TAG, "default_web_client_id resource missing; cannot start Google Sign-In")
      toast(R.string.cloud_backup_google_signin_unavailable)
      return
    }
    setBusy(true)
    scope.launch {
      try {
        val idToken = requestGoogleIdToken(activity, webClientId)
        val authResult =
          withContext(Dispatchers.IO) {
            FirebaseAuth.getInstance()
              .signInWithCredential(GoogleAuthProvider.getCredential(idToken, null))
              .awaitTask()
          }
        onSignedIn(authResult.user?.uid)
      } catch (_: GetCredentialCancellationException) {
        // User dismissed the Google account chooser.
      } catch (e: Throwable) {
        Log.e(TAG, "Google Sign-In failed", e)
        toast(R.string.cloud_backup_signin_failed)
      } finally {
        setBusy(false)
      }
    }
  }

  private suspend fun requestGoogleIdToken(context: Context, webClientId: String): String {
    val request = CloudBackupRepository.buildGoogleSignInRequest(webClientId)
    val credentialManager = CredentialManager.create(context)
    val result = credentialManager.getCredential(MutableContextWrapper(context), request)
    val credential = result.credential
    if (
      credential is CustomCredential &&
        credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
    ) {
      return GoogleIdTokenCredential.createFrom(credential.data).idToken
    }
    throw IllegalStateException("Unexpected credential type: ${credential.type}")
  }

  private fun showEmailSignInDialog() {
    val context = context ?: return
    val layout = CloudBackupDialogs.dialogContainer(context)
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
        performEmailSignIn(email, password)
      }
      .setNeutralButton(R.string.cloud_account_action_forgot_password) { _, _ ->
        val email = emailInput.text?.toString()?.trim().orEmpty()
        if (email.isEmpty()) {
          toast(R.string.cloud_account_enter_email_for_reset)
        } else {
          sendPasswordResetEmail(email)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showEmailSignUpDialog() {
    val context = context ?: return
    val layout = CloudBackupDialogs.dialogContainer(context)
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
    val confirmInput =
      EditText(context).apply {
        hint = getString(R.string.cloud_account_password_confirm_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      }
    layout.addView(emailInput)
    layout.addView(passwordInput)
    layout.addView(confirmInput)

    AlertDialog.Builder(context)
      .setTitle(R.string.title_pref_cloud_account_email_signup)
      .setView(layout)
      .setPositiveButton(R.string.cloud_backup_action_create_account) { _, _ ->
        val email = emailInput.text?.toString()?.trim().orEmpty()
        val password = passwordInput.text?.toString().orEmpty()
        val confirm = confirmInput.text?.toString().orEmpty()
        if (email.isEmpty() || password.length < 6) {
          toast(R.string.cloud_backup_email_invalid_input)
          return@setPositiveButton
        }
        if (password != confirm) {
          toast(R.string.cloud_account_password_mismatch)
          return@setPositiveButton
        }
        performEmailSignUp(email, password)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun performEmailSignIn(email: String, password: String) {
    if (email.isEmpty() || password.length < 6) {
      toast(R.string.cloud_backup_email_invalid_input)
      return
    }
    setBusy(true)
    scope.launch {
      try {
        val result =
          withContext(Dispatchers.IO) {
            FirebaseAuth.getInstance().signInWithEmailAndPassword(email, password).awaitTask()
          }
        onSignedIn(result.user?.uid)
      } catch (_: FirebaseAuthInvalidCredentialsException) {
        toast(R.string.cloud_backup_email_wrong_credentials)
      } catch (_: FirebaseAuthInvalidUserException) {
        toast(R.string.cloud_backup_email_wrong_credentials)
      } catch (e: Throwable) {
        Log.e(TAG, "Email sign-in failed", e)
        toast(R.string.cloud_backup_signin_failed)
      } finally {
        setBusy(false)
      }
    }
  }

  private fun performEmailSignUp(email: String, password: String) {
    setBusy(true)
    scope.launch {
      try {
        val result =
          withContext(Dispatchers.IO) {
            FirebaseAuth.getInstance().createUserWithEmailAndPassword(email, password).awaitTask()
          }
        onSignedIn(result.user?.uid)
      } catch (_: FirebaseAuthUserCollisionException) {
        toast(R.string.cloud_backup_email_already_exists)
      } catch (_: FirebaseAuthWeakPasswordException) {
        toast(R.string.cloud_backup_email_invalid_input)
      } catch (e: Throwable) {
        Log.e(TAG, "Email sign-up failed", e)
        toast(R.string.cloud_backup_signin_failed)
      } finally {
        setBusy(false)
      }
    }
  }

  private fun confirmSendPasswordReset() {
    val context = context ?: return
    val email = CloudBackupRepository.currentUser(context)?.email ?: return
    AlertDialog.Builder(context)
      .setTitle(R.string.title_pref_cloud_account_reset_password)
      .setMessage(getString(R.string.cloud_account_reset_password_confirm, email))
      .setPositiveButton(R.string.cloud_account_action_send_reset) { _, _ ->
        sendPasswordResetEmail(email)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun sendPasswordResetEmail(email: String) {
    setBusy(true)
    scope.launch {
      try {
        withContext(Dispatchers.IO) {
          val auth = FirebaseAuth.getInstance()
          auth.useAppLanguage()
          auth.sendPasswordResetEmail(email).awaitTask()
        }
        toast(R.string.cloud_account_reset_password_sent)
      } catch (e: Throwable) {
        Log.e(TAG, "Password reset email failed", e)
        toast(R.string.cloud_account_reset_password_failed)
      } finally {
        setBusy(false)
      }
    }
  }

  private fun confirmSignOut() {
    val context = context ?: return
    AlertDialog.Builder(context)
      .setTitle(R.string.cloud_backup_signout_title)
      .setMessage(R.string.cloud_backup_signout_message)
      .setPositiveButton(R.string.cloud_backup_action_sign_out) { _, _ ->
        setBusy(true)
        scope.launch {
          CloudBackupRepository.signOut(context)
          setBusy(false)
          refreshUi()
          toast(R.string.cloud_backup_signed_out)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun confirmDeleteAccount() {
    val context = context ?: return
    val user = CloudBackupRepository.currentUser(context) ?: return
    AlertDialog.Builder(context)
      .setTitle(R.string.cloud_account_delete_confirm_title)
      .setMessage(R.string.cloud_account_delete_confirm_message)
      .setPositiveButton(R.string.cloud_account_action_delete_account) { _, _ ->
        beginAccountDeletion(user)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  /**
   * Re-authenticates first when the session is older than 4 minutes so cloud backups are never
   * deleted if the user cancels re-authentication.
   */
  private fun beginAccountDeletion(user: FirebaseUser) {
    val lastSignInMs = user.metadata?.lastSignInTimestamp ?: 0L
    val needsFreshAuth = System.currentTimeMillis() - lastSignInMs > RECENT_LOGIN_WINDOW_MS
    if (needsFreshAuth) {
      promptReauthenticateForDeletion(user)
    } else {
      executeAccountDeletion(user, credential = null)
    }
  }

  private fun promptReauthenticateForDeletion(user: FirebaseUser) {
    val activity = activity ?: return
    if (CloudBackupRepository.isGoogleProvider(user)) {
      val webClientId = CloudBackupRepository.resolveWebClientId(activity)
      if (webClientId == null) {
        toast(R.string.cloud_account_delete_reauth_required)
        return
      }
      setBusy(true)
      scope.launch {
        try {
          val idToken = requestGoogleIdToken(activity, webClientId)
          setBusy(false)
          executeAccountDeletion(user, GoogleAuthProvider.getCredential(idToken, null))
        } catch (_: GetCredentialCancellationException) {
          setBusy(false)
        } catch (e: Throwable) {
          Log.e(TAG, "Google re-authentication for account deletion failed", e)
          setBusy(false)
          toast(R.string.cloud_account_delete_failed)
        }
      }
      return
    }

    val email = user.email
    if (CloudBackupRepository.isPasswordProvider(user) && !email.isNullOrBlank()) {
      val layout = CloudBackupDialogs.dialogContainer(activity)
      val passwordInput =
        EditText(activity).apply {
          hint = getString(R.string.cloud_backup_password_hint)
          inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
      layout.addView(passwordInput)
      AlertDialog.Builder(activity)
        .setTitle(R.string.cloud_account_reauth_title)
        .setMessage(R.string.cloud_account_reauth_password_message)
        .setView(layout)
        .setPositiveButton(R.string.cloud_account_action_delete_account) { _, _ ->
          val password = passwordInput.text?.toString().orEmpty()
          if (password.isEmpty()) {
            toast(R.string.cloud_backup_email_wrong_credentials)
            return@setPositiveButton
          }
          executeAccountDeletion(user, EmailAuthProvider.getCredential(email, password))
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    } else {
      toast(R.string.cloud_account_delete_reauth_required)
    }
  }

  private fun executeAccountDeletion(user: FirebaseUser, credential: AuthCredential?) {
    val appContext = context?.applicationContext ?: return
    setBusy(true)
    scope.launch {
      try {
        withContext(Dispatchers.IO) {
          if (credential != null) {
            user.reauthenticate(credential).awaitTask()
          }
          CloudBackupRepository.deleteAllBackupsForUser(user.uid)
          user.delete().awaitTask()
        }
        CloudBackupRepository.signOut(appContext)
        setBusy(false)
        refreshUi()
        toast(R.string.cloud_account_delete_done)
      } catch (_: FirebaseAuthRecentLoginRequiredException) {
        setBusy(false)
        if (isAdded) {
          promptReauthenticateForDeletion(user)
        }
      } catch (_: FirebaseAuthInvalidCredentialsException) {
        setBusy(false)
        toast(R.string.cloud_backup_email_wrong_credentials)
      } catch (e: Throwable) {
        Log.e(TAG, "Account deletion failed", e)
        setBusy(false)
        toast(R.string.cloud_account_delete_failed)
      }
    }
  }

  private suspend fun onSignedIn(uid: String?) {
    val context = context ?: return
    CloudBackupWorker.scheduleOrCancel(context)
    refreshUi()
    toast(R.string.cloud_backup_signed_in)
    if (uid.isNullOrBlank()) return

    val slots =
      try {
        withContext(Dispatchers.IO) { CloudBackupRepository.listSlots(uid) }
      } catch (e: Throwable) {
        Log.e(TAG, "Failed to check existing cloud backups after sign-in", e)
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
          CloudBackupDialogs.formatTimestamp(context, slot.updatedAtMs),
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
          CloudBackupDialogs.showSlotPickerDialog(context, slots, forDelete = false) { selected ->
            confirmAndRestoreSlot(selected)
          }
        }
        .setNegativeButton(R.string.cloud_backup_action_not_now, null)
        .show()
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

  private fun setBusy(value: Boolean) {
    busy = value
    findPref(R.string.pref_cloud_backup_google_signin_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_backup_email_signin_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_account_email_signup_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_account_reset_password_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_account_sign_out_key)?.isEnabled = !value
    findPref(R.string.pref_cloud_account_delete_key)?.isEnabled = !value
  }

  private fun findPref(keyResId: Int): Preference? = findPreference(getString(keyResId))

  private fun toast(messageResId: Int) {
    val appContext = context?.applicationContext ?: return
    Toast.makeText(appContext, messageResId, Toast.LENGTH_LONG).show()
  }

  companion object {
    private const val TAG = "CloudAccountFragment"
    private const val RECENT_LOGIN_WINDOW_MS = 4 * 60 * 1000L
  }
}
