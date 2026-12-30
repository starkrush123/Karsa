/*
 * Copyright 2026 Karsa contributors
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

package com.google.android.accessibility.talkback.preference.base;

import android.annotation.SuppressLint;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.RecyclerViewAccessibilityDelegate;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Keeps {@link Preference#onInitializeAccessibilityNodeInfo} working with {@link ReorderablePreferenceAdapter}. */
@SuppressLint("RestrictedApi")
public class ReorderablePreferenceAccessibilityDelegate extends RecyclerViewAccessibilityDelegate {
  private final RecyclerView recyclerView;
  private @Nullable ItemDelegate itemDelegate;

  public ReorderablePreferenceAccessibilityDelegate(@NonNull RecyclerView recyclerView) {
    super(recyclerView);
    this.recyclerView = recyclerView;
  }

  @Override
  public @NonNull AccessibilityDelegateCompat getItemDelegate() {
    // Superclass constructor invokes getItemDelegate() before subclass fields initialize.
    if (itemDelegate == null) {
      itemDelegate = new ReorderableItemDelegate(this);
    }
    return itemDelegate;
  }

  private final class ReorderableItemDelegate extends ItemDelegate {
    ReorderableItemDelegate(@NonNull RecyclerViewAccessibilityDelegate delegate) {
      super(delegate);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onInitializeAccessibilityNodeInfo(
        @NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
      super.onInitializeAccessibilityNodeInfo(host, info);
      if (recyclerView == null) {
        return;
      }
      int position = recyclerView.getChildAdapterPosition(host);
      if (position == RecyclerView.NO_POSITION) {
        return;
      }
      RecyclerView.Adapter<?> adapter = recyclerView.getAdapter();
      Preference preference = null;
      if (adapter instanceof ReorderablePreferenceAdapter reorderable) {
        preference = reorderable.getItem(position);
      } else if (adapter instanceof PreferenceGroupAdapter prefAdapter) {
        preference = prefAdapter.getItem(position);
      }
      if (preference != null) {
        preference.onInitializeAccessibilityNodeInfo(info);
      }
    }
  }
}
