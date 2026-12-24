/*
 * Copyright 2015 Google Inc.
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

package com.google.android.accessibility.talkback.actor;

import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Point;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;
import android.view.WindowMetrics;
import androidx.annotation.Nullable;
import com.google.android.accessibility.talkback.DimmingOverlayView;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Feedback.Part;
import com.google.android.accessibility.talkback.Feedback.Speech;
import com.google.android.accessibility.talkback.Feedback.Speech.Action;
import com.google.android.accessibility.talkback.Pipeline.FeedbackReturner;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.compositor.Compositor;
import com.google.android.accessibility.talkback.compositor.Compositor.Flavor;
import com.google.android.accessibility.talkback.monitor.DeviceConfigurationMonitor.OnConfigurationChangedListener;
import com.google.android.accessibility.talkback.utils.FocusIndicatorUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.monitor.ScreenMonitor;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.accessibility.utils.widget.DialogUtils;
import com.google.android.accessibility.utils.widget.OverlayWindowUtils;

/** Manages UI and state related to dimming the screen */
public class DimScreenActor implements OnConfigurationChangedListener {

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Constants

  private static final String TAG = "DimScreenActor";
  private static final float MAX_DIM_AMOUNT = 0.9f;
  private static final float MIN_BRIGHTNESS = 0.1f;
  private static final long[] STARTUP_RETRY_DELAYS_MS = {150L, 400L, 1000L, 2000L};

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Inner class for actor-state reader

  /** Read-only interface for actor-state data. */
  public class State {
    public boolean isDimmingEnabled() {
      return DimScreenActor.this.isDimmingEnabled();
    }
  }

  public final State state = new State();

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Member data

  private final AccessibilityService service;
  private FeedbackReturner pipeline;
  private final SharedPreferences prefs;
  private final DimScreenNotifier dimScreenNotifier;
  private final Handler retryHandler;
  private boolean isDimmed;
  private boolean isShutdown;
  private boolean stopFeedback;
  private int startupRetryIndex = -1;
  @Nullable private Runnable pendingRetryRunnable;
  private WindowManager windowManager;
  @Nullable private LayoutParams viewParams;
  @Nullable private DimmingOverlayView view;

  /**
   * Checks if dim/brighten screen is supported by the platform.
   *
   * <p>Note: This function just checks API restrictions. Availability of dim/brighten screen is
   * also dependent on the current device lock state.
   *
   * @see #isSupported(TalkBackService).
   */
  public static boolean isSupportedbyPlatform(TalkBackService service) {
    // Screen dimming is disabled on Jasper because there is no easy way to exit this mode since
    // Talkback cannot capture volume button key presses on this platform.
    @Flavor int compositorFlavor = service.getCompositorFlavor();
    return compositorFlavor != Compositor.FLAVOR_JASPER;
  }

  /**
   * Decides whether to support dim and brighten screen functionality. Dim/brighten screen support
   * depends on API level and current device lock state.
   */
  public static boolean isSupported(TalkBackService service) {
    if (!isSupportedbyPlatform(service)) {
      return false;
    }
    return !ScreenMonitor.isDeviceLocked(service);
  }

  public static boolean isDimScreenEnabled(Context context, SharedPreferences prefs) {
    return SharedPreferencesUtils.getBooleanPref(
        prefs,
        context.getResources(),
        R.string.pref_dim_when_talkback_enabled_key,
        R.bool.pref_dim_when_talkback_enabled_default);
  }

  public DimScreenActor(TalkBackService service, DimScreenNotifier dimScreenNotifier) {
    this(service, dimScreenNotifier, new Handler(Looper.getMainLooper()));
  }

  public DimScreenActor(
      TalkBackService service, DimScreenNotifier dimScreenNotifier, Handler retryHandler) {
    this.service = service;
    this.dimScreenNotifier = dimScreenNotifier;
    this.retryHandler = retryHandler;
    prefs = SharedPreferencesUtils.getSharedPreferences(service);
    stopFeedback = false;
  }

  public void setPipeline(FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  public boolean isDimmingEnabled() {
    return isDimScreenEnabled(service, prefs);
  }

  /**
   * Whether the curtain covers the screen now. The setting can be on while it doesn't, such as
   * while Karsa is paused.
   */
  public boolean isScreenHidden() {
    return isDimmed;
  }

  public void enableDimming() {
    makeScreenDim(SpeechController.QUEUE_MODE_INTERRUPT, /* allowStartupRetry= */ false);
    if (isDimmed) {
      SharedPreferencesUtils.putBooleanPref(
          prefs, service.getResources(), R.string.pref_dim_when_talkback_enabled_key, true);
    }
  }

  private void makeScreenDim(int queueMode, boolean allowStartupRetry) {
    if (isShutdown) {
      return;
    }

    if (!isDimmed) {
      initView();
      if (!OverlayWindowUtils.safeAddView(
          windowManager, view, viewParams, service, TAG, "dim screen")) {
        view = null;
        if (allowStartupRetry && isDimmingEnabled() && scheduleStartupRetry(queueMode)) {
          return;
        }
        cancelPendingRetry();
        HiddenScreenBrightness.restore(service);
        announceDimFailed(queueMode);
        return;
      }
      cancelPendingRetry();
      isDimmed = true;
      FocusIndicatorUtils.setAccessibilityFocusAppearance(
          service,
          service
              .getResources()
              .getDimensionPixelSize(R.dimen.accessibility_focus_highlight_stroke_width),
          Color.BLACK);
      HiddenScreenBrightness.lower(service);
      dimScreenNotifier.onScreenDim();
      announceScreenDimmed(queueMode);
      requestBrightnessPermission();
      return;
    }

    announceScreenDimmed(queueMode);
  }

  private boolean scheduleStartupRetry(int queueMode) {
    int nextIndex = startupRetryIndex + 1;
    if (nextIndex >= STARTUP_RETRY_DELAYS_MS.length) {
      return false;
    }
    if (pendingRetryRunnable != null) {
      retryHandler.removeCallbacks(pendingRetryRunnable);
    }
    startupRetryIndex = nextIndex;
    long delayMs = STARTUP_RETRY_DELAYS_MS[nextIndex];
    pendingRetryRunnable =
        () -> {
          pendingRetryRunnable = null;
          if (!isShutdown && !isDimmed && isDimmingEnabled()) {
            makeScreenDim(queueMode, /* allowStartupRetry= */ true);
          }
        };
    retryHandler.postDelayed(pendingRetryRunnable, delayMs);
    return true;
  }

  private void cancelPendingRetry() {
    if (pendingRetryRunnable != null) {
      retryHandler.removeCallbacks(pendingRetryRunnable);
      pendingRetryRunnable = null;
    }
    startupRetryIndex = -1;
  }

  /** Re-adds the curtain above newly attached overlays before removing the previous view. */
  public void bringCurtainToFrontIfDimmed() {
    if (!isDimmed || isShutdown) {
      return;
    }
    if (windowManager == null) {
      windowManager = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
    }
    if (viewParams == null) {
      initView();
    } else {
      initCurtainSize();
    }
    DimmingOverlayView replacement = new DimmingOverlayView(service);
    if (!OverlayWindowUtils.safeAddView(
        windowManager, replacement, viewParams, service, TAG, "dim screen raise")) {
      return;
    }
    DimmingOverlayView previous = view;
    view = replacement;
    OverlayWindowUtils.safeRemoveViewImmediate(windowManager, previous, TAG, "dim screen previous");
  }

  /**
   * The first time the screen is hidden without permission to modify system settings, asks for it,
   * so that the brightness can be lowered while the screen is hidden.
   */
  private void requestBrightnessPermission() {
    boolean opened =
        HiddenScreenBrightness.requestPermissionOnce(
            service,
            () -> {
              if (isDimmed) {
                HiddenScreenBrightness.lower(service);
              }
            });
    if (opened && pipeline != null) {
      pipeline.returnFeedback(
          EVENT_ID_UNTRACKED,
          Feedback.speech(
              service.getString(R.string.brightness_needs_permission),
              announcementOptions(SpeechController.QUEUE_MODE_QUEUE)));
    }
  }

  private void initView() {
    if (viewParams == null || view == null) {
      windowManager = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);

      viewParams = new LayoutParams();
      viewParams.type = DialogUtils.getDialogType();
      viewParams.flags |= LayoutParams.FLAG_NOT_FOCUSABLE;
      viewParams.flags |= LayoutParams.FLAG_NOT_TOUCHABLE;
      viewParams.flags |= LayoutParams.FLAG_FULLSCREEN;
      viewParams.flags |= LayoutParams.FLAG_LAYOUT_NO_LIMITS;
      viewParams.flags |= LayoutParams.FLAG_LAYOUT_IN_SCREEN;
      // Without a gravity the curtain is centred in a frame that leaves out the navigation bar, so
      // half the bar's height stayed uncovered at the bottom. The 1-pixel gap is at the bottom edge.
      viewParams.gravity = Gravity.TOP | Gravity.START;
      viewParams.x = 0;
      viewParams.y = 0;
      // Cover the camera cutout too, so the status bar doesn't show beside it.
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        // Lay out over the status and navigation bars.
        viewParams.setFitInsetsTypes(0);
        viewParams.setFitInsetsSides(0);
        viewParams.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
      } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        viewParams.layoutInDisplayCutoutMode =
            LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
      }
      viewParams.flags &= ~LayoutParams.FLAG_TURN_SCREEN_ON;
      viewParams.flags &= ~LayoutParams.FLAG_KEEP_SCREEN_ON;
      // Not OPAQUE: the window manager ignores FLAG_KEEP_SCREEN_ON on windows behind an opaque
      // window that fills the display. Before Android 15 the size it compares against excludes the
      // navigation bar and cutout, so the gap below doesn't stop an opaque curtain from filling it,
      // and a video under the curtain no longer kept the screen on. The view still draws black.
      viewParams.format = PixelFormat.TRANSLUCENT;

      viewParams.dimAmount = MAX_DIM_AMOUNT;
      viewParams.screenBrightness = MIN_BRIGHTNESS;
      viewParams.buttonBrightness = MIN_BRIGHTNESS;
      view = new DimmingOverlayView(service);
    }
    initCurtainSize();
  }

  private void initCurtainSize() {
    if (viewParams == null) {
      return;
    }

    int width;
    int height;

    if (FeatureSupport.supportWindowMetrics()) {
      if (windowManager == null) {
        return;
      }
      WindowMetrics windowMetrics = windowManager.getCurrentWindowMetrics();

      // The curtain lays out into the camera cutout, so it starts at the top of the display, and the
      // bounds already include the cutout. Adding its height as well covered the pixel left below.
      width = windowMetrics.getBounds().width();
      height = windowMetrics.getBounds().height();
    } else {
      android.view.Display display =
          windowManager == null ? null : windowManager.getDefaultDisplay();
      if (display == null) {
        return;
      }
      Point point = new Point();
      display.getRealSize(point);

      width = point.x;
      height = point.y;
    }

    // b/404312072: Hiding the entire screen disables the wake lock. TB avoids this by leaving a
    // small portion uncovered.
    height -= 1;

    viewParams.width = width;
    viewParams.height = height;
  }

  public void resume() {
    if (isDimmingEnabled()) {
      makeScreenDim(SpeechController.QUEUE_MODE_INTERRUPT, /* allowStartupRetry= */ true);
    } else {
      // Restores the brightness that Karsa lowered if it stopped while the screen was hidden.
      HiddenScreenBrightness.restore(service);
    }
  }

  /**
   * Hides the screen again after a pause if the setting is on. "Screen hidden" is queued after
   * "resumed".
   */
  public void resumeAfterPause() {
    if (isDimmingEnabled()) {
      makeScreenDim(SpeechController.QUEUE_MODE_QUEUE, /* allowStartupRetry= */ true);
    }
  }

  public void suspend() {
    cancelPendingRetry();
    makeScreenBright();
  }

  public void shutdown() {
    isShutdown = true;
    stopFeedback = true;
    cancelPendingRetry();
    suspend();
    viewParams = null;
    view = null;
  }

  /** Turns off screen dimming without setting the shared preference. */
  private void makeScreenBright() {
    boolean wasDimmed = isDimmed;
    if (isDimmed) {
      isDimmed = false;
      OverlayWindowUtils.safeRemoveViewImmediate(windowManager, view, TAG, "dim screen");
      dimScreenNotifier.onScreenBright();
    }
    HiddenScreenBrightness.restore(service);
    // Not to feedback since this actor is shut down.
    if (!stopFeedback && pipeline != null) {
      Part.Builder feedback =
          Feedback.speech(
              service.getString(R.string.screen_brightness_restored),
              announcementOptions(SpeechController.QUEUE_MODE_INTERRUPT));
      // The sound plays only when the curtain was up, as the screen is then shown again.
      if (wasDimmed) {
        feedback.setSound(Feedback.Sound.create(R.raw.screen_shown));
      }
      pipeline.returnFeedback(EVENT_ID_UNTRACKED, feedback);
    }
  }

  public void disableDimming() {
    cancelPendingRetry();
    makeScreenBright();
    SharedPreferencesUtils.putBooleanPref(
        prefs, service.getResources(), R.string.pref_dim_when_talkback_enabled_key, false);
    FocusIndicatorUtils.applyFocusAppearancePreference(service, prefs, service.getResources());
  }

  @Override
  public void onConfigurationChanged(Configuration newConfig) {
    if (isShutdown) {
      return;
    }
    if (!isDimmed) {
      view = null;
      initView();
      return;
    }
    DimmingOverlayView previous = view;
    view = null;
    initView();
    if (OverlayWindowUtils.safeAddView(
        windowManager, view, viewParams, service, TAG, "dim screen (rotation)")) {
      // Add replacement before removing previous so the screen never flashes unhidden.
      OverlayWindowUtils.safeRemoveViewImmediate(
          windowManager, previous, TAG, "dim screen (rotation previous)");
      return;
    }
    OverlayWindowUtils.safeRemoveViewImmediate(
        windowManager, previous, TAG, "dim screen (rotation fallback)");
    isDimmed = false;
    view = null;
    HiddenScreenBrightness.restore(service);
    dimScreenNotifier.onScreenBright();
    announceDimFailed(SpeechController.QUEUE_MODE_INTERRUPT);
  }

  private void announceDimFailed(int queueMode) {
    if (stopFeedback || pipeline == null) {
      return;
    }
    pipeline.returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.speech(
            service.getString(R.string.screen_dim_failed),
            announcementOptions(queueMode)));
  }

  private void announceScreenDimmed(int queueMode) {
    if (pipeline == null) {
      return;
    }
    pipeline.returnFeedback(
        EVENT_ID_UNTRACKED,
        Part.builder()
            .setSpeech(
                Speech.builder()
                    .setAction(Action.SPEAK)
                    .setText(service.getString(R.string.screen_dimmed))
                    .setOptions(announcementOptions(queueMode))
                    .build())
            .setSound(Feedback.Sound.create(R.raw.screen_hidden)));
  }

  /**
   * Options for saying that the screen was hidden or shown. The user asked for it, so it is said
   * even over other audio, or Backtalk's own speech, which would otherwise silence it. Without
   * that, hiding or showing the screen while something played went unannounced.
   */
  private static SpeakOptions announcementOptions(int queueMode) {
    return SpeakOptions.create()
        .setQueueMode(queueMode)
        .setFlags(
            FeedbackItem.FLAG_FORCE_FEEDBACK_ALL);
  }

  /** Notifies the listener for the status changed of screen. */
  public interface DimScreenNotifier {
    /** Notifies if the screen is hiding. */
    void onScreenDim();

    /** Notifies if the screen is showing. */
    void onScreenBright();
  }
}
