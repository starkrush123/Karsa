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

package com.google.android.accessibility.talkback.shizuku

import android.os.Build
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class ArtProfileOptimizerTest {

  @Test
  @Config(sdk = [Build.VERSION_CODES.O_MR1])
  fun unsupportedBelowAndroid9() {
    val context = RuntimeEnvironment.getApplication()
    assertFalse(ArtProfileOptimizer.isSupported(context))
    assertFalse(ArtProfileOptimizer.shouldAutoCompile(context))
  }

  @Test
  @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
  fun supportedOnAndroid9PlusInFullBuildAndTracksCompiledBuild() {
    val context = RuntimeEnvironment.getApplication()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().remove("art_profile_compiled_commit_count").commit()

    assertTrue(ArtProfileOptimizer.isSupported(context))
    assertFalse(ArtProfileOptimizer.isCompiledForCurrentBuild(context))

    prefs.edit().putInt("art_profile_compiled_commit_count", BuildConfig.COMMIT_COUNT).commit()
    assertTrue(ArtProfileOptimizer.isCompiledForCurrentBuild(context))
    assertFalse(ArtProfileOptimizer.shouldAutoCompile(context))
  }
}
