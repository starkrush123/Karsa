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

package com.google.android.accessibility.utils.output

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Build

/**
 * Shared direct-output routing state between the router and Karsa's in-process audio players.
 *
 * Setting [AudioTrack.setPreferredDevice] overrides system strategy routing (including Bluetooth
 * A2DP and LE Audio) without using call-mode communication routing or a silent keep-alive track.
 */
object AudioOutputRoute {

  /** Notified when players report that direct routing cannot handle playback on its own. */
  fun interface FallbackStateListener {
    fun onFallbackStateChanged()
  }

  @Volatile
  @JvmStatic
  var preferredDevice: AudioDeviceInfo? = null
    private set

  @Volatile private var directRouteMismatch: Boolean = false
  @Volatile private var crossProcessSpeechFallback: Boolean = false
  @Volatile private var listener: FallbackStateListener? = null

  /** Updates the preferred sink for in-process players and pushes it to active low-latency tracks. */
  @JvmStatic
  fun setPreferredDevice(device: AudioDeviceInfo?) {
    val previous = preferredDevice
    val changed = previous?.id != device?.id || previous?.type != device?.type
    preferredDevice = device
    if (changed) {
      val hadMismatch = directRouteMismatch
      directRouteMismatch = false
      LowLatencyAudio.applyPreferredOutputAll()
      if (hadMismatch) {
        listener?.onFallbackStateChanged()
      }
    }
  }

  /** Registers [fallbackListener] for fallback state changes; pass null to clear. */
  @JvmStatic
  fun setFallbackStateListener(fallbackListener: FallbackStateListener?) {
    listener = fallbackListener
  }

  /** Whether an Android 12+ communication-device fallback is currently needed. */
  @JvmStatic
  fun isFallbackNeeded(): Boolean = crossProcessSpeechFallback || directRouteMismatch

  /** Records whether speech is playing outside Karsa's process (engine playback). */
  @JvmStatic
  fun setCrossProcessSpeechFallback(needed: Boolean) {
    if (crossProcessSpeechFallback == needed) return
    crossProcessSpeechFallback = needed
    listener?.onFallbackStateChanged()
  }

  /** Records whether an active [AudioTrack] ignored [preferredDevice] and routed elsewhere. */
  @JvmStatic
  fun reportDirectRouteMismatch(mismatched: Boolean) {
    if (directRouteMismatch == mismatched) return
    directRouteMismatch = mismatched
    listener?.onFallbackStateChanged()
  }

  /** Applies [preferredDevice] to [track], restoring system routing when null. */
  @JvmStatic
  fun applyTo(track: AudioTrack?) {
    if (track == null) return
    try {
      val target = preferredDevice
      if (track.preferredDevice?.id != target?.id) {
        track.preferredDevice = target
      }
    } catch (_: IllegalStateException) {
      // Track was already released.
    }
  }

  /** Applies [preferredDevice] to [player] on Android 9+, where MediaPlayer supports it. */
  @JvmStatic
  fun applyTo(player: MediaPlayer?) {
    if (player == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
    try {
      val target = preferredDevice
      if (player.preferredDevice?.id != target?.id) {
        player.preferredDevice = target
      }
    } catch (_: IllegalStateException) {
      // Player was already released.
    }
  }

  /** Returns whether [actual] matches [expected] by port ID or equivalent output type. */
  @JvmStatic
  fun matchesDevice(expected: AudioDeviceInfo, actual: AudioDeviceInfo?): Boolean {
    if (actual == null) return false
    return actual.id == expected.id || isEquivalentType(expected.type, actual.type)
  }

  /** Returns whether [actualType] satisfies a request for [expectedType]. */
  @JvmStatic
  fun isEquivalentType(expectedType: Int, actualType: Int): Boolean {
    if (expectedType == actualType) return true
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        expectedType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    ) {
      return actualType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE
    }
    return false
  }

  /** Resets all state for tests. */
  @JvmStatic
  fun resetForTesting() {
    preferredDevice = null
    directRouteMismatch = false
    crossProcessSpeechFallback = false
    listener = null
  }
}
