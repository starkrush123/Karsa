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

package com.google.android.accessibility.brailleime

import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_FALL
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
import android.os.VibrationEffect.Composition.PRIMITIVE_SLOW_RISE
import android.os.VibrationEffect.Composition.PRIMITIVE_TICK
import com.google.android.accessibility.brailleime.BrailleImeVibrator.VibrationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleImeVibratorPatternTest {

  private val safePrimitives =
    setOf(
      PRIMITIVE_CLICK,
      PRIMITIVE_QUICK_RISE,
      PRIMITIVE_SLOW_RISE,
      PRIMITIVE_QUICK_FALL,
      PRIMITIVE_TICK,
    )

  @Test
  fun everyVibrationTypeIsWellFormedAndUsesOnlySafePrimitives() {
    for (type in VibrationType.entries) {
      assertTrue("${type.name} ERM pattern too short", type.onOff.size >= 2)
      assertEquals("${type.name} must start with 0ms off", 0, type.onOff[0])
      for (i in 1 until type.onOff.size) {
        val ms = type.onOff[i]
        if (i % 2 == 1) {
          assertTrue("${type.name} ERM pulse $ms ms out of crisp 10..35ms range", ms in 10..35)
        } else {
          assertTrue("${type.name} ERM gap $ms ms too short for coast-down", ms >= 40)
        }
      }

      assertTrue("${type.name} amplitudes empty", type.amplitudes.isNotEmpty())
      assertEquals("${type.name} amplitudes must be pairs", 0, type.amplitudes.size % 2)
      type.amplitudes.toList().chunked(2).forEach { (ms, amp) ->
        assertTrue("${type.name} bad amplitude duration $ms", ms > 0)
        assertTrue("${type.name} bad amplitude $amp", amp in 0..255)
      }

      assertTrue("${type.name} steps empty", type.steps.isNotEmpty())
      for (step in type.steps) {
        assertTrue(
          "${type.name} uses unsafe primitive ${step.primitive}",
          step.primitive in safePrimitives,
        )
        assertTrue("${type.name} scale out of range", step.scale in 0.1f..1f)
        assertTrue("${type.name} negative delay", step.delayMs >= 0)
      }
    }
  }

  @Test
  fun noTwoVibrationTypesShareAPatternInAnyTier() {
    val entries = VibrationType.entries
    assertEquals(entries.size, entries.map { it.themeName }.toSet().size)
    assertEquals(entries.size, entries.map { it.onOff.toList() }.toSet().size)
    assertEquals(entries.size, entries.map { it.amplitudes.toList() }.toSet().size)
    assertEquals(entries.size, entries.map { it.steps.toList() }.toSet().size)
  }

  @Test
  fun encodedPatternCarriesAllThreeHapticParserSections() {
    for (type in VibrationType.entries) {
      val encoded = type.toPattern().toList()
      val ampIndex = encoded.indexOf(-9998)
      val primIndex = encoded.indexOf(-9999)
      assertTrue("${type.name} missing amplitude sentinel", ampIndex > 0)
      assertTrue("${type.name} missing primitive sentinel", primIndex > ampIndex)
      assertEquals(type.onOff.toList(), encoded.subList(0, ampIndex))
      assertEquals(type.amplitudes.toList(), encoded.subList(ampIndex + 1, primIndex))
      val primitiveTriples = encoded.subList(primIndex + 1, encoded.size)
      assertEquals(type.steps.size * 3, primitiveTriples.size)
    }
  }
}
