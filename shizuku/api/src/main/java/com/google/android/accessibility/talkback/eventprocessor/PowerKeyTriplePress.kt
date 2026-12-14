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

package com.google.android.accessibility.talkback.eventprocessor

/**
 * Intercepts three quick presses of the power button while forwarding single presses, double
 * presses, long presses, key combinations, and 4+ presses (such as Emergency SOS) to Android.
 *
 * All timestamps use the same monotonic millisecond clock.
 */
class PowerKeyTriplePress(
  private val timeoutMs: Long,
  private val callbacks: Callbacks,
) {
  interface Callbacks {
    /** Called when three quick presses finish without a fourth press within [timeoutMs]. */
    fun onTriplePress()

    /** Sends a live power key down or up event to Android. */
    fun emitPower(pressed: Boolean)

    /** Replays [count] buffered short power presses to Android. */
    fun replayTaps(count: Int)

    /** Returns false during ringing or active calls so power presses pass straight through. */
    fun canIntercept(): Boolean
  }

  private val passthroughWindowMs: Long = maxOf(timeoutMs * 2L, MIN_PASSTHROUGH_WINDOW_MS)
  private var pendingTaps: Int = 0
  private var holding: Boolean = false
  private var passthroughHeld: Boolean = false
  private var passthroughSequenceActive: Boolean = false
  private var passthroughSequenceUntil: Long = NO_DEADLINE
  private var deadline: Long = NO_DEADLINE

  /** Next monotonic timestamp when [advance] needs to run, or -1 if idle. */
  fun nextDeadlineMs(): Long = deadline

  /** Handles a physical power button press at [timeMs]. */
  fun onPowerDown(timeMs: Long) {
    advance(timeMs)
    if (holding || passthroughHeld) {
      return
    }
    val inSequence =
      passthroughSequenceUntil != NO_DEADLINE && timeMs <= passthroughSequenceUntil
    if (!callbacks.canIntercept() || inSequence) {
      flushPendingTaps()
      passthroughHeld = true
      passthroughSequenceActive = inSequence
      callbacks.emitPower(true)
      return
    }
    // A fourth press within the gap likely belongs to Android's 5-press Emergency SOS gesture.
    if (pendingTaps >= TRIPLE_COUNT) {
      flushPendingTaps()
      passthroughHeld = true
      passthroughSequenceActive = true
      callbacks.emitPower(true)
      return
    }
    holding = true
    deadline = timeMs + timeoutMs
  }

  /** Handles a physical power button release at [timeMs]. */
  fun onPowerUp(timeMs: Long) {
    advance(timeMs)
    if (passthroughHeld) {
      passthroughHeld = false
      callbacks.emitPower(false)
      if (passthroughSequenceActive) {
        passthroughSequenceActive = false
        passthroughSequenceUntil = timeMs + passthroughWindowMs
      }
      return
    }
    if (!holding) {
      return
    }
    holding = false
    pendingTaps++
    deadline = timeMs + timeoutMs
  }

  /**
   * Called before forwarding another key from the same input device. If power is currently held,
   * escalate immediately so combos such as Power + Volume Down (screenshot) work without delay.
   */
  fun onOtherKeyDown(timeMs: Long) {
    advance(timeMs)
    if (!holding) {
      return
    }
    deadline = NO_DEADLINE
    flushPendingTaps()
    holding = false
    passthroughHeld = true
    passthroughSequenceActive = false
    callbacks.emitPower(true)
  }

  /** Fires any timer due at or before [nowMs]. */
  fun advance(nowMs: Long) {
    if (passthroughSequenceUntil != NO_DEADLINE && nowMs > passthroughSequenceUntil) {
      passthroughSequenceUntil = NO_DEADLINE
    }
    if (deadline == NO_DEADLINE || nowMs < deadline) {
      return
    }
    deadline = NO_DEADLINE
    if (holding) {
      flushPendingTaps()
      holding = false
      passthroughHeld = true
      passthroughSequenceActive = false
      callbacks.emitPower(true)
      return
    }
    val taps = pendingTaps
    pendingTaps = 0
    if (taps == TRIPLE_COUNT) {
      callbacks.onTriplePress()
    } else if (taps > 0) {
      callbacks.replayTaps(taps)
    }
  }

  /** Releases any live forwarded press before closing the virtual output device. */
  fun releaseOnStop() {
    deadline = NO_DEADLINE
    pendingTaps = 0
    holding = false
    passthroughSequenceActive = false
    passthroughSequenceUntil = NO_DEADLINE
    if (passthroughHeld) {
      passthroughHeld = false
      callbacks.emitPower(false)
    }
  }

  private fun flushPendingTaps() {
    deadline = NO_DEADLINE
    val taps = pendingTaps
    pendingTaps = 0
    if (taps > 0) {
      callbacks.replayTaps(taps)
    }
  }

  companion object {
    const val NO_DEADLINE = -1L
    const val DEFAULT_TIMEOUT_MS = 200L
    const val MIN_TIMEOUT_MS = 100L
    const val MAX_TIMEOUT_MS = 1000L
    private const val TRIPLE_COUNT = 3
    private const val MIN_PASSTHROUGH_WINDOW_MS = 500L
  }
}
