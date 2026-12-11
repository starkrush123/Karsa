/*
 * Copyright (C) 2016 The Android Open Source Project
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

package com.google.android.accessibility.talkback.compositor;

import static com.google.android.accessibility.talkback.compositor.CompositorConfigs.shouldEarlyAnnounceForLiftToType;

import android.app.Notification;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.PerformanceProfile;
import com.google.android.accessibility.talkback.calls.CallNotifications;
import com.google.android.accessibility.talkback.calls.CallerAnnouncer;
import com.google.android.accessibility.talkback.compositor.rule.EventTypeViewAccessibilityFocusedFeedbackRule;
import com.google.android.accessibility.talkback.feedbackpolicy.AppSpeechFilter;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.focusmanagement.ColumnWrap;
import com.google.android.accessibility.talkback.focusmanagement.TraversalTreeCache;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.notifications.NotificationReader;
import com.google.android.accessibility.talkback.notifications.Outcome;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.AccessibilityWindowInfoUtils;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.SettingsUtils;
import com.google.android.accessibility.utils.TelegramChatCell;
import com.google.android.accessibility.utils.TelegramReplyQuote;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.accessibility.utils.input.TextEventInterpreter;
import com.google.android.accessibility.utils.monitor.TouchMonitor;
import com.google.android.accessibility.utils.monitor.VoiceActionDelegate;
import com.google.android.accessibility.utils.output.SpeechHistory;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategy.SearchDirection;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Determines whether events should be passed on to the compositor. Also interprets events into more
 * specific event types, and extracts data from events.
 */
public class EventFilter {

  private static final String TAG = "EventFilter";

  private final Context context;
  private final Compositor compositor;
  private VoiceActionDelegate voiceActionDelegate;
  private @Nullable CallerAnnouncer callerAnnouncer;
  private @Nullable EarlyFocusHintListener earlyFocusHintListener;

  private AccessibilityFocusEventInterpreter accessibilityFocusEventInterpreter;
  private final GlobalVariables globalVariables;

  private final @NonNull TouchMonitor touchMonitor;
  private AccessibilityNodeInfoCompat lastHoverEnteredNode = null;
  private final EarlyFocusSpeech earlyFocusSpeech;

  /**
   * The source of the last focus event handled, or null from when SandFly sets accessibility focus
   * until the app's focus event for it is handled.
   */
  private @Nullable AccessibilityNodeInfoCompat focusEventNode;

  /** Works out which node a swipe from the focused node would most likely reach. */
  public interface TargetPredictor {
    @Nullable AccessibilityNodeInfoCompat predictTarget(
        AccessibilityNodeInfoCompat pivot, @SearchDirection int searchDirection);
  }

  /** Notifies the hint interpreter when focus is spoken early or cancelled before completing. */
  public interface EarlyFocusHintListener {
    void onEarlyFocusSpoken(
        AccessibilityNodeInfoCompat node, FocusActionInfo info, @Nullable EventId eventId);

    void onEarlyFocusCancelled(@Nullable EventId eventId);
  }

  private @Nullable TargetPredictor targetPredictor;
  // The direction of the last move to the next or previous item, which the next swipe most likely
  // takes too.
  private IntSupplier lastDirection = () -> TraversalStrategy.SEARCH_FOCUS_FORWARD;
  // Whether a finger is on the screen now.
  private BooleanSupplier fingerDown = () -> false;
  // The node that accessibility focus last moved to, as far as this filter knows.
  private @Nullable AccessibilityNodeInfoCompat lastFocusedNode;
  private @Nullable AccessibilityNodeInfoCompat pendingSecondaryPivot;
  private @Nullable AccessibilityNodeInfoCompat pendingSecondaryNext1;
  private @SearchDirection int pendingSecondaryDirection = TraversalStrategy.SEARCH_FOCUS_FORWARD;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Runnable preparePrimaryTarget = this::preparePrimaryTarget;
  private final Runnable prepareSecondaryTargets = this::prepareSecondaryTargets;
  private int cachedImeWindowId = AccessibilityWindowInfoUtils.WINDOW_ID_NONE;
  private boolean cachedWindowIsIme;

  // Post immediately after focus moves so rapid consecutive swipes still hit prepared speech.
  private static final long PREPARE_DELAY_MS = 0;

  /**
   * Whether a swipe's target that is only partly on screen is spoken before the swipe has scrolled
   * it into view, rather than from the app's focus event after it has, as TalkBack does.
   */
  private static volatile boolean speakItemsBeforeScroll = false;

  /** Focus spoken before its focus action, while the action runs. */
  private static final class SpokenFirst {
    /** The node that the action focuses. */
    final AccessibilityNodeInfoCompat focusedNode;

    /** The node that was described, read again from the app. */
    final AccessibilityNodeInfoCompat node;

    /** The state that follows focus as it was before, to put back if the action fails. */
    final GlobalVariables.SavedFocusState saved;

    /** Whether it was spoken, or only the state that follows focus updated. */
    final boolean spoken;

    SpokenFirst(
        AccessibilityNodeInfoCompat focusedNode,
        AccessibilityNodeInfoCompat node,
        GlobalVariables.SavedFocusState saved,
        boolean spoken) {
      this.focusedNode = focusedNode;
      this.node = node;
      this.saved = saved;
      this.spoken = spoken;
    }
  }

  private @Nullable SpokenFirst spokenFirst;

  /**
   * How long a node whose focus action failed after it was spoken is spoken only after its action.
   * A failed focus is tried again at once, and would be cut off a second time.
   */
  private static final long FAILED_FOCUS_MS = 2_000;

  // The last node whose focus action failed after it was spoken, and when.
  private @Nullable AccessibilityNodeInfoCompat failedFocusNode;
  private long failedFocusTime;

  public EventFilter(
      Context context,
      Compositor compositor,
      @NonNull TouchMonitor touchMonitor,
      GlobalVariables globalVariables,
      EarlyFocusSpeech earlyFocusSpeech) {
    this.context = context;
    this.compositor = compositor;
    this.touchMonitor = touchMonitor;
    this.globalVariables = globalVariables;
    this.earlyFocusSpeech = earlyFocusSpeech;
  }

  /** Sets what keeps the caller of incoming calls for Announce caller and Say caller. */
  public void setCallerAnnouncer(@Nullable CallerAnnouncer announcer) {
    callerAnnouncer = announcer;
  }

  /** Sets the listener notified when focus is spoken early, so focus hints still schedule. */
  public void setEarlyFocusHintListener(@Nullable EarlyFocusHintListener listener) {
    earlyFocusHintListener = listener;
  }

  private void notifyEarlyFocusSpoken(
      AccessibilityNodeInfoCompat node, FocusActionInfo info, @Nullable EventId eventId) {
    if (earlyFocusHintListener != null) {
      earlyFocusHintListener.onEarlyFocusSpoken(node, info, eventId);
    }
  }

  private void notifyEarlyFocusCancelled(@Nullable EventId eventId) {
    if (earlyFocusHintListener != null) {
      earlyFocusHintListener.onEarlyFocusCancelled(eventId);
    }
  }

  public void setVoiceActionDelegate(VoiceActionDelegate delegate) {
    voiceActionDelegate = delegate;
  }

  /**
   * Works out again what a swipe from the focused node would say, such as after a scroll has
   * brought the next item on screen.
   */
  public void prepareSwipeTargetsNow() {
    cancelTargetPreparation();
    if (!PerformanceProfile.allowSpeculativeTargetPrep()) {
      return;
    }
    if (targetPredictor != null && lastFocusedNode != null) {
      handler.post(preparePrimaryTarget);
    }
  }

  private void cancelTargetPreparation() {
    handler.removeCallbacks(preparePrimaryTarget);
    handler.removeCallbacks(prepareSecondaryTargets);
    pendingSecondaryPivot = null;
    pendingSecondaryNext1 = null;
  }

  public void setTargetPredictor(@Nullable TargetPredictor predictor) {
    targetPredictor = predictor;
  }

  /** Sets how to get the direction of the last move to the next or previous item. */
  public void setLastDirection(IntSupplier lastDirection) {
    this.lastDirection = lastDirection;
  }

  /** Sets how to tell whether a finger is on the screen, so that a swipe never waits for this. */
  public void setFingerDownSupplier(BooleanSupplier supplier) {
    fingerDown = supplier;
  }

  public void setAccessibilityFocusEventInterpreter(
      AccessibilityFocusEventInterpreter interpreter) {
    accessibilityFocusEventInterpreter = interpreter;
  }

  public void sendEvent(AccessibilityEvent event, @Nullable EventId eventId) {
    EarlyFocusMatch earlyFocus = earlyFocusSpeech.consume(event);
    if (earlyFocus == EarlyFocusMatch.SPOKEN) {
      // Spoken as soon as the focus was set, so this event only goes to the interpreter, which
      // passes it on for other uses, such as image captions.
      lastHoverEnteredNode = null;
      if (accessibilityFocusEventInterpreter != null) {
        accessibilityFocusEventInterpreter.interpret(event);
      }
      return;
    }
    if (earlyFocus == EarlyFocusMatch.STALE) {
      // Focus moved on, and was spoken, after this event was sent. Speaking it now would cut off
      // the newer focus, and its node's captions and state no longer matter.
      LogUtils.d(TAG, "Drop focus event older than the focus spoken early: %s", event);
      return;
    }
    if (earlyFocusSpeech.isDescriptionChangeFromFocus(event)) {
      // The app changed the description of the node because it was focused, such as the One UI
      // launcher adding the column to a folder item. The focus was spoken already.
      LogUtils.d(TAG, "Drop description change made for the focus spoken early: %s", event);
      return;
    }
    if (isTelegramRowDescriptionForFocus(event)) {
      LogUtils.d(TAG, "Drop description a Telegram chat row set for its focus event: %s", event);
      return;
    }

    int incomingType = event.getEventType();
    if (incomingType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        || incomingType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
      cachedImeWindowId = AccessibilityWindowInfoUtils.WINDOW_ID_NONE;
    }
    if (incomingType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      // The focus moved without being spoken early, so the prepared announcements are of no use.
      PreparedFocusSpeech.clear();
      @Nullable AccessibilityNodeInfoCompat focused = AccessibilityEventUtils.sourceCompat(event);
      if (focused != null) {
        onFocusMoved(focused);
      }
      focusEventNode = focused;
    }

    // Update persistent state, unless the focus spoken early already did, but failed to speak.
    if (earlyFocus != EarlyFocusMatch.STATE_UPDATED) {
      globalVariables.updateStateFromEvent(event);
    }

    // Interpret event more specifically, and extract data from event.
    EventInterpretation eventInterpreted =
        new EventInterpretation(Compositor.toCompositorEvent(event));
    AccessibilityFocusEventInterpretation a11yFocusEventInterpreted =
        (accessibilityFocusEventInterpreter == null)
            ? null
            : accessibilityFocusEventInterpreter.interpret(event);
    if (a11yFocusEventInterpreted != null) {
      eventInterpreted.setEvent(a11yFocusEventInterpreted.getEvent());
      a11yFocusEventInterpreted.setIsEqualsToLastHoverEnterKeyboardEventNode(
          isEqualsToLastHoverEnteredKeyboardNode(event));
      eventInterpreted.setAccessibilityFocusInterpretation(a11yFocusEventInterpreted);
    }

    eventInterpreted.setReadOnly();

    int eventType = eventInterpreted.getEvent();
    if (eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      // Drop accessibility-focus events based on EventState.
      // TODO: Remove this when focus management is done.
      {
        lastHoverEnteredNode = null;
        if (globalVariables.resettingSkipFocusProcessing()) {
          return;
        }
        if ((a11yFocusEventInterpreted != null)
            && a11yFocusEventInterpreted.getShouldMuteFeedback()) {
          return;
        }
        if (a11yFocusEventInterpreted != null) {
          accessibilityFocusEventInterpreter.beforeFocusSpoken(a11yFocusEventInterpreted);
        }
      }
    } else if (eventType == AccessibilityEvent.TYPE_VIEW_HOVER_ENTER) {
      if (globalVariables.isTapToType()
          && AccessibilityEventFeedbackUtils.isEventRelatedToKeyboardKey(event)) {
        // The key is typed without being spoken.
        return;
      }
      AccessibilityNodeInfoCompat node = AccessibilityEventUtils.sourceCompat(event);
      if (shouldEarlyAnnounceForLiftToType(context)
          && AccessibilityEventFeedbackUtils.isEventRelatedToKeyboardKey(event)
          && !Objects.equals(node, lastHoverEnteredNode)) {
        lastHoverEnteredNode = node;
      } else if (node != null) {
        lastHoverEnteredNode = node;
        // For focus fallback events, drop events with a source node.
        return;
      }
    } else if (eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
      // Event notification
      // REFERTO. If the user is touching on screen, skip event.
      // For toast events, the notification parcel is null. (Use event text instead.)
      Notification notification = AccessibilityEventUtils.extractNotification(event);
      // While the device is locked, a private notification's event has only its public version,
      // or none, and the notification listener reads the whole notification instead.
      if (notification == null
          && Notification.class.getName().contentEquals(String.valueOf(event.getClassName()))
          && NotificationReader.readsFromListener()) {
        LogUtils.d(TAG, "Notification without content while locked: read from the listener");
        return;
      }
      boolean isCall =
          (notification != null) && Notification.CATEGORY_CALL.equals(notification.category);
      if (notification != null) {
        // Answer call and End call use the call notifications of apps.
        CallNotifications.onNotificationEvent(context, event.getPackageName(), notification);
      }
      boolean isIncomingCall =
          isCall
              && (callerAnnouncer != null)
              && callerAnnouncer.isIncomingCall(event.getPackageName(), notification);
      if (isIncomingCall) {
        // Say caller says it whatever Announce caller and Do Not Disturb are.
        callerAnnouncer.onIncomingCall(notification);
      }
      // Read now: the state kept in GlobalVariables changes only when a setting does.
      boolean dnd = SettingsUtils.getDoNotDisturbState(context) > 0;
      boolean touching = touchMonitor.isUserTouchingScreen();
      // Do Not Disturb silences calls it doesn't let through. Toasts still answer what the user
      // just did.
      if (isCall && dnd && !NotificationReader.callAllowedDuringDnd(event, notification)) {
        LogUtils.d(TAG, "Do not announce call: DND is enabled");
        return;
      }
      if (isIncomingCall && !callerAnnouncer.announcesIncomingCalls()) {
        LogUtils.d(TAG, "Do not announce call: Announce caller is off");
        return;
      }
      if (isIncomingCall) {
        callerAnnouncer.onIncomingCallAnnounced();
      }
      if (isCall) {
        NotificationReader.noteCall(event, notification);
      } else if (notification != null) {
        NotificationReader.playOwnNotificationSound(event, notification, dnd);
      }
      // Incoming calls are still announced, so that the user hears who is calling.
      if ((notification != null) && !isCall && !globalVariables.getSpeakNotifications()) {
        LogUtils.d(TAG, "Do not announce notification: disabled in settings");
        NotificationReader.noteUnread(event, notification, Outcome.SPEECH_OFF);
        return;
      }
      // Notifications are read as the notification settings say, Do Not Disturb included, and
      // those that arrive while the screen is touched are read after the touch.
      if ((notification != null) && NotificationReader.handle(event, notification, touching, dnd)) {
        return;
      }
      if ((notification != null) && (touching || (dnd && !isCall))) {
        LogUtils.d(TAG, "Do not announce notification: DND is enabled or the screen is touched");
        return;
      }
      if ((voiceActionDelegate != null)
          && voiceActionDelegate.isVoiceRecognitionActive()
          && (Role.getSourceRole(event) == Role.ROLE_TOAST)) {
        LogUtils.d(TAG, "Do not announce the toast: Voice recognition is active.");
        return;
      }
    } else if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        || eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        || eventType == AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY) {
      return; // Text-events only travel through TextEventInterpreter.
    } else if (eventType == AccessibilityEvent.TYPE_VIEW_SELECTED) {
      LogUtils.d(
          TAG,
          "Do not handle TYPE_VIEW_SELECTED by ProcessEventQueue. "
              + "Handled in SelectionEventInterpreter.");
      return;
    } else {
      // Let event go to compositor.
    }

    compositor.handleEvent(event, eventId, eventInterpreted);
  }

  /**
   * Told when Backtalk has set accessibility focus on {@code node}, before the app's focus event
   * for it arrives. Speaks the focus at once if it can, see {@link #speakFocusEarly}; otherwise
   * makes sure the app's event for it is spoken.
   *
   * @param actionTime when the focus action started, in {@link SystemClock#uptimeMillis()} time
   * @param continuousReading whether continuous reading moved the focus. Its focus is not spoken
   *     early: continuous reading moves on when the speech for a node ends, and gains little from
   *     speaking sooner, so it keeps waiting for the app's event.
   */
  public void onAccessibilityFocusSet(
      AccessibilityNodeInfoCompat node,
      FocusActionInfo info,
      @Nullable EventId eventId,
      long actionTime,
      boolean continuousReading) {
    focusEventNode = null;
    // The speech history must know whether the node is a password before its focus is spoken,
    // without waiting for the app's focus event.
    SpeechHistory.onAccessibilityFocusSet(node.isPassword(), actionTime);
    @Nullable SpokenFirst first = spokenFirst;
    spokenFirst = null;
    if (first != null && first.focusedNode.equals(node)) {
      if (first.spoken) {
        earlyFocusSpeech.addSpoken(first.node, actionTime);
      } else {
        earlyFocusSpeech.addStateUpdated(first.node, actionTime);
      }
      onFocusMoved(first.node);
      return;
    }
    if (continuousReading || !speakFocusEarly(node, info, eventId, actionTime)) {
      // A node spoken early before, whose event never came here, must not hide this focus.
      earlyFocusSpeech.forget(node);
    }
  }

  /**
   * Told just before Karsa performs the action that sets accessibility focus on {@code node},
   * which waits for the app's main thread. Speaks the focus then, as {@link #speakFocusEarly} would
   * after the action, when it can work out what to say without the action, so that the speech
   * starts while the app sets the focus. Otherwise the focus is handled as usual after the action.
   *
   * <p>Items of web content are spoken here too, from their nodes, as their focus events carry
   * nothing more than their nodes.
   *
   * @return whether the focus was spoken, or its state updated, in which case {@link
   *     #onAccessibilityFocusSet} or {@link #onAccessibilityFocusNotSet} follows
   */
  public boolean speakBeforeFocusSet(
      AccessibilityNodeInfoCompat focusedNode,
      FocusActionInfo info,
      @Nullable EventId eventId,
      boolean continuousReading) {
    spokenFirst = null;
    if (continuousReading || !shouldSpeakFocusEarly(info)) {
      return false;
    }
    if (info.sourceAction == FocusActionInfo.TOUCH_EXPLORATION
        && !WebInterfaceUtils.supportsWebActions(focusedNode)) {
      return false;
    }
    if (focusedNode.equals(failedFocusNode)
        && SystemClock.uptimeMillis() - failedFocusTime < FAILED_FOCUS_MS) {
      return false;
    }
    // Only looked at: if nothing is spoken here, it is used after the action.
    PreparedFocusSpeech.@Nullable Prepared prepared =
        (info.columnWrap == ColumnWrap.NONE) ? PreparedFocusSpeech.peek(focusedNode) : null;
    AccessibilityNodeInfoCompat node;
    if (prepared != null) {
      node = prepared.getNode();
      if (node.getWindowId() != globalVariables.getCurrentWindowId()) {
        return false;
      }
    } else if (TraversalTreeCache.holdsCurrent(focusedNode)
        || (WebInterfaceUtils.isFastWebFocusEnabled()
            && WebInterfaceUtils.supportsWebActions(focusedNode))) {
      node = focusedNode;
      if (!shouldSpeakFocusBeforeAction(node)) {
        return false;
      }
    } else {
      // Refresh from the app before the focus action because the app has not redrawn focus yet.
      @SuppressWarnings("deprecation") // Copy so the cached node stays unchanged.
      AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(focusedNode);
      if (!copy.refresh()) {
        return false;
      }
      node = copy;
      if (!shouldSpeakFocusBeforeAction(node)) {
        return false;
      }
    }
    AccessibilityEvent event = focusEventFor(node);
    EventInterpretation eventInterpreted = focusInterpretation(info);
    GlobalVariables.SavedFocusState saved = globalVariables.saveFocusState();
    EventFeedback feedback;
    try {
      globalVariables.updateStateFromFocusedNode(node);
      globalVariables.updateCollectionStateFromFocusedNode(node, event);
      if (prepared != null) {
        feedback = prepared.getFeedback();
        EventTypeViewAccessibilityFocusedFeedbackRule.currentContainerTitle =
            prepared.getContainerTitle();
      } else {
        feedback = getSwipeTargetFeedback(event, node, eventInterpreted);
      }
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "Cannot speak focus before setting it: %s", e);
      globalVariables.restoreFocusState(saved);
      return false;
    }
    if (!hasSpeech(feedback)) {
      // Some nodes show their content only once focused, so they are left to the action.
      globalVariables.restoreFocusState(saved);
      return false;
    }
    // Keep any chained lookahead prepared specifically from focusedNode; discard everything else.
    PreparedFocusSpeech.advanceTo(focusedNode);
    lastHoverEnteredNode = null;
    // The speech history must know whether the node is a password before the speech starts; the
    // action, and the app's focus event, come after.
    SpeechHistory.onAccessibilityFocusSet(node.isPassword(), SystemClock.uptimeMillis());
    if (accessibilityFocusEventInterpreter != null
        && eventInterpreted.getAccessibilityFocusInterpretation() != null) {
      accessibilityFocusEventInterpreter.beforeFocusSpoken(
          eventInterpreted.getAccessibilityFocusInterpretation());
    }
    notifyEarlyFocusSpoken(node, info, eventId);
    boolean spoken = true;
    try {
      compositor.handleEvent(event, node, eventId, eventInterpreted, feedback);
    } catch (RuntimeException e) {
      // As after the action: the state was updated, so the app's event is spoken without updating
      // it again.
      LogUtils.e(TAG, "Cannot speak focus before setting it: %s", e);
      notifyEarlyFocusCancelled(eventId);
      spoken = false;
    }
    spokenFirst = new SpokenFirst(focusedNode, node, saved, spoken);
    return true;
  }

  /**
   * Told when the focus action that {@link #speakBeforeFocusSet} spoke failed. Puts back the state
   * that follows focus. The caller stops the speech.
   */
  public void onAccessibilityFocusNotSet(AccessibilityNodeInfoCompat focusedNode) {
    @Nullable SpokenFirst first = spokenFirst;
    spokenFirst = null;
    if (first != null && first.focusedNode.equals(focusedNode)) {
      notifyEarlyFocusCancelled(/* eventId= */ null);
      PreparedFocusSpeech.clear();
      // The focus stays where it was, which may be a password field.
      SpeechHistory.onFocusUnknown();
      globalVariables.restoreFocusState(first.saved);
      failedFocusNode = focusedNode;
      failedFocusTime = SystemClock.uptimeMillis();
    }
  }

  /**
   * Speaks the accessibility focus that a swipe or other user navigation just set on {@code node},
   * without waiting for the app's focus event, which takes a round trip to the app and every event
   * listener before it would be spoken. The focus event, when it arrives, is then not spoken again.
   *
   * <p>Only focus that stays in the same window is spoken early, so that window changes are still
   * announced from the event. Nodes whose descriptions need details only the event has, such as
   * keyboard keys, sliders, pages and web content, wait for their event.
   *
   * @return whether its node is now remembered, so that the app's focus event for it is handled
   *     by what was done here
   */
  private boolean speakFocusEarly(
      AccessibilityNodeInfoCompat focusedNode,
      FocusActionInfo info,
      @Nullable EventId eventId,
      long actionTime) {
    // The focus is moving, so the prepared announcements are used now or not at all.
    PreparedFocusSpeech.@Nullable Prepared prepared = PreparedFocusSpeech.take(focusedNode);
    if (!shouldSpeakFocusEarly(info)) {
      return false;
    }
    if (info.sourceAction == FocusActionInfo.TOUCH_EXPLORATION
        && !WebInterfaceUtils.supportsWebActions(focusedNode)) {
      return false;
    }
    AccessibilityNodeInfoCompat node;
    @Nullable EventFeedback preparedFeedback;
    @Nullable CharSequence preparedContainerTitle = null;
    if (prepared != null && info.columnWrap == ColumnWrap.NONE) {
      // Prepared from the node read again from the app, and thrown away had anything in its
      // window changed since, even its text or state. So it needs no second read, which would
      // wait for the app to finish drawing the focus it was just given.
      node = prepared.getNode();
      preparedFeedback = prepared.getFeedback();
      preparedContainerTitle = prepared.getContainerTitle();
    } else if (TraversalTreeCache.holdsCurrent(focusedNode)
        || (WebInterfaceUtils.isFastWebFocusEnabled()
            && WebInterfaceUtils.supportsWebActions(focusedNode))) {
      // Read from the app with the saved order, and nothing in its window has changed since, so a
      // second read would only wait for the app, which on a watch is often busy scrolling.
      node = focusedNode;
      preparedFeedback = null;
    } else {
      // The node may come from the saved reading order, which keeps nodes for a while after their
      // text or state changes, such as a progress label or a switch the app turned on. Read it
      // again from the app, as its focus event would. If it is gone, leave it to the event.
      @SuppressWarnings("deprecation") // obtain(): copy, so that the saved node is left as it was.
      AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(focusedNode);
      if (!copy.refresh()) {
        return false;
      }
      node = copy;
      preparedFeedback = null;
    }
    if (!shouldSpeakFocusEarly(node)) {
      return false;
    }
    AccessibilityEvent event = focusEventFor(node);
    EventInterpretation eventInterpreted = focusInterpretation(info);

    // The speech is composed from the state that follows focus, so it is updated first, and the
    // app's event must then not update it a second time, whether or not the speech succeeds:
    // moving the collection state twice would lose "list, N items" or "in table".
    globalVariables.updateStateFromFocusedNode(node);
    globalVariables.updateCollectionStateFromFocusedNode(node, event);
    lastHoverEnteredNode = null;
    try {
      EventFeedback feedback;
      if (preparedFeedback != null) {
        feedback = preparedFeedback;
        // Working the feedback out would have moved the container title to the node's, as
        // preparing it did before putting it back.
        EventTypeViewAccessibilityFocusedFeedbackRule.currentContainerTitle =
            preparedContainerTitle;
      } else {
        feedback = getSwipeTargetFeedback(event, node, eventInterpreted);
      }
      if (!hasSpeech(feedback)) {
        // Some nodes only show their content once focused, such as the second notification of a
        // collapsed group, whose text is hidden until then. Nothing to say yet means the app's
        // event, which comes after it shows the content, should say it.
        earlyFocusSpeech.addStateUpdated(node, actionTime);
        onFocusMoved(node);
        return true;
      }
      if (accessibilityFocusEventInterpreter != null
          && eventInterpreted.getAccessibilityFocusInterpretation() != null) {
        accessibilityFocusEventInterpreter.beforeFocusSpoken(
            eventInterpreted.getAccessibilityFocusInterpretation());
      }
      notifyEarlyFocusSpoken(node, info, eventId);
      compositor.handleEvent(event, node, eventId, eventInterpreted, feedback);
    } catch (RuntimeException e) {
      // Something on the way to speech needed more than a Backtalk-made event has. Leave the
      // focus to be spoken from the app's event rather than stop Backtalk.
      LogUtils.e(TAG, "Cannot speak focus early: %s", e);
      notifyEarlyFocusCancelled(eventId);
      earlyFocusSpeech.addStateUpdated(node, actionTime);
      onFocusMoved(node);
      return true;
    }
    earlyFocusSpeech.addSpoken(node, actionTime);
    onFocusMoved(node);
    return true;
  }

  /** Sets whether items are spoken before a swipe scrolls them into view; see the field. */
  public static void setSpeakItemsBeforeScroll(boolean speak) {
    speakItemsBeforeScroll = speak;
  }

  /**
   * Works out what focusing {@code node} by a swipe says. This comes before the swipe has scrolled
   * the node into view, so its children still off screen are described as they will be once it has.
   */
  private EventFeedback getSwipeTargetFeedback(
      AccessibilityEvent event, AccessibilityNodeInfoCompat node, EventInterpretation interpreted) {
    globalVariables.setDescribingSwipeTarget(speakItemsBeforeScroll);
    try {
      return compositor.getFeedback(event, node, interpreted);
    } finally {
      globalVariables.setDescribingSwipeTarget(false);
    }
  }

  /** The interpretation of the focus event for focus that user navigation set with {@code info}. */
  private static EventInterpretation focusInterpretation(FocusActionInfo info) {
    AccessibilityFocusEventInterpretation focusInterpretation =
        new AccessibilityFocusEventInterpretation(
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    focusInterpretation.setForceFeedbackEvenIfAudioPlaybackActive(
        info.forceFeedbackEvenIfAudioPlaybackActive());
    focusInterpretation.setForceFeedbackEvenIfMicrophoneActive(
        info.forceFeedbackEvenIfMicrophoneActive());
    focusInterpretation.setForceFeedbackEvenIfSsbActive(info.forceFeedbackEvenIfSsbActive());
    focusInterpretation.setIsNavigateByUser(true);
    focusInterpretation.setIsTouchExploration(info.sourceAction == FocusActionInfo.TOUCH_EXPLORATION);
    focusInterpretation.setIsMovedByUser(AppSpeechFilter.isMovedByUser(info.sourceAction));
    focusInterpretation.setColumnWrap(info.columnWrap);
    EventInterpretation eventInterpreted =
        new EventInterpretation(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    eventInterpreted.setAccessibilityFocusInterpretation(focusInterpretation);
    eventInterpreted.setReadOnly();
    return eventInterpreted;
  }

  /**
   * Whether {@code event} is a Telegram chat list row setting its description for the focus event
   * that it sends next, see {@link TelegramChatCell#isDescriptionForFocusEvent}.
   */
  private boolean isTelegramRowDescriptionForFocus(AccessibilityEvent event) {
    if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        || !TelegramReplyQuote.isTelegram(event.getPackageName())) {
      return false;
    }
    @Nullable AccessibilityNodeInfoCompat source = AccessibilityEventUtils.sourceCompat(event);
    return source != null
        && TelegramChatCell.isDescriptionForFocusEvent(
            event.getContentChangeTypes(),
            TelegramChatCell.isDescribedOnFocus(source),
            source.isAccessibilityFocused(),
            source.equals(focusEventNode));
  }

  /** Whether focus set with {@code info} may be spoken early, before looking at its node. */
  private boolean shouldSpeakFocusEarly(FocusActionInfo info) {
    boolean allowedAction =
        (info.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION && info.navigationAction != null)
            || (info.sourceAction == FocusActionInfo.TOUCH_EXPLORATION
                && WebInterfaceUtils.isFastWebFocusEnabled())
            || (info.sourceAction == FocusActionInfo.MANUAL_SCROLL
                && PerformanceProfile.isConstrained());
    return allowedAction
        && !info.forceMuteFeedback
        && !globalVariables.hasSkipFocusProcessing();
  }

  /** Whether focus on {@code node} may be spoken early. */
  private boolean shouldSpeakFocusEarly(AccessibilityNodeInfoCompat node) {
    if (WebInterfaceUtils.supportsWebActions(node)) {
      return WebInterfaceUtils.isFastWebFocusEnabled() && shouldSpeakFocusBeforeAction(node);
    }
    return shouldSpeakFocusEarly(node, Role.getRole(node));
  }

  /**
   * Whether focus on {@code node} may be spoken before the action that sets it. Unlike after the
   * action, items of web content may: a page sends nothing more for focus that Karsa set than
   * the item's node. The page itself is still spoken from its event.
   */
  private boolean shouldSpeakFocusBeforeAction(AccessibilityNodeInfoCompat node) {
    int role = Role.getRole(node);
    // The kind of a selectable image is said only while it has focus.
    if (role == Role.ROLE_WEB_VIEW
        || (role == Role.ROLE_IMAGE
            && AccessibilityNodeInfoUtils.supportsAction(
                node, AccessibilityNodeInfoCompat.ACTION_SELECT))) {
      return false;
    }
    return shouldSpeakFocusEarly(node, role);
  }

  /** Whether focus on {@code node}, which has {@code role}, may be spoken early, web or not. */
  private boolean shouldSpeakFocusEarly(AccessibilityNodeInfoCompat node, int role) {
    if (node.getWindowId() != globalVariables.getCurrentWindowId()) {
      return false;
    }
    if (role == Role.ROLE_TEXT_ENTRY_KEY
        || role == Role.ROLE_KEYBOARD_KEY
        || role == Role.ROLE_SEEK_CONTROL
        || role == Role.ROLE_PROGRESS_BAR
        || AccessibilityNodeInfoUtils.isPage(node)) {
      return false;
    }
    // A Telegram chat list row may still describe the conversation it showed before it was reused,
    // until the app fills in its focus event.
    if (TelegramChatCell.isDescribedOnFocus(node)) {
      return false;
    }
    if (!WebInterfaceUtils.supportsWebActions(node) && isNamedOnlyByFocusEvent(node)) {
      return false;
    }
    if (isImeWindow(node)) {
      return false;
    }
    // Wait for the app's post-scroll event when a partly visible item has off-screen children.
    return speakItemsBeforeScroll
        || PerformanceProfile.isUserLightweightMode()
        || !hasChildOffScreen(node);
  }

  private boolean isImeWindow(AccessibilityNodeInfoCompat node) {
    int windowId = node.getWindowId();
    if (windowId != AccessibilityWindowInfoUtils.WINDOW_ID_NONE && windowId == cachedImeWindowId) {
      return cachedWindowIsIme;
    }
    AccessibilityWindowInfo window = AccessibilityNodeInfoUtils.getWindow(node.unwrap());
    boolean isIme =
        AccessibilityWindowInfoUtils.getType(window) == AccessibilityWindowInfo.TYPE_INPUT_METHOD;
    if (windowId != AccessibilityWindowInfoUtils.WINDOW_ID_NONE && window != null) {
      cachedImeWindowId = windowId;
      cachedWindowIsIme = isIme;
    }
    return isIme;
  }

  /**
   * Whether {@code node} has no name of its own and nothing inside it that names it, so that only
   * the app's focus event can. The app fills that event with the text of views left out of the
   * node tree, such as the app name on a card of a launcher's recent apps screen. A Karsa-made
   * event has only the node's own text, so speaking it early would say "Unlabeled".
   */
  static boolean isNamedOnlyByFocusEvent(AccessibilityNodeInfoCompat node) {
    return TextUtils.isEmpty(AccessibilityNodeInfoUtils.getNodeText(node))
        && TextUtils.isEmpty(node.getStateDescription())
        && TextUtils.isEmpty(node.getHintText())
        && (node.getChildCount() == 0
            || AccessibilityNodeInfoUtils.isClickableWithOnlyDecorativeChild(node));
  }

  /** Whether a child of {@code node} is off screen. */
  private static boolean hasChildOffScreen(AccessibilityNodeInfoCompat node) {
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child != null && !child.isVisibleToUser()) {
        return true;
      }
    }
    return false;
  }

  /** Prepares the announcement of the node after {@code node}, which focus just moved to. */
  private void onFocusMoved(AccessibilityNodeInfoCompat node) {
    lastFocusedNode = node;
    cancelTargetPreparation();
    if (targetPredictor != null && PerformanceProfile.allowSpeculativeTargetPrep()) {
      handler.postDelayed(preparePrimaryTarget, PREPARE_DELAY_MS);
    }
  }

  /**
   * Precomputes the immediate next target first so rapid swipes are not stalled behind secondary
   * lookahead, then posts step-2 and opposite-direction preparation in a separate message.
   */
  private void preparePrimaryTarget() {
    if (!PerformanceProfile.allowSpeculativeTargetPrep()) {
      return;
    }
    @Nullable AccessibilityNodeInfoCompat pivot = lastFocusedNode;
    if (pivot == null || targetPredictor == null) {
      return;
    }
    boolean cacheCurrent = TraversalTreeCache.holdsCurrent(pivot);
    if (fingerDown.getAsBoolean() && !cacheCurrent) {
      // Avoid Binder IPC while a finger is down so an incoming swipe does not wait on this.
      return;
    }
    int primaryDirection = lastDirection.getAsInt();
    @Nullable AccessibilityNodeInfoCompat next1 = predictTargetSafe(pivot, primaryDirection);
    if (next1 != null && !PreparedFocusSpeech.has(next1)) {
      prepareSingleTarget(pivot, next1);
    }
    if (!PerformanceProfile.allowSecondaryTargetPrep()) {
      return;
    }
    pendingSecondaryPivot = pivot;
    pendingSecondaryNext1 = next1;
    pendingSecondaryDirection = primaryDirection;
    handler.post(prepareSecondaryTargets);
  }

  private void prepareSecondaryTargets() {
    @Nullable AccessibilityNodeInfoCompat pivot = pendingSecondaryPivot;
    @Nullable AccessibilityNodeInfoCompat next1 = pendingSecondaryNext1;
    int primaryDirection = pendingSecondaryDirection;
    pendingSecondaryPivot = null;
    pendingSecondaryNext1 = null;
    if (pivot == null || !pivot.equals(lastFocusedNode) || targetPredictor == null) {
      return;
    }
    if (fingerDown.getAsBoolean() && !TraversalTreeCache.holdsCurrent(pivot)) {
      return;
    }
    if (next1 != null) {
      prepareChainedSecondTarget(pivot, next1, primaryDirection);
    }
    int oppositeDirection =
        primaryDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD
            ? TraversalStrategy.SEARCH_FOCUS_FORWARD
            : TraversalStrategy.SEARCH_FOCUS_BACKWARD;
    @Nullable AccessibilityNodeInfoCompat opposite = predictTargetSafe(pivot, oppositeDirection);
    if (opposite != null && !opposite.equals(next1) && !PreparedFocusSpeech.has(opposite)) {
      prepareSingleTarget(pivot, opposite);
    }
  }

  private @Nullable AccessibilityNodeInfoCompat predictTargetSafe(
      AccessibilityNodeInfoCompat pivot, @SearchDirection int direction) {
    if (targetPredictor == null) {
      return null;
    }
    try {
      return targetPredictor.predictTarget(pivot, direction);
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "Cannot predict swipe target: %s", e);
      return null;
    }
  }

  /**
   * Advances state through [next1] to precompute [next2] with accurate collection and container
   * transitions, then restores [globalVariables].
   */
  private void prepareChainedSecondTarget(
      AccessibilityNodeInfoCompat pivot,
      AccessibilityNodeInfoCompat next1,
      @SearchDirection int direction) {
    if (globalVariables.hasSkipFocusProcessing()) {
      return;
    }
    boolean fromCache1 = TraversalTreeCache.holdsCurrent(next1);
    if (fingerDown.getAsBoolean() && !fromCache1) {
      return;
    }
    @Nullable AccessibilityNodeInfoCompat next2 = predictTargetSafe(next1, direction);
    if (next2 == null
        || next2.equals(pivot)
        || next2.equals(next1)
        || PreparedFocusSpeech.has(next2)) {
      return;
    }
    AccessibilityNodeInfoCompat node1 = resolveNodeForPrepare(next1);
    AccessibilityNodeInfoCompat node2 = resolveNodeForPrepare(next2);
    if (node1 == null
        || node2 == null
        || !shouldSpeakFocusEarly(node1)
        || !shouldSpeakFocusEarly(node2)) {
      return;
    }
    GlobalVariables.SavedFocusState saved = globalVariables.saveFocusState();
    try {
      AccessibilityEvent event1 = focusEventFor(node1);
      globalVariables.updateStateFromFocusedNode(node1);
      globalVariables.updateCollectionStateFromFocusedNode(node1, event1);
      boolean fromCache2 =
          TraversalTreeCache.holdsCurrent(next2)
              || (WebInterfaceUtils.isFastWebFocusEnabled()
                  && WebInterfaceUtils.supportsWebActions(next2));
      computeAndStorePrepared(node2, next1, fromCache2);
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "Cannot prepare focus speech: %s", e);
    } finally {
      globalVariables.restoreFocusState(saved);
    }
  }

  /** Prepares a single target [focusedNode] from [pivot], restoring [globalVariables] afterward. */
  private void prepareSingleTarget(
      AccessibilityNodeInfoCompat pivot, AccessibilityNodeInfoCompat focusedNode) {
    if (globalVariables.hasSkipFocusProcessing()) {
      return;
    }
    AccessibilityNodeInfoCompat node = resolveNodeForPrepare(focusedNode);
    if (node == null || !shouldSpeakFocusEarly(node)) {
      return;
    }
    boolean fromCache =
        TraversalTreeCache.holdsCurrent(focusedNode)
            || (WebInterfaceUtils.isFastWebFocusEnabled()
                && WebInterfaceUtils.supportsWebActions(focusedNode));
    GlobalVariables.SavedFocusState saved = globalVariables.saveFocusState();
    try {
      computeAndStorePrepared(node, pivot, fromCache);
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "Cannot prepare focus speech: %s", e);
    } finally {
      globalVariables.restoreFocusState(saved);
    }
  }

  private @Nullable AccessibilityNodeInfoCompat resolveNodeForPrepare(
      AccessibilityNodeInfoCompat focusedNode) {
    if (TraversalTreeCache.holdsCurrent(focusedNode)
        || (WebInterfaceUtils.isFastWebFocusEnabled()
            && WebInterfaceUtils.supportsWebActions(focusedNode))) {
      return focusedNode;
    }
    @SuppressWarnings("deprecation") // obtain(): copy so the cached node stays unchanged.
    AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(focusedNode);
    return copy.refresh() ? copy : null;
  }

  private void computeAndStorePrepared(
      AccessibilityNodeInfoCompat node,
      AccessibilityNodeInfoCompat expectedFrom,
      boolean fromCurrentCache) {
    AccessibilityEvent event = focusEventFor(node);
    FocusActionInfo info =
        FocusActionInfo.builder().setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION).build();
    globalVariables.updateStateFromFocusedNode(node);
    globalVariables.updateCollectionStateFromFocusedNode(node, event);
    EventFeedback feedback = getSwipeTargetFeedback(event, node, focusInterpretation(info));
    CharSequence containerTitle =
        EventTypeViewAccessibilityFocusedFeedbackRule.currentContainerTitle;
    if (hasSpeech(feedback)) {
      PreparedFocusSpeech.put(node, feedback, containerTitle, expectedFrom, fromCurrentCache);
    }
  }

  /** Whether {@code feedback} says anything. */
  private static boolean hasSpeech(EventFeedback feedback) {
    return !TextUtils.isEmpty(feedback.ttsOutput().orElse(null));
  }

  /** Makes the focus event the app would send for {@code node}, without its source. */
  @SuppressWarnings("deprecation") // AccessibilityEvent(int) needs Android 11.
  private static AccessibilityEvent focusEventFor(AccessibilityNodeInfoCompat node) {
    AccessibilityEvent event =
        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    event.setEventTime(SystemClock.uptimeMillis());
    event.setClassName(node.getClassName());
    event.setPackageName(node.getPackageName());
    event.setContentDescription(node.getContentDescription());
    if (node.getText() != null) {
      event.getText().add(node.getText());
    }
    event.setEnabled(node.isEnabled());
    event.setChecked(node.isChecked());
    event.setPassword(node.isPassword());
    event.setScrollable(node.isScrollable());
    return event;
  }

  /** Passes text-event-interpretation to compositor. */
  public void accept(TextEventInterpreter.Interpretation textEventInterpreted) {
    AccessibilityEvent event = textEventInterpreted.event;
    globalVariables.setLastTextEditIsPassword(event.isPassword());

    int eventType =
        (textEventInterpreted.interpretation == null)
            ? Compositor.toCompositorEvent(event)
            : Compositor.toCompositorEvent(textEventInterpreted.interpretation.getEvent());
    EventInterpretation eventInterpreted = new EventInterpretation(eventType);
    eventInterpreted.setTextEventInterpretation(textEventInterpreted.interpretation);
    eventInterpreted.setPackageName(event.getPackageName());
    eventInterpreted.setReadOnly();

    compositor.handleEvent(event, textEventInterpreted.eventId, eventInterpreted);
  }

  private boolean isEqualsToLastHoverEnteredKeyboardNode(@Nullable AccessibilityEvent event) {
    if (!FeatureFlagReader.enableEarlyAnnounceForLiftToType(context)
        || !AccessibilityEventFeedbackUtils.isEventRelatedToKeyboardKey(event)) {
      return false;
    }
    return Objects.equals(lastHoverEnteredNode, AccessibilityEventUtils.sourceCompat(event));
  }
}
