package com.google.android.accessibility.talkback.handwriting

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions

internal class HandwritingSpeech(private val context: Context, private val unavailable: () -> Unit) {
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  private val handler = Handler(Looper.getMainLooper())
  private var engine: TextToSpeech? = null
  private var ready = false
  private var pending: (() -> Unit)? = null
  private var generation = 0
  private var failed = false

  private fun source(): Source {
    val service = TalkBackService.getInstance()
    val active = TalkBackService.isServiceActive()
    return select(
      service != null || HandwritingKeyboardHost.feedback != null,
      active && HandwritingKeyboardHost.feedback != null && service?.speechController?.isMute == false,
      PauseController.isPaused(),
      prefs.getBoolean("hw_standalone", false),
    )
  }

  fun update() {
    val current = source()
    if (current != Source.ANDROID && engine != null) close()
    if (current == Source.SILENT) unavailable()
  }

  fun whenReady(action: () -> Unit) {
    when (source()) {
      Source.SILENT -> unavailable()
      Source.KARSA -> action()
      Source.ANDROID -> {
        if (failed) return unavailable()
        if (ready) return action()
        pending = action
        if (engine != null) return
        val token = generation
        try {
          engine = TextToSpeech(context.applicationContext) { status ->
            handler.post {
              if (token != generation) return@post
              if (status != TextToSpeech.SUCCESS) return@post fail()
              ready = true
              val next = pending
              pending = null
              if (next != null) whenReady(next)
            }
          }
        } catch (_: RuntimeException) {
          fail()
        }
      }
    }
  }

  fun speak(text: CharSequence) = whenReady {
    if (source() == Source.KARSA) {
      HandwritingKeyboardHost.feedback?.returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.speech(
          text,
          SpeakOptions.create()
            .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
            .setFlags(FeedbackItem.FLAG_NO_HISTORY or FeedbackItem.FLAG_FORCE_FEEDBACK_ALL),
        ),
      )
    } else if (engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "handwriting") != TextToSpeech.SUCCESS) {
      fail()
    }
  }

  private fun fail() {
    close()
    failed = true
    unavailable()
  }

  fun close() {
    generation++
    pending = null
    ready = false
    failed = false
    engine?.stop()
    engine?.shutdown()
    engine = null
  }

  enum class Source { KARSA, ANDROID, SILENT }

  companion object {
    fun select(connected: Boolean, audible: Boolean, paused: Boolean, standalone: Boolean) =
      when {
        paused -> Source.SILENT
        connected -> if (audible) Source.KARSA else Source.SILENT
        standalone -> Source.ANDROID
        else -> Source.SILENT
      }
  }
}
