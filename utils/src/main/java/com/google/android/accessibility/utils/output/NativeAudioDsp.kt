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

import com.google.android.libraries.accessibility.utils.log.LogUtils

/** JNI bridge to the Rust audio DSP library with silent Kotlin fallback when unavailable. */
object NativeAudioDsp {
  private const val TAG = "NativeAudioDsp"

  @Volatile
  private var available: Boolean = loadLibrary()

  private fun loadLibrary(): Boolean =
    try {
      System.loadLibrary("karsa_audio_dsp")
      true
    } catch (e: Throwable) {
      LogUtils.i(TAG, "Using Kotlin audio DSP fallback: %s", e.javaClass.simpleName)
      false
    }

  @JvmStatic
  fun isAvailable(): Boolean = available

  @JvmStatic
  fun tryRenderSinc(
    input: FloatArray,
    bufferFrames: Int,
    channels: Int,
    inRate: Int,
    outRate: Int,
    dropped: Long,
    startOutIndex: Long,
    kernelFlat: FloatArray,
    out: FloatArray,
    outFrames: Int,
  ): Boolean {
    if (!available) return false
    return try {
      renderSinc(
        input,
        bufferFrames,
        channels,
        inRate,
        outRate,
        dropped,
        startOutIndex,
        kernelFlat,
        out,
        outFrames,
      )
    } catch (_: UnsatisfiedLinkError) {
      available = false
      false
    }
  }

  @JvmStatic
  fun tryProcessEqualizer(
    samples: FloatArray,
    channels: Int,
    bandCoeffs: FloatArray,
    bandState: FloatArray,
    compress: Boolean,
    crossoverCoeffs: FloatArray,
    crossoverState: FloatArray,
    compParams: FloatArray,
    compState: FloatArray,
    limit: Boolean,
    limiterRelease: Float,
    limiterCeiling: Float,
    limiterState: FloatArray,
  ): Boolean {
    if (!available) return false
    return try {
      processEqualizer(
        samples,
        channels,
        bandCoeffs,
        bandState,
        compress,
        crossoverCoeffs,
        crossoverState,
        compParams,
        compState,
        limit,
        limiterRelease,
        limiterCeiling,
        limiterState,
      )
    } catch (_: UnsatisfiedLinkError) {
      available = false
      false
    }
  }

  @JvmStatic
  fun tryPcm16ToFloat(input: ByteArray, out: FloatArray): Boolean {
    if (!available) return false
    return try {
      pcm16ToFloat(input, out)
    } catch (_: UnsatisfiedLinkError) {
      available = false
      false
    }
  }

  @JvmStatic
  fun tryMixSpeech(
    src: FloatArray,
    srcFrameOffset: Int,
    dst: FloatArray,
    dstFrameOffset: Int,
    frames: Int,
    left: Float,
    right: Float,
  ): Boolean {
    if (!available) return false
    return try {
      mixSpeech(src, srcFrameOffset, dst, dstFrameOffset, frames, left, right)
    } catch (_: UnsatisfiedLinkError) {
      available = false
      false
    }
  }

  @JvmStatic
  fun tryMixClip(
    clipFrames: FloatArray,
    channels: Int,
    startPos: Double,
    step: Double,
    left: Float,
    right: Float,
    dst: FloatArray,
    burstFrames: Int,
  ): Double {
    if (!available) return Double.NaN
    return try {
      mixClip(clipFrames, channels, startPos, step, left, right, dst, burstFrames)
    } catch (_: UnsatisfiedLinkError) {
      available = false
      Double.NaN
    }
  }

  @JvmStatic
  fun trySanitizeAndClamp(buf: FloatArray): Boolean {
    if (!available) return false
    return try {
      sanitizeAndClamp(buf)
    } catch (_: UnsatisfiedLinkError) {
      available = false
      false
    }
  }

  /**
   * Speeds up interleaved PCM frames with Sonic. Returns `(consumedFrames shl 32) or writtenFrames`,
   * or `-1L` when unavailable or invalid.
   */
  @JvmStatic
  fun trySonicSpeedUp(
    input: FloatArray,
    inputFrames: Int,
    channels: Int,
    sampleRate: Int,
    speed: Float,
    state: FloatArray,
    out: FloatArray,
  ): Long {
    if (!available) return -1L
    return try {
      sonicSpeedUp(input, inputFrames, channels, sampleRate, speed, state, out)
    } catch (_: UnsatisfiedLinkError) {
      available = false
      -1L
    }
  }

  @JvmStatic
  fun tryRenderHrtfStereo(
    mono: FloatArray,
    leftIr: FloatArray,
    rightIr: FloatArray,
    outStereo: FloatArray,
  ): Boolean {
    if (!available) return false
    return try {
      renderHrtfStereo(mono, leftIr, rightIr, outStereo)
    } catch (_: UnsatisfiedLinkError) {
      available = false
      false
    }
  }

  @JvmStatic
  private external fun renderSinc(
    input: FloatArray,
    bufferFrames: Int,
    channels: Int,
    inRate: Int,
    outRate: Int,
    dropped: Long,
    startOutIndex: Long,
    kernelFlat: FloatArray,
    out: FloatArray,
    outFrames: Int,
  ): Boolean

  @JvmStatic
  private external fun processEqualizer(
    samples: FloatArray,
    channels: Int,
    bandCoeffs: FloatArray,
    bandState: FloatArray,
    compress: Boolean,
    crossoverCoeffs: FloatArray,
    crossoverState: FloatArray,
    compParams: FloatArray,
    compState: FloatArray,
    limit: Boolean,
    limiterRelease: Float,
    limiterCeiling: Float,
    limiterState: FloatArray,
  ): Boolean

  @JvmStatic
  private external fun pcm16ToFloat(input: ByteArray, out: FloatArray): Boolean

  @JvmStatic
  private external fun mixSpeech(
    src: FloatArray,
    srcFrameOffset: Int,
    dst: FloatArray,
    dstFrameOffset: Int,
    frames: Int,
    left: Float,
    right: Float,
  ): Boolean

  @JvmStatic
  private external fun mixClip(
    clipFrames: FloatArray,
    channels: Int,
    startPos: Double,
    step: Double,
    left: Float,
    right: Float,
    dst: FloatArray,
    burstFrames: Int,
  ): Double

  @JvmStatic
  private external fun sanitizeAndClamp(buf: FloatArray): Boolean

  @JvmStatic
  private external fun sonicSpeedUp(
    input: FloatArray,
    inputFrames: Int,
    channels: Int,
    sampleRate: Int,
    speed: Float,
    state: FloatArray,
    out: FloatArray,
  ): Long

  @JvmStatic
  private external fun renderHrtfStereo(
    mono: FloatArray,
    leftIr: FloatArray,
    rightIr: FloatArray,
    outStereo: FloatArray,
  ): Boolean
}
