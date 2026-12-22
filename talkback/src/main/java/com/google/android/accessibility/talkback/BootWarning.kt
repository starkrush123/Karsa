package com.google.android.accessibility.talkback

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.talkback.migration.ComponentLists
import com.google.android.accessibility.talkback.updatetasks.BatteryOptimizationCheck
import com.google.android.accessibility.talkback.utils.NotificationUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.util.Locale

class BootWarning : BroadcastReceiver() {
  companion object {
    private const val ID = 0x0BA77E22
    private const val ACTIVE = "was_active"

    private fun state(context: Context) =
      SharedPreferencesUtils.getSharedPreferences(context, "boot_warning")

    @JvmStatic
    fun enabled(context: Context) =
      SharedPreferencesUtils.getSharedPreferences(context).getBoolean(
        context.getString(R.string.pref_boot_warning_key),
        BatteryOptimizationCheck.isAggressiveMaker(Build.MANUFACTURER),
      )

    private fun switchedOff(context: Context): Boolean {
      val list = try {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
      } catch (_: SecurityException) {
        return false
      }
      return !ComponentLists.contains(list, AppIdMove.serviceName(context.packageName))
    }

    @JvmStatic
    fun connected(context: Context) {
      state(context).edit().putBoolean(ACTIVE, true).apply()
      context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }

    @JvmStatic
    fun turnedOff(context: Context) {
      state(context).edit().remove(ACTIVE).apply()
    }

    @JvmStatic
    fun disconnected(context: Context) {
      if (switchedOff(context)) turnedOff(context)
    }

    internal fun shouldWarn(previouslyActive: Boolean, enabled: Boolean, off: Boolean) =
      previouslyActive && enabled && off
  }

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Intent.ACTION_LOCKED_BOOT_COMPLETED && intent.action != Intent.ACTION_BOOT_COMPLETED) return
    if (!shouldWarn(state(context).getBoolean(ACTIVE, false), enabled(context), switchedOff(context))) return
    val message = context.getString(R.string.boot_warning_message)
    val settings = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    if (NotificationUtils.canShowNotifications(context) && settings.resolveActivity(context.packageManager) != null) {
      val action = PendingIntent.getActivity(context, ID, settings, PendingIntent.FLAG_IMMUTABLE)
      val warning = NotificationUtils.createDefaultNotificationBuilder(context)
        .setContentTitle(context.getString(R.string.talkback_title))
        .setContentText(message)
        .setContentIntent(action)
        .addAction(0, context.getString(R.string.title_pref_accessibility_settings), action)
        .setOnlyAlertOnce(true)
        .setAutoCancel(true)
        .build()
      runCatching { context.getSystemService(NotificationManager::class.java)?.notify(ID, warning) }
    }

    // A locked boot may have no speech engine. Keep the marker for the unlocked broadcast.
    val pending = goAsync()
    val handler = Handler(Looper.getMainLooper())
    var engine: TextToSpeech? = null
    var finished = false
    fun finish(spoken: Boolean) {
      if (finished) return
      finished = true
      handler.removeCallbacksAndMessages(null)
      if ((spoken || intent.action == Intent.ACTION_BOOT_COMPLETED) && switchedOff(context)) {
        turnedOff(context)
      }
      runCatching { engine?.shutdown() }
      pending.finish()
    }
    handler.postDelayed({ finish(false) }, 8000)
    try {
      engine = TextToSpeech(context.applicationContext) { status ->
        handler.post {
          if (finished) return@post
          val tts = engine
          if (status != TextToSpeech.SUCCESS || tts == null || !switchedOff(context)) {
            finish(false)
            return@post
          }
          try {
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
              override fun onStart(id: String?) {}
              override fun onDone(id: String?) { handler.post { finish(true) } }
              @Deprecated("Deprecated in Java")
              override fun onError(id: String?) { handler.post { finish(false) } }
            })
            val locales = context.resources.configuration.locales
            tts.language = if (!locales.isEmpty) locales[0] else Locale.getDefault()
            if (tts.speak(message, TextToSpeech.QUEUE_ADD, null, "boot") != TextToSpeech.SUCCESS) finish(false)
          } catch (_: RuntimeException) {
            finish(false)
          }
        }
      }
    } catch (_: RuntimeException) {
      finish(false)
    }
  }
}
