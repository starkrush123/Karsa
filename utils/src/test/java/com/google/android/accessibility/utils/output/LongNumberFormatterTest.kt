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
import org.junit.Assert.assertArrayEquals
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
  fun groupSizes_followAdaptiveRhythm() {
    assertArrayEquals(intArrayOf(4), LongNumberFormatter.groupSizes(4))
    assertArrayEquals(intArrayOf(3, 2), LongNumberFormatter.groupSizes(5))
    assertArrayEquals(intArrayOf(3, 3), LongNumberFormatter.groupSizes(6))
    assertArrayEquals(intArrayOf(3, 4), LongNumberFormatter.groupSizes(7))
    assertArrayEquals(intArrayOf(4, 4), LongNumberFormatter.groupSizes(8))
    assertArrayEquals(intArrayOf(3, 3, 3), LongNumberFormatter.groupSizes(9))
    assertArrayEquals(intArrayOf(4, 3, 3), LongNumberFormatter.groupSizes(10))
    assertArrayEquals(intArrayOf(4, 3, 4), LongNumberFormatter.groupSizes(11))
    assertArrayEquals(intArrayOf(4, 4, 4), LongNumberFormatter.groupSizes(12))
    assertArrayEquals(intArrayOf(4, 3, 3, 3), LongNumberFormatter.groupSizes(13))
    assertArrayEquals(intArrayOf(4, 4, 3, 3), LongNumberFormatter.groupSizes(14))
    assertArrayEquals(intArrayOf(4, 4, 4, 3), LongNumberFormatter.groupSizes(15))
    assertArrayEquals(intArrayOf(4, 4, 4, 4), LongNumberFormatter.groupSizes(16))
    assertArrayEquals(intArrayOf(4, 4, 3, 3, 3), LongNumberFormatter.groupSizes(17))
    assertArrayEquals(intArrayOf(4, 4, 4, 3, 3), LongNumberFormatter.groupSizes(18))
    assertArrayEquals(intArrayOf(4, 4, 4, 4, 3), LongNumberFormatter.groupSizes(19))
    assertArrayEquals(intArrayOf(4, 4, 4, 4, 4), LongNumberFormatter.groupSizes(20))
  }

  @Test
  fun contiguousNumbers_withPositivePause_splitWithItemPauseAndOffsets() {
    val pieces = LongNumberFormatter.format("Hubungi 081234567890 sekarang", pauseMs = 20)
    assertEquals(3, pieces.size)
    assertEquals("Hubungi 0 8 1 2", pieces[0].text.toString())
    assertEquals(0, pieces[0].originalOffset)
    assertEquals(0, pieces[0].pauseBeforeMs)
    assertEquals("3 4 5 6", pieces[1].text.toString())
    assertEquals(8, pieces[1].originalOffset)
    assertEquals(20, pieces[1].pauseBeforeMs)
    assertEquals("7 8 9 0 sekarang", pieces[2].text.toString())
    assertEquals(8, pieces[2].originalOffset)
    assertEquals(20, pieces[2].pauseBeforeMs)

    val otp = LongNumberFormatter.format("OTP 482910", pauseMs = 40)
    assertEquals(2, otp.size)
    assertEquals("OTP 4 8 2", otp[0].text.toString())
    assertEquals("9 1 0", otp[1].text.toString())
    assertEquals(40, otp[1].pauseBeforeMs)

    val shortPhone = LongNumberFormatter.format("14045", pauseMs = 30)
    assertEquals(2, shortPhone.size)
    assertEquals("1 4 0", shortPhone[0].text.toString())
    assertEquals("4 5", shortPhone[1].text.toString())
    assertEquals(30, shortPhone[1].pauseBeforeMs)

    val intl = LongNumberFormatter.format("+6281234567890", pauseMs = 25)
    assertEquals(4, intl.size)
    assertEquals("+ 6 2 8 1", intl[0].text.toString())
    assertEquals(0, intl[0].pauseBeforeMs)
    assertEquals("2 3 4", intl[1].text.toString())
    assertEquals("5 6 7", intl[2].text.toString())
    assertEquals("8 9 0", intl[3].text.toString())
  }

  @Test
  fun contiguousNumbers_withZeroPause_joinWithCommaInSinglePiece() {
    val pieces = LongNumberFormatter.format("081234567890", pauseMs = 0)
    assertEquals(1, pieces.size)
    assertEquals("0 8 1 2, 3 4 5 6, 7 8 9 0", pieces[0].text.toString())
    assertEquals(0, pieces[0].pauseBeforeMs)

    val intl = LongNumberFormatter.format("+62 812-3456-7890", pauseMs = 0)
    assertEquals(1, intl.size)
    assertEquals("+ 6 2, 8 1 2, 3 4 5 6, 7 8 9 0", intl[0].text.toString())
  }

  @Test
  fun formattedPhones_preserveOriginalGroupsAndSubgroupLongOnes() {
    val intl = LongNumberFormatter.format("+62 812-3456-7890", pauseMs = 30)
    assertEquals(listOf("+ 6 2", "8 1 2", "3 4 5 6", "7 8 9 0"), intl.map { it.text.toString() })
    assertEquals(listOf(0, 30, 30, 30), intl.map { it.pauseBeforeMs })

    val local = LongNumberFormatter.format("0812-3456-7890", pauseMs = 20)
    assertEquals(listOf("0 8 1 2", "3 4 5 6", "7 8 9 0"), local.map { it.text.toString() })

    val area = LongNumberFormatter.format("(021) 555-1234", pauseMs = 20)
    assertEquals(listOf("0 2 1", "5 5 5", "1 2 3 4"), area.map { it.text.toString() })

    val subgrouped = LongNumberFormatter.format("021-5551234", pauseMs = 20)
    assertEquals(listOf("0 2 1", "5 5 5", "1 2 3 4"), subgrouped.map { it.text.toString() })

    val card = LongNumberFormatter.format("4532 1234 5678 9012", pauseMs = 20)
    assertEquals(
      listOf("4 5 3 2", "1 2 3 4", "5 6 7 8", "9 0 1 2"),
      card.map { it.text.toString() },
    )
  }

  @Test
  fun mixedAlphanumericCodesAndUrls_areGrouped() {
    val jne = LongNumberFormatter.format("Resi JNE00123456789 tiba", pauseMs = 20)
    assertEquals(listOf("Resi JNE 0 0 1 2", "3 4 5", "6 7 8 9 tiba"), jne.map { it.text.toString() })

    val inv = LongNumberFormatter.format("INV2026041299", pauseMs = 20)
    assertEquals(listOf("INV 2 0 2 6", "0 4 1", "2 9 9"), inv.map { it.text.toString() })

    val suffix = LongNumberFormatter.format("12345678ABC", pauseMs = 20)
    assertEquals(listOf("1 2 3 4", "5 6 7 8 ABC"), suffix.map { it.text.toString() })

    val url = LongNumberFormatter.format("https://example.com/orders/123456789", pauseMs = 20)
    assertEquals(
      listOf("https://example.com/orders/1 2 3", "4 5 6", "7 8 9"),
      url.map { it.text.toString() },
    )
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
    assertEquals(3, pieces.size)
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
    assertEquals(3, phonePieces.size)
    for (piece in phonePieces) {
      val text = piece.text
      if (text is Spanned) {
        assertEquals(0, text.getSpans(0, text.length, TtsSpan::class.java).size)
      }
    }
  }
}
