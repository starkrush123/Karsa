/*
 * Copyright 2026 Backtalk contributors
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

package com.google.android.accessibility.talkback.soundthemes

import com.google.android.accessibility.talkback.directtouch.FakeSharedPreferences
import com.google.android.accessibility.utils.output.FeedbackController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialAudioTest {
  private val prefs = FakeSharedPreferences()

  @Test
  fun offByDefaultAndFull3dWhenEnabled() {
    assertFalse(SpatialAudio.isEnabled(prefs))
    assertEquals(FeedbackController.SPATIAL_OFF, SpatialAudio.spatialMode(prefs))
    prefs.edit().putBoolean(SpatialAudio.PREF_3D, true).apply()
    assertTrue(SpatialAudio.isEnabled(prefs))
    assertEquals(FeedbackController.SPATIAL_3D, SpatialAudio.spatialMode(prefs))
    prefs.edit().putBoolean(SpatialAudio.PREF_3D, false).apply()
    assertEquals(FeedbackController.SPATIAL_OFF, SpatialAudio.spatialMode(prefs))
  }

  @Test
  fun migrateDefaultOffForcesOffOnceAndPreservesLaterManualEnable() {
    prefs.edit().putString(SpatialAudio.LEGACY_PREF_3D, "always").apply()
    SpatialAudio.migrateDefaultOff(prefs)
    assertFalse(prefs.contains(SpatialAudio.LEGACY_PREF_3D))
    assertFalse(SpatialAudio.isEnabled(prefs))
    assertTrue(prefs.getBoolean(SpatialAudio.PREF_3D_MIGRATED_OFF, false))
    assertEquals(FeedbackController.SPATIAL_OFF, SpatialAudio.spatialMode(prefs))

    prefs.edit().putBoolean(SpatialAudio.PREF_3D, true).apply()
    SpatialAudio.migrateDefaultOff(prefs)
    assertTrue(SpatialAudio.isEnabled(prefs))
    assertEquals(FeedbackController.SPATIAL_3D, SpatialAudio.spatialMode(prefs))
  }
}
