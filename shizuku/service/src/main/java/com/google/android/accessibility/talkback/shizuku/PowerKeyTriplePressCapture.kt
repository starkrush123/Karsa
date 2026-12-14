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
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.RemoteException
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import android.view.Display
import com.google.android.accessibility.talkback.eventprocessor.PowerKeyTriplePress
import java.io.File
import java.io.IOException

/** Owns the built-in power key hardware device(s) for one screen-on interval. */
internal class PowerKeyTriplePressCapture(
  private val context: Context,
  private val timeoutMs: Long,
  private val listener: IPowerKeyTriplePressListener,
) : AutoCloseable {
  private val power = context.getSystemService(PowerManager::class.java)
  private val displays = context.getSystemService(DisplayManager::class.java)
  private val audio = context.getSystemService(AudioManager::class.java)
  private val stopPipe = ParcelFileDescriptor.createPipe()
  private val death = IBinder.DeathRecipient { stop(byClient = true) }
  private val worker = Thread({ capture() }, TAG)
  @Volatile private var stopped = false
  @Volatile private var stoppedByClient = false

  fun isWatching(callback: IPowerKeyTriplePressListener): Boolean =
    listener.asBinder() == callback.asBinder()

  fun start() {
    try {
      listener.asBinder().linkToDeath(death, 0)
      worker.start()
    } catch (failure: Exception) {
      stop(byClient = true)
      stopPipe[0].close()
      throw failure
    }
  }

  @Synchronized
  private fun stop(byClient: Boolean) {
    if (byClient) stoppedByClient = true
    if (!stopped) {
      stopped = true
      runCatching { stopPipe[1].close() }
    }
  }

  override fun close() {
    stop(byClient = true)
    worker.join(1000)
  }

  private fun screenOn(): Boolean {
    if (stopped) return false
    val interactive = power?.isInteractive == true
    val state = displays?.getDisplay(Display.DEFAULT_DISPLAY)?.state
    return interactive && state != Display.STATE_OFF
  }

  private fun capture() {
    val devices = mutableListOf<ParcelFileDescriptor>()
    val allKeyCodes = LinkedHashSet<Int>()
    var reason: String? = null
    val displayThread = HandlerThread(TAG).apply { start() }
    val displayListener =
      object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
          if (displayId == Display.DEFAULT_DISPLAY && !screenOn()) stop(byClient = false)
        }
      }
    try {
      PowerKeyDevice.ensureLoaded(context)
      displays?.registerDisplayListener(displayListener, Handler(displayThread.looper))
      if (!screenOn()) return
      for (file in File("/dev/input").listFiles().orEmpty()) {
        if (!EVENT_NODE.matches(file.name)) continue
        val device =
          try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
          } catch (_: IOException) {
            continue
          }
        val keys =
          try {
            PowerKeyDevice.supportedKeys(device.fd)
          } catch (failure: Throwable) {
            device.close()
            throw failure
          }
        if (keys == null || keys.isEmpty()) {
          device.close()
          continue
        }
        devices += device
        keys.forEach { allKeyCodes += it }
      }
      check(devices.isNotEmpty() && KEY_POWER in allKeyCodes) { "No built-in power key device" }
      check(allKeyCodes.size <= MAX_OUTPUT_KEYS) { "Too many keys on power key device" }
      ParcelFileDescriptor.open(File("/dev/uinput"), ParcelFileDescriptor.MODE_WRITE_ONLY).use { output ->
        check(PowerKeyDevice.createOutput(output.fd, allKeyCodes.toIntArray())) {
          "Cannot create virtual power key device"
        }
        if (!waitForOutput()) return
        if (!waitForKeysReleased(devices)) return
        val grabbedAt = LongArray(devices.size)
        try {
          for ((index, device) in devices.withIndex()) {
            if (!screenOn()) return
            checkNoKeysDown(device)
            grabbedAt[index] = SystemClock.uptimeMillis()
            check(PowerKeyDevice.grab(device.fd)) { "Cannot grab power key device" }
            checkNoKeysDown(device)
          }
          Log.i(TAG, "Watching built-in power key while display is on")
          readKeys(devices, grabbedAt, output.fd)
        } finally {
          // Closing the physical fds returns the power button to Android immediately.
          devices.forEach { runCatching { it.close() } }
          devices.clear()
          Log.i(TAG, "Returned built-in power key to Android")
        }
      }
    } catch (failure: Exception) {
      if (!stopped) {
        Log.w(TAG, "Leaving power key to Android", failure)
        reason = failure.message ?: failure.toString()
      }
    } catch (failure: LinkageError) {
      if (!stopped) {
        Log.w(TAG, "Cannot load power key support", failure)
        reason = "Cannot load power key support: $failure"
      }
    } finally {
      devices.forEach { runCatching { it.close() } }
      runCatching { displays?.unregisterDisplayListener(displayListener) }
      displayThread.quitSafely()
      stop(byClient = false)
      runCatching { stopPipe[0].close() }
      runCatching { listener.asBinder().unlinkToDeath(death, 0) }
      if (!stoppedByClient) {
        try {
          listener.stopped(reason)
        } catch (_: RemoteException) {
          // Karsa stopped.
        }
      }
    }
  }

  private fun waitForKeysReleased(devices: List<ParcelFileDescriptor>): Boolean {
    val stopFd = pollFd(stopPipe[0])
    val until = SystemClock.uptimeMillis() + KEY_RELEASE_WAIT_MS
    while (screenOn()) {
      var anyDown = false
      for (device in devices) {
        val state = PowerKeyDevice.anyKeyDown(device.fd)
        check(state >= 0) { "Cannot read power key state" }
        if (state != 0) {
          anyDown = true
          break
        }
      }
      if (!anyDown) return true
      check(SystemClock.uptimeMillis() < until) { "Power key stayed held when display turned on" }
      if (Os.poll(arrayOf(stopFd), POLL_STEP_MS) > 0) return false
    }
    return false
  }

  private fun checkNoKeysDown(device: ParcelFileDescriptor) {
    val down = PowerKeyDevice.anyKeyDown(device.fd)
    check(down >= 0) { "Cannot read power key state" }
    check(down == 0) { "Power key held during grab" }
  }

  /** Waits for Android to register the virtual fallback device before grabbing physical hardware. */
  private fun waitForOutput(): Boolean {
    val input = context.getSystemService(InputManager::class.java) ?: return false
    val stopFd = pollFd(stopPipe[0])
    val until = SystemClock.uptimeMillis() + OUTPUT_START_TIMEOUT_MS
    while (screenOn()) {
      if (input.inputDeviceIds.any { input.getInputDevice(it)?.name == OUTPUT_NAME }) return true
      check(SystemClock.uptimeMillis() < until) { "Android did not register power key fallback" }
      if (Os.poll(arrayOf(stopFd), POLL_STEP_MS) > 0) return false
    }
    return false
  }

  private fun readKeys(devices: List<ParcelFileDescriptor>, grabbedAt: LongArray, output: Int) {
    val stopFd = pollFd(stopPipe[0])
    val sources = (listOf(stopPipe[0]) + devices).map(::pollFd).toTypedArray()
    val edge = LongArray(3)
    val otherHeld = HashSet<Int>()

    fun emitKey(keyCode: Int, pressed: Boolean) {
      check(PowerKeyDevice.emit(output, keyCode, pressed)) { "Power key fallback disconnected" }
    }

    val state =
      PowerKeyTriplePress(
        timeoutMs = timeoutMs,
        callbacks =
          object : PowerKeyTriplePress.Callbacks {
            override fun onTriplePress() {
              if (!screenOn()) return
              try {
                listener.onTriplePress()
              } catch (_: RemoteException) {
                stop(byClient = true)
              }
            }

            override fun emitPower(pressed: Boolean) {
              emitKey(KEY_POWER, pressed)
            }

            override fun replayTaps(count: Int) {
              for (i in 0 until count) {
                emitKey(KEY_POWER, true)
                val continued = sleepInterruptible(stopFd, REPLAY_HOLD_MS)
                emitKey(KEY_POWER, false)
                if (!continued) return
                if (i + 1 < count && !sleepInterruptible(stopFd, REPLAY_GAP_MS)) return
              }
            }

            override fun canIntercept(): Boolean = canInterceptNow()
          },
      )

    try {
      while (!stopped && screenOn()) {
        val waitMs = pollTimeoutMs(state.nextDeadlineMs())
        val ready = Os.poll(sources, waitMs)
        if (sources[0].revents.toInt() != 0 || !screenOn()) return
        if (ready == 0) {
          state.advance(SystemClock.uptimeMillis())
          continue
        }
        for (index in devices.indices) {
          val flags = sources[index + 1].revents.toInt()
          if (flags == 0) continue
          check(flags and INVALID_FD == 0) { "Power key device disconnected" }
          if (flags and OsConstants.POLLIN == 0) continue
          val status = PowerKeyDevice.readKeyEdge(devices[index].fd, edge)
          check(status >= 0) { "Power key input overrun or disconnected" }
          if (status == 0) continue
          val eventTime = edge[0]
          if (eventTime < grabbedAt[index]) continue
          val keyCode = edge[1].toInt()
          val pressed = edge[2] != 0L
          if (keyCode == KEY_POWER) {
            if (pressed) state.onPowerDown(eventTime) else state.onPowerUp(eventTime)
          } else {
            // Forward non-power keys on shared devices immediately without adding latency.
            if (pressed) {
              state.onOtherKeyDown(eventTime)
              otherHeld.add(keyCode)
              emitKey(keyCode, true)
            } else if (otherHeld.remove(keyCode)) {
              emitKey(keyCode, false)
            }
          }
        }
      }
    } finally {
      runCatching { state.releaseOnStop() }
      for (keyCode in otherHeld) {
        runCatching { emitKey(keyCode, false) }
      }
      otherHeld.clear()
    }
  }

  private fun canInterceptNow(): Boolean {
    val mode = audio?.mode ?: return true
    return mode != AudioManager.MODE_RINGTONE && mode != AudioManager.MODE_IN_CALL
  }

  private fun pollTimeoutMs(deadline: Long): Int {
    if (deadline == PowerKeyTriplePress.NO_DEADLINE) return -1
    return (deadline - SystemClock.uptimeMillis()).coerceAtLeast(0L).toInt()
  }

  private fun sleepInterruptible(stopFd: StructPollfd, durationMs: Int): Boolean {
    stopFd.revents = 0
    return Os.poll(arrayOf(stopFd), durationMs) == 0 && !stopped
  }

  private fun pollFd(descriptor: ParcelFileDescriptor): StructPollfd =
    StructPollfd().apply {
      fd = descriptor.fileDescriptor
      events = OsConstants.POLLIN.toShort()
    }

  companion object {
    private const val TAG = "PowerKeyTriplePress"
    private const val OUTPUT_NAME = "Karsa Power Key"
    private const val KEY_POWER = 116
    private const val MAX_OUTPUT_KEYS = 64
    private const val OUTPUT_START_TIMEOUT_MS = 750L
    private const val KEY_RELEASE_WAIT_MS = 1_500L
    private const val POLL_STEP_MS = 25
    private const val REPLAY_HOLD_MS = 15
    private const val REPLAY_GAP_MS = 20
    private val EVENT_NODE = Regex("event[0-9]+")
    private val INVALID_FD = OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL
  }
}

private object PowerKeyDevice {
  @Volatile private var loaded = false

  @Synchronized
  fun ensureLoaded(context: Context) {
    if (loaded) return
    try {
      System.loadLibrary("karsa_volume_keys")
      loaded = true
      return
    } catch (first: UnsatisfiedLinkError) {
      val nativeDir = context.applicationInfo?.nativeLibraryDir
      val candidate = nativeDir?.let { File(it, "libkarsa_volume_keys.so") }
      if (candidate != null && candidate.isFile) {
        System.load(candidate.absolutePath)
        loaded = true
        return
      }
      throw first
    }
  }

  external fun supportedKeys(fd: Int): IntArray?
  external fun anyKeyDown(fd: Int): Int
  external fun grab(fd: Int): Boolean
  external fun readKeyEdge(fd: Int, out: LongArray): Int
  external fun createOutput(fd: Int, keyCodes: IntArray): Boolean
  external fun emit(fd: Int, keyCode: Int, pressed: Boolean): Boolean
}
