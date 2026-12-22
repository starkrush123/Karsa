package com.google.android.accessibility.talkback.handwriting

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK as CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_FALL as FALL
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE as RISE
import android.os.VibrationEffect.Composition.PRIMITIVE_TICK as TICK
import android.os.Vibrator
import android.provider.Settings
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.HapticPatternParser
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private const val PULSES = -9998
private const val EFFECTS = -9999

// Each pattern contains on/off timings, duration/amplitude pairs and primitive/strength/delay triples.
internal enum class Cue(val key: String, vararg val pattern: Int) {
  STROKE("hw_stroke", 0, 15, PULSES, 7, 65, EFFECTS, TICK, 64, 0),
  LETTER("hw_result", 0, 25, PULSES, 13, 140, EFFECTS, CLICK, 140, 0),
  WORD("hw_result", 0, 18, 55, 30, PULSES, 9, 65, 9, 110, 9, 155, 16, 0, 11, 216, EFFECTS, RISE, 115, 0, CLICK, 217, 0),
  SPACE("hw_command", 0, 20, PULSES, 18, 102, EFFECTS, CLICK, 102, 0),
  DELETE("hw_command", 0, 28, 60, 15, PULSES, 12, 190, 55, 0, 8, 76, EFFECTS, CLICK, 191, 0, TICK, 76, 55),
  LINE("hw_command", 0, 15, 60, 32, PULSES, 8, 115, 55, 0, 15, 242, EFFECTS, TICK, 115, 0, CLICK, 242, 55),
  ALTERNATIVE("hw_command", 0, 15, 55, 15, PULSES, 8, 102, 50, 0, 8, 140, EFFECTS, TICK, 102, 0, TICK, 140, 50),
  READ("hw_command", 0, 32, PULSES, 23, 125, EFFECTS, CLICK, 166, 0),
  ERROR("hw_error", 0, 35, 75, 35, PULSES, 12, 178, 12, 118, 12, 60, 60, 0, 8, 89, EFFECTS, FALL, 178, 0, TICK, 89, 60),
  NO_ALTERNATIVE("hw_error", 0, 22, 55, 13, PULSES, 10, 145, 55, 0, 7, 80, EFFECTS, TICK, 145, 0, TICK, 80, 55),
  EMPTY("hw_error", 0, 38, 90, 38, PULSES, 18, 185, 80, 0, 18, 185, EFFECTS, CLICK, 185, 0, CLICK, 185, 80),
  OPEN("hw_visibility", 0, 15, 55, 32, PULSES, 12, 75, 12, 130, 12, 165, 20, 0, 12, 204, EFFECTS, RISE, 166, 0, CLICK, 204, 0),
  CLOSE("hw_visibility", 0, 28, 55, 14, PULSES, 12, 140, 12, 90, 12, 45, EFFECTS, FALL, 140, 0),
  STEP("hw_tutorial", 0, 14, 50, 24, PULSES, 7, 85, 50, 0, 10, 170, EFFECTS, TICK, 85, 0, CLICK, 170, 50),
  DONE("hw_tutorial", 0, 14, 55, 20, 55, 32, PULSES, 7, 80, 55, 0, 10, 145, 55, 0, 15, 225, EFFECTS, TICK, 80, 0, TICK, 145, 55, CLICK, 225, 55),
}

internal class HandwritingHaptics(private val context: Context) {
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  private val vibrator = context.getSystemService(Vibrator::class.java)
  private var protectUntil = 0L
  private val worker = ThreadPoolExecutor(
    1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1), ThreadPoolExecutor.DiscardOldestPolicy()
  )

  fun play(cue: Cue, preview: Boolean = false) {
    val device = vibrator ?: return
    if (!prefs.getBoolean("hw_vibrate", true) || (!preview && !prefs.getBoolean(cue.key, true))) return
    val now = SystemClock.uptimeMillis()
    if (!preview && cue == Cue.STROKE && now < protectUntil) return
    if (cue != Cue.STROKE) protectUntil = now + 65
    worker.execute {
      try {
        val strength = prefs.getInt(
          context.getString(R.string.pref_vibration_strength_key),
          context.resources.getInteger(R.integer.pref_vibration_strength_default),
        )
        val global = prefs.getBoolean(
          context.getString(R.string.pref_vibration_key),
          context.resources.getBoolean(R.bool.pref_vibration_default),
        )
        if (!enabled(prefs.getBoolean("hw_vibrate", true), global, strength)) return@execute
        if (!device.hasVibrator()) return@execute
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 33 &&
          Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0
        ) return@execute
        val type = prefs.getString(context.getString(R.string.pref_vibration_type_key), null)
        val parser = HapticPatternParser(device)
        parser.setStrength(strength / 100f)
        parser.setType(supportedType(type, Build.VERSION.SDK_INT))
        val effect = parser.parse(cue.pattern) ?: return@execute
        if (Build.VERSION.SDK_INT >= 33) {
          device.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
          device.vibrate(effect)
        }
      } catch (_: RuntimeException) {
        // Some vendor drivers reject effects they report as supported.
      }
    }
  }

  fun close() = worker.shutdown()

  companion object {
    internal fun enabled(local: Boolean, global: Boolean, strength: Int) = local && global && strength > 0

    // Android 11 reports composition support without checking the individual primitives.
    internal fun supportedType(type: String?, sdk: Int): String? =
      if (sdk < 31 && type != HapticPatternParser.TYPE_ON_OFF) HapticPatternParser.TYPE_PULSES else type
  }
}
