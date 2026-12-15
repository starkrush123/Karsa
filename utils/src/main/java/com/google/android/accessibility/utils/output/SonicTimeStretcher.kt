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

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Streaming pitch-preserving speech time-stretcher based on Bill Cox's Sonic algorithm
 * (Apache 2.0). Delegates hot loops to [NativeAudioDsp.trySonicSpeedUp] with a Kotlin fallback.
 */
internal class SonicTimeStretcher(
  private val sampleRate: Int,
  private val channels: Int,
  speed: Float,
) {
  private val speed = speed.coerceIn(1f, SpeechRateBoost.MAX_SONIC_SPEED)
  private val minPeriod = max(1, sampleRate / MAX_PITCH_HZ)
  private val maxPeriod = max(minPeriod + 1, sampleRate / MIN_PITCH_HZ)
  private val maxRequired = maxPeriod * 2
  private val skip = if (sampleRate > AMDF_FREQ_HZ) sampleRate / AMDF_FREQ_HZ else 1
  private val maxBufferedFrames = max(maxRequired * 4, sampleRate * MAX_BUFFER_SECONDS)

  // State layout shared with Rust JNI: [prevPeriod, prevMinDiff, timeError].
  private val state = FloatArray(3)
  private var inputBuf = FloatArray(maxRequired * 2 * channels)
  private var bufferedFrames = 0
  private var outScratch = FloatArray(maxRequired * 2 * channels)
  private val downScratch = if (channels > 1 || skip > 1) FloatArray(maxRequired) else FloatArray(0)

  /** Processes interleaved [samples] and returns sped-up frames ready for playback. */
  fun process(samples: FloatArray): FloatArray {
    val totalFrames = samples.size / channels
    if (totalFrames <= 0) return FloatArray(0)
    if (speed <= 1.0001f) return samples.copyOf(totalFrames * channels)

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
    if (speed <= 1.0001f) {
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
    resetState()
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
    val capFrames = min(maxBufferedFrames + maxRequired * 2, max(neededFrames, inputBuf.size / channels * 2))
    val grown = FloatArray(max(neededSamples, capFrames * channels))
    inputBuf.copyInto(grown, 0, 0, bufferedFrames * channels)
    inputBuf = grown
  }

  private fun drainAvailable(): FloatArray {
    if (bufferedFrames < maxRequired) return FloatArray(0)
    val neededOutSamples = bufferedFrames * channels
    if (outScratch.size < neededOutSamples) {
      outScratch = FloatArray(neededOutSamples)
    }
    val packed =
      NativeAudioDsp.trySonicSpeedUp(
        inputBuf,
        bufferedFrames,
        channels,
        sampleRate,
        speed,
        state,
        outScratch,
      )
    val consumed: Int
    val written: Int
    if (packed >= 0L) {
      consumed = (packed ushr 32).toInt()
      written = (packed and 0xFFFFFFFFL).toInt()
    } else {
      val fallback = speedUpKotlin(bufferedFrames)
      consumed = (fallback ushr 32).toInt()
      written = (fallback and 0xFFFFFFFFL).toInt()
    }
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

  private fun speedUpKotlin(inputFrames: Int): Long {
    var prevPeriod = if (state[0].isFinite() && state[0] >= 0f) state[0].toInt() else 0
    var prevMinDiff = if (state[1].isFinite() && state[1] >= 0f) state[1] else 0f
    var timeError = if (state[2].isFinite()) state[2] else 0f

    val outCap = outScratch.size / channels
    var position = 0
    var written = 0

    while (position + maxRequired <= inputFrames) {
      if (speed < 2f && timeError < 0f) {
        val available = inputFrames - position
        val needed = max(0f, 1f - timeError * speed / (speed - 1f)).toInt()
        val count = min(needed, min(available, outCap - written))
        if (count > 0) {
          inputBuf.copyInto(
            outScratch,
            destinationOffset = written * channels,
            startIndex = position * channels,
            endIndex = (position + count) * channels,
          )
          position += count
          written += count
          timeError += count * (speed - 1f) / speed
        } else {
          timeError = 0f
        }
        continue
      }

      val pitchResult = findPitchPeriodKotlin(position, prevPeriod, prevMinDiff)
      val period = pitchResult.period
      prevPeriod = pitchResult.nextPrevPeriod
      prevMinDiff = pitchResult.nextPrevMinDiff

      val newSamples =
        (if (speed >= 2f) (period / (speed - 1f)).toInt() else period).coerceIn(1, period)
      if (written + newSamples > outCap) break

      overlapAddKotlin(newSamples, written, position, position + period)
      written += newSamples
      position += period + newSamples

      if (speed < 2f) {
        timeError += newSamples - (period + newSamples) / speed
      }
    }

    state[0] = prevPeriod.toFloat()
    state[1] = prevMinDiff
    state[2] = timeError
    return (position.toLong() shl 32) or (written.toLong() and 0xFFFFFFFFL)
  }

  private class PitchResult(val period: Int, val nextPrevPeriod: Int, val nextPrevMinDiff: Float)

  private fun findPitchPeriodKotlin(
    framePos: Int,
    prevPeriod: Int,
    prevMinDiff: Float,
  ): PitchResult {
    var period: Int
    var minDiff: Float
    var maxDiff: Float
    val sampleOffset = framePos * channels

    if (channels == 1 && skip == 1) {
      val r = findPitchPeriodInRange(inputBuf, sampleOffset, maxRequired, minPeriod, maxPeriod)
      period = r.bestPeriod
      minDiff = r.minDiff
      maxDiff = r.maxDiff
    } else {
      val downLen = maxRequired / skip
      downSampleInput(sampleOffset, skip, downLen)
      val dsMin = max(1, minPeriod / skip)
      val dsMax = max(dsMin, min(maxPeriod / skip, downLen / 2))
      var r = findPitchPeriodInRange(downScratch, 0, downLen, dsMin, dsMax)
      period = r.bestPeriod
      minDiff = r.minDiff
      maxDiff = r.maxDiff
      if (skip > 1) {
        period *= skip
        val lo = max(minPeriod, period - (skip shl 2))
        val hi = min(maxPeriod, period + (skip shl 2))
        r =
          if (channels == 1) {
            findPitchPeriodInRange(inputBuf, sampleOffset, maxRequired, lo, hi)
          } else {
            downSampleInput(sampleOffset, 1, maxRequired)
            findPitchPeriodInRange(downScratch, 0, maxRequired, lo, hi)
          }
        period = r.bestPeriod
        minDiff = r.minDiff
        maxDiff = r.maxDiff
      }
    }

    val usePrev =
      minDiff != 0f &&
        prevPeriod != 0 &&
        maxDiff <= minDiff * 3f &&
        minDiff * 2f > prevMinDiff * 3f
    val chosen = if (usePrev) prevPeriod.coerceIn(minPeriod, maxPeriod) else period
    return PitchResult(chosen, period, minDiff)
  }

  private fun downSampleInput(sampleOffset: Int, step: Int, downLen: Int) {
    val group = channels * step
    val inv = 1f / group
    for (i in 0 until downLen) {
      val base = sampleOffset + i * group
      var sum = 0f
      for (j in 0 until group) {
        sum += inputBuf[base + j]
      }
      downScratch[i] = sum * inv
    }
  }

  private class RangeMatch(val bestPeriod: Int, val minDiff: Float, val maxDiff: Float)

  private fun findPitchPeriodInRange(
    samples: FloatArray,
    offset: Int,
    length: Int,
    lo: Int,
    hi: Int,
  ): RangeMatch {
    var bestPeriod = lo
    var minDiff = Float.POSITIVE_INFINITY
    var maxDiff = 0f
    val clampedHi = min(hi, length / 2)
    for (p in lo..clampedHi) {
      var diff = 0f
      for (i in 0 until p) {
        diff += abs(samples[offset + i] - samples[offset + i + p])
      }
      val mean = diff / p
      if (mean < minDiff) {
        minDiff = mean
        bestPeriod = p
      }
      if (mean > maxDiff) {
        maxDiff = mean
      }
    }
    if (!minDiff.isFinite()) minDiff = 0f
    return RangeMatch(bestPeriod, minDiff, maxDiff)
  }

  private fun overlapAddKotlin(
    numSamples: Int,
    outFrame: Int,
    rampDownFrame: Int,
    rampUpFrame: Int,
  ) {
    val inv = 1f / numSamples
    val outBase = outFrame * channels
    val downBase = rampDownFrame * channels
    val upBase = rampUpFrame * channels
    for (t in 0 until numSamples) {
      val up = t * inv
      val down = 1f - up
      val rel = t * channels
      for (c in 0 until channels) {
        outScratch[outBase + rel + c] =
          inputBuf[downBase + rel + c] * down + inputBuf[upBase + rel + c] * up
      }
    }
  }

  companion object {
    private const val MIN_PITCH_HZ = 65
    private const val MAX_PITCH_HZ = 400
    private const val AMDF_FREQ_HZ = 4000
    private const val MAX_BUFFER_SECONDS = 4
  }
}
