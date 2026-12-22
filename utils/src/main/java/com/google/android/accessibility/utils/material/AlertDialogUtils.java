package com.google.android.accessibility.utils.material;

import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.errorprone.annotations.CanIgnoreReturnValue;

/** An utils that handles alert dialog's operation. */
public class AlertDialogUtils {

  public static final String TAG = "DialogUtils";

  @CanIgnoreReturnValue
  public static boolean safeShow(A11yAlertDialogWrapper dialogWrapper) {
    if (dialogWrapper == null) {
      return false;
    }
    try {
      dialogWrapper.show();
    } catch (RuntimeException e) {
      // Covers BadTokenException, InvalidDisplayException, and OEM overlay rejections.
      LogUtils.e(TAG, e, "Dialog could not be shown.");
      return false;
    }
    return true;
  }

  private AlertDialogUtils() {}
}
