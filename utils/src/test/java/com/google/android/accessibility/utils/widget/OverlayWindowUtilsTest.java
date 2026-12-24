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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class OverlayWindowUtilsTest {

  @Test
  public void safeAddUpdateRemove_handleNullAndPlatformExceptions() {
    Context context = RuntimeEnvironment.getApplication();
    View view = new View(context);
    LayoutParams params = new LayoutParams();
    params.type = LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;

    assertFalse(OverlayWindowUtils.safeAddView(null, view, params, context, "Test", "overlay"));
    assertFalse(OverlayWindowUtils.safeAddView(throwingWm(null), null, params, context, "Test", "overlay"));
    assertFalse(OverlayWindowUtils.safeAddView(throwingWm(null), view, null, context, "Test", "overlay"));

    RuntimeException[] failures = {
      new WindowManager.BadTokenException("token invalid"),
      new WindowManager.InvalidDisplayException("display gone"),
      new IllegalStateException("already added"),
      new IllegalArgumentException("not attached"),
    };
    for (RuntimeException failure : failures) {
      WindowManager wm = throwingWm(failure);
      assertFalse(OverlayWindowUtils.safeAddView(wm, view, params, context, "Test", "overlay"));
      assertFalse(OverlayWindowUtils.safeUpdateViewLayout(wm, view, params, "Test", "overlay"));
      OverlayWindowUtils.safeRemoveViewImmediate(wm, view, "Test", "overlay");
      OverlayWindowUtils.safeRemoveView(wm, view, "Test", "overlay");
    }
  }

  @Test
  public void safeDialogMethods_handleNullAndWindowExceptions() {
    Context context = RuntimeEnvironment.getApplication();
    OverlayWindowUtils.safeSetAccessibilityOverlayType(null);
    assertFalse(OverlayWindowUtils.safeShowDialog(null, context, "Test", "dialog"));
    OverlayWindowUtils.safeDismissDialog(null, "Test", "dialog");

    AlertDialog failingDialog =
        new AlertDialog(context) {
          @Override
          public void show() {
            throw new WindowManager.BadTokenException("gone");
          }

          @Override
          public void dismiss() {
            throw new IllegalArgumentException("not attached");
          }
        };
    OverlayWindowUtils.safeSetAccessibilityOverlayType(failingDialog);
    assertFalse(OverlayWindowUtils.safeShowDialog(failingDialog, context, "Test", "dialog"));
    OverlayWindowUtils.safeDismissDialog(failingDialog, "Test", "dialog");
  }

  @Test
  public void safeAddView_succeedsWhenWindowManagerAccepts() {
    Context context = RuntimeEnvironment.getApplication();
    AtomicReference<View> added = new AtomicReference<>();
    WindowManager wm =
        (WindowManager)
            Proxy.newProxyInstance(
                WindowManager.class.getClassLoader(),
                new Class<?>[] {WindowManager.class},
                (proxy, method, args) -> {
                  switch (method.getName()) {
                    case "addView" -> {
                      added.set((View) args[0]);
                      return null;
                    }
                    case "updateViewLayout", "removeView", "removeViewImmediate" -> {
                      return null;
                    }
                    case "getDefaultDisplay" -> {
                      return context.getSystemService(WindowManager.class).getDefaultDisplay();
                    }
                    default -> {
                      return null;
                    }
                  }
                });
    View view = new View(context);
    LayoutParams params = new LayoutParams();
    assertTrue(OverlayWindowUtils.safeAddView(wm, view, params, context, "Test", "overlay"));
    assertTrue(added.get() == view);
    assertTrue(OverlayWindowUtils.safeUpdateViewLayout(wm, view, params, "Test", "overlay"));
    assertTrue(Display.DEFAULT_DISPLAY == 0);
    assertTrue(params instanceof ViewGroup.LayoutParams);
  }

  private static WindowManager throwingWm(RuntimeException toThrow) {
    return (WindowManager)
        Proxy.newProxyInstance(
            WindowManager.class.getClassLoader(),
            new Class<?>[] {WindowManager.class},
            (proxy, method, args) -> {
              if (toThrow != null) {
                throw toThrow;
              }
              return null;
            });
  }
}
