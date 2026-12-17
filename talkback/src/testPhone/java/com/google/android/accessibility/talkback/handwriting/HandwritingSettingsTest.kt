package com.google.android.accessibility.talkback.handwriting

import android.text.InputType
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.handwriting.HandwritingSpeech.Source
import com.google.android.accessibility.talkback.keyboard.isPassword
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.HapticPatternParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HandwritingSettingsTest {
  private val context = RuntimeEnvironment.getApplication()
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)

  @Test
  fun localVibrationSwitchSurvivesGlobalChanges() {
    for (local in listOf(true, false)) {
      prefs.edit().putBoolean("hw_vibrate", local).commit()
      for (global in listOf(true, false, true)) {
        val stored = SharedPreferencesUtils.getSharedPreferences(context).getBoolean("hw_vibrate", true)
        assertEquals(local && global, HandwritingHaptics.enabled(stored, global, 100))
      }
    }
    assertFalse(HandwritingHaptics.enabled(true, true, 0))
  }

  @Test
  fun everyPreviewHasThreePlayableForms() {
    assertEquals(Cue.entries.size, context.resources.getStringArray(R.array.hw_patterns).size)
    for (cue in Cue.entries) {
      var form = "effects"
      val parser = HapticPatternParser(
        { times -> assertTrue(times.size >= 2); form = "simple"; null },
        { times, amps ->
          assertEquals(times.size, amps.size)
          assertTrue(amps.any { it > 0 })
          form = "pulses"
          null
        },
        { true },
      )
      assertNotNull(parser.parse(cue.pattern))
      assertEquals("effects", form)
      parser.setType(HandwritingHaptics.supportedType(null, 30))
      parser.parse(cue.pattern)
      assertEquals("pulses", form)
      parser.setType(HandwritingHaptics.supportedType(HapticPatternParser.TYPE_ON_OFF, 31))
      parser.parse(cue.pattern)
      assertEquals("simple", form)
    }
  }

  @Test
  fun manualPauseUsesKarsaButNeverBypassesMuteOrAnotherReader() {
    for (standalone in listOf(false, true)) {
      assertEquals(Source.KARSA, HandwritingSpeech.select(true, true, false, standalone, false))
      assertEquals(Source.PAUSED_KARSA, HandwritingSpeech.select(true, true, true, standalone, false))
      assertEquals(Source.SILENT, HandwritingSpeech.select(true, true, true, standalone, true))
      assertEquals(Source.SILENT, HandwritingSpeech.select(false, false, true, standalone, false))
      for (paused in listOf(false, true)) {
        assertEquals(Source.SILENT, HandwritingSpeech.select(true, false, paused, standalone, false))
      }
    }
    assertEquals(Source.SILENT, HandwritingSpeech.select(false, false, false, false, false))
    assertEquals(Source.ANDROID, HandwritingSpeech.select(false, false, false, true, false))
  }

  @Test
  fun passwordTypesIncludeVisibleWebAndNumericFields() {
    for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
      InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
      assertTrue(isPassword(InputType.TYPE_CLASS_TEXT or variation))
    }
    assertTrue(isPassword(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
    assertFalse(isPassword(InputType.TYPE_CLASS_TEXT))
  }

  @Test
  fun disablingEnterStillAllowsLineBreaks() {
    assertFalse(HandwritingSettings.blocksEnter(prefs, false))
    prefs.edit().putBoolean("hw_enter", false).commit()
    assertTrue(HandwritingSettings.blocksEnter(prefs, false))
    assertFalse(HandwritingSettings.blocksEnter(prefs, true))
  }

  @Test
  fun defaultsAndStoredChoices() {
    assertEquals(5, HandwritingSettings.swipeMm(prefs))
    assertEquals(200, HandwritingSettings.readLength(prefs))
    assertEquals(600L, HandwritingSettings.waitMs(context))
    prefs.edit().putString("hw_sensitivity", "3").putString("hw_length", "500")
      .putString(context.getString(R.string.pref_handwriting_wait_key), "1500").commit()
    assertEquals(3, HandwritingSettings.swipeMm(prefs))
    assertEquals(500, HandwritingSettings.readLength(prefs))
    assertEquals(1500L, HandwritingSettings.waitMs(context))
  }
}
