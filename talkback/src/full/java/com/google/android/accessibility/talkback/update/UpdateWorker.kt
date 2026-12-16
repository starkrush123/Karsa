package com.google.android.accessibility.talkback.update

import android.content.Context
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.TimeUnit

class UpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
  override fun doWork(): Result {
    val context = applicationContext
    if (!Updater.isAutomaticCheckEnabled(context)) return Result.success()
    val build = inputData.getInt(BUILD, 0)
    return try {
      if (build == 0) {
        Updater.checkAutomatically(context) { isStopped }
      } else if (Updater.autoInstall(context)) {
        if (context.getSystemService(PowerManager::class.java).isInteractive) return Result.retry()
        Updater.installWhenIdle(context, build) { isStopped }
      }
      Result.success()
    } catch (e: Exception) {
      LogUtils.w("UpdateWorker", "Update failed: %s", e)
      if (runAttemptCount < 2) Result.retry() else Result.failure()
    }
  }

  companion object {
    private const val CHECK = "karsa_update_check"
    private const val INSTALL = "karsa_idle_install"
    private const val BUILD = "build"

    fun schedule(context: Context) {
      val manager = WorkManager.getInstance(context)
      val auto = Updater.autoInstall(context)
      if (!auto) manager.cancelUniqueWork(INSTALL)
      if (!Updater.isAutomaticCheckEnabled(context)) {
        manager.cancelUniqueWork(CHECK)
        return
      }
      val network = if (auto) NetworkType.UNMETERED else NetworkType.CONNECTED
      val hours = if (FormFactorUtils.isAndroidWear()) 1L else 24L
      val request = PeriodicWorkRequestBuilder<UpdateWorker>(hours, TimeUnit.HOURS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
        .build()
      manager.enqueueUniquePeriodicWork(CHECK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun scheduleInstall(context: Context, build: Int) {
      val request = OneTimeWorkRequestBuilder<UpdateWorker>()
        .setConstraints(Constraints.Builder().setRequiresDeviceIdle(true).build())
        .setInputData(workDataOf(BUILD to build))
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork(INSTALL, ExistingWorkPolicy.REPLACE, request)
    }
  }
}
