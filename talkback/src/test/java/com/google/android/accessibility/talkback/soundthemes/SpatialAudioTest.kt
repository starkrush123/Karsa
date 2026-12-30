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
import org.junit.Test

class SpatialAudioTest {
  private val prefs = FakeSharedPreferences()

  @Test
  fun threeDWithHeadphonesByDefault() {
    assertEquals(
      FeedbackController.SPATIAL_3D_WITH_HEADPHONES,
      SpatialAudio.spatialMode(prefs),
    )
    prefs.edit().putString(SpatialAudio.PREF_3D, SpatialAudio.VALUE_3D_ALWAYS).apply()
    assertEquals(FeedbackController.SPATIAL_3D, SpatialAudio.spatialMode(prefs))
    prefs.edit().putString(SpatialAudio.PREF_3D, SpatialAudio.VALUE_3D_NEVER).apply()
    assertEquals(FeedbackController.SPATIAL_STEREO, SpatialAudio.spatialMode(prefs))
    prefs
      .edit()
      .putString(SpatialAudio.PREF_3D, SpatialAudio.VALUE_3D_WITH_HEADPHONES_CENTRED)
      .apply()
    assertEquals(
      FeedbackController.SPATIAL_3D_WITH_HEADPHONES_CENTRED,
      SpatialAudio.spatialMode(prefs),
    )
  }
}
