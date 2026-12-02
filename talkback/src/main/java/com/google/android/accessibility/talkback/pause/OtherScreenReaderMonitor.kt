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

package com.google.android.accessibility.talkback.pause

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.dialog.BaseDialog
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Watches for another accessibility service holding touch exploration without polling.
 *
 * Uses [AccessibilityManager.AccessibilityServicesStateChangeListener] on Android 13+, and a
 * [ContentObserver] on `ENABLED_ACCESSIBILITY_SERVICES` plus a wait-only
 * [AccessibilityManager.TouchExplorationStateChangeListener] on Android 8 to 12.
 */
class OtherScreenReaderMonitor
@JvmOverloads
constructor(
  private val service: AccessibilityService,
  private val host: Host,
  @get:VisibleForTesting internal val handler: Handler = Handler(Looper.getMainLooper()),
  @get:VisibleForTesting internal val settleDelayMs: Long = SETTLE_DELAY_MS,
  @get:VisibleForTesting internal val sdkInt: Int = Build.VERSION.SDK_INT,
  @get:VisibleForTesting
  internal val enabledServicesSettingProvider: () -> String? = {
    Settings.Secure.getString(
      service.contentResolver,
      Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    )
  },
  @get:VisibleForTesting
  internal val enabledServiceInfosProvider: () -> List<AccessibilityServiceInfo> = {
    service
      .getSystemService(AccessibilityManager::class.java)
      ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
      .orEmpty()
  },
  @get:VisibleForTesting
  internal val labelProvider: (AccessibilityServiceInfo) -> String? = { info ->
    info.resolveInfo?.loadLabel(service.packageManager)?.toString()?.trim()
  },
) {

  /** Callbacks invoked on the main thread when conflicting screen readers appear or clear. */
  interface Host {
    fun onConflictDetected(names: List<String>)

    fun onConflictUpdated(names: List<String>)

    fun onConflictCleared()
  }

  private val accessibilityManager = service.getSystemService(AccessibilityManager::class.java)
  private val ownComponent = ComponentName(service, service.javaClass)

  private var started = false
  private var waitingForClear = false
  private var settlePending = false
  private var lastConflictNames: List<String> = emptyList()
  private var dialog: OtherScreenReaderDialog? = null

  private var servicesStateListener: Any? = null
  private var enabledServicesObserver: ContentObserver? = null
  private var touchExplorationListener: AccessibilityManager.TouchExplorationStateChangeListener? =
    null

  private val settleRunnable = Runnable {
    settlePending = false
    if (!started || !waitingForClear) {
      return@Runnable
    }
    val remaining = findConflictingScreenReaders()
    if (remaining.isNotEmpty()) {
      if (remaining != lastConflictNames) {
        lastConflictNames = remaining
        host.onConflictUpdated(remaining)
      }
      return@Runnable
    }
    waitingForClear = false
    lastConflictNames = emptyList()
    unregisterTouchExplorationListener()
    host.onConflictCleared()
  }

  /**
   * Starts event-driven monitoring and returns any other screen readers currently holding touch
   * exploration.
   */
  fun start(): List<String> {
    if (started) {
      return lastConflictNames
    }
    started = true
    registerMonitors()
    val conflicts = findConflictingScreenReaders()
    if (conflicts.isNotEmpty()) {
      waitingForClear = true
      lastConflictNames = conflicts
      if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
        registerTouchExplorationListener()
      }
    }
    return conflicts
  }

  /** Shows the warning dialog naming [names] when available. */
  fun showDialog(names: List<String>) {
    if (!started) {
      return
    }
    val warningDialog = dialog ?: OtherScreenReaderDialog(service).also { dialog = it }
    warningDialog.show(names)
  }

  /** Stops monitoring, cancels any pending settle timer, and closes the warning dialog. */
  fun stop() {
    started = false
    waitingForClear = false
    lastConflictNames = emptyList()
    cancelSettle()
    dismissDialog()
    unregisterMonitors()
    unregisterTouchExplorationListener()
  }

  @VisibleForTesting
  internal fun onStateChanged() {
    if (!started) {
      return
    }
    // Skip Binder IPC when Settings confirms Karsa is the only enabled accessibility service.
    if (!waitingForClear && isOnlyOwnComponent(enabledServicesSettingProvider(), ownComponent)) {
      return
    }
    val conflicts = findConflictingScreenReaders()
    if (conflicts.isNotEmpty()) {
      cancelSettle()
      if (!waitingForClear) {
        waitingForClear = true
        lastConflictNames = conflicts
        if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
          registerTouchExplorationListener()
        }
        host.onConflictDetected(conflicts)
        showDialog(conflicts)
      } else if (conflicts != lastConflictNames) {
        lastConflictNames = conflicts
        host.onConflictUpdated(conflicts)
      }
      return
    }

    if (waitingForClear) {
      dismissDialog()
      scheduleSettle()
    }
  }

  private fun findConflictingScreenReaders(): List<String> {
    if (isOnlyOwnComponent(enabledServicesSettingProvider(), ownComponent)) {
      return emptyList()
    }
    val services =
      try {
        enabledServiceInfosProvider()
      } catch (e: RuntimeException) {
        LogUtils.w(TAG, "Cannot query enabled accessibility services: %s", e)
        return emptyList()
      }
    val names = LinkedHashSet<String>(MAX_DISPLAYED_NAMES)
    var foundAny = false
    for (info in services) {
      if (!isConflictingScreenReader(info, ownComponent)) {
        continue
      }
      foundAny = true
      if (names.size < MAX_DISPLAYED_NAMES) {
        val label =
          try {
            labelProvider(info)?.takeIf { it.isNotEmpty() }
          } catch (e: RuntimeException) {
            null
          }
        if (label != null) {
          names.add(label)
        }
      }
    }
    if (!foundAny) {
      return emptyList()
    }
    return if (names.isEmpty()) listOf("") else names.toList()
  }

  private fun scheduleSettle() {
    if (settlePending) {
      return
    }
    settlePending = true
    handler.postDelayed(settleRunnable, settleDelayMs)
  }

  private fun cancelSettle() {
    if (settlePending) {
      handler.removeCallbacks(settleRunnable)
      settlePending = false
    }
  }

  private fun dismissDialog() {
    dialog?.dismissDialog()
  }

  private fun registerMonitors() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && sdkInt >= Build.VERSION_CODES.TIRAMISU) {
      registerApi33Listener()
    } else {
      registerLegacyObserver()
    }
  }

  private fun unregisterMonitors() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && sdkInt >= Build.VERSION_CODES.TIRAMISU) {
      unregisterApi33Listener()
    } else {
      unregisterLegacyObserver()
    }
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  private fun registerApi33Listener() {
    val manager = accessibilityManager ?: return
    if (servicesStateListener != null) {
      return
    }
    val listener = AccessibilityManager.AccessibilityServicesStateChangeListener { onStateChanged() }
    manager.addAccessibilityServicesStateChangeListener(service.mainExecutor, listener)
    servicesStateListener = listener
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  private fun unregisterApi33Listener() {
    val listener =
      servicesStateListener as? AccessibilityManager.AccessibilityServicesStateChangeListener
        ?: return
    servicesStateListener = null
    accessibilityManager?.removeAccessibilityServicesStateChangeListener(listener)
  }

  private fun registerLegacyObserver() {
    if (enabledServicesObserver != null) {
      return
    }
    val observer =
      object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
          onStateChanged()
        }
      }
    try {
      service.contentResolver.registerContentObserver(
        Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        /* notifyForDescendants= */ false,
        observer,
      )
      enabledServicesObserver = observer
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Cannot observe enabled accessibility services: %s", e)
    }
  }

  private fun unregisterLegacyObserver() {
    val observer = enabledServicesObserver ?: return
    enabledServicesObserver = null
    try {
      service.contentResolver.unregisterContentObserver(observer)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Cannot unregister accessibility services observer: %s", e)
    }
  }

  private fun registerTouchExplorationListener() {
    val manager = accessibilityManager ?: return
    if (touchExplorationListener != null) {
      return
    }
    val listener =
      AccessibilityManager.TouchExplorationStateChangeListener { onStateChanged() }
    manager.addTouchExplorationStateChangeListener(listener)
    touchExplorationListener = listener
  }

  private fun unregisterTouchExplorationListener() {
    val listener = touchExplorationListener ?: return
    touchExplorationListener = null
    accessibilityManager?.removeTouchExplorationStateChangeListener(listener)
  }

  companion object {
    private const val TAG = "OtherScreenReaderMonitor"
    private const val MAX_DISPLAYED_NAMES = 3

    // Match AppIdHandOver's delay so Android finishes tearing down the prior touch explorer.
    @VisibleForTesting internal const val SETTLE_DELAY_MS = 500L

    @JvmStatic
    internal fun isOnlyOwnComponent(
      enabledServicesSetting: String?,
      ownComponent: ComponentName,
    ): Boolean {
      if (enabledServicesSetting.isNullOrEmpty()) {
        return false
      }
      var sawOwn = false
      var start = 0
      val length = enabledServicesSetting.length
      while (start < length) {
        var end = enabledServicesSetting.indexOf(':', start)
        if (end < 0) {
          end = length
        }
        if (end > start) {
          val entry = enabledServicesSetting.substring(start, end)
          val parsed = ComponentName.unflattenFromString(entry) ?: return false
          if (parsed != ownComponent) {
            return false
          }
          sawOwn = true
        }
        start = end + 1
      }
      return sawOwn
    }

    @JvmStatic
    internal fun isConflictingScreenReader(
      info: AccessibilityServiceInfo,
      ownComponent: ComponentName,
    ): Boolean {
      val component = componentNameOf(info)
      if (component != null && component == ownComponent) {
        return false
      }
      return (info.flags and AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) != 0
    }

    @JvmStatic
    internal fun formatScreenReaderNames(names: List<String>): String? {
      val clean = names.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_DISPLAYED_NAMES).toList()
      return if (clean.isEmpty()) null else clean.joinToString(", ")
    }

    private fun componentNameOf(info: AccessibilityServiceInfo): ComponentName? {
      val serviceInfo = info.resolveInfo?.serviceInfo
      if (serviceInfo != null) {
        return ComponentName(serviceInfo.packageName, serviceInfo.name)
      }
      val id = info.id
      return if (id.isNullOrEmpty()) null else ComponentName.unflattenFromString(id)
    }
  }
}

private class OtherScreenReaderDialog(context: Context) :
  BaseDialog(context, R.string.dialog_title_other_screen_reader, /* pipeline= */ null) {

  private var message: String = context.getString(R.string.dialog_message_other_screen_reader_generic)

  init {
    setIncludeNegativeButton(false)
    setPositiveButtonStringRes(android.R.string.ok)
  }

  fun show(otherScreenReaderNames: List<String>) {
    val formatted = OtherScreenReaderMonitor.formatScreenReaderNames(otherScreenReaderNames)
    message =
      if (formatted != null) {
        context.getString(R.string.dialog_message_other_screen_reader_named, formatted)
      } else {
        context.getString(R.string.dialog_message_other_screen_reader_generic)
      }
    showDialog()
  }

  override fun handleDialogClick(buttonClicked: Int) {}

  override fun handleDialogDismiss() {}

  override fun getMessageString(): String = message

  override fun getCustomizedView(inflater: LayoutInflater): View? = null
}
