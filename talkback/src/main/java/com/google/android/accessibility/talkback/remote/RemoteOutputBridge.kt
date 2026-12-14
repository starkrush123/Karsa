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

package com.google.android.accessibility.talkback.remote

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import com.google.android.accessibility.talkback.soundthemes.SoundThemes
import com.google.android.accessibility.utils.output.FeedbackController
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechControllerImpl
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/**
 * Bridges local speech and earcon playback to and from Karsa Remote.
 *
 * On the controlled device (Follower), observes outgoing TTS utterances, interrupts, and earcons
 * and streams them to peers. On the controlling device (Leader), plays incoming speech, earcons,
 * and NVDA tones locally while suppressing loopback.
 */
class RemoteOutputBridge(
  private val context: Context,
  private val speechController: SpeechControllerImpl,
  private val feedbackController: FeedbackController,
) : SpeechController.Observer, FeedbackController.AuditoryFeedbackListener {

  private val suppressingSpeech = AtomicBoolean(false)
  private val suppressingEarcon = AtomicBoolean(false)
  private val toneExecutor: ScheduledExecutorService =
    Executors.newSingleThreadScheduledExecutor { r ->
      Thread(r, "karsa-remote-tone").apply { isDaemon = true }
    }

  private val soundNameToResId: MutableMap<String, Int> =
    Collections.synchronizedMap(
      object : LinkedHashMap<String, Int>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean =
          size > MAX_SOUND_CACHE
      }
    )

  fun attach() {
    speechController.addObserver(this)
    feedbackController.addAuditoryFeedbackListener(this)
  }

  fun detach() {
    speechController.removeObserver(this)
    feedbackController.removeAuditoryFeedbackListener(this)
    toneExecutor.shutdownNow()
  }

  override fun onSpeechStarting() {}

  override fun onSpeechCompleted() {}

  override fun onSpeechPaused() {}

  override fun onUtteranceSpoken(item: FeedbackItem) {
    if (suppressingSpeech.get()) return
    if (!RemoteSessionManager.isFollowerConnected()) return
    val text = item.aggregateText?.toString()?.trim().orEmpty()
    if (text.isEmpty()) return
    // Flush stale leader speech when the follower utterance interrupted local speech.
    if (item.shouldFlushGlobalTtsQueue()) {
      RemoteSessionManager.sendCancelFromFollower()
    }
    RemoteSessionManager.sendSpeechFromFollower(text, priority = 0, language = null)
  }

  override fun onSpeechInterrupted() {
    if (suppressingSpeech.get()) return
    if (!RemoteSessionManager.isFollowerConnected()) return
    RemoteSessionManager.sendCancelFromFollower()
  }

  override fun onAuditoryFeedbackStarting(soundName: String, rate: Float, volume: Float) {
    if (suppressingEarcon.get()) return
    if (!RemoteSessionManager.isFollowerConnected()) return
    RemoteSessionManager.sendEarconFromFollower(soundName, rate, volume)
  }

  fun speakRemote(text: String, priority: Int, language: String?) {
    if (text.isBlank()) return
    val options = buildSpeakOptions(priority, language)
    suppressingSpeech.set(true)
    try {
      speechController.speak(text, /* eventId= */ null, options)
    } finally {
      suppressingSpeech.set(false)
    }
  }

  fun cancelRemoteSpeech() {
    suppressingSpeech.set(true)
    try {
      speechController.interrupt(/* stopTtsSpeechCompletely= */ false)
    } finally {
      suppressingSpeech.set(false)
    }
  }

  fun playRemoteEarcon(soundName: String, rate: Float, volume: Float) {
    val resId = resolveSoundResId(soundName)
    if (resId == 0) return
    suppressingEarcon.set(true)
    try {
      feedbackController.playAuditory(resId, rate, volume, /* eventId= */ null)
    } finally {
      suppressingEarcon.set(false)
    }
  }

  /** Plays a local sound without echoing it back across an active follower link. */
  fun playLocalEarcon(resId: Int) {
    if (resId == 0) return
    suppressingEarcon.set(true)
    try {
      feedbackController.playAuditory(resId, /* rate= */ 1.0f, /* volume= */ 1.0f, /* eventId= */ null)
    } finally {
      suppressingEarcon.set(false)
    }
  }

  fun playRemoteTone(hz: Int, lengthMs: Int, leftVolume: Int, rightVolume: Int) {
    val clampedMs = lengthMs.coerceIn(10, MAX_TONE_MS)
    val clampedHz = hz.coerceIn(50, 8_000)
    val amp = (maxOf(leftVolume, rightVolume).coerceIn(0, 100) / 100f) * 0.25f
    if (amp <= 0f) return
    runCatching {
      toneExecutor.execute { playSineTone(clampedHz, clampedMs, amp) }
    }
  }

  private fun resolveSoundResId(soundName: String): Int {
    if (!SOUND_NAME_REGEX.matches(soundName)) return 0
    soundNameToResId[soundName]?.let { return it }
    val rawId = context.resources.getIdentifier(soundName, "raw", context.packageName)
    val id =
      if (rawId != 0) rawId
      else if (soundName in SoundThemes.DEFAULT_SILENT_SOUNDS) {
        context.resources.getIdentifier(soundName, "id", context.packageName)
      } else {
        0
      }
    soundNameToResId[soundName] = id
    return id
  }

  private fun playSineTone(hz: Int, lengthMs: Int, amplitude: Float) {
    val sampleCount = (TONE_SAMPLE_RATE * lengthMs) / 1000
    if (sampleCount <= 0) return
    val samples = ShortArray(sampleCount)
    val fade = minOf(sampleCount / 8, 80)
    for (i in 0 until sampleCount) {
      val env =
        when {
          i < fade -> i.toFloat() / fade
          i > sampleCount - fade -> (sampleCount - i).toFloat() / fade
          else -> 1f
        }
      val angle = 2.0 * PI * i * hz / TONE_SAMPLE_RATE
      samples[i] = (sin(angle) * Short.MAX_VALUE * amplitude * env).toInt().toShort()
    }
    var track: AudioTrack? = null
    try {
      val minBuf =
        AudioTrack.getMinBufferSize(
          TONE_SAMPLE_RATE,
          AudioFormat.CHANNEL_OUT_MONO,
          AudioFormat.ENCODING_PCM_16BIT,
        )
      val bufBytes = maxOf(minBuf, samples.size * 2)
      track =
        AudioTrack.Builder()
          .setAudioAttributes(
            AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
              .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
              .build()
          )
          .setAudioFormat(
            AudioFormat.Builder()
              .setSampleRate(TONE_SAMPLE_RATE)
              .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
              .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
              .build()
          )
          .setBufferSizeInBytes(bufBytes)
          .setTransferMode(AudioTrack.MODE_STATIC)
          .build()
      track.write(samples, 0, samples.size)
      track.play()
      val activeTrack = track
      track = null
      toneExecutor.schedule(
        {
          runCatching {
            activeTrack.stop()
            activeTrack.release()
          }
        },
        lengthMs.toLong() + 30L,
        TimeUnit.MILLISECONDS,
      )
    } catch (_: Throwable) {
      // AudioTrack is unavailable in headless unit tests or restricted audio states.
      runCatching {
        track?.stop()
        track?.release()
      }
    }
  }

  companion object {
    private const val MAX_SOUND_CACHE = 128
    private const val MAX_TONE_MS = 500
    private const val TONE_SAMPLE_RATE = 22_050
    private val SOUND_NAME_REGEX = Regex("^[a-z0-9_]{1,64}$")

    // Remote speech must bypass local media, microphone, dictation, and call silencing.
    internal const val REMOTE_SPEECH_FLAGS =
      FeedbackItem.FLAG_NO_HISTORY or
        FeedbackItem.FLAG_FORCE_FEEDBACK_ALL or
        FeedbackItem.FLAG_FORCE_FEEDBACK

    internal fun buildSpeakOptions(priority: Int, language: String?): SpeechController.SpeakOptions {
      val queueMode =
        if (priority >= 1) SpeechController.QUEUE_MODE_FLUSH_ALL else SpeechController.QUEUE_MODE_QUEUE
      val options =
        SpeechController.SpeakOptions.create()
          .setQueueMode(queueMode)
          .setFlags(REMOTE_SPEECH_FLAGS)
      if (!language.isNullOrBlank()) {
        val params = Bundle()
        params.putString("language", language)
        options.setSpeechParams(params)
      }
      return options
    }
  }
}
