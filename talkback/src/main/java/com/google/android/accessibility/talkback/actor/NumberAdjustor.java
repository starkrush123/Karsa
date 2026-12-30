/*
 * Copyright (C) 2020 Google Inc.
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

import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;

import android.content.Context;
import android.text.TextUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.compositor.roledescription.SeekBarDescription;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Adjusts the focused slider or number picker and announces its limits. */
public class NumberAdjustor {
  private final Context context;
  private Pipeline.FeedbackReturner pipeline;
  private final AccessibilityFocusMonitor accessibilityFocusMonitor;

  public NumberAdjustor(Context context, AccessibilityFocusMonitor accessibilityFocusMonitor) {
    this.context = context;
    this.accessibilityFocusMonitor = accessibilityFocusMonitor;
  }

  public void setPipeline(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  /** Returns whether the adjustment or boundary feedback was handled. */
  public boolean adjustValue(boolean decrease) {
    @Nullable AccessibilityNodeInfoCompat node =
        accessibilityFocusMonitor.getSupportedAdjustableNode();
    if (node == null) {
      return false;
    }
    boolean backward = AccessibilityNodeInfoUtils.supportsAction(node, ACTION_SCROLL_BACKWARD.getId());
    boolean forward = AccessibilityNodeInfoUtils.supportsAction(node, ACTION_SCROLL_FORWARD.getId());
    boolean supported = decrease ? backward : forward;
    var range = node.getRangeInfo();
    boolean atLimit = range != null && (decrease
        ? range.getCurrent() <= range.getMin() : range.getCurrent() >= range.getMax());
    // A wrapping number picker can still move in both directions at the endpoints.
    if ((atLimit && Role.getRole(node) == Role.ROLE_SEEK_CONTROL)
        || (!supported && (backward || forward || atLimit))) {
      CharSequence value = node.getStateDescription();
      if (TextUtils.isEmpty(value) && range != null) {
        value =
            range.getType() == AccessibilityNodeInfoCompat.RangeInfoCompat.RANGE_TYPE_PERCENT
                    && range.getCurrent() == (int) range.getCurrent()
                ? context.getString(R.string.template_seekbar_range, (int) range.getCurrent())
                : SeekBarDescription.rangeText(null, node, context);
      }
      if (TextUtils.isEmpty(value)) {
        value = node.getText();
        for (int i = 0; TextUtils.isEmpty(value) && i < node.getChildCount(); i++) {
          var child = node.getChild(i);
          if (child != null && child.isEditable()) value = child.getText();
        }
      }
      pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.sound(R.raw.complete));
      if (!TextUtils.isEmpty(value)) {
        pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(value, SpeakOptions.create()));
      }
      return true;
    }
    if (!supported) return false;
    return pipeline.returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.nodeAction(node, (decrease ? ACTION_SCROLL_BACKWARD : ACTION_SCROLL_FORWARD).getId()));
  }
}
