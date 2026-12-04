/*
 * Copyright (C) 2023 Google Inc.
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
package com.google.android.accessibility.talkback.compositor.rule;

import static com.google.android.accessibility.talkback.compositor.AccessibilityNodeFeedbackUtils.updateAndGetErrorStateText;
import static com.google.android.accessibility.talkback.compositor.Compositor.EVENT_TYPE_INPUT_TEXT_PASSWORD_ADD;
import static com.google.android.accessibility.talkback.compositor.Compositor.EVENT_TYPE_INPUT_TEXT_PASSWORD_REMOVE;
import static com.google.android.accessibility.talkback.compositor.Compositor.EVENT_TYPE_INPUT_TEXT_PASSWORD_REPLACE;
import static com.google.android.accessibility.talkback.compositor.Compositor.QUEUE_MODE_INTERRUPTIBLE_IF_LONG;

import android.content.Context;
import android.os.SystemClock;
import android.text.TextUtils;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.compositor.AccessibilityNodeFeedbackUtils;
import com.google.android.accessibility.talkback.compositor.AccessibilityNodeFeedbackUtils.ErrorInfo;
import com.google.android.accessibility.talkback.compositor.Compositor.HandleEventOptions;
import com.google.android.accessibility.talkback.compositor.CompositorUtils;
import com.google.android.accessibility.talkback.compositor.DeleteFeedback;
import com.google.android.accessibility.talkback.compositor.EventFeedback;
import com.google.android.accessibility.talkback.compositor.GlobalVariables;
import com.google.android.accessibility.utils.OwnKeyboards;
import com.google.android.accessibility.utils.StringBuilderUtils;
import com.google.android.accessibility.utils.input.TextEventInterpretation;
import com.google.android.accessibility.utils.output.SpeechController;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Event feedback rules for the input text password events, {@link TextEventInterpretation}.
 *
 * <p>These rules will provide the event feedback output function by inputting the {@link
 * HandleEventOptions} and outputting {@link EventFeedback}.
 *
 * <ul>
 *   Input text password events with speech feedback.
 *   <li>EVENT_TYPE_INPUT_TEXT_PASSWORD_ADD,
 *   <li>EVENT_TYPE_INPUT_TEXT_PASSWORD_REMOVE,
 *   <li>EVENT_TYPE_INPUT_TEXT_PASSWORD_REPLACE,
 * </ul>
 */
public final class InputTextPasswordFeedbackRules {

  private static final String TAG = "InputTextPasswordFeedbackRules";

  private static final AtomicReference<ErrorInfo> lastAnnouncedErrorInfo =
      new AtomicReference<>(null);

  /**
   * Adds the feedback rules to the provided event feedback rules map. So {@link
   * TalkBackFeedbackProvider} can provide the event feedback by the rules.
   *
   * @param eventFeedbackRules the event feedback rules
   * @param context the parent context
   */
  public static void addFeedbackRules(
      Map<Integer, Function<HandleEventOptions, EventFeedback>> eventFeedbackRules,
      Context context,
      GlobalVariables globalVariables) {
    eventFeedbackRules.put(
        EVENT_TYPE_INPUT_TEXT_PASSWORD_ADD,
        (eventOptions) -> inputTextPasswordAdd(eventOptions, context, globalVariables));
    eventFeedbackRules.put(
        EVENT_TYPE_INPUT_TEXT_PASSWORD_REMOVE,
        (eventOptions) -> inputTextPasswordRemove(eventOptions, context, globalVariables));
    eventFeedbackRules.put(
        EVENT_TYPE_INPUT_TEXT_PASSWORD_REPLACE,
        (eventOptions) -> inputTextPasswordReplace(eventOptions, context));
  }

  /**
   * Returns whether a text-add event is a masked password character (bullet/dot) rather than
   * revealed plain text.
   */
  public static boolean isMaskedPasswordAdd(
      HandleEventOptions eventOptions, TextEventInterpretation textEventInterpretation) {
    boolean isPassword =
        textEventInterpretation.isPassword()
            || (eventOptions.eventObject != null && eventOptions.eventObject.isPassword())
            || (eventOptions.sourceNode != null && eventOptions.sourceNode.isPassword());
    return isPassword && isPasswordMaskText(textEventInterpretation.getAddedText());
  }

  private static boolean isPasswordMaskText(@Nullable CharSequence text) {
    if (TextUtils.isEmpty(text)) {
      return false;
    }
    for (int i = 0; i < text.length(); i++) {
      char ch = text.charAt(i);
      if (ch != '\u2022' && ch != '\u25CF' && ch != '\u25E6' && ch != '\u2023') {
        return false;
      }
    }
    return true;
  }

  public static EventFeedback inputTextPasswordAdd(
      HandleEventOptions eventOptions, Context context, GlobalVariables globalVariables) {
    long eventTime =
        eventOptions.eventObject != null
            ? eventOptions.eventObject.getEventTime()
            : SystemClock.uptimeMillis();
    boolean handledByBraillePasswordSound = OwnKeyboards.hadRecentBraillePasswordSound(eventTime);
    boolean playPasswordSound =
        !handledByBraillePasswordSound && globalVariables.willPlayPasswordTypingSound();
    // Play a sound instead of speaking "bullet", unless silenced or off (then fall back to bullet).
    String symbolBullet =
        (handledByBraillePasswordSound || playPasswordSound)
            ? ""
            : context.getString(R.string.symbol_bullet);
    CharSequence notifyMaxLengthReachedState =
        AccessibilityNodeFeedbackUtils.notifyMaxLengthReachedStateText(
            eventOptions.sourceNode, context);
    CharSequence notifyErrorState =
        updateAndGetErrorStateText(eventOptions, context, lastAnnouncedErrorInfo);

    CharSequence ttsOutput =
        CompositorUtils.joinCharSequences(
            symbolBullet, notifyMaxLengthReachedState, notifyErrorState);

    LogUtils.v(
        TAG,
        StringBuilderUtils.joinFields(
            " ttsOutputRule= ",
            StringBuilderUtils.optionalText("symbolBullet", symbolBullet),
            StringBuilderUtils.optionalText(
                "notifyMaxLengthReachedState", notifyMaxLengthReachedState),
            StringBuilderUtils.optionalText("notifyErrorState", notifyErrorState)));

    EventFeedback.Builder builder =
        EventFeedback.builder()
            .setTtsOutput(TextUtils.isEmpty(ttsOutput) ? Optional.empty() : Optional.of(ttsOutput))
            .setQueueMode(QUEUE_MODE_INTERRUPTIBLE_IF_LONG)
            .setTtsAddToHistory(true)
            .setTtsClearQueueGroup(SpeechController.UTTERANCE_GROUP_TEXT_SELECTION)
            .setTtsInterruptSameGroup(true)
            .setForceFeedbackEvenIfAudioPlaybackActive(true)
            .setForceFeedbackEvenIfMicrophoneActive(true)
            .setForceFeedbackEvenIfSsbActive(true);
    if (playPasswordSound) {
      builder.setEarcon(R.raw.password_typing);
    }
    return builder.build();
  }

  private static EventFeedback inputTextPasswordRemove(
      HandleEventOptions eventOptions, Context context, GlobalVariables globalVariables) {
    if (eventOptions.eventObject != null) {
      DeleteFeedback.recordTextRemoved(eventOptions.eventObject.getEventTime());
    }
    DeleteFeedback.recordEditedNode(eventOptions.sourceNode);
    boolean useIntonation = globalVariables.getUseIntonation();
    CharSequence textRemovedState =
        DeleteFeedback.formatDeletedText(
            context, context.getString(R.string.symbol_bullet), useIntonation);
    CharSequence notifyErrorState =
        updateAndGetErrorStateText(eventOptions, context, lastAnnouncedErrorInfo);
    CharSequence ttsOutput = CompositorUtils.joinCharSequences(textRemovedState, notifyErrorState);

    LogUtils.v(
        TAG,
        StringBuilderUtils.joinFields(
            " ttsOutputRule= ",
            StringBuilderUtils.optionalText("textRemovedState", textRemovedState),
            StringBuilderUtils.optionalText("notifyErrorState", notifyErrorState)));

    return EventFeedback.builder()
        .setTtsOutput(Optional.of(ttsOutput))
        .setQueueMode(QUEUE_MODE_INTERRUPTIBLE_IF_LONG)
        .setTtsAddToHistory(true)
        .setTtsClearQueueGroup(SpeechController.UTTERANCE_GROUP_TEXT_SELECTION)
        .setTtsInterruptSameGroup(true)
        .setForceFeedbackEvenIfAudioPlaybackActive(true)
        .setForceFeedbackEvenIfMicrophoneActive(true)
        .setForceFeedbackEvenIfSsbActive(true)
        .setTtsPitch(DeleteFeedback.deletedPitch(useIntonation))
        .build();
  }

  private static EventFeedback inputTextPasswordReplace(
      HandleEventOptions eventOptions, Context context) {
    String addedCount = String.valueOf(eventOptions.eventObject.getAddedCount());
    String removedCount = String.valueOf(eventOptions.eventObject.getRemovedCount());
    String textReplacedState =
        context.getString(R.string.template_replaced_characters, removedCount, addedCount);
    CharSequence notifyMaxLengthReachedState =
        AccessibilityNodeFeedbackUtils.notifyMaxLengthReachedStateText(
            eventOptions.sourceNode, context);
    CharSequence notifyErrorState =
        updateAndGetErrorStateText(eventOptions, context, lastAnnouncedErrorInfo);

    CharSequence ttsOutput =
        CompositorUtils.joinCharSequences(
            textReplacedState, notifyMaxLengthReachedState, notifyErrorState);

    LogUtils.v(
        TAG,
        StringBuilderUtils.joinFields(
            " ttsOutputRule= ",
            StringBuilderUtils.optionalText("textReplacedState", textReplacedState),
            StringBuilderUtils.optionalText(
                "notifyMaxLengthReachedState", notifyMaxLengthReachedState),
            StringBuilderUtils.optionalText("notifyErrorState", notifyErrorState)));

    return EventFeedback.builder()
        .setTtsOutput(Optional.of(ttsOutput))
        .setQueueMode(QUEUE_MODE_INTERRUPTIBLE_IF_LONG)
        .setTtsAddToHistory(true)
        .setTtsClearQueueGroup(SpeechController.UTTERANCE_GROUP_TEXT_SELECTION)
        .setTtsInterruptSameGroup(true)
        .setForceFeedbackEvenIfAudioPlaybackActive(true)
        .setForceFeedbackEvenIfMicrophoneActive(true)
        .setForceFeedbackEvenIfSsbActive(true)
        .setTtsPitch(1.2d)
        .build();
  }

  private InputTextPasswordFeedbackRules() {}
}
