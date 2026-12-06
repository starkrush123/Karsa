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
import android.os.Build
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.backup.SettingsBackup
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import java.security.GeneralSecurityException
import java.util.Date
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Quota-conscious Cloud Firestore backup repository.
 *
 * Metadata and compressed payloads live in separate collections so listing up to [MAX_SLOTS]
 * device backups never downloads archive bytes. Uploads skip Firestore entirely when the local
 * SHA-256 matches the last synced snapshot.
 */
object CloudBackupRepository {
  private const val TAG = "CloudBackupRepository"

  const val MAX_SLOTS = 3
  const val MAX_PAYLOAD_BYTES = 850_000
  const val MAX_SECRETS_BYTES = 65_536
  const val SCHEMA_VERSION = 1

  private const val COLLECTION_USERS = "users"
  private const val COLLECTION_BACKUPS = "backups"
  private const val COLLECTION_PAYLOADS = "backupPayloads"

  data class BackupSlot(
    val slotId: String,
    val deviceName: String,
    val deviceModel: String,
    val appVersion: String,
    val sha256: String,
    val sizeBytes: Long,
    val hasEncryptedSecrets: Boolean,
    val updatedAtMs: Long,
  )

  sealed class UploadResult {
    data class Uploaded(val sizeBytes: Int, val secretsIncluded: Boolean) : UploadResult()
    data object UpToDate : UploadResult()
    data class PayloadTooLarge(val sizeBytes: Int, val maxBytes: Int) : UploadResult()
    data class Error(val message: String, val cause: Throwable? = null) : UploadResult()
  }

  sealed class RestoreResult {
    data class Success(val secretsRestored: Boolean) : RestoreResult()
    data object NotFound : RestoreResult()
    data object WrongPassphrase : RestoreResult()
    data class Error(val message: String, val cause: Throwable? = null) : RestoreResult()
  }

  fun isFirebaseConfigured(context: Context): Boolean {
    return try {
      if (FirebaseApp.getApps(context).isNotEmpty()) return true
      FirebaseApp.initializeApp(context) != null
    } catch (_: Throwable) {
      false
    }
  }

  fun currentUser(context: Context): FirebaseUser? {
    if (!isFirebaseConfigured(context)) return null
    return FirebaseAuth.getInstance().currentUser
  }

  fun isGoogleProvider(user: FirebaseUser): Boolean =
    user.providerData.any { it.providerId == GoogleAuthProvider.PROVIDER_ID }

  fun isPasswordProvider(user: FirebaseUser): Boolean =
    user.providerData.any { it.providerId == EmailAuthProvider.PROVIDER_ID }

  fun resolveWebClientId(context: Context): String? {
    @Suppress("DiscouragedApi")
    val id = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
    return if (id != 0) context.getString(id).takeIf { it.isNotBlank() } else null
  }

  /** Builds the explicit Sign in with Google button request for Android Credential Manager. */
  fun buildGoogleSignInRequest(webClientId: String): GetCredentialRequest {
    val option = GetSignInWithGoogleOption.Builder(webClientId).build()
    return GetCredentialRequest.Builder().addCredentialOption(option).build()
  }

  suspend fun signOut(context: Context) {
    val appContext = context.applicationContext
    if (isFirebaseConfigured(appContext)) {
      FirebaseAuth.getInstance().signOut()
    }
    try {
      CredentialManager.create(appContext).clearCredentialState(ClearCredentialStateRequest())
    } catch (e: Throwable) {
      Log.w(TAG, "Failed to clear credential state on sign-out", e)
    }
    CloudBackupPrefs.clearSyncState(appContext)
    CloudBackupWorker.cancel(appContext)
  }

  /**
   * Lists the authenticated user's backup slots ordered by most recent update. Reads metadata
   * documents only (at most [MAX_SLOTS] small documents).
   */
  suspend fun listSlots(uid: String): List<BackupSlot> {
    val db = FirebaseFirestore.getInstance()
    val snapshot =
      db.collection(COLLECTION_USERS)
        .document(uid)
        .collection(COLLECTION_BACKUPS)
        .get()
        .awaitTask()
    return snapshot.documents
      .mapNotNull { doc ->
        val slotId = doc.getString("slotId") ?: doc.id
        val deviceName = doc.getString("deviceName") ?: return@mapNotNull null
        val deviceModel = doc.getString("deviceModel") ?: ""
        val appVersion = doc.getString("appVersion") ?: ""
        val sha256 = doc.getString("sha256") ?: ""
        val sizeBytes = doc.getLong("sizeBytes") ?: 0L
        val hasSecrets = doc.getBoolean("hasEncryptedSecrets") ?: false
        val updatedAtMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L
        BackupSlot(
          slotId = slotId,
          deviceName = deviceName,
          deviceModel = deviceModel,
          appVersion = appVersion,
          sha256 = sha256,
          sizeBytes = sizeBytes,
          hasEncryptedSecrets = hasSecrets,
          updatedAtMs = updatedAtMs,
        )
      }
      .sortedByDescending { it.updatedAtMs }
  }

  /**
   * Packs local settings and uploads them to this device's Firestore slot.
   *
   * When [passphrase] is null and [force] is false, skips network I/O completely if the archive
   * SHA-256 matches the last synced hash for [uid].
   */
  suspend fun uploadBackup(
    context: Context,
    uid: String,
    passphrase: CharArray? = null,
    force: Boolean = false,
  ): UploadResult {
    return try {
      val archiveBytes = SettingsBackup.exportCloudArchive(context)
      if (archiveBytes.size > MAX_PAYLOAD_BYTES) {
        return UploadResult.PayloadTooLarge(archiveBytes.size, MAX_PAYLOAD_BYTES)
      }
      val sha256 = CloudBackupCrypto.sha256Hex(archiveBytes)
      if (
        !force &&
          passphrase == null &&
          uid == CloudBackupPrefs.lastSyncedUid(context) &&
          sha256 == CloudBackupPrefs.lastSyncedHash(context)
      ) {
        return UploadResult.UpToDate
      }

      val encryptedSecrets =
        if (passphrase != null) {
          val secretsJson = SettingsBackup.exportSecrets(context)
          if (secretsJson != null) {
            val blob = CloudBackupCrypto.encrypt(secretsJson.toByteArray(Charsets.UTF_8), passphrase)
            if (blob.ciphertext.size > MAX_SECRETS_BYTES) {
              return UploadResult.PayloadTooLarge(blob.ciphertext.size, MAX_SECRETS_BYTES)
            }
            blob
          } else {
            null
          }
        } else {
          null
        }

      val db = FirebaseFirestore.getInstance()
      val userDoc = db.collection(COLLECTION_USERS).document(uid)
      val slotId = CloudBackupPrefs.slotId(context)
      val existingSlots = listSlots(uid)
      val existingCurrent = existingSlots.firstOrNull { it.slotId == slotId }
      val preserveExistingSecrets = passphrase == null && existingCurrent?.hasEncryptedSecrets == true

      val nowMs = System.currentTimeMillis()
      val timestamp = Timestamp(Date(nowMs))

      val metadata =
        hashMapOf<String, Any>(
          "slotId" to slotId,
          "deviceName" to deviceDisplayName(),
          "deviceModel" to Build.MODEL.orEmpty().take(120),
          "appVersion" to BuildConfig.KARSA_VERSION.take(64),
          "schemaVersion" to SCHEMA_VERSION,
          "sha256" to sha256,
          "sizeBytes" to archiveBytes.size,
          "hasEncryptedSecrets" to (encryptedSecrets != null || preserveExistingSecrets),
          "updatedAt" to timestamp,
        )

      val payloadData =
        hashMapOf<String, Any>(
          "schemaVersion" to SCHEMA_VERSION,
          "sha256" to sha256,
          "payload" to Blob.fromBytes(archiveBytes),
          "updatedAt" to timestamp,
        )
      if (encryptedSecrets != null) {
        payloadData["encryptedSecrets"] = Blob.fromBytes(encryptedSecrets.ciphertext)
        payloadData["secretsSalt"] = Blob.fromBytes(encryptedSecrets.salt)
        payloadData["secretsIv"] = Blob.fromBytes(encryptedSecrets.iv)
        payloadData["secretsIterations"] = encryptedSecrets.iterations
      }

      val batch = db.batch()
      // Evict oldest slots when adding a new device beyond MAX_SLOTS.
      if (existingCurrent == null && existingSlots.size >= MAX_SLOTS) {
        val toEvict =
          existingSlots
            .sortedBy { it.updatedAtMs }
            .take(existingSlots.size - MAX_SLOTS + 1)
        for (old in toEvict) {
          batch.delete(userDoc.collection(COLLECTION_BACKUPS).document(old.slotId))
          batch.delete(userDoc.collection(COLLECTION_PAYLOADS).document(old.slotId))
        }
      }

      val metaRef = userDoc.collection(COLLECTION_BACKUPS).document(slotId)
      val payloadRef = userDoc.collection(COLLECTION_PAYLOADS).document(slotId)
      batch.set(metaRef, metadata)
      // Merge on auto-backup so previously uploaded encrypted secrets stay intact without a passphrase.
      if (preserveExistingSecrets) {
        batch.set(payloadRef, payloadData, SetOptions.merge())
      } else {
        batch.set(payloadRef, payloadData)
      }
      batch.commit().awaitTask()

      CloudBackupPrefs.recordSync(context, uid, sha256, nowMs)
      UploadResult.Uploaded(archiveBytes.size, encryptedSecrets != null)
    } catch (e: Throwable) {
      Log.e(TAG, "Cloud backup upload failed", e)
      UploadResult.Error(e.message ?: "Upload failed", e)
    }
  }

  /**
   * Downloads a slot's payload (1 Firestore read) and restores settings locally. If [passphrase]
   * is supplied and the slot holds encrypted API keys, decryption is verified before mutating any
   * local preferences.
   */
  suspend fun downloadAndRestore(
    context: Context,
    uid: String,
    slotId: String,
    passphrase: CharArray? = null,
  ): RestoreResult {
    return try {
      val db = FirebaseFirestore.getInstance()
      val doc =
        db.collection(COLLECTION_USERS)
          .document(uid)
          .collection(COLLECTION_PAYLOADS)
          .document(slotId)
          .get()
          .awaitTask()
      if (!doc.exists()) return RestoreResult.NotFound

      val payloadBytes = doc.getBlob("payload")?.toBytes() ?: return RestoreResult.NotFound

      val decryptedSecretsJson =
        if (passphrase != null) {
          val cipherBytes = doc.getBlob("encryptedSecrets")?.toBytes()
          val salt = doc.getBlob("secretsSalt")?.toBytes()
          val iv = doc.getBlob("secretsIv")?.toBytes()
          val iterations = doc.getLong("secretsIterations")?.toInt()
          if (cipherBytes != null && salt != null && iv != null && iterations != null) {
            try {
              val plain =
                CloudBackupCrypto.decrypt(
                  CloudBackupCrypto.EncryptedBlob(cipherBytes, salt, iv, iterations),
                  passphrase,
                )
              String(plain, Charsets.UTF_8)
            } catch (_: GeneralSecurityException) {
              return RestoreResult.WrongPassphrase
            }
          } else {
            null
          }
        } else {
          null
        }

      if (!SettingsBackup.importCloudArchive(context, payloadBytes)) {
        return RestoreResult.Error("Backup archive could not be imported")
      }
      val secretsRestored =
        if (decryptedSecretsJson != null) {
          SettingsBackup.importSecrets(context, decryptedSecretsJson)
        } else {
          false
        }
      RestoreResult.Success(secretsRestored)
    } catch (e: Throwable) {
      Log.e(TAG, "Cloud backup restore failed", e)
      RestoreResult.Error(e.message ?: "Restore failed", e)
    }
  }

  suspend fun deleteSlot(uid: String, slotId: String) {
    val db = FirebaseFirestore.getInstance()
    val userDoc = db.collection(COLLECTION_USERS).document(uid)
    val batch = db.batch()
    batch.delete(userDoc.collection(COLLECTION_BACKUPS).document(slotId))
    batch.delete(userDoc.collection(COLLECTION_PAYLOADS).document(slotId))
    batch.commit().awaitTask()
  }

  /** Removes every cloud backup metadata and payload document owned by [uid]. */
  suspend fun deleteAllBackupsForUser(uid: String) {
    val db = FirebaseFirestore.getInstance()
    val userDoc = db.collection(COLLECTION_USERS).document(uid)
    val metaDocs = userDoc.collection(COLLECTION_BACKUPS).get().awaitTask().documents
    val payloadDocs = userDoc.collection(COLLECTION_PAYLOADS).get().awaitTask().documents
    if (metaDocs.isEmpty() && payloadDocs.isEmpty()) return
    val batch = db.batch()
    for (doc in metaDocs) batch.delete(doc.reference)
    for (doc in payloadDocs) batch.delete(doc.reference)
    batch.commit().awaitTask()
  }

  fun deviceDisplayName(): String {
    val manufacturer = Build.MANUFACTURER.orEmpty().trim()
    val model = Build.MODEL.orEmpty().trim()
    val combined =
      when {
        manufacturer.isEmpty() -> model
        model.startsWith(manufacturer, ignoreCase = true) -> model
        else -> "$manufacturer $model"
      }
    return combined.ifEmpty { "Android device" }.take(120)
  }

  suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
      if (task.isCanceled) {
        cont.cancel()
      } else if (task.isSuccessful) {
        @Suppress("UNCHECKED_CAST")
        cont.resume(task.result as T)
      } else {
        cont.resumeWithException(task.exception ?: RuntimeException("Firebase task failed"))
      }
    }
  }
}
