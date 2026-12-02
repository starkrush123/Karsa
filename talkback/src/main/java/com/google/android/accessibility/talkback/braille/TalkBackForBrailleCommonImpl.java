package com.google.android.accessibility.talkback.braille;

import android.os.Bundle;
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleCommon;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.compositor.DeleteFeedback;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech.SpeechParam;
import com.google.android.accessibility.utils.output.FeedbackController;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;

/** Implements TalkBack functionalities exposed to BrailleCommon. */
public class TalkBackForBrailleCommonImpl implements TalkBackForBrailleCommon {
  private final Pipeline.FeedbackReturner feedbackReturner;
  private final TalkBackService service;

  public TalkBackForBrailleCommonImpl(
      TalkBackService talkBackService, Pipeline.FeedbackReturner feedbackReturner) {
    this.service = talkBackService;
    this.feedbackReturner = feedbackReturner;
  }

  @Override
  public void speak(CharSequence textToSpeak, int delayMs, SpeakOptions speakOptions) {
    feedbackReturner.returnFeedback(
        Performance.EVENT_ID_UNTRACKED,
        Feedback.speech(textToSpeak, speakOptions).setDelayMs(delayMs));
  }

  @Override
  public void speakDeleted(CharSequence deletedText, int delayMs, SpeakOptions speakOptions) {
    boolean useIntonation = DeleteFeedback.usesPitchChanges(service);
    CharSequence spoken = DeleteFeedback.formatDeletedText(service, deletedText, useIntonation);
    SpeakOptions options =
        SpeakOptions.create()
            .setQueueMode(speakOptions.mQueueMode)
            .setFlags(speakOptions.mFlags)
            .setCompletedAction(speakOptions.mCompletedAction);
    if (useIntonation) {
      Bundle params =
          speakOptions.mSpeechParams != null ? new Bundle(speakOptions.mSpeechParams) : new Bundle();
      params.putFloat(SpeechParam.PITCH, DeleteFeedback.DELETED_PITCH_FLOAT);
      options.setSpeechParams(params);
    } else if (speakOptions.mSpeechParams != null) {
      options.setSpeechParams(speakOptions.mSpeechParams);
    }
    feedbackReturner.returnFeedback(
        Performance.EVENT_ID_UNTRACKED,
        Feedback.speech(spoken, options).setDelayMs(delayMs));
  }

  @Override
  public FeedbackController getFeedBackController() {
    return service.getFeedbackController();
  }
}
