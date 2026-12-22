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
import androidx.core.os.UserManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Daily background sync worker. Uploads only when the user is signed in, auto-backup is enabled,
 * and the local archive SHA-256 changed since the last sync.
 */
class CloudBackupWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

  override suspend fun doWork(): Result {
    if (!CloudBackupPrefs.isAutoBackupEnabled(applicationContext)) {
      return Result.success()
    }
    val user = CloudBackupRepository.currentUser(applicationContext) ?: return Result.success()
    return when (CloudBackupRepository.uploadBackup(applicationContext, user.uid, passphrase = null, force = false)) {
      is CloudBackupRepository.UploadResult.Uploaded,
      is CloudBackupRepository.UploadResult.UpToDate,
      is CloudBackupRepository.UploadResult.PayloadTooLarge -> Result.success()
      is CloudBackupRepository.UploadResult.Error -> Result.retry()
    }
  }

  companion object {
    private const val UNIQUE_WORK_NAME = "karsa_cloud_auto_backup"

    fun scheduleOrCancel(context: Context) {
      val appContext = context.applicationContext
      if (!UserManagerCompat.isUserUnlocked(appContext)) return
      if (!CloudBackupPrefs.isAutoBackupEnabled(appContext) || CloudBackupRepository.currentUser(appContext) == null) {
        cancel(appContext)
        return
      }
      val networkType =
        if (CloudBackupPrefs.isWifiOnly(appContext)) NetworkType.UNMETERED else NetworkType.CONNECTED
      val constraints =
        Constraints.Builder()
          .setRequiredNetworkType(networkType)
          .setRequiresBatteryNotLow(true)
          .build()
      val request =
        PeriodicWorkRequestBuilder<CloudBackupWorker>(24, TimeUnit.HOURS)
          .setConstraints(constraints)
          .build()
      runCatching {
        WorkManager.getInstance(appContext)
          .enqueueUniquePeriodicWork(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
      }
    }

    fun cancel(context: Context) {
      val appContext = context.applicationContext
      if (!UserManagerCompat.isUserUnlocked(appContext)) return
      runCatching { WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_WORK_NAME) }
    }
  }
}
