/*
 * Copyright 2020 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.android.accessibility.brailleime

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_FALL
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
import android.os.VibrationEffect.Composition.PRIMITIVE_TICK
import android.os.Vibrator
import com.google.android.accessibility.utils.output.HapticPatternParser
import com.google.android.accessibility.utils.output.ThemeVibrations
import com.google.android.accessibility.utils.output.VibrationSettings
import java.util.concurrent.Executors

/** Plays tiered haptic patterns for the braille keyboard across LRA and ERM motors. */
class BrailleImeVibrator private constructor(context: Context) {

  /**
   * Braille keyboard haptic patterns matched to the typing sounds across three hardware tiers:
   * 1. [onOff]: ERM on/off timings (12-30ms pulses, >=40ms gaps to avoid buzz and coast-down blur).
   * 2. [amplitudes]: ms/amplitude pairs for amplitude-capable LRAs without primitives (6-10ms taps).
   * 3. [steps]: [HapticPatternParser] primitives restricted to universally supported primitives
   *    (CLICK, QUICK_RISE, SLOW_RISE, QUICK_FALL, TICK) so devices never fall back unexpectedly.
   *
   * A sound theme can replace any entry by its [themeName].
   */
  enum class VibrationType(
    internal val themeName: String,
    internal val onOff: IntArray,
    internal val amplitudes: IntArray,
    internal vararg val steps: Step,
  ) {
    // Matches braille_keyboard_character.wav (40ms crisp 500-600Hz pop).
    BRAILLE_COMMISSION(
      themeName = "braille_keyboard_character",
      onOff = intArrayOf(0, 15),
      amplitudes = intArrayOf(7, 105),
      Step(PRIMITIVE_TICK, scale = 0.62f),
    ),
    // Matches braille_keyboard_space.wav (55ms fuller 250-375Hz warm tap).
    SPACE_DELETE_OR_MOVE_CURSOR_OR_GRANULARITY(
      themeName = "braille_keyboard_space",
      onOff = intArrayOf(0, 25),
      amplitudes = intArrayOf(9, 148),
      Step(PRIMITIVE_CLICK, scale = 0.78f),
    ),
    // Matches braille_keyboard_delete.wav (60ms damped 500Hz -> 250Hz snap).
    DELETE(
      themeName = "braille_keyboard_delete",
      onOff = intArrayOf(0, 20, 42, 12),
      amplitudes = intArrayOf(8, 136, 36, 0, 6, 74),
      Step(PRIMITIVE_CLICK, scale = 0.70f),
      Step(PRIMITIVE_TICK, scale = 0.38f, delayMs = 36),
    ),
    // Matches braille_keyboard_new_line.wav (100ms two-beat rhythm with ~50ms onset spacing).
    NEWLINE_OR_DELETE_WORD(
      themeName = "braille_keyboard_new_line",
      onOff = intArrayOf(0, 15, 48, 26),
      amplitudes = intArrayOf(7, 102, 44, 0, 10, 165),
      Step(PRIMITIVE_TICK, scale = 0.58f),
      Step(PRIMITIVE_CLICK, scale = 0.96f, delayMs = 44),
    ),
    // Light symmetric double-tick when holding fingers down for a dot-hold gesture.
    HOLD(
      themeName = "braille_keyboard_hold",
      onOff = intArrayOf(0, 12, 44, 12),
      amplitudes = intArrayOf(6, 86, 42, 0, 6, 86),
      Step(PRIMITIVE_TICK, scale = 0.45f),
      Step(PRIMITIVE_TICK, scale = 0.45f, delayMs = 46),
    ),
    // Rising swell into a crisp confirmation click for mode and action gestures.
    OTHER_GESTURES(
      themeName = "braille_keyboard_gesture",
      onOff = intArrayOf(0, 14, 40, 30),
      amplitudes = intArrayOf(12, 70, 12, 110, 12, 145, 24, 0, 9, 165),
      Step(PRIMITIVE_QUICK_RISE, scale = 0.72f),
      Step(PRIMITIVE_CLICK, scale = 0.88f),
    ),
    // Damped downward stop when there is nothing left to delete.
    NOTHING_TO_DELETE(
      themeName = "braille_keyboard_nothing_to_delete",
      onOff = intArrayOf(0, 28, 52, 14),
      amplitudes = intArrayOf(10, 132, 10, 88, 10, 48, 38, 0, 6, 64),
      Step(PRIMITIVE_QUICK_FALL, scale = 0.62f),
      Step(PRIMITIVE_TICK, scale = 0.36f, delayMs = 42),
    );

    /** Encodes all three tiers into the format [HapticPatternParser] reads. */
    internal fun toPattern(): IntArray =
      buildList(onOff.size + 1 + amplitudes.size + 1 + steps.size * 3) {
        onOff.forEach(::add)
        add(AMPLITUDE_SEPARATOR)
        amplitudes.forEach(::add)
        add(PRIMITIVE_SEPARATOR)
        steps.forEach { addAll(listOf(it.primitive, Math.round(it.scale * 255), it.delayMs)) }
      }.toIntArray()
  }

  /** One primitive in a composition, with its scale and the delay before it plays. */
  internal data class Step(val primitive: Int, val scale: Float = 1f, val delayMs: Int = 0)

  private val vibrator: Vibrator? = context.getSystemService(Vibrator::class.java)
  private var enabled = false

  fun enable() {
    enabled = true
  }

  fun disable() {
    enabled = false
  }

  /** Vibrates with [Vibrator]. */
  fun vibrate(vibrationType: VibrationType) {
    val activeVibrator = vibrator ?: return
    if (!enabled || ThemeVibrations.play(activeVibrator, vibrationType.themeName)) {
      return
    }
    playOwn(activeVibrator, vibrationType)
  }

  /**
   * Vibrates without toggling [enabled], so overlays such as braille launcher mode do not disturb
   * the system braille keyboard's vibrator lifecycle.
   */
  fun vibrateDirect(vibrationType: VibrationType) {
    val activeVibrator = vibrator ?: return
    if (ThemeVibrations.play(activeVibrator, vibrationType.themeName)) {
      return
    }
    playOwn(activeVibrator, vibrationType)
  }

  /**
   * Plays Karsa's own vibration named [themeName], even while the keyboard is closed, so that
   * Individual sounds and vibrations can preview it. Returns false if there is no such vibration.
   */
  fun preview(themeName: String): Boolean {
    val vibrationType = VibrationType.entries.firstOrNull { it.themeName == themeName }
    val activeVibrator = vibrator
    if (vibrationType == null || activeVibrator == null || !activeVibrator.hasVibrator()) {
      return false
    }
    playOwn(activeVibrator, vibrationType)
    return true
  }

  // Runs off the UI thread so binder IPC does not stall multi-finger typing.
  private fun playOwn(activeVibrator: Vibrator, vibrationType: VibrationType) {
    val pattern = vibrationType.toPattern()
    vibrationExecutor.execute {
      try {
        if (!activeVibrator.hasVibrator()) return@execute
        val effect = VibrationSettings.parser(activeVibrator).parse(pattern)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          activeVibrator.vibrate(
            effect,
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY),
          )
        } else {
          activeVibrator.vibrate(effect)
        }
      } catch (_: RuntimeException) {
        // Ignore devices that reject a vibration effect.
      }
    }
  }

  companion object {
    private const val AMPLITUDE_SEPARATOR = -9998
    private const val PRIMITIVE_SEPARATOR = -9999
    private val vibrationExecutor =
      Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "BrailleImeVibrator").apply { isDaemon = true }
      }
    private var instance: BrailleImeVibrator? = null

    @JvmStatic
    fun getInstance(context: Context): BrailleImeVibrator =
      instance ?: BrailleImeVibrator(context.applicationContext).also { instance = it }
  }
}
