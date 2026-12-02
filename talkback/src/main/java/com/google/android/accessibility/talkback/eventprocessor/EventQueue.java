/*
 * Copyright (C) 2009 The Android Open Source Project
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

package com.google.android.accessibility.talkback.eventprocessor;

import android.text.TextUtils;
import android.util.SparseIntArray;
import android.view.accessibility.AccessibilityEvent;
import androidx.core.view.accessibility.AccessibilityEventCompat;
import com.google.android.accessibility.talkback.PerformanceProfile;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * This class is a queue that tracks events that TalkBack will process. This queue self-prunes
 * events that exceed a maximum threshold for certain event types.
 */
class EventQueue {

  /**
   * The maximum number of events for each type included in {@code MASK_LIMITED_EVENT_TYPES} that
   * may remain in the queue.
   */
  private static final int MAXIMUM_QUALIFYING_EVENTS = 2;

  /**
   * Maximum queued window content changes kept at once so animation storms stay bounded while
   * preserving normal page-load bursts and recent state updates.
   */
  static final int MAX_WINDOW_CONTENT_CHANGED_EVENTS = 64;

  private static final int MAX_COALESCE_LOOKBACK = 8;

  private static final int NON_COALESCIBLE_CONTENT_CHANGE_MASK =
      AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED
          | AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED
          | AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE
          | AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION;

  /**
   * The types of events that should be pruned if there are more than {@code
   * MAXIMUM_QUALIFYING_EVENTS} of these events in the queue.
   */
  private static final int MASK_LIMITED_EVENT_TYPES =
      AccessibilityEventCompat.TYPE_VIEW_HOVER_ENTER
          | AccessibilityEventCompat.TYPE_VIEW_ACCESSIBILITY_FOCUSED
          | AccessibilityEventCompat.TYPE_VIEW_SCROLLED;

  private static final int MASK_INTERACTIVE_PRIORITY_EVENTS =
      AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
          | AccessibilityEvent.TYPE_VIEW_HOVER_ENTER
          | AccessibilityEvent.TYPE_VIEW_CLICKED
          | AccessibilityEvent.TYPE_VIEW_SELECTED
          | AccessibilityEvent.TYPE_VIEW_SCROLLED
          | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
          | AccessibilityEvent.TYPE_ANNOUNCEMENT;

  /** The list responsible for maintaining events in the event queue. */
  private final ArrayList<AccessibilityEvent> eventQueue = new ArrayList<>();

  /**
   * The current number of events in the queue for each event type that match a type defined in
   * {@code MASK_LIMITED_EVENT_TYPES}.
   */
  private final SparseIntArray qualifyingEvents = new SparseIntArray();

  private int windowContentChangedCount;

  /**
   * Adds an {@link AccessibilityEvent} to the queue for processing. If this addition causes the
   * queue to exceed the maximum allowable events for an event's type, earlier events of this type
   * will be pruned from the queue.
   *
   * @param event The event to add to the queue
   */
  public void enqueue(AccessibilityEvent event) {
    final AccessibilityEvent clone = AccessibilityEvent.obtain(event);
    final int eventType = clone.getEventType();

    if (AccessibilityEventUtils.eventMatchesAnyType(clone, MASK_LIMITED_EVENT_TYPES)) {
      final int eventCountOfType = qualifyingEvents.get(eventType, 0);
      qualifyingEvents.put(eventType, (eventCountOfType + 1));
    }
    if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
      coalesceDuplicateContentChange(clone);
      windowContentChangedCount++;
    }

    eventQueue.add(clone);
    enforceEventLimits();
  }

  private void coalesceDuplicateContentChange(AccessibilityEvent incoming) {
    if (incoming.getWindowId() < 0
        || (incoming.getContentChangeTypes() & NON_COALESCIBLE_CONTENT_CHANGE_MASK) != 0) {
      return;
    }
    boolean aggressiveCoalesce =
        PerformanceProfile.isConstrained()
            && (incoming.getContentChangeTypes()
                    & (AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
                        | AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT
                        | AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION))
                != 0;
    int floor = Math.max(0, eventQueue.size() - MAX_COALESCE_LOOKBACK);
    for (int i = eventQueue.size() - 1; i >= floor; i--) {
      AccessibilityEvent existing = eventQueue.get(i);
      if (existing.getEventType() != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
        continue;
      }
      if ((existing.getContentChangeTypes() & NON_COALESCIBLE_CONTENT_CHANGE_MASK) != 0) {
        continue;
      }
      boolean sameSourceBucket =
          existing.getWindowId() == incoming.getWindowId()
              && existing.getContentChangeTypes() == incoming.getContentChangeTypes()
              && TextUtils.equals(existing.getPackageName(), incoming.getPackageName())
              && TextUtils.equals(existing.getClassName(), incoming.getClassName());
      if (!sameSourceBucket) {
        continue;
      }
      if (aggressiveCoalesce
          || (TextUtils.equals(existing.getContentDescription(), incoming.getContentDescription())
              && Objects.equals(existing.getText(), incoming.getText()))) {
        eventQueue.remove(i);
        windowContentChangedCount--;
        return;
      }
    }
  }

  /**
   * Removes and returns an AccessibilityEvent from the front of the event queue.
   *
   * @return The event at the front of the queue.
   */
  public AccessibilityEvent dequeue() {
    return dequeueAt(0);
  }

  /**
   * Dequeues the earliest interactive event ahead of queued content changes when under load so
   * focus, scroll, and touch feedback never stall behind animation bursts.
   */
  public AccessibilityEvent dequeuePrioritized() {
    if (eventQueue.isEmpty()) {
      return null;
    }
    if (eventQueue.get(0).getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        && windowContentChangedCount < eventQueue.size()) {
      for (int i = 1; i < eventQueue.size(); i++) {
        if (AccessibilityEventUtils.eventMatchesAnyType(
            eventQueue.get(i), MASK_INTERACTIVE_PRIORITY_EVENTS)) {
          return dequeueAt(i);
        }
      }
    }
    return dequeueAt(0);
  }

  private AccessibilityEvent dequeueAt(int index) {
    if (eventQueue.isEmpty() || index < 0 || index >= eventQueue.size()) {
      return null;
    }

    final AccessibilityEvent event = eventQueue.remove(index);

    if (event != null
        && AccessibilityEventUtils.eventMatchesAnyType(event, MASK_LIMITED_EVENT_TYPES)) {
      final int eventType = event.getEventType();
      final int eventCountOfType = qualifyingEvents.get(eventType, 0);
      qualifyingEvents.put(eventType, (eventCountOfType - 1));
    }
    if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
      windowContentChangedCount--;
    }
    return event;
  }

  /** Returns the event at the front of the queue without removing it, or null if empty. */
  public AccessibilityEvent peek() {
    return eventQueue.isEmpty() ? null : eventQueue.get(0);
  }

  /** Whether every queued event is a window content change. */
  public boolean hasOnlyContentChanges() {
    return !eventQueue.isEmpty() && windowContentChangedCount == eventQueue.size();
  }

  /**
   * Returns the last {@code max} or fewer events of type {@code eventType} in the queue, latest
   * first, and leaves them queued.
   */
  public List<AccessibilityEvent> latestOfType(int eventType, int max) {
    List<AccessibilityEvent> latest = new ArrayList<>();
    for (int i = eventQueue.size() - 1; i >= 0 && latest.size() < max; i--) {
      AccessibilityEvent event = eventQueue.get(i);
      if (event.getEventType() == eventType) {
        latest.add(event);
      }
    }
    return latest;
  }

  /** Removes the events that {@code filter} accepts from the queue, and returns them in order. */
  public List<AccessibilityEvent> removeMatching(Predicate<AccessibilityEvent> filter) {
    List<AccessibilityEvent> removed = new ArrayList<>();
    final Iterator<AccessibilityEvent> iterator = eventQueue.iterator();
    while (iterator.hasNext()) {
      final AccessibilityEvent next = iterator.next();
      if (!filter.test(next)) {
        continue;
      }
      iterator.remove();
      removed.add(next);
      if (AccessibilityEventUtils.eventMatchesAnyType(next, MASK_LIMITED_EVENT_TYPES)) {
        final int eventType = next.getEventType();
        qualifyingEvents.put(eventType, qualifyingEvents.get(eventType, 0) - 1);
      }
      if (next.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
        windowContentChangedCount--;
      }
    }
    return removed;
  }

  /** Clears the event queue and discards all events waiting for processing. */
  public void clear() {
    eventQueue.clear();
    qualifyingEvents.clear();
    windowContentChangedCount = 0;
  }

  /**
   * Determines if the event queue is empty.
   *
   * @return {@code true} if the queue is empty, {@code false} otherwise
   */
  public boolean isEmpty() {
    return eventQueue.isEmpty();
  }

  /**
   * Enforces that the event queue has no more than {@code MAXIMUM_QUALIFYING_EVENTS} events of each
   * type defined by {@code MASK_LIMITED_EVENT_TYPES}. The excessive events are pruned by removing
   * the oldest event first.
   */
  private void enforceEventLimits() {
    int eventTypesToPrune = 0;
    // Locate event types which exceed the allowable limit
    for (int i = 0; i < qualifyingEvents.size(); i++) {
      final int eventType = qualifyingEvents.keyAt(i);
      final int eventsOfType = qualifyingEvents.valueAt(i);
      if (eventsOfType > MAXIMUM_QUALIFYING_EVENTS) {
        eventTypesToPrune |= eventType;
      }
    }

    final Iterator<AccessibilityEvent> iterator = eventQueue.iterator();
    while (iterator.hasNext() && (eventTypesToPrune != 0)) {
      final AccessibilityEvent next = iterator.next();

      // Prune offending events
      if (AccessibilityEventUtils.eventMatchesAnyType(next, eventTypesToPrune)) {
        final int eventType = next.getEventType();
        int eventCountOfType = qualifyingEvents.get(eventType, 0);
        eventCountOfType--;
        qualifyingEvents.put(eventType, eventCountOfType);
        iterator.remove();

        // Stop pruning further events of this type if the number of
        // events is below the limit
        if (eventCountOfType <= MAXIMUM_QUALIFYING_EVENTS) {
          eventTypesToPrune &= ~eventType;
        }
      }
    }

    // Drop the oldest non-state-description content changes first when an animated app floods.
    int maxContentChanges = PerformanceProfile.maxWindowContentChangedEvents();
    while (windowContentChangedCount > maxContentChanges) {
      int removeIndex = -1;
      int fallbackIndex = -1;
      for (int i = 0; i < eventQueue.size(); i++) {
        AccessibilityEvent queued = eventQueue.get(i);
        if (queued.getEventType() != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
          continue;
        }
        if (fallbackIndex < 0) {
          fallbackIndex = i;
        }
        if ((queued.getContentChangeTypes()
                & AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION)
            == 0) {
          removeIndex = i;
          break;
        }
      }
      int target = removeIndex >= 0 ? removeIndex : fallbackIndex;
      if (target < 0) {
        windowContentChangedCount = 0;
        break;
      }
      eventQueue.remove(target);
      windowContentChangedCount--;
    }
  }
}
