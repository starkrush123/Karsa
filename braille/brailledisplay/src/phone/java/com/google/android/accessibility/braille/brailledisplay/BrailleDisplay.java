/*
 * Copyright (C) 2023 Google Inc.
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

package com.google.android.accessibility.braille.brailledisplay;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbManager;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import com.google.android.accessibility.braille.brailledisplay.controller.BdController;
import com.google.android.accessibility.braille.brailledisplay.platform.BrailleDisplayManager;
import com.google.android.accessibility.braille.brailledisplay.platform.Connectioneer;
import com.google.android.accessibility.braille.brailledisplay.platform.PersistentStorage;
import com.google.android.accessibility.braille.brailledisplay.platform.external.ExternalBrailleDisplays;
import com.google.android.accessibility.braille.brailledisplay.platform.external.ExternalDisplayApps;
import com.google.android.accessibility.braille.common.BrailleCommonTalkBackSpeaker;
import com.google.android.accessibility.braille.interfaces.BrailleDisplayForBrailleIme;
import com.google.android.accessibility.braille.interfaces.BrailleDisplayForTalkBack;
import com.google.android.accessibility.braille.interfaces.BrailleImeForBrailleDisplay;
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleCommon;
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleDisplay;
import com.google.errorprone.annotations.CanIgnoreReturnValue;

/** Entry point between TalkBack and the braille display feature. */
public class BrailleDisplay implements BrailleDisplayForTalkBack, BrailleDisplayForBrailleIme {
  private static final String TAG = "BrailleDisplay";

  private boolean isRunning;
  private boolean triggersRegistered;
  private BrailleDisplayManager brailleDisplayManager;
  private BdController controller;
  private final AccessibilityService accessibilityService;
  private final TalkBackForBrailleDisplay talkBackForBrailleDisplay;
  private final TalkBackForBrailleCommon talkBackForBrailleCommon;
  private final BrailleImeProvider brailleImeProvider;
  // Braille displays that other apps provide.
  private ExternalBrailleDisplays externalBrailleDisplays;

  private final SharedPreferences.OnSharedPreferenceChangeListener lazyPrefListener;

  private final BroadcastReceiver lazyTriggerReceiver =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
          if (!triggersRegistered || (intent.getData() != null && !hasExternalDisplays())) {
            return;
          }
          ensureStarted();
          if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
            Connectioneer.getInstance(accessibilityService).onInitialUsbAttachment(intent);
          }
        }
      };

  /** Provides BrailleIme callbacks for BrailleDisplay. */
  public interface BrailleImeProvider {
    BrailleImeForBrailleDisplay getBrailleImeForBrailleDisplay();
  }

  public BrailleDisplay(
      AccessibilityService accessibilityService,
      TalkBackForBrailleDisplay talkBackForBrailleDisplay,
      TalkBackForBrailleCommon talkBackForBrailleCommon,
      BrailleImeProvider brailleImeProvider) {
    this.accessibilityService = accessibilityService;
    this.talkBackForBrailleDisplay = talkBackForBrailleDisplay;
    this.talkBackForBrailleCommon = talkBackForBrailleCommon;
    this.brailleImeProvider = brailleImeProvider;
    this.lazyPrefListener =
        (prefs, key) -> {
          if (triggersRegistered
              && PersistentStorage.PREF_CONNECTION_ENABLED.equals(key)
              && PersistentStorage.isConnectionEnabled(this.accessibilityService)) {
            ensureStarted();
          }
        };
    BrailleCommonTalkBackSpeaker.getInstance().initialize(talkBackForBrailleCommon);
  }

  private boolean shouldStartEagerly() {
    if (PersistentStorage.isConnectionEnabled(accessibilityService)) {
      return true;
    }
    if (!PersistentStorage.getRememberedDevices(accessibilityService).isEmpty()) {
      return true;
    }
    return hasExternalDisplays();
  }

  private boolean hasExternalDisplays() {
    return !ExternalDisplayApps.displayServices(
            accessibilityService,
            PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE)
        .isEmpty();
  }

  private void ensureInitialized() {
    if (controller != null) {
      return;
    }
    controller =
        new BdController(
            accessibilityService,
            talkBackForBrailleDisplay,
            talkBackForBrailleCommon,
            brailleImeProvider);
    externalBrailleDisplays = new ExternalBrailleDisplays(accessibilityService, controller);
    // Displays connected through BRLTTY and displays from other apps take turns with the controller.
    brailleDisplayManager =
        new BrailleDisplayManager(
            accessibilityService, externalBrailleDisplays.brlttyController());
  }

  private void ensureStarted() {
    if (isRunning) {
      return;
    }
    unregisterLazyTriggers();
    ensureInitialized();
    brailleDisplayManager.setAccessibilityServiceContextProvider(() -> accessibilityService);
    brailleDisplayManager.onServiceStarted();
    externalBrailleDisplays.start();
    isRunning = true;
  }

  private void registerLazyTriggers() {
    if (triggersRegistered) {
      return;
    }
    PersistentStorage.registerListener(accessibilityService, lazyPrefListener);
    IntentFilter filter = new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
    ContextCompat.registerReceiver(
        accessibilityService, lazyTriggerReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    IntentFilter packages = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
    packages.addAction(Intent.ACTION_PACKAGE_CHANGED);
    packages.addAction(Intent.ACTION_PACKAGE_REPLACED);
    packages.addDataScheme("package");
    ContextCompat.registerReceiver(
        accessibilityService, lazyTriggerReceiver, packages, ContextCompat.RECEIVER_NOT_EXPORTED);
    IntentFilter changed = new IntentFilter(ExternalBrailleDisplays.ACTION_BRAILLE_DISPLAYS_CHANGED);
    changed.addAction(ExternalBrailleDisplays.LEGACY_ACTION_BRAILLE_DISPLAYS_CHANGED);
    ContextCompat.registerReceiver(
        accessibilityService,
        lazyTriggerReceiver,
        changed,
        ExternalDisplayApps.permissionBrailleDisplay(accessibilityService),
        /* scheduler= */ null,
        ContextCompat.RECEIVER_EXPORTED);
    triggersRegistered = true;
  }

  private void unregisterLazyTriggers() {
    if (!triggersRegistered) {
      return;
    }
    PersistentStorage.unregisterListener(accessibilityService, lazyPrefListener);
    try {
      accessibilityService.unregisterReceiver(lazyTriggerReceiver);
    } catch (IllegalArgumentException ignored) {
      // Receiver was not registered or already unregistered.
    }
    triggersRegistered = false;
  }

  /** Starts braille display. */
  @Override
  public void start() {
    BrailleDisplayLog.d(TAG, "start");
    if (shouldStartEagerly()) {
      ensureStarted();
    } else {
      BrailleDisplayLog.d(TAG, "Deferring braille display initialization until needed");
      registerLazyTriggers();
    }
  }

  /** Stops braille display. */
  @Override
  public void stop() {
    BrailleDisplayLog.d(TAG, "stop");
    unregisterLazyTriggers();
    if (externalBrailleDisplays != null) {
      externalBrailleDisplays.stop();
      externalBrailleDisplays = null;
    }
    if (brailleDisplayManager != null) {
      brailleDisplayManager.onServiceStopped();
      brailleDisplayManager.setAccessibilityServiceContextProvider(() -> null);
      brailleDisplayManager = null;
    }
    controller = null;
    isRunning = false;
  }

  /** Notifies receiving accessibility event. */
  @Override
  public void onAccessibilityEvent(AccessibilityEvent accessibilityEvent) {
    if (isRunning) {
      brailleDisplayManager.onAccessibilityEvent(accessibilityEvent);
      externalBrailleDisplays.onAccessibilityEvent(accessibilityEvent);
    }
  }

  @CanIgnoreReturnValue
  @Override
  public boolean onKeyEvent(KeyEvent keyEvent) {
    if (isRunning) {
      return brailleDisplayManager.onKeyEvent(keyEvent);
    }
    return false;
  }

  @Override
  public void onReadingControlSettingsChanged(CharSequence readingControlDescription) {
    if (isRunning) {
      controller.onReadingControlSettingsChanged(readingControlDescription);
    }
  }

  @Override
  public void onReadingControlValueChanged() {
    if (isRunning) {
      controller.onReadingControlValueChanged();
    }
  }

  @Override
  public void showMath(@Nullable CharSequence nemeth, @Nullable CharSequence ueb) {
    if (isRunning) {
      controller.showMath(nemeth, ueb);
    }
  }

  @Override
  public void switchBrailleDisplayOnOrOff() {
    ensureStarted();
    if (isRunning) {
      controller.switchBrailleDisplayOnOrOff();
    }
  }

  @Override
  public void toggleBrailleContractedMode() {
    ensureStarted();
    if (isRunning) {
      controller.toggleBrailleContractedMode();
    }
  }

  @Override
  public void toggleBrailleOnScreenOverlay() {
    ensureStarted();
    if (isRunning) {
      controller.toggleBrailleOnScreenOverlay();
    }
  }

  @Override
  public void onImeVisibilityChanged(boolean visible) {
    if (isRunning) {
      controller.getBrailleDisplayForBrailleIme().onImeVisibilityChanged(visible);
    }
  }

  @Override
  public void showOnDisplay(ResultForDisplay result) {
    if (isRunning) {
      controller.getBrailleDisplayForBrailleIme().showOnDisplay(result);
    }
  }

  @Override
  public boolean isBrailleDisplayConnectedAndNotSuspended() {
    if (isRunning) {
      return controller.getBrailleDisplayForBrailleIme().isBrailleDisplayConnectedAndNotSuspended();
    }
    return false;
  }

  @Override
  public void suspendInFavorOfBrailleKeyboard() {
    if (isRunning) {
      controller.getBrailleDisplayForBrailleIme().suspendInFavorOfBrailleKeyboard();
    }
  }
}
