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

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.LocaleSpan
import android.text.style.TtsSpan
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LongNumberFormatterTest {

  @Test
  fun resolveSpeed_trimsSonicFirstAndMaintainsProportionalReduction() {
    val noChange = LongNumberFormatter.resolveSpeed(ttsRate = 1.5f, sonicBoost = 2.0f, 0)
    assertEquals(1.5f, noChange.ttsRate, 0.0001f)
    assertEquals(2.0f, noChange.sonicSpeed, 0.0001f)

    val noSonic = LongNumberFormatter.resolveSpeed(ttsRate = 2.0f, sonicBoost = 1.0f, 30)
    assertEquals(1.4f, noSonic.ttsRate, 0.0001f)
    assertEquals(1.0f, noSonic.sonicSpeed, 0.0001f)

    val sonicStaysActive = LongNumberFormatter.resolveSpeed(ttsRate = 1.0f, sonicBoost = 2.0f, 30)
    assertEquals(1.0f, sonicStaysActive.ttsRate, 0.0001f)
    assertEquals(1.4f, sonicStaysActive.sonicSpeed, 0.0001f)

    val sonicDropsToTts = LongNumberFormatter.resolveSpeed(ttsRate = 1.5f, sonicBoost = 1.25f, 30)
    assertEquals(1.5f * 1.25f * 0.7f, sonicDropsToTts.ttsRate, 0.0001f)
    assertEquals(1.0f, sonicDropsToTts.sonicSpeed, 0.0001f)

    val floored = LongNumberFormatter.resolveSpeed(ttsRate = 0.15f, sonicBoost = 1.0f, 50)
    assertEquals(0.1f, floored.ttsRate, 0.0001f)
    assertEquals(1.0f, floored.sonicSpeed, 0.0001f)

    assertEquals(0, LongNumberFormatter.snapRateReductionPercent(-5))
    assertEquals(15, LongNumberFormatter.snapRateReductionPercent(13))
    assertEquals(20, LongNumberFormatter.snapRateReductionPercent(18))
    assertEquals(50, LongNumberFormatter.snapRateReductionPercent(80))
  }

  @Test
  fun contiguousNumbers_withPositivePause_emitOnePiecePerDigitWithItemPause() {
    val pieces = LongNumberFormatter.format("Hubungi 081234567890 sekarang", pauseMs = 20)
    assertEquals(
      listOf("Hubungi", "0", "8", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "sekarang"),
      pieces.map { it.text.toString() },
    )
    assertEquals(
      listOf(0, 0, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 0),
      pieces.map { it.pauseBeforeMs },
    )
    assertEquals(
      listOf(false, true, true, true, true, true, true, true, true, true, true, true, true, false),
      pieces.map { it.isNumber },
    )
    assertEquals(0, pieces[0].originalOffset)
    assertEquals(8, pieces[1].originalOffset)
    assertEquals(9, pieces[2].originalOffset)
    assertEquals(19, pieces[12].originalOffset)
    assertEquals(21, pieces[13].originalOffset)

    val otp = LongNumberFormatter.format("OTP 482910", pauseMs = 40)
    assertEquals(listOf("OTP", "4", "8", "2", "9", "1", "0"), otp.map { it.text.toString() })
    assertEquals(listOf(0, 0, 40, 40, 40, 40, 40), otp.map { it.pauseBeforeMs })

    val shortPhone = LongNumberFormatter.format("14045", pauseMs = 30)
    assertEquals(listOf("1", "4", "0", "4", "5"), shortPhone.map { it.text.toString() })
    assertEquals(listOf(0, 30, 30, 30, 30), shortPhone.map { it.pauseBeforeMs })

    val intl = LongNumberFormatter.format("+6281234567890", pauseMs = 25)
    assertEquals(
      listOf("+ 6", "2", "8", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
      intl.map { it.text.toString() },
    )
    assertEquals(0, intl[0].originalOffset)
    assertEquals(2, intl[1].originalOffset)
    assertEquals(listOf(0, 25, 25, 25, 25, 25, 25, 25, 25, 25, 25, 25, 25), intl.map { it.pauseBeforeMs })
  }

  @Test
  fun formattedPhones_useDoublePauseAtOriginalSeparatorsWithoutSubgrouping() {
    val intl = LongNumberFormatter.format("+62 812-3456-7890", pauseMs = 30)
    assertEquals(
      listOf("+ 6", "2", "8", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
      intl.map { it.text.toString() },
    )
    assertEquals(
      listOf(0, 30, 60, 30, 30, 60, 30, 30, 30, 60, 30, 30, 30),
      intl.map { it.pauseBeforeMs },
    )

    val local = LongNumberFormatter.format("0812-3456-7890", pauseMs = 20)
    assertEquals(
      listOf("0", "8", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
      local.map { it.text.toString() },
    )
    assertEquals(
      listOf(0, 20, 20, 20, 40, 20, 20, 20, 40, 20, 20, 20),
      local.map { it.pauseBeforeMs },
    )

    val area = LongNumberFormatter.format("(021) 555-1234", pauseMs = 20)
    assertEquals(
      listOf("0", "2", "1", "5", "5", "5", "1", "2", "3", "4"),
      area.map { it.text.toString() },
    )
    assertEquals(
      listOf(0, 20, 20, 40, 20, 20, 40, 20, 20, 20),
      area.map { it.pauseBeforeMs },
    )

    val ungrouped = LongNumberFormatter.format("021-5551234", pauseMs = 20)
    assertEquals(
      listOf("0", "2", "1", "5", "5", "5", "1", "2", "3", "4"),
      ungrouped.map { it.text.toString() },
    )
    // Only the original hyphen gets a 2x pause; 5551234 is not artificially subgrouped.
    assertEquals(
      listOf(0, 20, 20, 40, 20, 20, 20, 20, 20, 20),
      ungrouped.map { it.pauseBeforeMs },
    )

    val card = LongNumberFormatter.format("4532 1234 5678 9012", pauseMs = 20)
    assertEquals(16, card.size)
    assertEquals(
      listOf(0, 20, 20, 20, 40, 20, 20, 20, 40, 20, 20, 20, 40, 20, 20, 20),
      card.map { it.pauseBeforeMs },
    )
  }

  @Test
  fun zeroPause_joinsEveryDigitWithCommaAndRespectsSlowDownSplit() {
    val single = LongNumberFormatter.format("081234567890", pauseMs = 0)
    assertEquals(1, single.size)
    assertEquals("0, 8, 1, 2, 3, 4, 5, 6, 7, 8, 9, 0", single[0].text.toString())
    assertEquals(0, single[0].pauseBeforeMs)
    assertFalse(single[0].isNumber)

    val intl = LongNumberFormatter.format("+62 812-3456-7890", pauseMs = 0)
    assertEquals(1, intl.size)
    assertEquals("+ 6, 2, 8, 1, 2, 3, 4, 5, 6, 7, 8, 9, 0", intl[0].text.toString())

    val slowed =
      LongNumberFormatter.format(
        "Hubungi 081234567890 sekarang",
        pauseMs = 0,
        separateDigits = true,
        slowDownNumbers = true,
      )
    assertEquals(
      listOf("Hubungi", "0, 8, 1, 2, 3, 4, 5, 6, 7, 8, 9, 0", "sekarang"),
      slowed.map { it.text.toString() },
    )
    assertEquals(listOf(false, true, false), slowed.map { it.isNumber })
  }

  @Test
  fun slowDownOnly_keepsNumberIntactAndFlagsNumberPieces() {
    val pieces =
      LongNumberFormatter.format(
        "Hubungi 081234567890 sekarang",
        pauseMs = 20,
        separateDigits = false,
        slowDownNumbers = true,
      )
    assertEquals(listOf("Hubungi", "081234567890", "sekarang"), pieces.map { it.text.toString() })
    assertEquals(listOf(false, true, false), pieces.map { it.isNumber })
    assertEquals(listOf(0, 0, 0), pieces.map { it.pauseBeforeMs })

    val single =
      LongNumberFormatter.format(
        "081234567890",
        pauseMs = 20,
        separateDigits = false,
        slowDownNumbers = true,
      )
    assertEquals(1, single.size)
    assertEquals("081234567890", single[0].text.toString())
    assertTrue(single[0].isNumber)
  }

  @Test
  fun mixedAlphanumericCodesUrlsAndPunctuation_emitNoBlankOrPunctuationOnlyPieces() {
    val jne = LongNumberFormatter.format("Resi JNE00123456789 tiba", pauseMs = 20)
    assertEquals(
      listOf("Resi JNE", "0", "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "tiba"),
      jne.map { it.text.toString() },
    )

    val url = LongNumberFormatter.format("https://example.com/orders/123456789", pauseMs = 20)
    assertEquals(
      listOf("https://example.com/orders/", "1", "2", "3", "4", "5", "6", "7", "8", "9"),
      url.map { it.text.toString() },
    )

    val wrapped = LongNumberFormatter.format("(081234567890).", pauseMs = 20)
    assertEquals(
      listOf("(0", "8", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0)."),
      wrapped.map { it.text.toString() },
    )
    assertTrue(wrapped.all { it.isNumber })
    assertTrue(wrapped.all { it.text.toString().any(Character::isLetterOrDigit) })
  }

  @Test
  fun currencyRoundThousandsDecimalsDatesTimesYearsAndRanges_areExcluded() {
    val untouched =
      listOf(
        "Rp 50000",
        "Rp50000",
        "Rp. 100000",
        "IDR 250000",
        "$50000",
        "USD 10000",
        "50000",
        "100000",
        "250000",
        "1.500.000",
        "1,250,000",
        "3.14159",
        "2026",
        "2026-12-23",
        "23/12/2026",
        "14:30:00",
        "2020-2026",
        "100-500",
      )
    for (sample in untouched) {
      assertFalse("Expected untouched: $sample", LongNumberFormatter.hasFormattableNumber(sample))
      val pieces = LongNumberFormatter.format(sample, pauseMs = 20)
      assertEquals(1, pieces.size)
      assertEquals(sample, pieces[0].text.toString())
    }

    assertTrue(LongNumberFormatter.hasFormattableNumber("050000"))
    assertTrue(LongNumberFormatter.hasFormattableNumber("JNE100000"))
    assertTrue(LongNumberFormatter.hasFormattableNumber("1234567000"))
  }

  @Test
  fun spansArePreservedAndDigitTtsSpanIsSkipped() {
    val withLocale = SpannableStringBuilder("Call 081234567890")
    val localeSpan = LocaleSpan(Locale.US)
    withLocale.setSpan(localeSpan, 0, withLocale.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    val pieces = LongNumberFormatter.format(withLocale, pauseMs = 20)
    assertEquals(13, pieces.size)
    for (piece in pieces) {
      val spanned = piece.text as Spanned
      assertTrue(spanned.getSpans(0, spanned.length, LocaleSpan::class.java).contains(localeSpan))
    }

    val digitSpanText = SpannableStringBuilder("Code 123456")
    digitSpanText.setSpan(
      TtsSpan.DigitsBuilder("123456").build(),
      5,
      11,
      Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
    )
    assertFalse(LongNumberFormatter.hasFormattableNumber(digitSpanText))

    val hyphenSpanText = SpannableStringBuilder("0812-3456-7890")
    hyphenSpanText.setSpan(
      TtsSpan.TextBuilder("hyphen").build(),
      4,
      5,
      Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
    )
    val phonePieces = LongNumberFormatter.format(hyphenSpanText, pauseMs = 20)
    assertEquals(12, phonePieces.size)
    for (piece in phonePieces) {
      val text = piece.text
      if (text is Spanned) {
        assertEquals(0, text.getSpans(0, text.length, TtsSpan::class.java).size)
      }
    }
  }
}
