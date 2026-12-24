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

package com.google.android.accessibility.utils.widget;

import android.app.Dialog;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.view.Display;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import androidx.annotation.Nullable;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

/** Guards WindowManager overlay and dialog operations against token and display races. */
public final class OverlayWindowUtils {

  private OverlayWindowUtils() {}

  /** Adds {@code view} to {@code wm}, returning {@code false} if the platform rejects it. */
  public static boolean safeAddView(
      @Nullable WindowManager wm,
      @Nullable View view,
      @Nullable WindowManager.LayoutParams params,
      @Nullable Context context,
      String logTag,
      String label) {
    if (wm == null || view == null || params == null) {
      LogUtils.w(logTag, "Skipped adding %s overlay: missing WindowManager, view, or params.", label);
      return false;
    }
    try {
      wm.addView(view, params);
      return true;
    } catch (RuntimeException e) {
      // BadTokenException, InvalidDisplayException, or IllegalStateException during rebind.
      LogUtils.e(
          logTag,
          e,
          "Failed to add %s overlay (type=%d, sdk=%d, displayId=%d, interactive=%s).",
          label,
          params.type,
          Build.VERSION.SDK_INT,
          getDisplayId(context),
          isInteractive(context));
      return false;
    }
  }

  /** Updates layout params on {@code view}, ignoring detached or stale window errors. */
  public static boolean safeUpdateViewLayout(
      @Nullable WindowManager wm,
      @Nullable View view,
      @Nullable WindowManager.LayoutParams params,
      String logTag,
      String label) {
    if (wm == null || view == null || params == null) {
      return false;
    }
    try {
      wm.updateViewLayout(view, params);
      return true;
    } catch (RuntimeException e) {
      LogUtils.w(logTag, "Failed to update %s overlay layout: %s", label, e);
      return false;
    }
  }

  /** Removes {@code view} immediately, ignoring errors if it is already detached. */
  public static void safeRemoveViewImmediate(
      @Nullable WindowManager wm, @Nullable View view, String logTag, String label) {
    if (wm == null || view == null) {
      return;
    }
    try {
      wm.removeViewImmediate(view);
    } catch (RuntimeException e) {
      LogUtils.w(logTag, "Failed to remove %s overlay immediately: %s", label, e);
    }
  }

  /** Removes {@code view}, ignoring errors if it is already detached. */
  public static void safeRemoveView(
      @Nullable WindowManager wm, @Nullable View view, String logTag, String label) {
    if (wm == null || view == null) {
      return;
    }
    try {
      wm.removeView(view);
    } catch (RuntimeException e) {
      LogUtils.w(logTag, "Failed to remove %s overlay: %s", label, e);
    }
  }

  /** Sets {@link WindowManager.LayoutParams#TYPE_ACCESSIBILITY_OVERLAY} when the window exists. */
  public static void safeSetAccessibilityOverlayType(@Nullable Dialog dialog) {
    if (dialog == null) {
      return;
    }
    Window window = dialog.getWindow();
    if (window != null) {
      window.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
    }
  }

  /** Shows {@code dialog}, returning {@code false} if the window token or display is invalid. */
  public static boolean safeShowDialog(
      @Nullable Dialog dialog, @Nullable Context context, String logTag, String label) {
    if (dialog == null) {
      return false;
    }
    try {
      dialog.show();
      return true;
    } catch (RuntimeException e) {
      Window window = dialog.getWindow();
      int type = window != null ? window.getAttributes().type : -1;
      LogUtils.e(
          logTag,
          e,
          "Failed to show %s dialog (type=%d, sdk=%d, displayId=%d, interactive=%s).",
          label,
          type,
          Build.VERSION.SDK_INT,
          getDisplayId(context),
          isInteractive(context));
      return false;
    }
  }

  /** Dismisses {@code dialog}, ignoring errors if its window is already detached. */
  public static void safeDismissDialog(@Nullable Dialog dialog, String logTag, String label) {
    if (dialog == null) {
      return;
    }
    try {
      dialog.dismiss();
    } catch (RuntimeException e) {
      LogUtils.w(logTag, "Failed to dismiss %s dialog: %s", label, e);
    }
  }

  private static int getDisplayId(@Nullable Context context) {
    if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
      return Display.INVALID_DISPLAY;
    }
    try {
      Display display = context.getDisplay();
      return display != null ? display.getDisplayId() : Display.INVALID_DISPLAY;
    } catch (RuntimeException e) {
      // Non-UI contexts throw UnsupportedOperationException on Android 11+.
      return Display.INVALID_DISPLAY;
    }
  }

  private static String isInteractive(@Nullable Context context) {
    if (context == null) {
      return "unknown";
    }
    try {
      PowerManager powerManager = context.getSystemService(PowerManager.class);
      return powerManager != null ? String.valueOf(powerManager.isInteractive()) : "unknown";
    } catch (RuntimeException e) {
      return "unknown";
    }
  }
}
