/*
 * Copyright (C) 2021 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.android.accessibility.utils.preference;

import android.annotation.SuppressLint;
import android.app.ActionBar;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.RecyclerViewAccessibilityDelegate;
import com.google.android.accessibility.utils.PreferenceSettingsUtils;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Fragment that holds the preference user interface controls. */
public abstract class BasePreferencesFragment extends PreferenceFragmentCompat {
  /** Title shown in the app bar. */
  protected abstract CharSequence getTitle();

  /** Optional subtitle shown in the app bar, or null for none. */
  protected abstract @Nullable CharSequence getSubTitle();

  /** Preference XML resource ID for this screen. */
  protected abstract int getXmlResId();

  @Override
  public void onResume() {
    super.onResume();

    FragmentActivity activity = getActivity();
    activity.setTitle(getTitle());

    @Nullable CharSequence subTitle = getSubTitle();
    if (subTitle != null) {
      ActionBar actionBar = activity.getActionBar();
      if (actionBar != null) {
        actionBar.setSubtitle(subTitle);
      }
    }
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    PreferenceSettingsUtils.addPreferencesFromResource(this, getXmlResId());
  }

  @Override
  public @NonNull RecyclerView onCreateRecyclerView(
      @NonNull LayoutInflater inflater,
      @NonNull ViewGroup parent,
      @Nullable Bundle savedInstanceState) {
    RecyclerView recyclerView = super.onCreateRecyclerView(inflater, parent, savedInstanceState);
    // PreferenceFragmentCompat uses PreferenceRecyclerViewAccessibilityDelegate, whose item
    // delegate is not an ItemDelegate and discards per-item delegates on bind.
    recyclerView.setAccessibilityDelegateCompat(
        new PreferenceItemAccessibilityDelegate(recyclerView));
    return recyclerView;
  }

  /** Preserves per-item accessibility delegates while still forwarding preference node hooks. */
  public static final class PreferenceItemAccessibilityDelegate
      extends RecyclerViewAccessibilityDelegate {
    private final RecyclerView recyclerView;
    private @Nullable ItemDelegate itemDelegate;

    public PreferenceItemAccessibilityDelegate(@NonNull RecyclerView recyclerView) {
      super(recyclerView);
      this.recyclerView = recyclerView;
    }

    @Override
    public @NonNull AccessibilityDelegateCompat getItemDelegate() {
      // Superclass constructor invokes getItemDelegate() before subclass fields initialize.
      if (itemDelegate == null) {
        itemDelegate = new PreferenceItemDelegate(this);
      }
      return itemDelegate;
    }

    private final class PreferenceItemDelegate extends ItemDelegate {
      PreferenceItemDelegate(@NonNull RecyclerViewAccessibilityDelegate delegate) {
        super(delegate);
      }

      @SuppressWarnings("deprecation") // Keep compatibility with Preference subclasses still overriding it.
      @SuppressLint("RestrictedApi")
      @Override
      public void onInitializeAccessibilityNodeInfo(
          @NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
        super.onInitializeAccessibilityNodeInfo(host, info);
        if (recyclerView == null) {
          return;
        }
        int position = recyclerView.getChildAdapterPosition(host);
        RecyclerView.Adapter<?> adapter = recyclerView.getAdapter();
        if (!(adapter instanceof PreferenceGroupAdapter preferenceAdapter)
            || position == RecyclerView.NO_POSITION) {
          return;
        }
        Preference preference = preferenceAdapter.getItem(position);
        if (preference != null) {
          preference.onInitializeAccessibilityNodeInfo(info);
        }
      }
    }
  }
}
