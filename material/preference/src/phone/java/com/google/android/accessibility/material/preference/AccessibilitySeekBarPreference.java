/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.google.android.accessibility.material.preference;

import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat;
import androidx.preference.PreferenceViewHolder;
import androidx.preference.SeekBarPreference;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Customized SeekBarPreference that exposes the whole row as a single slider node. */
public class AccessibilitySeekBarPreference extends SeekBarPreference {

  public AccessibilitySeekBarPreference(@NonNull Context context) {
    super(context);
  }

  public AccessibilitySeekBarPreference(Context context, @Nullable AttributeSet attrs) {
    super(context, attrs);
  }

  @Override
  public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
    super.onBindViewHolder(holder);

    final View itemView = holder.itemView;
    final TextView titleView = (TextView) holder.findViewById(android.R.id.title);
    final TextView summaryView = (TextView) holder.findViewById(android.R.id.summary);
    final View valueView = holder.findViewById(androidx.preference.R.id.seekbar_value);
    final SeekBar seekbar = (SeekBar) holder.findViewById(androidx.preference.R.id.seekbar);

    itemView.setClickable(false);
    if (seekbar == null) {
      return;
    }

    // Hide child views so title, summary, value, and slider merge into one focusable row.
    if (titleView != null) {
      ViewCompat.setLabelFor(titleView, View.NO_ID);
      titleView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    if (summaryView != null) {
      summaryView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    if (valueView != null) {
      valueView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    seekbar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

    itemView.setFocusable(true);
    ViewCompat.setScreenReaderFocusable(itemView, true);
    itemView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    // Clear recycled state description so the delegate supplies the current slider state.
    ViewCompat.setStateDescription(itemView, null);

    ViewCompat.setAccessibilityDelegate(
        itemView,
        new AccessibilityDelegateCompat() {
          @Override
          public void onInitializeAccessibilityNodeInfo(
              @NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
            super.onInitializeAccessibilityNodeInfo(host, info);
            info.setClassName(SeekBar.class.getName());
            info.setEnabled(isEnabled());
            info.setClickable(false);
            info.removeAction(AccessibilityActionCompat.ACTION_CLICK);

            CharSequence title = getTitle();
            CharSequence summary = getSummary();
            if (!TextUtils.isEmpty(title)) {
              info.setContentDescription(title);
              if (!TextUtils.isEmpty(summary)) {
                info.setSupplementalDescription(summary);
              }
            } else if (!TextUtils.isEmpty(summary)) {
              info.setContentDescription(summary);
            }

            int minProgress = seekbar.getMin();
            int maxProgress = seekbar.getMax();
            int currentProgress = seekbar.getProgress();
            info.setRangeInfo(
                RangeInfoCompat.obtain(
                    RangeInfoCompat.RANGE_TYPE_INT, minProgress, maxProgress, currentProgress));

            CharSequence stateDescription = ViewCompat.getStateDescription(seekbar);
            if (!TextUtils.isEmpty(stateDescription)) {
              info.setStateDescription(stateDescription);
            }

            if (isEnabled()) {
              info.addAction(AccessibilityActionCompat.ACTION_SET_PROGRESS);
              if (currentProgress < maxProgress) {
                info.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD);
              }
              if (currentProgress > minProgress) {
                info.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD);
              }
            }
          }

          @Override
          public boolean performAccessibilityAction(
              @NonNull View host, int action, @Nullable Bundle args) {
            if (action == AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD
                || action == AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD
                || action == android.R.id.accessibilityActionSetProgress) {
              if (!isEnabled()) {
                return false;
              }
              int beforeProgress = seekbar.getProgress();
              boolean handled = seekbar.performAccessibilityAction(action, args);
              if (handled) {
                announceProgressChange(host, seekbar, beforeProgress);
              }
              return handled;
            }
            return super.performAccessibilityAction(host, action, args);
          }
        });
  }

  private static void announceProgressChange(
      @NonNull View host, @NonNull SeekBar seekbar, int beforeProgress) {
    CharSequence state = ViewCompat.getStateDescription(seekbar);
    if (!TextUtils.isEmpty(state)) {
      CharSequence previous = ViewCompat.getStateDescription(host);
      ViewCompat.setStateDescription(host, state);
      if (TextUtils.equals(previous, state) && seekbar.getProgress() != beforeProgress) {
        sendStateChangedEvent(host);
      }
    } else if (seekbar.getProgress() != beforeProgress) {
      sendStateChangedEvent(host);
    }
  }

  private static void sendStateChangedEvent(@NonNull View host) {
    AccessibilityEvent event =
        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
    event.setContentChangeTypes(AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION);
    host.sendAccessibilityEventUnchecked(event);
  }
}
