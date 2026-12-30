/*
 * Copyright 2026 SandFly contributors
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

package com.google.android.accessibility.talkback.compositor

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.android.accessibility.talkback.Interpretation
import com.google.android.accessibility.talkback.Mappers
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.compositor.Compositor.HandleEventOptions
import com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor
import com.google.android.accessibility.talkback.directtouch.FakeSharedPreferences
import com.google.android.accessibility.talkback.eventprocessor.ProcessorAccessibilityHints
import com.google.android.accessibility.talkback.eventprocessor.ProcessorPhoneticLetters
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.monitor.CollectionState
import com.google.android.accessibility.utils.monitor.InputModeTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ActionsAvailableTest {
  // An ID an app gives a custom action, outside Android's IDs.
  private val replyId = 0x7f0a0001

  private fun node(
    className: String = "android.view.ViewGroup",
    configure: AccessibilityNodeInfoCompat.() -> Unit = {},
  ) =
    AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain()).apply {
      this.className = className
      packageName = "example.chat"
      isVisibleToUser = true
      configure()
    }

  @Test
  fun aChatMessageWithReplyHasActions() {
    val message = node {
      isClickable = true
      addAction(AccessibilityActionCompat.ACTION_CLICK)
      addAction(AccessibilityActionCompat(replyId, "Reply"))
    }
    assertTrue(ActionsAvailable.has(message))
  }

  @Test
  fun aPlainButtonHasNone() {
    val button = node("android.widget.Button") {
      isClickable = true
      isLongClickable = true
      addAction(AccessibilityActionCompat.ACTION_CLICK)
      addAction(AccessibilityActionCompat.ACTION_LONG_CLICK)
      addAction(AccessibilityActionCompat.ACTION_FOCUS)
      addAction(AccessibilityActionCompat.ACTION_SELECT)
      addAction(AccessibilityActionCompat.ACTION_ACCESSIBILITY_FOCUS)
    }
    assertFalse(ActionsAvailable.has(button))
  }

  @Test
  fun androidsActionsDoNotCountEvenWithALabelOfTheApp() {
    val item = node {
      addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, "Play"))
      addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
      addAction(AccessibilityActionCompat.ACTION_EXPAND)
      addAction(AccessibilityActionCompat.ACTION_DISMISS)
    }
    assertFalse(ActionsAvailable.has(item))
  }

  @Test
  fun aCustomActionWithoutALabelDoesNotCount() {
    assertFalse(ActionsAvailable.has(node { addAction(AccessibilityActionCompat(replyId, null)) }))
  }

  @Test
  fun keyboardKeysDoNotCount() {
    val key = node("android.widget.TextView") {
      isTextEntryKey = true
      addAction(AccessibilityActionCompat(replyId, "Insert accent"))
    }
    assertFalse(ActionsAvailable.has(key))
    assertFalse(ActionsAvailable.has(null))
  }

  @Test
  fun bothSettingsKeepTheDefaultBehaviour() {
    val prefs = FakeSharedPreferences()
    assertTrue(ActionsAvailable.isSpoken(prefs))
    assertFalse(ActionsAvailable.isSpokenWithoutPause(prefs))
    assertFalse(ActionsAvailable.isSoundAfterSpeech(prefs))
    prefs
      .edit()
      .putString(ActionsAvailable.PREF_SOUND_TIMING, ActionsAvailable.TIMING_AFTER_SPEECH)
      .putBoolean(ActionsAvailable.PREF_SPEAK, false)
      .putBoolean(ActionsAvailable.PREF_SPEAK_WITHOUT_PAUSE, true)
      .apply()
    assertTrue(ActionsAvailable.isSoundAfterSpeech(prefs))
    assertFalse(ActionsAvailable.isSpoken(prefs))
    assertTrue(ActionsAvailable.isSpokenWithoutPause(prefs))
  }

  @Test
  fun migrateSpeakDefaultRunsOnceAndPreservesLaterOffChoice() {
    val prefs = FakeSharedPreferences()
    prefs.edit().putBoolean(ActionsAvailable.PREF_SPEAK, false).apply()

    ActionsAvailable.migrateSpeakDefault(prefs)
    assertTrue(ActionsAvailable.isSpoken(prefs))

    prefs.edit().putBoolean(ActionsAvailable.PREF_SPEAK, false).apply()
    ActionsAvailable.migrateSpeakDefault(prefs)
    assertFalse(ActionsAvailable.isSpoken(prefs))
  }

  @Test
  fun soundIsOffByDefaultAndCanBeTurnedOn() {
    val prefs = FakeSharedPreferences()
    assertFalse(ActionsAvailable.isSoundOn(prefs))
    assertFalse(ActionsAvailable.isSoundAfterSpeech(prefs))
    prefs.edit().putString(ActionsAvailable.PREF_SOUND_TIMING, ActionsAvailable.TIMING_FOCUS).apply()
    assertTrue(ActionsAvailable.isSoundOn(prefs))
    assertFalse(ActionsAvailable.isSoundAfterSpeech(prefs))
    prefs
      .edit()
      .putString(ActionsAvailable.PREF_SOUND_TIMING, ActionsAvailable.TIMING_AFTER_SPEECH)
      .apply()
    assertTrue(ActionsAvailable.isSoundOn(prefs))
    assertTrue(ActionsAvailable.isSoundAfterSpeech(prefs))
  }

  @Test
  fun migrateSoundDefaultRunsOnceAndPreservesAfterSpeechAndLaterFocusChoice() {
    val focusPrefs = FakeSharedPreferences()
    focusPrefs
      .edit()
      .putString(ActionsAvailable.PREF_SOUND_TIMING, ActionsAvailable.TIMING_FOCUS)
      .apply()

    ActionsAvailable.migrateSoundDefault(focusPrefs)
    assertFalse(ActionsAvailable.isSoundOn(focusPrefs))

    focusPrefs
      .edit()
      .putString(ActionsAvailable.PREF_SOUND_TIMING, ActionsAvailable.TIMING_FOCUS)
      .apply()
    ActionsAvailable.migrateSoundDefault(focusPrefs)
    assertTrue(ActionsAvailable.isSoundOn(focusPrefs))

    val afterSpeechPrefs = FakeSharedPreferences()
    afterSpeechPrefs
      .edit()
      .putString(ActionsAvailable.PREF_SOUND_TIMING, ActionsAvailable.TIMING_AFTER_SPEECH)
      .apply()
    ActionsAvailable.migrateSoundDefault(afterSpeechPrefs)
    assertTrue(ActionsAvailable.isSoundAfterSpeech(afterSpeechPrefs))
  }

  private fun feedbackProvider(
    speakActions: Boolean,
    withoutPause: Boolean,
    usageHints: Boolean,
    flavor: Int = Compositor.FLAVOR_NONE,
  ): Triple<Context, GlobalVariables, TalkBackFeedbackProvider> {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    FormFactorUtils.initialize(service)
    val globalVariables = GlobalVariables(service, InputModeTracker(), CollectionState(), null)
    globalVariables.setSpeakActionsAvailable(speakActions)
    globalVariables.setSpeakActionsAvailableWithoutPause(withoutPause)
    globalVariables.setUsageHintEnabled(usageHints)
    val provider =
      TalkBackFeedbackProvider(
        flavor,
        service,
        null,
        globalVariables,
        RoleDescriptionExtractor(service, null, globalVariables),
        ProcessorPhoneticLetters(service, globalVariables),
      )
    return Triple(service, globalVariables, provider)
  }

  private fun focusEvent(node: AccessibilityNodeInfoCompat): AccessibilityEvent =
    AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED).apply {
      shadowOf(this).setSourceNode(node.unwrap())
    }

  private fun hintOptions(node: AccessibilityNodeInfoCompat): HandleEventOptions {
    val eventInterp = EventInterpretation(Compositor.EVENT_SPEAK_HINT)
    eventInterp.setHint(HintEventInterpretation(HintEventInterpretation.HINT_TYPE_ACCESSIBILITY_FOCUS))
    return HandleEventOptions().source(node).interpretation(eventInterp)
  }

  private fun focusOptions(
    node: AccessibilityNodeInfoCompat,
    event: AccessibilityEvent,
  ): HandleEventOptions {
    val interp = EventInterpretation(Compositor.EVENT_TYPE_VIEW_ACCESSIBILITY_FOCUSED)
    interp.setAccessibilityFocusInterpretation(
      AccessibilityFocusEventInterpretation(Compositor.EVENT_TYPE_VIEW_ACCESSIBILITY_FOCUSED)
    )
    return HandleEventOptions().source(node).`object`(event).interpretation(interp)
  }

  @Test
  fun continuousReadingKeepsSpeechAndRestoresFocusFeedbackWhenStopped() {
    val message = node {
      contentDescription = "Hello"
      isClickable = true
      addAction(AccessibilityActionCompat(replyId, "Reply"))
    }
    val (_, globals, provider) =
      feedbackProvider(speakActions = false, withoutPause = false, usageHints = false)
    globals.setActionsSoundOn(true)
    globals.setActionsSoundAfterSpeech(true)
    var active = true
    globals.setContinuousReading { active }
    fun focus() = provider.buildEventFeedback(
      Compositor.EVENT_TYPE_VIEW_ACCESSIBILITY_FOCUSED, focusOptions(message, focusEvent(message))
    )

    val reading = focus()
    assertTrue(reading.ttsOutput().get().toString().contains("Hello"))
    assertTrue(reading.advanceContinuousReading())
    assertEquals(-1, reading.earcon())
    assertEquals(-1, reading.secondEarcon())
    assertEquals(-1, reading.actionsEarcon())
    assertEquals(-1, reading.containerEarcon())
    assertEquals(-1, reading.haptic())

    active = false
    val manual = focus()
    assertTrue(manual.earcon() != -1)
    assertTrue(manual.actionsEarcon() != -1)
    assertTrue(manual.haptic() != -1)
  }

  @Test
  fun delayedByDefault_speaksActionsAvailableAtEndOfHintEvenWithoutUsageHints() {
    val message = node {
      contentDescription = "Hello"
      isClickable = true
      isEnabled = true
      isAccessibilityFocused = true
      addAction(AccessibilityActionCompat.ACTION_CLICK)
      addAction(AccessibilityActionCompat(replyId, "Reply"))
    }
    val event = focusEvent(message)

    val (_, _, withHints) =
      feedbackProvider(speakActions = true, withoutPause = false, usageHints = true)
    val focusSpeech =
      withHints.buildEventFeedback(Compositor.EVENT_TYPE_VIEW_ACCESSIBILITY_FOCUSED, focusOptions(message, event))
        .ttsOutput()
        .get()
        .toString()
    assertFalse(focusSpeech.contains("Actions available"))
    val hintWithHints =
      withHints.buildEventFeedback(Compositor.EVENT_SPEAK_HINT, hintOptions(message))
        .ttsOutput()
        .get()
        .toString()
    assertTrue(hintWithHints.startsWith("Double-tap to activate"))
    assertTrue(hintWithHints.endsWith(", Actions available"))

    val (_, _, withoutHints) =
      feedbackProvider(speakActions = true, withoutPause = false, usageHints = false)
    val hintWithoutHints =
      withoutHints.buildEventFeedback(Compositor.EVENT_SPEAK_HINT, hintOptions(message))
        .ttsOutput()
        .get()
        .toString()
    assertEquals("Actions available", hintWithoutHints)
  }

  @Test
  fun withoutPause_speaksActionsAvailableInlineAndNotInHint() {
    val message = node {
      contentDescription = "Hello"
      isClickable = true
      isEnabled = true
      isAccessibilityFocused = true
      addAction(AccessibilityActionCompat.ACTION_CLICK)
      addAction(AccessibilityActionCompat(replyId, "Reply"))
    }
    val event = focusEvent(message)

    val (_, _, provider) =
      feedbackProvider(speakActions = true, withoutPause = true, usageHints = true)
    val focusSpeech =
      provider.buildEventFeedback(Compositor.EVENT_TYPE_VIEW_ACCESSIBILITY_FOCUSED, focusOptions(message, event))
        .ttsOutput()
        .get()
        .toString()
    assertTrue(focusSpeech.contains("Actions available"))
    val hint =
      provider.buildEventFeedback(Compositor.EVENT_SPEAK_HINT, hintOptions(message))
        .ttsOutput()
        .get()
        .toString()
    assertFalse(hint.contains("Actions available"))
    assertTrue(hint.contains("Double-tap to activate"))
  }

  @Test
  fun processorHintsAllowsDelayedActionsAvailableWhenUsageHintsAreOff() {
    val message = node {
      contentDescription = "Hello"
      isEnabled = true
      isAccessibilityFocused = true
      addAction(AccessibilityActionCompat(replyId, "Reply"))
    }
    val event = focusEvent(message)
    val (context, globalVariables, provider) =
      feedbackProvider(speakActions = true, withoutPause = false, usageHints = false)
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs
      .edit()
      .putBoolean(context.getString(R.string.pref_a11y_hints_key), false)
      .putBoolean(ActionsAvailable.PREF_SPEAK, true)
      .putBoolean(ActionsAvailable.PREF_SPEAK_WITHOUT_PAUSE, false)
      .commit()

    val variables =
      Mappers.Variables(context, event, Interpretation.HintableEvent(true, false), null)
    val composer =
      Compositor.TextComposer { source, e, interp ->
        provider.buildEventFeedback(e, HandleEventOptions().source(source).interpretation(interp))
          .ttsOutput()
          .orElse(null)
      }

    val part = ProcessorAccessibilityHints.toFeedback(variables, 0, context, composer)?.build()
    assertNotNull(part)
    assertEquals("Actions available", part!!.speech()?.hint()?.toString())
    assertTrue(part.speech()!!.speakHintWithoutUsageHints())

    prefs.edit().putBoolean(ActionsAvailable.PREF_SPEAK_WITHOUT_PAUSE, true).commit()
    globalVariables.setSpeakActionsAvailableWithoutPause(true)
    val inlinePart = ProcessorAccessibilityHints.toFeedback(variables, 0, context, composer)?.build()
    assertNotNull(inlinePart)
    assertNull(inlinePart!!.speech())
  }
}
