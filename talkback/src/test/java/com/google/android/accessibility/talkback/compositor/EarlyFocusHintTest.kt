/*
 * Copyright 2026 Backtalk contributors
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

import android.view.accessibility.AccessibilityEvent
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.android.accessibility.talkback.ActorState
import com.google.android.accessibility.talkback.ActorStateWritable
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Interpretation
import com.google.android.accessibility.talkback.Mappers
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.compositor.Compositor.HandleEventOptions
import com.google.android.accessibility.talkback.compositor.Compositor.TextComposer
import com.google.android.accessibility.talkback.compositor.hint.AccessibilityFocusHint
import com.google.android.accessibility.talkback.compositor.rule.HintFeedbackRule
import com.google.android.accessibility.talkback.eventprocessor.ProcessorAccessibilityHints
import com.google.android.accessibility.talkback.focusmanagement.action.NavigationAction
import com.google.android.accessibility.talkback.focusmanagement.record.AccessibilityFocusActionHistory
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo
import com.google.android.accessibility.talkback.interpreters.HintEventInterpreter
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.input.CursorGranularity
import com.google.android.accessibility.utils.monitor.CollectionState
import com.google.android.accessibility.utils.monitor.InputModeTracker
import java.util.function.Function
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EarlyFocusHintTest {
  private lateinit var service: TalkBackService
  private lateinit var globalVariables: GlobalVariables
  private lateinit var textComposer: TextComposer

  @Before
  fun setUp() {
    service = Robolectric.buildService(TalkBackService::class.java).get()
    FormFactorUtils.initialize(service)
    globalVariables = GlobalVariables(service, InputModeTracker(), CollectionState(), null)
    globalVariables.setSpeakActionsAvailable(true)
    globalVariables.setSpeakActionsAvailableWithoutPause(false)
    SharedPreferencesUtils.getSharedPreferences(service)
      .edit()
      .putBoolean(ActionsAvailable.PREF_SPEAK, true)
      .putBoolean(ActionsAvailable.PREF_SPEAK_WITHOUT_PAUSE, false)
      .commit()
    val rules = HashMap<Int, Function<HandleEventOptions, EventFeedback>>()
    HintFeedbackRule.addFeedbackRule(
      rules,
      service,
      AccessibilityFocusHint(service, globalVariables),
      globalVariables,
    )
    textComposer = TextComposer { source, event, eventInterp ->
      val rule = rules[event] ?: return@TextComposer ""
      val options = HandleEventOptions().source(source).interpretation(eventInterp)
      rule.apply(options).ttsOutput().orElse("")
    }
  }

  private fun setUsageHints(enabled: Boolean) {
    SharedPreferencesUtils.getSharedPreferences(service)
      .edit()
      .putBoolean(service.getString(R.string.pref_a11y_hints_key), enabled)
      .commit()
  }

  private fun createNode(text: String = "Item", withCustomAction: Boolean = true): AccessibilityNodeInfoCompat =
    AccessibilityNodeInfoCompat.obtain().apply {
      this.text = text
      isEnabled = true
      isClickable = true
      isAccessibilityFocused = false
      if (withCustomAction) {
        addAction(AccessibilityActionCompat(0x7f0a0001, "Pin"))
      }
    }

  private fun logicalFocusInfo(
    granularity: CursorGranularity? = null,
    mute: Boolean = false,
  ): FocusActionInfo =
    FocusActionInfo.builder()
      .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION)
      .setForceMuteFeedback(mute)
      .setNavigationAction(
        NavigationAction.Builder()
          .setAction(NavigationAction.DIRECTIONAL_NAVIGATION)
          .apply {
            if (granularity != null) {
              setOriginalNavigationGranularity(granularity)
            }
          }
          .build()
      )
      .build()

  @Test
  fun earlyFocusHint_speaksActionsAvailableBeforeNodeReportsFocused() {
    setUsageHints(false)
    val node = createNode(withCustomAction = true)
    val feedback =
      ProcessorAccessibilityHints.toFeedback(
          Mappers.Variables(service, null, Interpretation.HintableEvent(true, false, node, true), null),
          0,
          service,
          textComposer,
        )
        ?.build()
    assertNotNull(feedback)
    val speech = feedback!!.speech()
    assertNotNull(speech)
    assertTrue(
      speech!!.hint().toString().contains(service.getString(R.string.value_actions_available))
    )
    assertTrue(speech.speakHintWithoutUsageHints())
  }

  @Test
  fun earlyFocusHint_includesUsageHintsBeforeNodeReportsFocused() {
    setUsageHints(true)
    val node = createNode(withCustomAction = false)
    val feedback =
      ProcessorAccessibilityHints.toFeedback(
          Mappers.Variables(service, null, Interpretation.HintableEvent(true, false, node, true), null),
          0,
          service,
          textComposer,
        )
        ?.build()
    assertNotNull(feedback)
    val speech = feedback!!.speech()
    assertNotNull(speech)
    assertTrue(speech!!.hint().toString().isNotEmpty())
  }

  @Test
  fun hintEventInterpreter_earlyFocusSpoken_suppressesLateEventAndRespectsCancel() {
    var now = 100L
    val earlyFocusSpeech = EarlyFocusSpeech { now }
    val recorded = mutableListOf<Interpretation>()
    val interpreter = HintEventInterpreter(service)
    val actorState =
      ActorState(
        ActorStateWritable(
          null,
          null,
          null,
          null,
          AccessibilityFocusActionHistory(service).reader,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
        )
      )
    interpreter.setActorState(actorState)
    interpreter.setEarlyFocusSpeech(earlyFocusSpeech)
    interpreter.setPipelineInterpretationReceiver(
      Pipeline.InterpretationReceiver { _, _, interpretation, _ ->
        if (interpretation != null) recorded.add(interpretation)
        true
      }
    )

    val node = createNode("First")
    interpreter.onEarlyFocusSpoken(node, logicalFocusInfo(), EVENT_ID_UNTRACKED)
    assertEquals(1, recorded.size)
    val hintEvent = recorded[0] as Interpretation.HintableEvent
    assertTrue(hintEvent.assumeAccessibilityFocused)
    assertFalse(hintEvent.cancel)

    // Simulate app delivering TYPE_VIEW_ACCESSIBILITY_FOCUSED after early focus spoke it.
    earlyFocusSpeech.addSpoken(node, now)
    @Suppress("DEPRECATION")
    val lateEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
    lateEvent.eventTime = now + 10L
    shadowOf(lateEvent).setSourceNode(node.unwrap())
    interpreter.onAccessibilityEvent(lateEvent, EVENT_ID_UNTRACKED)
    assertEquals(1, recorded.size)

    // Newer focus spoken early makes older events STALE; STALE events must not emit hints.
    val newerNode = createNode("Second")
    now = 200L
    earlyFocusSpeech.addSpoken(newerNode, now)
    interpreter.onAccessibilityEvent(lateEvent, EVENT_ID_UNTRACKED)
    assertEquals(1, recorded.size)

    // Micro-granularity must not schedule hints.
    interpreter.onEarlyFocusSpoken(
      newerNode,
      logicalFocusInfo(granularity = CursorGranularity.CHARACTER),
      EVENT_ID_UNTRACKED,
    )
    assertEquals(1, recorded.size)

    // Cancelling early focus emits cancelFocusHint(), which maps to a speech-free HINT interrupt.
    interpreter.onEarlyFocusCancelled(EVENT_ID_UNTRACKED)
    assertEquals(2, recorded.size)
    val cancelEvent = recorded[1] as Interpretation.HintableEvent
    assertTrue(cancelEvent.cancel)
    val cancelFeedback =
      ProcessorAccessibilityHints.toFeedback(
          Mappers.Variables(service, null, cancelEvent, null),
          0,
          service,
          textComposer,
        )
        ?.build()
    assertNotNull(cancelFeedback)
    assertEquals(Feedback.HINT, cancelFeedback!!.interruptGroup())
    assertEquals(2, cancelFeedback.interruptLevel())
    assertNull(cancelFeedback.speech())
  }
}
