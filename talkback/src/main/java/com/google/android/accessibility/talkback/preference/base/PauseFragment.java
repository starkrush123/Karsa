/*
 * Copyright 2026 SandFly contributors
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

import android.os.Bundle;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.shizuku.PowerKeyPauseController;
import com.google.android.accessibility.talkback.shizuku.ShizukuGrants;
import com.google.android.accessibility.talkback.shizuku.ShizukuShell;
import com.google.android.accessibility.utils.FormFactorUtils;
import kotlin.Unit;

/** Pause and turn off: when Karsa resumes and how to turn it off. */
public class PauseFragment extends AdvancedSettingFragment {
  @Nullable private TwoStatePreference powerKeyPause;
  @Nullable private Preference powerKeyTimeout;
  private final Runnable statusListener = this::updatePowerKeyUi;

  public PauseFragment() {
    super(R.xml.pause_preferences, R.string.title_pref_pause);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    TwoStatePreference warning = findPreference(getString(R.string.pref_boot_warning_key));
    if (warning != null) {
      warning.setChecked(com.google.android.accessibility.talkback.BootWarning.enabled(requireContext()));
    }
    powerKeyPause = findPreference(getString(R.string.pref_power_key_pause_key));
    powerKeyTimeout = findPreference(getString(R.string.pref_power_key_pause_timeout_key));
    boolean supported =
        !FormFactorUtils.isAndroidWear()
            && !FormFactorUtils.isAndroidTv()
            && ShizukuShell.isAvailable(requireContext());
    if (powerKeyPause != null) {
      powerKeyPause.setVisible(supported);
      powerKeyPause.setOnPreferenceChangeListener(
          (preference, value) -> {
            boolean enabled = Boolean.TRUE.equals(value);
            if (!enabled
                || !ShizukuGrants.INSTANCE.isReady()
                || ShizukuGrants.INSTANCE.hasShizukuPermission()) {
              updatePowerKeyUi(enabled);
              return true;
            }
            ShizukuGrants.INSTANCE.withShizukuPermission(
                allowed -> {
                  if (allowed && isAdded() && powerKeyPause != null) {
                    powerKeyPause.setChecked(true);
                    updatePowerKeyUi(true);
                  }
                  return Unit.INSTANCE;
                });
            return false;
          });
    }
    updatePowerKeyUi();
  }

  @Override
  public void onStart() {
    super.onStart();
    PowerKeyPauseController.addStatusListener(statusListener);
    updatePowerKeyUi();
  }

  @Override
  public void onResume() {
    super.onResume();
    updatePowerKeyUi();
  }

  @Override
  public void onStop() {
    PowerKeyPauseController.removeStatusListener(statusListener);
    super.onStop();
  }

  private void updatePowerKeyUi() {
    if (powerKeyPause == null) {
      return;
    }
    updatePowerKeyUi(powerKeyPause.isChecked());
  }

  private void updatePowerKeyUi(boolean enabled) {
    if (!isAdded() || powerKeyPause == null) {
      return;
    }
    boolean supported = powerKeyPause.isVisible();
    if (powerKeyTimeout != null) {
      powerKeyTimeout.setVisible(supported && enabled);
    }
    if (!supported || !enabled) {
      powerKeyPause.setSummary(R.string.summary_pref_power_key_pause);
      return;
    }
    PowerKeyPauseController.Status status = PowerKeyPauseController.lastStatus();
    int summaryRes;
    switch (status) {
      case ACTIVE:
        summaryRes = R.string.summary_pref_power_key_pause_active;
        break;
      case WAITING_SCREEN_ON:
        summaryRes = R.string.summary_pref_power_key_pause_waiting;
        break;
      case SHIZUKU_NOT_READY:
        summaryRes = R.string.summary_pref_power_key_pause_not_ready;
        break;
      case PERMISSION_NEEDED:
        summaryRes = R.string.summary_pref_power_key_pause_permission;
        break;
      case FAILED:
        summaryRes = R.string.summary_pref_power_key_pause_failed;
        break;
      default:
        if (!ShizukuGrants.INSTANCE.isReady()) {
          summaryRes = R.string.summary_pref_power_key_pause_not_ready;
        } else if (!ShizukuShell.isAllowed()) {
          summaryRes = R.string.summary_pref_power_key_pause_permission;
        } else {
          summaryRes = R.string.summary_pref_power_key_pause;
        }
        break;
    }
    powerKeyPause.setSummary(summaryRes);
  }
}
