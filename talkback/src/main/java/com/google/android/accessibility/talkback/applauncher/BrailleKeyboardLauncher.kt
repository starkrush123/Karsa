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
package com.google.android.accessibility.talkback.applauncher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.braille.TalkBackForBrailleUtils
import com.google.android.accessibility.talkback.focusmanagement.HomeScreenPages
import com.google.android.accessibility.talkback.overview.SystemOverviewRedirect
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils.Constants
import com.google.android.accessibility.utils.FeatureSupport
import com.google.android.accessibility.utils.KeyboardUtils
import com.google.android.accessibility.utils.monitor.ScreenMonitor
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.function.Consumer

/**
 * Handles the Switch to braille keyboard command across contexts: opens launcher mode on the home
 * screen when no keyboard is open, switches permanently to the braille keyboard when another
 * keyboard is open, and reports when no keyboard is open inside other apps.
 */
object BrailleKeyboardLauncher {
  private const val TAG = "BrailleKeyboardLauncher"

  @VisibleForTesting
  internal enum class Action {
    SWITCH_FROM_OVERLAY,
    ALREADY_OPEN,
    SWITCH_TO_BRAILLE_KEYBOARD,
    OPEN_LAUNCHER,
    NO_KEYBOARD_OPEN,
  }

  @VisibleForTesting
  internal fun decide(
    overlayShowing: Boolean,
    brailleKeyboardShown: Boolean,
    softKeyboardActive: Boolean,
    launcherScreen: Boolean,
  ): Action =
    when {
      overlayShowing -> Action.SWITCH_FROM_OVERLAY
      brailleKeyboardShown -> Action.ALREADY_OPEN
      softKeyboardActive -> Action.SWITCH_TO_BRAILLE_KEYBOARD
      launcherScreen -> Action.OPEN_LAUNCHER
      else -> Action.NO_KEYBOARD_OPEN
    }

  /**
   * Runs the context-aware Switch to braille keyboard flow. Returns false only if an action
   * handled by the overlay reported no editable field without speaking via [speak].
   */
  @JvmStatic
  fun run(
    service: AccessibilityService,
    brailleScreenInput: BrailleScreenInput,
    isBrailleKeyboardShown: Boolean,
    speak: Consumer<String>,
  ): Boolean =
    when (
      decide(
        overlayShowing = brailleScreenInput.isShowing,
        brailleKeyboardShown = isBrailleKeyboardShown,
        softKeyboardActive = KeyboardUtils.isSoftKeyboardActive(service),
        launcherScreen = isLauncherScreen(service),
      )
    ) {
      Action.SWITCH_FROM_OVERLAY -> brailleScreenInput.switchToBrailleKeyboard()
      Action.ALREADY_OPEN -> true
      Action.SWITCH_TO_BRAILLE_KEYBOARD -> {
        switchToBrailleKeyboard(service, speak)
        true
      }
      Action.OPEN_LAUNCHER -> {
        if (!ensureEnabled(service, speak).isEmpty()) {
          brailleScreenInput.showApps()
        }
        true
      }
      Action.NO_KEYBOARD_OPEN -> {
        speak.accept(service.getString(R.string.braille_keyboard_no_keyboard_open))
        true
      }
    }

  /**
   * Ensures Karsa's braille keyboard is enabled (automatically on Android 13+) and switches the
   * active system IME to it persistently.
   */
  @JvmStatic
  fun switchToBrailleKeyboard(service: AccessibilityService, speak: Consumer<String>): Boolean {
    val imeId = ensureEnabled(service, speak)
    if (imeId.isEmpty()) return false
    if (
      Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
        !FeatureSupport.supportSwitchToInputMethod() ||
        !service.softKeyboardController.switchToInputMethod(imeId)
    ) {
      speak.accept(service.getString(R.string.switch_to_braille_keyboard_failure_msg))
      return false
    }
    return true
  }

  private fun ensureEnabled(service: AccessibilityService, speak: Consumer<String>): String {
    if (KeyboardUtils.isImeEnabled(service, Constants.BRAILLE_KEYBOARD)) {
      return KeyboardUtils.getImeId(service, Constants.BRAILLE_KEYBOARD, /* enabledOnly= */ true)
    }
    // Android 13+ lets an accessibility service enable its own IME without leaving the screen.
    if (
      FeatureSupport.supportEnableDisableIme() &&
        TalkBackForBrailleUtils.setBrailleKeyboardEnabled(service)
    ) {
      val id = KeyboardUtils.getImeId(service, Constants.BRAILLE_KEYBOARD, /* enabledOnly= */ false)
      if (id.isNotEmpty()) return id
    }
    speak.accept(service.getString(R.string.switch_to_braille_keyboard_failure_msg))
    if (!FeatureSupport.supportEnableDisableIme() && !ScreenMonitor.isDeviceLocked(service)) {
      runCatching {
          service.startActivity(
            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          )
        }
        .onFailure { LogUtils.w(TAG, "Failed to open input method settings: %s", it) }
    }
    return ""
  }

  @VisibleForTesting
  internal fun isLauncherScreen(service: AccessibilityService): Boolean {
    if (ScreenMonitor.isDeviceLocked(service)) return false
    val rootPackage = service.rootInActiveWindow?.packageName ?: return false
    return HomeScreenPages.isLauncherPackage(service, rootPackage) &&
      !SystemOverviewRedirect.isShowingSystemOverview(service)
  }
}
