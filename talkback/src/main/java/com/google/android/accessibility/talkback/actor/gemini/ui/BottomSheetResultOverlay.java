/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.google.android.accessibility.talkback.actor.gemini.ui;

import static com.google.android.accessibility.talkback.imagecaption.ImageCaptionUtils.CaptionType.IMAGE_DESCRIPTION;

import android.content.Context;
import androidx.annotation.Nullable;
import com.google.android.accessibility.utils.widget.OverlayWindowUtils;
import com.google.android.accessibility.talkback.Feedback.ScreenOverviewResult;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.Pipeline.FeedbackReturner;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.actor.gemini.GeminiActor.Action;
import com.google.android.accessibility.talkback.actor.gemini.GeminiActor.GeminiChatMetricProcessor;
import com.google.android.accessibility.talkback.actor.gemini.GeminiConfiguration;
import com.google.android.accessibility.talkback.actor.gemini.screenqa.OverviewResponse;
import com.google.android.accessibility.talkback.imagecaption.Result;
import com.google.android.accessibility.talkback.dictation.DictationSettings;
import com.google.android.accessibility.talkback.dictation.GoogleSpeechLanguages;
import com.google.android.accessibility.talkback.utils.SpeechRecognizerPerformer;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import java.util.Arrays;

/** A class to show the Gemini result in a bottom sheet dialog. */
public class BottomSheetResultOverlay {
  private static final String TAG = "BottomSheetResultOverlay";
  private static final int SPEECH_RECOGNIZER_TIMEOUT_MS = 10000;

  private final Context context;
  private final ImageCaptionResultBottomSheet imageCaptionResultBottomSheet;
  private BottomSheetDialog dialog;
  private FeedbackReturner pipeline;
  @Nullable private ScreenQAChatController screenQAChatController;

  public BottomSheetResultOverlay(TalkBackService service, GeminiChatMetricProcessor chatMetrics) {
    context = service.getBaseContext();
    SpeechRecognizerPerformer recognizer =
        new SpeechRecognizerPerformer(
            service, SPEECH_RECOGNIZER_TIMEOUT_MS, /* partialResultFastFeedback= */ false);
    // Questions are recognized as dictation is: Google on-device recognition first when it has the
    // phone's language, as the phone's default service may fail for other apps.
    recognizer.setPreferredService(
        () ->
            DictationSettings.INSTANCE.googleInstalled(service)
                    && !Boolean.FALSE.equals(GoogleSpeechLanguages.INSTANCE.hasPhoneLanguage())
                ? DictationSettings.INSTANCE.getGOOGLE_SERVICE()
                : null);
    imageCaptionResultBottomSheet =
        new ImageCaptionResultBottomSheet(service, recognizer, chatMetrics);
  }

  public void setPipeline(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
    imageCaptionResultBottomSheet.setPipeline(pipeline);
  }

  /**
   * Shows the image captioning result in a bottom sheet dialog.
   *
   * @param imageBytes The image to be used for image Q&A.
   * @param imageDescriptionResult The result of screen overview.
   * @param iconLabelResult The result of icon label.
   * @param ocrTextResult The result of OCR text.
   * @param screenDescription If the dialog is for screen description.
   */
  public void showImageCaptionResultBottomSheet(
      byte[] imageBytes,
      Result imageDescriptionResult,
      Result iconLabelResult,
      Result ocrTextResult,
      boolean screenDescription) {
    requestDismissDialog();
    imageCaptionResultBottomSheet.setOnDismissCancelStream(null);
    var controller =
        new ImageQnAChatController(
            context,
            pipeline,
            screenDescription ? Action.SCREEN_QNA : Action.IMAGE_QNA,
            Arrays.asList(imageDescriptionResult, iconLabelResult, ocrTextResult));
    dialog =
        imageCaptionResultBottomSheet.getBottomSheetDialog(
            controller,
            imageBytes,
            imageDescriptionResult,
            iconLabelResult,
            ocrTextResult,
            screenDescription);

    OverlayWindowUtils.safeSetAccessibilityOverlayType(dialog);
    if (!OverlayWindowUtils.safeShowDialog(dialog, context, TAG, "image caption result")) {
      dialog = null;
    }
  }

  /**
   * Opens the result bottom sheet as soon as the first streamed sentence arrives and cancels the
   * in-flight stream if the user closes the sheet before completion.
   */
  public void showStreamingImageCaptionResultBottomSheet(
      byte[] imageBytes,
      String initialText,
      boolean screenDescription,
      @Nullable Runnable onCancelStream) {
    requestDismissDialog();
    imageCaptionResultBottomSheet.setOnDismissCancelStream(onCancelStream);
    Result initialResult = Result.create(IMAGE_DESCRIPTION, initialText);
    var controller =
        new ImageQnAChatController(
            context,
            pipeline,
            screenDescription ? Action.SCREEN_QNA : Action.IMAGE_QNA,
            Arrays.asList(initialResult, null, null));
    dialog =
        imageCaptionResultBottomSheet.getBottomSheetDialog(
            controller,
            imageBytes,
            initialResult,
            /* iconLabelResult= */ null,
            /* ocrTextResult= */ null,
            screenDescription);

    OverlayWindowUtils.safeSetAccessibilityOverlayType(dialog);
    if (!OverlayWindowUtils.safeShowDialog(
        dialog, context, TAG, "streaming image caption result")) {
      dialog = null;
    }
  }

  public void updateStreamingDescription(String text) {
    imageCaptionResultBottomSheet.updateStreamingDescription(text);
  }

  public void finishStreamingDescription(String finalText) {
    imageCaptionResultBottomSheet.setOnDismissCancelStream(null);
    imageCaptionResultBottomSheet.updateStreamingDescription(finalText);
  }

  public void setOnDismissCancelStream(@Nullable Runnable cancelStream) {
    imageCaptionResultBottomSheet.setOnDismissCancelStream(cancelStream);
  }

  public void requestDismissDialog() {
    if (dialog != null) {
      OverlayWindowUtils.safeDismissDialog(dialog, TAG, "gemini result");
      dialog = null;
    }
  }

  public void onImageQnaStreamingChunk(String message) {
    imageCaptionResultBottomSheet.onImageQnaStreamingChunk(message);
  }

  /**
   * Notifies the image Q&A response to the image caption result bottom sheet.
   *
   * @param message The response of image Q&A.
   */
  public void onImageQnaResponse(String message) {
    imageCaptionResultBottomSheet.setOnDismissCancelStream(null);
    imageCaptionResultBottomSheet.onImageQnaResponse(message);
  }

  /**
   * Shows the image captioning result in a bottom sheet dialog.
   *
   * @param screenOverviewResult The result of screen overview.
   */
  public void showScreenOverviewResultBottomSheet(ScreenOverviewResult screenOverviewResult) {
    if (GeminiConfiguration.screenOverviewEndpointEnabled(context)) {
      showRichScreenOverviewResultBottomSheet(screenOverviewResult);
    } else {
      // Rich overviews disabled, just treat it the same as image Q&A
      if (screenOverviewResult.response() instanceof OverviewResponse.Success overview) {
        showImageCaptionResultBottomSheet(
            overview.getImageBytes(),
            Result.create(IMAGE_DESCRIPTION, overview.getOverview().getSummary()),
            /* iconLabelResult= */ null,
            /* ocrTextResult= */ null,
            /* screenDescription= */ true);
      }
    }
  }

  private void showRichScreenOverviewResultBottomSheet(ScreenOverviewResult screenOverviewResult) {
    if (screenOverviewResult.response() instanceof OverviewResponse.Success overview) {
      screenQAChatController =
          new ScreenQAChatController(context, pipeline, Action.SCREEN_QNA, overview);
      dialog =
          imageCaptionResultBottomSheet.getBottomSheetDialog(
              screenQAChatController,
              new byte[0],
              Result.create(IMAGE_DESCRIPTION, overview.getOverview().getSummary()),
              null,
              null, /* isScreenDescription */
              true);
      OverlayWindowUtils.safeSetAccessibilityOverlayType(dialog);
      if (!OverlayWindowUtils.safeShowDialog(dialog, context, TAG, "screen overview result")) {
        dialog = null;
      }
    } else if (screenOverviewResult.response() instanceof OverviewResponse.QueryAnswer answer) {
      if (screenQAChatController == null) {
        LogUtils.e(TAG, "screenQAChatController is null when receiving a result");
        return;
      }
      screenQAChatController.onScreenQueryAnswer(answer);
    }
  }
}
