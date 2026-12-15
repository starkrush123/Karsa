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

import kotlin.math.max
import kotlin.math.min

/**
 * Streaming buffer and JNI wrapper for the native Rust Sonic time-stretcher. Falls back to
 * passthrough if the native library is unavailable.
 */
internal class SonicTimeStretcher(
  private val sampleRate: Int,
  private val channels: Int,
  speed: Float,
  private val speedUpFn: (FloatArray, Int, Int, Int, Float, FloatArray, FloatArray) -> Long =
    NativeAudioDsp::trySonicSpeedUp,
) {
  private val speed = speed.coerceIn(1f, SpeechRateBoost.MAX_MULTIPLIER)
  private val minPeriod = max(1, sampleRate / MAX_PITCH_HZ)
  private val maxPeriod = max(minPeriod + 1, sampleRate / MIN_PITCH_HZ)
  private val maxRequired = maxPeriod * 2
  private val maxBufferedFrames = max(maxRequired * 4, sampleRate * MAX_BUFFER_SECONDS)

  // State layout shared with Rust JNI: [prevPeriod, prevMinDiff, timeError].
  private val state = FloatArray(3)
  private var inputBuf = FloatArray(maxRequired * 2 * channels)
  private var bufferedFrames = 0
  private var outScratch = FloatArray(maxRequired * 2 * channels)
  private var nativeFailed = false

  /** Processes interleaved [samples] and returns sped-up frames ready for playback. */
  fun process(samples: FloatArray): FloatArray {
    val totalFrames = samples.size / channels
    if (totalFrames <= 0) return FloatArray(0)
    if (speed <= 1.0001f || nativeFailed) return samples.copyOf(totalFrames * channels)

    // Process large inputs in bounded slices so inputBuf stays within maxBufferedFrames.
    if (bufferedFrames + totalFrames <= maxBufferedFrames) {
      appendInput(samples, 0, totalFrames)
      return drainAvailable()
    }
    val chunks = ArrayList<FloatArray>()
    var totalOut = 0
    var offset = 0
    while (offset < totalFrames) {
      val room = max(1, maxBufferedFrames - bufferedFrames)
      val take = min(room, totalFrames - offset)
      appendInput(samples, offset, take)
      offset += take
      val piece = drainAvailable()
      if (piece.isNotEmpty()) {
        chunks.add(piece)
        totalOut += piece.size
      }
    }
    if (totalOut == 0) return FloatArray(0)
    if (chunks.size == 1) return chunks[0]
    val merged = FloatArray(totalOut)
    var dst = 0
    for (piece in chunks) {
      piece.copyInto(merged, dst)
      dst += piece.size
    }
    return merged
  }

  /** Flushes remaining buffered frames at the end of an utterance without adding trailing silence. */
  fun flush(): FloatArray {
    val remaining = bufferedFrames
    if (remaining <= 0) return FloatArray(0)
    if (speed <= 1.0001f || nativeFailed) {
      val out = inputBuf.copyOf(remaining * channels)
      resetState()
      return out
    }
    val expectedFrames = ((remaining / speed) + 0.5f).toInt().coerceAtLeast(1)
    val padFrames = maxRequired * 2
    ensureInputCapacity(remaining + padFrames)
    inputBuf.fill(0f, remaining * channels, (remaining + padFrames) * channels)
    bufferedFrames = remaining + padFrames
    val raw = drainAvailable()
    val failed = nativeFailed
    resetState()
    if (failed) {
      return raw.copyOf(min(raw.size, remaining * channels))
    }
    val keepSamples = min(raw.size, expectedFrames * channels)
    return if (keepSamples == raw.size) raw else raw.copyOf(keepSamples)
  }

  private fun resetState() {
    bufferedFrames = 0
    state.fill(0f)
  }

  private fun appendInput(samples: FloatArray, frameOffset: Int, frameCount: Int) {
    ensureInputCapacity(bufferedFrames + frameCount)
    samples.copyInto(
      inputBuf,
      destinationOffset = bufferedFrames * channels,
      startIndex = frameOffset * channels,
      endIndex = (frameOffset + frameCount) * channels,
    )
    bufferedFrames += frameCount
  }

  private fun ensureInputCapacity(neededFrames: Int) {
    val neededSamples = neededFrames * channels
    if (inputBuf.size >= neededSamples) return
    val capFrames =
      min(maxBufferedFrames + maxRequired * 2, max(neededFrames, inputBuf.size / channels * 2))
    val grown = FloatArray(max(neededSamples, capFrames * channels))
    inputBuf.copyInto(grown, 0, 0, bufferedFrames * channels)
    inputBuf = grown
  }

  private fun drainAvailable(): FloatArray {
    if (nativeFailed) {
      val pass = inputBuf.copyOf(bufferedFrames * channels)
      bufferedFrames = 0
      return pass
    }
    if (bufferedFrames < maxRequired) return FloatArray(0)
    val neededOutSamples = bufferedFrames * channels
    if (outScratch.size < neededOutSamples) {
      outScratch = FloatArray(neededOutSamples)
    }
    val packed =
      speedUpFn(
        inputBuf,
        bufferedFrames,
        channels,
        sampleRate,
        speed,
        state,
        outScratch,
      )
    if (packed < 0L) {
      nativeFailed = true
      val pass = inputBuf.copyOf(bufferedFrames * channels)
      bufferedFrames = 0
      return pass
    }
    val consumed = (packed ushr 32).toInt()
    val written = (packed and 0xFFFFFFFFL).toInt()
    if (consumed > 0) {
      val remaining = bufferedFrames - consumed
      if (remaining > 0) {
        inputBuf.copyInto(
          inputBuf,
          destinationOffset = 0,
          startIndex = consumed * channels,
          endIndex = bufferedFrames * channels,
        )
      }
      bufferedFrames = remaining
    }
    return if (written > 0) outScratch.copyOf(written * channels) else FloatArray(0)
  }

  companion object {
    private const val MIN_PITCH_HZ = 65
    private const val MAX_PITCH_HZ = 400
    private const val MAX_BUFFER_SECONDS = 4
  }
}
