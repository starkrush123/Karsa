package com.google.android.accessibility.talkback.braille;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityService.SoftKeyboardController;
import android.annotation.SuppressLint;
import android.text.TextUtils;
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.KeyboardUtils;
import com.google.errorprone.annotations.CanIgnoreReturnValue;

/** Utility class for TalkBack functions related to braille functions interaction. */
public class TalkBackForBrailleUtils {

  /** TalkBack provides the ability to enable BrailleIme. */
  @CanIgnoreReturnValue
  @SuppressLint("NewApi")
  public static boolean setBrailleKeyboardEnabled(AccessibilityService service) {
    if (service != null && FeatureSupport.supportEnableDisableIme()) {
      String imeId =
          KeyboardUtils.getImeId(
              service,
              AccessibilityServiceCompatUtils.Constants.BRAILLE_KEYBOARD,
              /* enabledOnly= */ false);
      if (TextUtils.isEmpty(imeId)) {
        return false;
      }
      return service.getSoftKeyboardController().setInputMethodEnabled(imeId, /* enabled= */ true)
          == SoftKeyboardController.ENABLE_IME_SUCCESS;
    }
    return false;
  }
}
