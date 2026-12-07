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

package com.google.android.accessibility.talkback.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.PowerManager;
import android.provider.Settings;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline.FeedbackReturner;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.contextmenu.ListMenuManager;
import com.google.android.accessibility.talkback.status.StatusReader;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.ServiceStateListener;
import com.google.android.accessibility.utils.monitor.DisplayMonitor;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class ScreenSoundRingerModeTest {
  private TalkBackService service;
  private TalkBackService previousService;
  private FormFactorUtils previousFormFactor;
  private boolean previousWatchFeature;
  private RingerModeAndScreenMonitor monitor;
  private final List<Feedback> feedbacks = new ArrayList<>();

  @Before
  public void setUp() {
    previousService = TalkBackService.getInstance();
    previousFormFactor = ReflectionHelpers.getStaticField(FormFactorUtils.class, "instance");
    service = Robolectric.buildService(TalkBackService.class).get();
    previousWatchFeature = service.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
    shadowOf(service.getPackageManager()).setSystemFeature(PackageManager.FEATURE_WATCH, false);
    FormFactorUtils.initialize(service);
    ReflectionHelpers.setStaticField(TalkBackService.class, "instance", service);
    ReflectionHelpers.setField(service, "serviceState", ServiceStateListener.SERVICE_STATE_ACTIVE);
    Settings.Secure.putInt(service.getContentResolver(), Settings.Secure.DEVICE_PROVISIONED, 1);
    PowerManager power = (PowerManager) service.getSystemService(Context.POWER_SERVICE);
    shadowOf(power).setIsInteractive(true);

    FeedbackReturner pipeline =
        feedback -> {
          feedbacks.add(feedback);
          return true;
        };
    ListMenuManager menus =
        new ListMenuManager(service, pipeline, new ActorState(null), null, null, null);
    monitor =
        new RingerModeAndScreenMonitor(
            menus,
            pipeline,
            new CallStateMonitor(service),
            new DisplayMonitor(service),
            new StatusReader(service, new BatteryMonitor(service)),
            service);
    ReflectionHelpers.setField(monitor, "monitoring", true);
  }

  @After
  public void tearDown() {
    if (monitor != null) {
      ExecutorService executor = ReflectionHelpers.getField(monitor, "executor");
      executor.shutdownNow();
    }
    ReflectionHelpers.setStaticField(TalkBackService.class, "instance", previousService);
    shadowOf(service.getPackageManager())
        .setSystemFeature(PackageManager.FEATURE_WATCH, previousWatchFeature);
    ReflectionHelpers.setStaticField(FormFactorUtils.class, "instance", previousFormFactor);
  }

  @Test
  public void screenOnSoundPlaysInVibrateAndSilentModes() {
    for (int mode : new int[] {AudioManager.RINGER_MODE_VIBRATE, AudioManager.RINGER_MODE_SILENT}) {
      feedbacks.clear();
      ReflectionHelpers.setField(monitor, "ringerMode", mode);
      assertEquals(1.0f, monitor.screenSoundVolume(), 0.001f);

      monitor.onReceiveIntent(new Intent(Intent.ACTION_SCREEN_ON));

      boolean playedScreenOn =
          feedbacks.stream()
              .flatMap(f -> f.failovers().stream())
              .anyMatch(
                  part ->
                      part.sound() != null && part.sound().resourceId() == R.raw.screen_on);
      assertTrue("Expected screen_on sound for ringerMode=" + mode, playedScreenOn);
    }
  }
}
