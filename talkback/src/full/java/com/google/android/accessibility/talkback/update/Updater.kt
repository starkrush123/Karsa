/*
 * Copyright 2026 Backtalk contributors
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

package com.google.android.accessibility.talkback.update

import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.gemini.local.DownloadProgress
import com.google.android.accessibility.talkback.dialog.BaseDialog
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.talkback.monitor.CallDurationAnnouncer
import com.google.android.accessibility.talkback.network.NetworkForeground
import com.google.android.accessibility.talkback.utils.NotificationUtils
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.PreferenceSettingsUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper
import com.google.android.accessibility.talkback.shizuku.PlayInstaller
import com.google.android.accessibility.talkback.shizuku.ShizukuShell
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks for new stable releases and development builds, shows a notification when one is available,
 * and installs it.
 *
 * Automatic checks run when the service starts, and then about once an hour while it runs.
 *
 * Backtalk Aaron installs Karsa next to itself. The accessibility settings for Karsa then
 * open, so the user can turn it on.
 */
object Updater {
  private const val TAG = "Updater"
  private const val NOTIFICATION_ID = 0x0BAC7A1C
  private const val PROGRESS_NOTIFICATION_ID = 0x0BAC7A1D
  private const val CONFIRM_NOTIFICATION_ID = 0x0BAC7A1E
  private const val CONFIRM_MANUAL_REQUEST_CODE = 0x0BAC7A1F
  /** The install prompt's notification goes away after this, in case the update was installed. */
  private val CONFIRM_NOTIFICATION_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(10)
  internal const val PREF_LAST_CHECK_TIME = "update_last_check_time"
  internal const val PREF_LAST_NOTIFIED_BUILD = "update_last_notified_build"
  private const val APK_FILE_NAME = "karsa.apk"
  private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
  private const val FILE_PROVIDER_SUFFIX = ".providers.FileProvider"
  private const val PART_SUFFIX = ".part"
  private const val PROGRESS_INTERVAL_MS = 1_000L
  private const val DOWNLOAD_DIRECTORY = "update"
  private const val MAX_TRACKED_SESSIONS = 16
  private val MIUI_SYSTEM_PACKAGES =
    listOf(
      "com.miui.securitycenter",
      "com.miui.packageinstaller",
      "com.miui.global.packageinstaller",
    )
  /** How long to wait for the shell install before falling back; Karsa usually restarts first. */
  private const val INSTALL_TIMEOUT_SECONDS = 150L
  private val CHECK_INTERVAL_MS = TimeUnit.HOURS.toMillis(1)
  private val POLL_INTERVAL_MS = TimeUnit.MINUTES.toMillis(15)
  // Gives the network time to come up when the service starts at boot.
  private val STARTUP_DELAY_MS = TimeUnit.SECONDS.toMillis(30)
  // Lets the screen that opens be announced before the toast.
  private const val TOAST_AFTER_SCREEN_DELAY_MS = 1500L
  // Settings.ACTION_ACCESSIBILITY_DETAILS_SETTINGS and its permission, which the SDK hides.
  private const val ACTION_ACCESSIBILITY_DETAILS_SETTINGS =
    "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
  private const val PERMISSION_OPEN_DETAILS =
    "android.permission.OPEN_ACCESSIBILITY_DETAILS_SETTINGS"

  private val mainHandler = Handler(Looper.getMainLooper())
  private val executor = Executors.newSingleThreadExecutor()
  // Downloads have a thread of their own, so a check made meanwhile is answered.
  private val downloadExecutor = Executors.newSingleThreadExecutor()
  private val downloading = AtomicBoolean(false)
  private val installing = AtomicBoolean(false)
  private val sessionLock = Any()
  private val promptedSessions = ArrayDeque<Int>(MAX_TRACKED_SESSIONS)
  private val fallbackAttemptedSessions = ArrayDeque<Int>(MAX_TRACKED_SESSIONS)
  @Volatile private var lastActivityRef: WeakReference<Activity>? = null
  @Volatile private var manualInstallDialogRef: WeakReference<BaseDialog>? = null

  /** Whether an update is downloading or being handed to the installer. */
  @JvmStatic
  val isBusy: Boolean
    get() = downloading.get() || installing.get()
  private var serviceContext: Context? = null

  private val startupCheck = Runnable { serviceContext?.let { checkAutomatically(it, true) } }

  private val periodicCheck =
    object : Runnable {
      override fun run() {
        val context = serviceContext ?: return
        checkAutomatically(context, false)
        mainHandler.postDelayed(this, POLL_INTERVAL_MS)
      }
    }

  /** Starts automatic checks. Called when the service starts. */
  @JvmStatic
  fun startAutomaticChecks(context: Context) {
    serviceContext = context.applicationContext
    // A download interrupted by the process ending leaves its APK behind.
    if (!isBusy) {
      File(context.filesDir, DOWNLOAD_DIRECTORY).deleteRecursively()
    }
    mainHandler.removeCallbacks(startupCheck)
    mainHandler.removeCallbacks(periodicCheck)
    mainHandler.postDelayed(startupCheck, STARTUP_DELAY_MS)
    mainHandler.postDelayed(periodicCheck, POLL_INTERVAL_MS)
  }

  /** Stops automatic checks. Called when the service stops. */
  @JvmStatic
  fun stopAutomaticChecks() {
    mainHandler.removeCallbacks(startupCheck)
    mainHandler.removeCallbacks(periodicCheck)
    serviceContext = null
  }

  /** Sets up the "Check for updates" preference in the main settings screen. */
  @JvmStatic
  fun setUpPreferences(fragment: PreferenceFragmentCompat) {
    val preference =
      fragment.findPreference<Preference>(fragment.getString(R.string.pref_check_for_updates_key))
        ?: return
    preference.summary =
      fragment.getString(
        R.string.summary_pref_check_for_updates_version,
        BuildConfig.KARSA_VERSION,
        BuildConfig.COMMIT_COUNT,
      )
    preference.setOnPreferenceClickListener {
      fragment.activity?.let { checkManually(it) }
      true
    }
  }

  private fun isAutomaticCheckEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getBooleanPref(
      SharedPreferencesUtils.getSharedPreferences(context),
      context.resources,
      R.string.pref_auto_update_check_key,
      R.bool.pref_auto_update_check_default,
    )

  private fun checkAutomatically(context: Context, ignoreInterval: Boolean) {
    if (!isAutomaticCheckEnabled(context)) {
      return
    }
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val now = System.currentTimeMillis()
    val lastCheck = prefs.getLong(PREF_LAST_CHECK_TIME, 0)
    // A clock that moved back also makes a check due.
    if (!ignoreInterval && now >= lastCheck && now - lastCheck < CHECK_INTERVAL_MS) {
      return
    }
    executor.execute {
      val update =
        try {
          UpdateChecker.check(context)
        } catch (e: Exception) {
          LogUtils.w(TAG, "Automatic update check failed: %s", e)
          return@execute
        }
      prefs.edit().putLong(PREF_LAST_CHECK_TIME, System.currentTimeMillis()).apply()
      if (update != null && update.build > prefs.getInt(PREF_LAST_NOTIFIED_BUILD, 0)) {
        // A notification that Android won't show doesn't count, so the build is still announced
        // once notifications are allowed.
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
          LogUtils.w(TAG, "Build %d is available, but notifications are off", update.build)
          return@execute
        }
        prefs.edit().putInt(PREF_LAST_NOTIFIED_BUILD, update.build).apply()
        showNotification(context, update)
      }
    }
  }

  /** Checks now, and offers to install a newer build. */
  @JvmStatic
  fun checkManually(activity: Activity) {
    val context = activity.applicationContext
    toast(context, R.string.update_checking)
    executor.execute {
      val update =
        try {
          UpdateChecker.check(context)
        } catch (e: Exception) {
          LogUtils.w(TAG, "Update check failed: %s", e)
          mainHandler.post { toast(context, R.string.update_check_failed) }
          return@execute
        }
      SharedPreferencesUtils.getSharedPreferences(context)
        .edit()
        .putLong(PREF_LAST_CHECK_TIME, System.currentTimeMillis())
        .apply()
      mainHandler.post {
        when {
          update == null -> toast(context, R.string.update_up_to_date)
          activity.isFinishing || activity.isDestroyed -> showNotification(context, update)
          else -> showUpdateDialog(activity, update)
        }
      }
    }
  }

  private fun notificationText(context: Context, update: UpdateInfo): String =
    if (update.move) {
      context.getString(R.string.update_move_notification_text)
    } else {
      context.getString(R.string.update_notification_text, update.build)
    }

  private fun describe(context: Context, update: UpdateInfo): String =
    (listOf(notificationText(context, update)) + update.changes).joinToString("\n")

  private fun showUpdateDialog(activity: Activity, update: UpdateInfo) {
    val title: String
    val message: String
    if (update.move) {
      title = activity.getString(R.string.update_move_title)
      message = activity.getString(R.string.update_move_dialog_message)
    } else {
      title = activity.getString(R.string.update_dialog_title, update.build)
      message =
        update.changes
          .joinToString("\n")
          .ifEmpty { activity.getString(R.string.update_notification_text, update.build) }
    }
    A11yAlertDialogWrapper.materialDialogBuilder(activity)
      .setTitle(title)
      .setMessage(message)
      .setPositiveButton(R.string.update_dialog_install) { _, _ ->
        install(activity, update.downloadUrl, update.apiDownloadUrl, update.size)
      }
      .setNegativeButton(android.R.string.cancel) { dialog, _ -> dialog.dismiss() }
      .setCancelable(true)
      .create()
      .show()
  }

  private fun showNotification(context: Context, update: UpdateInfo) {
    val intent =
      Intent(context, UpdateReceiver::class.java)
        .setAction(UpdateReceiver.ACTION_INSTALL)
        .putExtra(UpdateReceiver.EXTRA_DOWNLOAD_URL, update.downloadUrl)
        .putExtra(UpdateReceiver.EXTRA_API_DOWNLOAD_URL, update.apiDownloadUrl)
        .putExtra(UpdateReceiver.EXTRA_SIZE, update.size)
    val pendingIntent =
      PendingIntent.getBroadcast(
        context,
        0,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val title =
      context.getString(
        if (update.move) R.string.update_move_title else R.string.update_notification_title
      )
    val text = notificationText(context, update)
    val notification =
      NotificationUtils.createDefaultNotificationBuilder(context)
        .setTicker(title)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(describe(context, update)))
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)
        .build()
    context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
  }

  /**
   * Downloads the APK and opens the system install prompt. A build of this app updates it, and
   * Karsa installs as a new app. Anything else is refused.
   */
  @JvmStatic
  @JvmOverloads
  fun install(
    context: Context,
    downloadUrl: String,
    apiDownloadUrl: String? = null,
    size: Long = -1L,
  ) {
    val appContext = context.applicationContext
    // With the Play-installer setting on and Shizuku, the shell installs the update, so Karsa
    // doesn't need permission to install apps itself.
    val throughShizuku = PlayInstaller.isEnabled(appContext) && ShizukuShell.isAllowed()
    if (!throughShizuku && !appContext.packageManager.canRequestPackageInstalls()) {
      val intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + appContext.packageName),
          )
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      try {
        appContext.startActivity(intent)
      } catch (e: ActivityNotFoundException) {
        LogUtils.w(TAG, "Cannot open the install apps setting: %s", e)
      }
      mainHandler.postDelayed(
        { toast(appContext, R.string.update_allow_install, Toast.LENGTH_LONG) },
        TOAST_AFTER_SCREEN_DELAY_MS,
      )
      return
    }
    if (!downloading.compareAndSet(false, true)) {
      toast(appContext, R.string.update_already_downloading)
      return
    }
    if (context is Activity && !NotificationUtils.hasPostNotificationPermission(appContext)) {
      NotificationUtils.requestPostNotificationPermissionIfNeeded(context)
    }
    val hostActivityRef =
      if (context is Activity && !context.isFinishing && !context.isDestroyed) {
        WeakReference(context)
      } else {
        null
      }
    lastActivityRef = hostActivityRef
    val progressDialog =
      hostActivityRef?.get()?.let { activity ->
        DownloadProgressDialog(activity).also { dialog -> mainHandler.post { dialog.show() } }
      }
    if (progressDialog == null) {
      toast(appContext, R.string.update_downloading)
    }
    downloadExecutor.execute {
      try {
        val apk =
          try {
            download(appContext, downloadUrl, apiDownloadUrl, size, progressDialog)
          } finally {
            // Set before downloading ends, so that the update counts as busy throughout.
            installing.set(true)
            downloading.set(false)
            cancelProgress(appContext)
            progressDialog?.let { dialog -> mainHandler.post { dialog.dismiss() } }
          }
        try {
          installApk(appContext, apk, hostActivityRef)
        } catch (e: Exception) {
          apk.delete()
          throw e
        }
      } catch (e: WrongPackageException) {
        LogUtils.e(TAG, "Refused the update: %s", e.message)
        mainHandler.post { toast(appContext, R.string.update_wrong_package, Toast.LENGTH_LONG) }
      } catch (e: DownloadFailedException) {
        LogUtils.e(TAG, "Cannot download the update: %s", e)
        mainHandler.post { toast(appContext, R.string.update_download_failed) }
      } catch (e: Exception) {
        LogUtils.e(TAG, "Cannot install the update: %s", e)
        mainHandler.post { toast(appContext, R.string.update_install_failed) }
      } finally {
        installing.set(false)
      }
    }
  }

  /**
   * Downloads the APK, showing its progress in a notification. Each attempt resumes what the
   * previous one downloaded, and a part left by a failed download is resumed by the next install of
   * the same build. A watch downloads over its own Wi-Fi when it comes up, not through the phone.
   */
  private fun download(
    context: Context,
    url: String,
    apiUrl: String?,
    size: Long,
    progressDialog: DownloadProgressDialog?,
  ): File {
    // Not the cache directory: with little free storage, Android deletes cache files to make room
    // for the install session, which would delete this APK before it is copied there.
    val directory = File(context.filesDir, DOWNLOAD_DIRECTORY)
    directory.mkdirs()
    val file = File(directory, APK_FILE_NAME)
    file.delete()
    val fast = if (FormFactorUtils.isAndroidWear()) FastNetwork.request(context) else null
    val progress = ProgressNotifier(context, progressDialog)
    val download =
      ResumableDownload(
        File(directory, APK_FILE_NAME + PART_SUFFIX),
        ResumableDownload.identity(url, size),
        size,
        { UpdateChecker.openConnection(context, it, fast?.network) },
        progress::onProgress,
      )
    try {
      DownloadRetry.run { attempt ->
        val attemptUrl = DownloadRetry.urlFor(attempt, url, apiUrl)
        NetworkForeground.run { download.attempt(attemptUrl, attemptUrl == apiUrl) }
      }
      download.finish(file)
      return file
    } catch (e: PermanentDownloadException) {
      download.discard()
      throw DownloadFailedException(e)
    } catch (e: IOException) {
      // The part stays for the next install of this build.
      throw DownloadFailedException(e)
    } finally {
      fast?.release()
    }
  }

  /** Shows the download's percentage and time left, at most once a second. */
  private class ProgressNotifier(
    private val context: Context,
    private val progressDialog: DownloadProgressDialog?,
  ) {
    private val throughput = DownloadThroughput()
    private var shownAt = 0L
    private var shownText: String? = null

    fun onProgress(done: Long, total: Long) {
      val now = SystemClock.elapsedRealtime()
      throughput.add(now, done)
      if (shownText != null && now - shownAt < PROGRESS_INTERVAL_MS) return
      val percent = if (total > 0) DownloadProgress.percent(done, total) else -1
      val text =
        if (percent < 0) {
          ""
        } else {
          throughput.secondsLeft(done, total)?.let {
            context.getString(
              R.string.update_download_progress_time,
              percent,
              CallDurationAnnouncer.formatDuration(DownloadThroughput.roundSecondsLeft(it)),
            )
          } ?: context.getString(R.string.update_download_progress, percent)
        }
      shownAt = now
      if (text == shownText) return
      shownText = text
      showProgress(context, percent, text)
      progressDialog?.let { dialog -> mainHandler.post { dialog.update(percent, text) } }
    }
  }

  /** Progress bar dialog shown while an update started from settings downloads. */
  private class DownloadProgressDialog(activity: Activity) {
    private val activityRef = WeakReference(activity)
    private var dialog: A11yAlertDialogWrapper? = null
    private var progressBar: ProgressBar? = null
    private var progressText: TextView? = null
    private var hiddenOrDismissed = false

    fun show() {
      if (hiddenOrDismissed) return
      val activity = activityRef.get() ?: return
      if (activity.isFinishing || activity.isDestroyed) return
      val content =
        LayoutInflater.from(activity).inflate(R.layout.update_download_progress_dialog, null)
      progressBar = content.findViewById(R.id.update_download_progress_bar)
      progressText = content.findViewById(R.id.update_download_progress_text)
      dialog =
        A11yAlertDialogWrapper.materialDialogBuilder(activity)
          .setTitle(R.string.update_downloading)
          .setView(content)
          .setNegativeButton(R.string.update_download_hide) { d, _ ->
            hiddenOrDismissed = true
            d.dismiss()
          }
          .setOnDismissListener { hiddenOrDismissed = true }
          .setCancelable(true)
          .create()
      dialog?.show()
    }

    fun update(percent: Int, text: String) {
      val current = dialog ?: return
      if (hiddenOrDismissed || !current.isShowing()) return
      progressBar?.let { bar ->
        if (percent < 0) {
          bar.isIndeterminate = true
        } else {
          bar.isIndeterminate = false
          bar.progress = percent.coerceIn(0, 100)
        }
      }
      progressText?.text = text
    }

    fun dismiss() {
      hiddenOrDismissed = true
      val current = dialog
      dialog = null
      progressBar = null
      progressText = null
      try {
        if (current != null && current.isShowing()) {
          current.dismiss()
        }
      } catch (_: RuntimeException) {}
    }
  }

  private fun showProgress(context: Context, percent: Int, text: String) {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    val notification =
      NotificationUtils.createDefaultNotificationBuilder(context)
        .setContentTitle(context.getString(R.string.update_downloading))
        .setContentText(text.ifEmpty { null })
        .setProgress(100, percent.coerceAtLeast(0), percent < 0)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .build()
    context.getSystemService(NotificationManager::class.java)
      ?.notify(PROGRESS_NOTIFICATION_ID, notification)
  }

  private fun cancelProgress(context: Context) {
    context.getSystemService(NotificationManager::class.java)?.cancel(PROGRESS_NOTIFICATION_ID)
  }

  private fun cancelConfirm(context: Context) {
    context.getSystemService(NotificationManager::class.java)?.cancel(CONFIRM_NOTIFICATION_ID)
  }

  /**
   * Shows the install prompt in a notification too, since Android doesn't open it from the
   * background on some devices, such as a watch whose screen went off during the download.
   */
  private fun showConfirmNotification(
    context: Context,
    confirmIntent: Intent,
    sessionId: Int = 0,
  ) {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    val pendingIntent =
      PendingIntent.getActivity(
        context,
        sessionId,
        Intent(confirmIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val title = context.getString(R.string.update_ready_title)
    val notification =
      NotificationUtils.createDefaultNotificationBuilder(context)
        .setTicker(title)
        .setContentTitle(title)
        .setContentText(context.getString(R.string.update_ready_text))
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)
        .setTimeoutAfter(CONFIRM_NOTIFICATION_TIMEOUT_MS)
        .build()
    context.getSystemService(NotificationManager::class.java)
      ?.notify(CONFIRM_NOTIFICATION_ID, notification)
  }

  private class WrongPackageException(message: String) : Exception(message)

  /** The update could not be downloaded, or what was downloaded is not a readable APK. */
  private class DownloadFailedException : Exception {
    constructor(cause: Throwable) : super(cause)

    constructor(message: String) : super(message)
  }

  @VisibleForTesting
  internal fun createInstallSessionParams(
    apkPackage: String,
    kind: AppIdMove.InstallKind,
  ): PackageInstaller.SessionParams =
    PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
      setAppPackageName(apkPackage)
      if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && kind == AppIdMove.InstallKind.UPDATE
      ) {
        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
      }
    }

  @VisibleForTesting
  internal fun abandonStaleSessions(installer: PackageInstaller) {
    val sessions =
      try {
        installer.mySessions
      } catch (e: Exception) {
        return
      }
    for (session in sessions) {
      try {
        installer.abandonSession(session.sessionId)
      } catch (_: Exception) {}
    }
  }

  @VisibleForTesting
  internal fun isXiaomiHardware(
    manufacturer: String = Build.MANUFACTURER,
    brand: String = Build.BRAND,
  ): Boolean =
    manufacturer.equals("Xiaomi", ignoreCase = true) ||
      brand.equals("Xiaomi", ignoreCase = true) ||
      brand.equals("Redmi", ignoreCase = true) ||
      brand.equals("POCO", ignoreCase = true)

  /** Stock MIUI and HyperOS reject non-allowlisted PackageInstaller sessions. */
  @VisibleForTesting
  internal fun isStockMiuiOrHyperOs(
    context: Context,
    manufacturer: String = Build.MANUFACTURER,
    brand: String = Build.BRAND,
  ): Boolean {
    if (!isXiaomiHardware(manufacturer, brand)) return false
    return MIUI_SYSTEM_PACKAGES.any { hasInstalledPackage(context, it) }
  }

  @Suppress("DEPRECATION") // Needed down to API 26 without branching on PackageInfoFlags.
  private fun hasInstalledPackage(context: Context, packageName: String): Boolean =
    try {
      context.packageManager.getPackageInfo(packageName, 0)
      true
    } catch (_: PackageManager.NameNotFoundException) {
      false
    } catch (_: RuntimeException) {
      false
    }

  /** Detects OEM session rejections that abort before the user sees an install prompt. */
  @VisibleForTesting
  internal fun shouldFallbackToSystemInstaller(
    status: Int,
    statusMessage: String?,
    userWasPrompted: Boolean,
  ): Boolean {
    if (status != PackageInstaller.STATUS_FAILURE_ABORTED && status != PackageInstaller.STATUS_FAILURE) {
      return false
    }
    if (statusMessage?.contains("permission denied", ignoreCase = true) == true) {
      return true
    }
    return status == PackageInstaller.STATUS_FAILURE_ABORTED && !userWasPrompted
  }

  /** Resolves an exported system package installer explicitly before falling back to ACTION_VIEW. */
  @VisibleForTesting
  @Suppress("DEPRECATION") // ACTION_INSTALL_PACKAGE resolves the system installer directly.
  internal fun buildSystemInstallerIntent(context: Context, apkUri: Uri): Intent {
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
    val queryFlags = PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY
    val candidates =
      listOf(
        Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(apkUri, APK_MIME_TYPE).addFlags(flags),
        Intent(Intent.ACTION_VIEW).setDataAndType(apkUri, APK_MIME_TYPE).addFlags(flags),
      )
    for (candidate in candidates) {
      val resolved =
        try {
          context.packageManager
            .queryIntentActivities(candidate, queryFlags)
            .firstOrNull { it.activityInfo?.exported == true }
        } catch (_: RuntimeException) {
          null
        }
      if (resolved != null) {
        return candidate.setComponent(
          ComponentName(resolved.activityInfo.packageName, resolved.activityInfo.name)
        )
      }
    }
    return Intent(Intent.ACTION_VIEW).setDataAndType(apkUri, APK_MIME_TYPE).addFlags(flags)
  }

  private fun stagedApkFile(context: Context): File =
    File(File(context.filesDir, DOWNLOAD_DIRECTORY), APK_FILE_NAME)

  private fun deleteStagedApk(context: Context) {
    stagedApkFile(context).delete()
  }

  private fun recordBoundedSession(queue: ArrayDeque<Int>, sessionId: Int): Boolean {
    synchronized(sessionLock) {
      if (queue.contains(sessionId)) return false
      if (queue.size >= MAX_TRACKED_SESSIONS) {
        queue.removeFirst()
      }
      queue.addLast(sessionId)
      return true
    }
  }

  private fun wasUserPrompted(sessionId: Int): Boolean =
    synchronized(sessionLock) { promptedSessions.contains(sessionId) }

  private fun verifyApk(context: Context, apk: File): Pair<PackageInfo, AppIdMove.InstallKind> {
    val info =
      readArchive(context, apk) ?: throw DownloadFailedException("The download is not an APK")
    val apkPackage = info.packageName
    val kind =
      AppIdMove.installKind(
        apkPackage,
        context.packageName,
        isSameSigner(context, info),
        isSignedByKarsa(info),
      )
    if (kind == AppIdMove.InstallKind.REFUSE) {
      throw WrongPackageException("The APK is $apkPackage, and this app is ${context.packageName}")
    }
    return info to kind
  }

  private fun installApk(
    context: Context,
    apk: File,
    hostActivityRef: WeakReference<Activity>?,
  ) {
    val (info, kind) = verifyApk(context, apk)
    val apkPackage = info.packageName
    if (kind == AppIdMove.InstallKind.MOVE) {
      LogUtils.i(TAG, "Installing Karsa")
      mainHandler.post { toast(context, R.string.update_move_installing, Toast.LENGTH_LONG) }
    }
    // An update to this app, with the Play-installer setting on and Shizuku, is installed by the
    // shell so that it keeps recording Google Play as the installer. If that fails, fall back to
    // the normal install.
    if (kind == AppIdMove.InstallKind.UPDATE &&
      PlayInstaller.isEnabled(context) &&
      ShizukuShell.isAllowed()) {
      val installed = CountDownLatch(1)
      val worked = AtomicBoolean(false)
      PlayInstaller.installUpdateAsPlay(
        context,
        apk,
        { ok ->
          worked.set(ok)
          installed.countDown()
        },
      )
      // On success Karsa restarts before this returns, so the await just times out.
      installed.await(INSTALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
      if (worked.get()) {
        apk.delete()
        return
      }
      LogUtils.w(TAG, "Installing the update through Shizuku failed; installing normally")
    }
    if (isStockMiuiOrHyperOs(context)) {
      handOffApkToSystemInstaller(context, apk, hostActivityRef?.get())
      return
    }
    val installer = context.packageManager.packageInstaller
    abandonStaleSessions(installer)
    // The session names the APK's app ID: this app's for an update, and the new one for a move,
    // which installs as a new app next to this one.
    val params = createInstallSessionParams(apkPackage, kind)
    val sessionId = installer.createSession(params)
    try {
      installer.openSession(sessionId).use { session ->
        session.openWrite(APK_FILE_NAME, 0, apk.length()).use { output ->
          apk.inputStream().use { it.copyTo(output) }
          session.fsync(output)
        }
        val intent =
          Intent(context, UpdateReceiver::class.java)
            .setAction(UpdateReceiver.ACTION_INSTALL_STATUS)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(UpdateReceiver.EXTRA_INSTALLED_PACKAGE, apkPackage)
            .putExtra(
              UpdateReceiver.EXTRA_INSTALLED_VERSION,
              PackageInfoCompat.getLongVersionCode(info),
            )
        // The installer fills in the status, so the intent must be mutable.
        val flags =
          PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val statusIntent = PendingIntent.getBroadcast(context, sessionId, intent, flags)
        session.commit(statusIntent.intentSender)
      }
    } catch (e: Exception) {
      installer.abandonSession(sessionId)
      throw e
    }
  }

  private fun handOffApkToSystemInstaller(
    appContext: Context,
    apk: File,
    hostActivity: Activity?,
  ) {
    val apkUri =
      FileProvider.getUriForFile(appContext, appContext.packageName + FILE_PROVIDER_SUFFIX, apk)
    val installerIntent = buildSystemInstallerIntent(appContext, apkUri)
    showManualInstallDialog(appContext, installerIntent, hostActivity)
  }

  private fun handOffStagedApkToSystemInstaller(appContext: Context): Boolean {
    val apk = stagedApkFile(appContext)
    if (!apk.isFile) return false
    return try {
      verifyApk(appContext, apk)
      handOffApkToSystemInstaller(appContext, apk, lastActivityRef?.get())
      true
    } catch (e: Exception) {
      LogUtils.w(TAG, "Cannot hand off staged APK to system installer: %s", e)
      apk.delete()
      false
    }
  }

  private fun showManualInstallDialog(
    appContext: Context,
    installerIntent: Intent,
    hostActivity: Activity?,
  ) {
    val hostRef = hostActivity?.let { WeakReference(it) }
    mainHandler.post {
      showConfirmNotification(appContext, installerIntent, CONFIRM_MANUAL_REQUEST_CODE)
      val service = TalkBackService.getInstance()
      val dialogContext: Context? =
        service ?: hostRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
      if (dialogContext == null) {
        launchInstallerIntent(appContext, appContext, installerIntent)
        return@post
      }
      manualInstallDialogRef?.get()?.dismissDialog()
      val dialog =
        object : BaseDialog(dialogContext, R.string.update_manual_install_title, null) {
          override fun handleDialogClick(buttonClicked: Int) {
            when (buttonClicked) {
              DialogInterface.BUTTON_POSITIVE ->
                launchInstallerIntent(dialogContext, appContext, installerIntent)
              DialogInterface.BUTTON_NEGATIVE -> {
                cancelConfirm(appContext)
                deleteStagedApk(appContext)
              }
            }
          }

          override fun handleDialogDismiss() {
            if (manualInstallDialogRef?.get() === this) {
              manualInstallDialogRef = null
            }
          }

          override fun getMessageString(): String =
            dialogContext.getString(R.string.update_manual_install_message)

          override fun getCustomizedView(inflater: LayoutInflater): View? = null
        }
      dialog.setPositiveButtonStringRes(R.string.update_dialog_install)
      dialog.setNegativeButtonStringRes(android.R.string.cancel)
      manualInstallDialogRef = WeakReference(dialog)
      dialog.showDialog()
    }
  }

  private fun launchInstallerIntent(
    launchContext: Context,
    appContext: Context,
    installerIntent: Intent,
  ) {
    try {
      launchContext.startActivity(Intent(installerIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: RuntimeException) {
      LogUtils.e(TAG, "Cannot open the system installer: %s", e)
      if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) {
        toast(appContext, R.string.update_install_failed)
      }
    }
  }

  /** Reads the app ID and, where Android can, the signing certificates of a downloaded APK. */
  private fun readArchive(context: Context, apk: File): PackageInfo? {
    val flags =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
      } else {
        0
      }
    return context.packageManager.getPackageArchiveInfo(apk.path, flags)
  }

  /**
   * Returns false only if the APK is known to be signed with a different key than this app. When
   * Android cannot read the APK's certificates, the system still checks the key of an update, and
   * the new app checks the old one's key before it takes any settings.
   */
  private fun isSameSigner(context: Context, info: PackageInfo?): Boolean {
    if (info == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      return true
    }
    val signers = info.signingInfo?.apkContentsSigners
    if (signers.isNullOrEmpty()) {
      return true
    }
    return signers.all {
      context.packageManager.hasSigningCertificate(
        context.packageName,
        it.toByteArray(),
        PackageManager.CERT_INPUT_RAW_X509,
      )
    }
  }

  /**
   * Returns false only if the APK is known not to be signed with Karsa's key. When Android cannot
   * read the APK's certificates, each app checks the other's key before any settings are shared.
   */
  private fun isSignedByKarsa(info: PackageInfo?): Boolean {
    if (info == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      return true
    }
    val signers = info.signingInfo?.apkContentsSigners
    if (signers.isNullOrEmpty()) {
      return true
    }
    return signers.all { AppIdMove.sha256Of(it) == AppIdMove.NEW_CERT_SHA256 }
  }

  /** Handles a status update from the install session. */
  fun onInstallStatus(context: Context, intent: Intent) {
    val appContext = context.applicationContext
    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
    val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0)
    val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
    when (status) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        recordBoundedSession(promptedSessions, sessionId)
        val confirmIntent =
          IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        if (confirmIntent == null) {
          if (
            recordBoundedSession(fallbackAttemptedSessions, sessionId) &&
              handOffStagedApkToSystemInstaller(appContext)
          ) {
            return
          }
          deleteStagedApk(appContext)
          toast(appContext, R.string.update_install_failed)
          return
        }
        showConfirmNotification(appContext, confirmIntent, sessionId)
        try {
          appContext.startActivity(confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
          // Older MIUI builds omit CONFIRM_INSTALL in com.miui.packageinstaller.
          LogUtils.w(TAG, "Installer confirmation activity missing; falling back: %s", e)
          if (
            recordBoundedSession(fallbackAttemptedSessions, sessionId) &&
              handOffStagedApkToSystemInstaller(appContext)
          ) {
            return
          }
          if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) {
            toast(appContext, R.string.update_install_failed)
          }
        } catch (e: RuntimeException) {
          LogUtils.e(TAG, "Cannot open the install prompt: %s", e)
          if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) {
            toast(appContext, R.string.update_install_failed)
          }
        }
      }
      // For an update, the system stops Backtalk to replace it, and restarts the service if it
      // was on. A move installs a new app, and this one keeps running until that one is on.
      PackageInstaller.STATUS_SUCCESS -> {
        cancelConfirm(appContext)
        deleteStagedApk(appContext)
        val installed = intent.getStringExtra(UpdateReceiver.EXTRA_INSTALLED_PACKAGE)
        if (installed != null && installed != appContext.packageName) {
          onMoved(appContext, installed)
        }
      }
      PackageInstaller.STATUS_FAILURE_ABORTED -> {
        cancelConfirm(appContext)
        // Some installers report an abort after the install finished. Stay quiet if the
        // installed version is already the one this session was installing.
        if (isInstalled(appContext, intent)) {
          deleteStagedApk(appContext)
          return
        }
        if (
          shouldFallbackToSystemInstaller(status, statusMessage, wasUserPrompted(sessionId)) &&
            recordBoundedSession(fallbackAttemptedSessions, sessionId) &&
            handOffStagedApkToSystemInstaller(appContext)
        ) {
          LogUtils.w(TAG, "Install session aborted by system (%s); falling back", statusMessage)
          return
        }
        deleteStagedApk(appContext)
        toast(appContext, R.string.update_install_canceled)
      }
      else -> {
        cancelConfirm(appContext)
        if (
          shouldFallbackToSystemInstaller(status, statusMessage, wasUserPrompted(sessionId)) &&
            recordBoundedSession(fallbackAttemptedSessions, sessionId) &&
            handOffStagedApkToSystemInstaller(appContext)
        ) {
          LogUtils.w(TAG, "Install session rejected (%s); falling back", statusMessage)
          return
        }
        deleteStagedApk(appContext)
        LogUtils.e(TAG, "Install failed with status %d: %s", status, statusMessage)
        toast(appContext, R.string.update_install_failed)
      }
    }
  }

  /** Returns true if the APK that the install session was installing is already installed. */
  private fun isInstalled(context: Context, intent: Intent): Boolean {
    val packageName = intent.getStringExtra(UpdateReceiver.EXTRA_INSTALLED_PACKAGE) ?: return false
    val version = intent.getLongExtra(UpdateReceiver.EXTRA_INSTALLED_VERSION, -1L)
    if (version < 0) {
      return false
    }
    return try {
      val current = context.packageManager.getPackageInfo(packageName, 0)
      PackageInfoCompat.getLongVersionCode(current) >= version
    } catch (e: PackageManager.NameNotFoundException) {
      false
    }
  }

  /** Opens the accessibility settings for the newly installed Karsa, so the user turns it on. */
  private fun onMoved(context: Context, packageName: String) {
    LogUtils.i(TAG, "Installed Karsa, %s", packageName)
    val component = ComponentName(packageName, AppIdMove.SERVICE_CLASS)
    val intents = buildList {
      // The screen for a single service is on Android 12 and later, but Android lets only the
      // system installer open it. Some phones may grant it, so try it when it is granted.
      if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
          context.checkSelfPermission(PERMISSION_OPEN_DETAILS) == PackageManager.PERMISSION_GRANTED
      ) {
        add(
          Intent(ACTION_ACCESSIBILITY_DETAILS_SETTINGS)
            .putExtra(Intent.EXTRA_COMPONENT_NAME, component.flattenToString())
        )
      }
      // Otherwise the accessibility settings open, and Pixel phones highlight the new app.
      add(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).also {
          PreferenceSettingsUtils.attachSettingsHighlightBundle(it, component)
        }
      )
    }
    for (intent in intents) {
      try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        break
      } catch (e: ActivityNotFoundException) {
        LogUtils.w(TAG, "Cannot open %s: %s", intent.action, e)
      } catch (e: SecurityException) {
        LogUtils.w(TAG, "Cannot open %s: %s", intent.action, e)
      }
    }
    mainHandler.postDelayed(
      { toast(context, R.string.update_move_turn_on, Toast.LENGTH_LONG) },
      TOAST_AFTER_SCREEN_DELAY_MS,
    )
  }

  private fun toast(context: Context, @StringRes message: Int, duration: Int = Toast.LENGTH_SHORT) {
    Toast.makeText(context, message, duration).show()
  }
}
