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

package com.google.android.accessibility.talkback.camera

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.recognition.LiveRecognition
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin

/** Coordinates spoken guidance, synthesized alignment tones, and haptics for Karsa Camera. */
internal class CameraFeedbackController(private val context: Context) {
  private val toneExecutor = Executors.newSingleThreadExecutor()
  private val prefs = KarsaCameraPrefs.prefs(context)
  @Volatile private var recordingMuted = false
  @Volatile private var lastBeepAtMs = 0L

  private val vibrator: Vibrator? by lazy {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
      @Suppress("DEPRECATION")
      context.getSystemService(Vibrator::class.java)
    }
  }

  fun setRecordingMuted(muted: Boolean) {
    recordingMuted = muted
  }

  /** Speaks [text] through Karsa if active, or accessibility announcement otherwise. */
  fun speak(text: String, anchor: View?, interrupt: Boolean = true, forceWhenMuted: Boolean = false) {
    if (!forceWhenMuted && (recordingMuted || !KarsaCameraPrefs.spokenGuidance(prefs))) return
    val service = TalkBackService.getInstance()
    if (service != null) {
      LiveRecognition.speak(text, interrupt)
    } else {
      anchor?.announceForAccessibility(text)
    }
  }

  /** Plays a short guidance beep whose pitch rises with [alignmentScore] (0..1). */
  fun playAlignmentBeep(alignmentScore: Float, nowMs: Long) {
    if (recordingMuted || !KarsaCameraPrefs.guidanceTones(prefs)) return
    val interval = (750L - (alignmentScore.coerceIn(0f, 1f) * 420f)).toLong()
    if (nowMs - lastBeepAtMs < interval) return
    lastBeepAtMs = nowMs
    val freq = 360.0 + alignmentScore.coerceIn(0f, 1f) * 520.0
    playTone(freq, durationMs = 55, amplitude = 0.22)
  }

  fun playLockChord() {
    if (recordingMuted || !KarsaCameraPrefs.guidanceTones(prefs)) return
    playTone(660.0, durationMs = 80, amplitude = 0.28)
    playTone(990.0, durationMs = 110, amplitude = 0.28)
  }

  fun playCountdownTick(step: Int) {
    if (recordingMuted || !KarsaCameraPrefs.guidanceTones(prefs)) return
    val freq = if (step == 1) 920.0 else 640.0
    playTone(freq, durationMs = 70, amplitude = 0.28)
  }

  fun vibrateLight() {
    if (!KarsaCameraPrefs.guidanceHaptics(prefs)) return
    vibrate(durationMs = 28L, amplitude = 90)
  }

  fun vibrateConfirm() {
    if (!KarsaCameraPrefs.guidanceHaptics(prefs)) return
    vibrate(durationMs = 65L, amplitude = 180)
  }

  fun vibrateStartStopVideo() {
    if (!KarsaCameraPrefs.guidanceHaptics(prefs)) return
    val v = vibrator ?: return
    if (!v.hasVibrator()) return
    v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 45, 50, 45), -1))
  }

  private fun vibrate(durationMs: Long, amplitude: Int) {
    val v = vibrator ?: return
    if (!v.hasVibrator()) return
    val amp = if (v.hasAmplitudeControl()) amplitude else VibrationEffect.DEFAULT_AMPLITUDE
    v.vibrate(VibrationEffect.createOneShot(durationMs, amp))
  }

  private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
  private val activeTracks = java.util.Collections.synchronizedList(ArrayList<AudioTrack>())

  private fun playTone(freqHz: Double, durationMs: Int, amplitude: Double) {
    toneExecutor.execute {
      val sampleRate = 24_000
      val count = (sampleRate * durationMs) / 1000
      val samples = ShortArray(count)
      for (i in 0 until count) {
        val env =
          when {
            i < count / 10 -> i.toDouble() / (count / 10).coerceAtLeast(1)
            i > count * 8 / 10 -> (count - i).toDouble() / (count * 2 / 10).coerceAtLeast(1)
            else -> 1.0
          }
        samples[i] = (sin(2.0 * PI * freqHz * i / sampleRate) * Short.MAX_VALUE * amplitude * env).toInt().toShort()
      }
      var track: AudioTrack? = null
      try {
        // Bound concurrent tracks so rapid alignment updates cannot leak AudioTrack handles.
        while (activeTracks.size >= 4) {
          runCatching { activeTracks.removeAt(0).release() }
        }
        val built =
          AudioTrack.Builder()
            .setAudioAttributes(
              AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            )
            .setAudioFormat(
              AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            )
            .setBufferSizeInBytes(samples.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track = built
        built.write(samples, 0, samples.size)
        activeTracks.add(built)
        val releaseTask = Runnable {
          if (activeTracks.remove(built)) runCatching { built.release() }
        }
        built.setNotificationMarkerPosition(count)
        built.setPlaybackPositionUpdateListener(
          object : AudioTrack.OnPlaybackPositionUpdateListener {
            override fun onMarkerReached(t: AudioTrack) {
              mainHandler.post(releaseTask)
            }

            override fun onPeriodicNotification(t: AudioTrack) {}
          },
          mainHandler,
        )
        built.play()
        // Fallback release if the HAL drops the marker callback.
        mainHandler.postDelayed(releaseTask, (durationMs + 250).toLong())
      } catch (_: Throwable) {
        track?.let {
          activeTracks.remove(it)
          runCatching { it.release() }
        }
      }
    }
  }

  fun release() {
    mainHandler.removeCallbacksAndMessages(null)
    val snapshot = synchronized(activeTracks) { activeTracks.toList().also { activeTracks.clear() } }
    snapshot.forEach { runCatching { it.release() } }
    toneExecutor.shutdownNow()
  }
}
