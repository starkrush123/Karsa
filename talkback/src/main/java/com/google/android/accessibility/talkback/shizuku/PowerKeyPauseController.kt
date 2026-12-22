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

package com.google.android.accessibility.talkback.shizuku

import android.content.Context
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.RemoteException
import android.util.Log
import android.view.Display
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.eventprocessor.PowerKeyTriplePress
import com.google.android.accessibility.utils.FormFactorUtils
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Watches for three quick presses of the power button while the screen is on via Shizuku or root,
 * and toggles Karsa pause directly without turning off the display.
 */
class PowerKeyPauseController(
  context: Context,
  private val onTriplePress: Runnable,
) : DisplayManager.DisplayListener {

  enum class Status {
    DISABLED,
    UNAVAILABLE,
    ACTIVE,
    WAITING_SCREEN_ON,
    SHIZUKU_NOT_READY,
    PERMISSION_NEEDED,
    FAILED,
  }

  private val appContext = context.applicationContext
  private val main = Handler(Looper.getMainLooper())
  private val displays = appContext.getSystemService(DisplayManager::class.java)
  private val power = appContext.getSystemService(PowerManager::class.java)

  private var enabled = false
  private var timeoutMs = PowerKeyTriplePress.DEFAULT_TIMEOUT_MS
  private var active = false
  private var listening = false
  private var stoppedThisScreenOn = false

  @Volatile private var session: Session? = null
  private val connected: (IShizukuGrants) -> Unit = { session?.register(it) }
  private val ready: () -> Unit = { main.post { refresh() } }

  fun reload(prefs: SharedPreferences) {
    val key = appContext.getString(R.string.pref_power_key_pause_key)
    val timeoutKey = appContext.getString(R.string.pref_power_key_pause_timeout_key)
    val nextEnabled = prefs.getBoolean(key, false)
    val rawTimeout =
      try {
        prefs.getString(timeoutKey, PowerKeyTriplePress.DEFAULT_TIMEOUT_MS.toString())
      } catch (_: ClassCastException) {
        null
      }
    val nextTimeout =
      rawTimeout
        ?.toLongOrNull()
        ?.coerceIn(PowerKeyTriplePress.MIN_TIMEOUT_MS, PowerKeyTriplePress.MAX_TIMEOUT_MS)
        ?: PowerKeyTriplePress.DEFAULT_TIMEOUT_MS
    if (enabled != nextEnabled || timeoutMs != nextTimeout) {
      enabled = nextEnabled
      timeoutMs = nextTimeout
      stoppedThisScreenOn = false
      updateListening()
    }
  }

  fun setActive(value: Boolean) {
    if (active == value) return
    active = value
    updateListening()
  }

  fun shutdown() {
    active = false
    enabled = false
    updateListening()
  }

  private fun isSupportedDevice(): Boolean =
    !FormFactorUtils.isAndroidWear() &&
      !FormFactorUtils.isAndroidTv() &&
      ShizukuShell.isAvailable(appContext)

  private fun updateListening() {
    val shouldListen = active && enabled && isSupportedDevice()
    if (listening != shouldListen) {
      listening = shouldListen
      if (shouldListen) {
        displays?.registerDisplayListener(this, main)
        ShizukuShell.addConnectListener(connected)
        ShizukuShell.hold(appContext)
        try {
          ShellAccess.addReadyListener(appContext, ready)
        } catch (failure: RuntimeException) {
          Log.w(TAG, "Cannot listen for Shizuku or root", failure)
        }
      } else {
        displays?.unregisterDisplayListener(this)
        ShellAccess.removeReadyListener(ready)
        ShizukuShell.removeConnectListener(connected)
        refresh()
        ShizukuShell.release()
        return
      }
    }
    refresh()
  }

  fun refresh() {
    val on = screenOn()
    if (!on) {
      stoppedThisScreenOn = false
    }
    if (!enabled) {
      stopSession()
      publishStatus(Status.DISABLED, null)
      return
    }
    if (!isSupportedDevice()) {
      stopSession()
      publishStatus(Status.UNAVAILABLE, null)
      return
    }
    if (!listening) {
      stopSession()
      return
    }
    if (!ShizukuGrants.isReady()) {
      stopSession()
      publishStatus(Status.SHIZUKU_NOT_READY, null)
      return
    }
    if (!ShizukuShell.isAllowed()) {
      stopSession()
      publishStatus(Status.PERMISSION_NEEDED, null)
      return
    }
    if (!on) {
      stopSession()
      publishStatus(Status.WAITING_SCREEN_ON, null)
      return
    }
    if (stoppedThisScreenOn) {
      stopSession()
      return
    }
    val previous = session
    if (previous != null && previous.timeoutMs == timeoutMs) {
      return
    }
    val next = Session(timeoutMs)
    session = next
    previous?.stop()
    ShizukuShell.call(appContext, { next.register(it) }) { registered ->
      if (registered == null && session === next) {
        session = null
        publishStatus(Status.FAILED, null)
      }
    }
  }

  private fun stopSession() {
    val previous = session ?: return
    session = null
    previous.stop()
  }

  private fun screenOn(): Boolean {
    val interactive = power?.isInteractive == true
    val state = displays?.getDisplay(Display.DEFAULT_DISPLAY)?.state
    return interactive && state != Display.STATE_OFF
  }

  override fun onDisplayAdded(displayId: Int) = Unit

  override fun onDisplayRemoved(displayId: Int) = Unit

  override fun onDisplayChanged(displayId: Int) {
    if (displayId == Display.DEFAULT_DISPLAY) refresh()
  }

  private inner class Session(val timeoutMs: Long) : IPowerKeyTriplePressListener.Stub() {
    @Volatile private var service: IShizukuGrants? = null

    /** Runs on ShizukuShell's commands thread. */
    fun register(connected: IShizukuGrants): Boolean {
      if (session !== this || service === connected) return true
      val error = connected.watchPowerKeyTriplePress(timeoutMs, this)
      if (error != null) {
        Log.w(TAG, "Cannot watch power key: $error")
        main.post {
          if (session === this) {
            session = null
            stoppedThisScreenOn = true
            publishStatus(Status.FAILED, error)
          }
        }
        return false
      }
      service = connected
      main.post {
        if (session === this) {
          publishStatus(Status.ACTIVE, null)
        }
      }
      if (session !== this) stop()
      return true
    }

    /** Oneway so releasing the power button does not queue behind another shell command. */
    fun stop() {
      try {
        service?.stopPowerKeyTriplePress(this)
      } catch (_: RemoteException) {
        // The service already stopped.
      }
    }

    override fun onTriplePress() {
      main.post {
        if (session === this && screenOn()) {
          Log.i(TAG, "Power key triple press toggled pause")
          this@PowerKeyPauseController.onTriplePress.run()
        }
      }
    }

    override fun stopped(reason: String?) {
      main.post {
        if (session !== this) return@post
        session = null
        if (reason != null) {
          Log.w(TAG, "Power key returned to Android: $reason")
          stoppedThisScreenOn = true
          publishStatus(Status.FAILED, reason)
        } else if (!screenOn()) {
          publishStatus(Status.WAITING_SCREEN_ON, null)
        }
      }
    }
  }

  companion object {
    private const val TAG = "PowerKeyPause"
    private const val MAX_LISTENERS = 16

    @Volatile private var currentStatus: Status = Status.DISABLED
    @Volatile private var currentError: String? = null
    private val statusListeners = CopyOnWriteArrayList<Runnable>()

    @JvmStatic fun lastStatus(): Status = currentStatus

    @JvmStatic fun lastError(): String? = currentError

    @JvmStatic
    fun addStatusListener(listener: Runnable) {
      if (statusListeners.size >= MAX_LISTENERS || statusListeners.contains(listener)) return
      statusListeners.add(listener)
    }

    @JvmStatic
    fun removeStatusListener(listener: Runnable) {
      statusListeners.remove(listener)
    }

    private fun publishStatus(status: Status, error: String?) {
      if (currentStatus == status && currentError == error) return
      currentStatus = status
      currentError = error
      for (listener in statusListeners) {
        listener.run()
      }
    }
  }
}
