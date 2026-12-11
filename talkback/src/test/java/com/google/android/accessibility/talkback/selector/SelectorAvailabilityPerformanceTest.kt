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

package com.google.android.accessibility.talkback.selector

import android.content.Context;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.braille.TalkBackForBrailleImeImpl;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.selector.SelectorController.Setting;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.monitor.CollectionState;
import com.google.common.collect.ImmutableList;
import org.junit.Assert.assertEquals;
import org.junit.Assert.assertFalse;
import org.junit.Assert.assertTrue;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

/**
 * Verifies that single-setting availability checks and braille rotor validation avoid repeated
 * full-list scans and focus IPCs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SelectorAvailabilityPerformanceTest {

  private fun createController(focusCalls: IntArray): SelectorController {
    val context = RuntimeEnvironment.getApplication().also { FormFactorUtils.initialize(it) }
    val prefs =
      context.getSharedPreferences("selector-availability-perf", Context.MODE_PRIVATE).also {
        it.edit().clear().commit()
      }
    val monitor =
      object : AccessibilityFocusMonitor(null, null, null) {
        override fun getAccessibilityFocus(
          useInputFocusIfEmpty: Boolean
        ): AccessibilityNodeInfoCompat? {
          focusCalls[0]++
          return null
        }
      }
    return (SelectorController::class.java.constructors.single { it.parameterCount == 11 }
        .newInstance(
          context,
          Pipeline.FeedbackReturner { true },
          null,
          monitor,
          null,
          null,
          null,
          null,
          null,
          null,
          CollectionState(),
        ) as SelectorController)
      .apply {
        ReflectionHelpers.setField(this, "prefs", prefs)
        ReflectionHelpers.setField(this, "contextualSettings", ImmutableList.of<Any>())
        ReflectionHelpers.setField(this, "hiddenSettings", ImmutableList.of<Setting>())
      }
  }

  private fun enableOnly(controller: SelectorController, vararg enabled: Setting) {
    val context = RuntimeEnvironment.getApplication()
    val prefs =
      context.getSharedPreferences("selector-availability-perf", Context.MODE_PRIVATE)
    val editor = prefs.edit()
    for (setting in Setting.values()) {
      editor.putBoolean(context.getString(setting.prefKeyResId), setting in enabled)
    }
    editor.commit()
  }

  @Test
  fun isSettingAvailable_skipsFocusIpcForNonNodeAndDisabledSettings() {
    val focusCalls = intArrayOf(0)
    val controller = createController(focusCalls)
    enableOnly(controller, Setting.GRANULARITY_CHARACTERS, Setting.SPEECH_RATE)

    assertTrue(controller.isSettingAvailable(Setting.GRANULARITY_CHARACTERS))
    assertTrue(controller.isSettingAvailable(Setting.SPEECH_RATE))
    assertFalse(controller.isSettingAvailable(Setting.ACTIONS))
    assertFalse(controller.isSettingAvailable(Setting.VERBOSITY))
    assertFalse(controller.isSettingAvailable(Setting.GRANULARITY))
    assertEquals(0, focusCalls[0])

    val filtered = controller.getFilteredSettings()
    for (setting in listOf(
      Setting.GRANULARITY_CHARACTERS,
      Setting.SPEECH_RATE,
      Setting.GRANULARITY_WORDS,
      Setting.VERBOSITY,
      Setting.GRANULARITY,
    )) {
      assertEquals(filtered.contains(setting), controller.isSettingAvailable(setting))
    }
  }

  @Test
  fun brailleRotorValidation_shortCircuitsWithoutFocusIpc() {
    val focusCalls = intArrayOf(0)
    val controller = createController(focusCalls)

    enableOnly(controller, Setting.GRANULARITY_CHARACTERS, Setting.GRANULARITY_WORDS)
    assertTrue(TalkBackForBrailleImeImpl.isSwitchGranularityValid(controller))
    assertEquals(0, focusCalls[0])

    enableOnly(controller, Setting.GRANULARITY_CHARACTERS, Setting.SPEECH_RATE)
    assertTrue(TalkBackForBrailleImeImpl.isSwitchGranularityValid(controller))
    assertEquals(0, focusCalls[0])

    enableOnly(controller, Setting.SPEECH_RATE)
    assertFalse(TalkBackForBrailleImeImpl.isSwitchGranularityValid(controller))
    assertEquals(0, focusCalls[0])
  }
}
