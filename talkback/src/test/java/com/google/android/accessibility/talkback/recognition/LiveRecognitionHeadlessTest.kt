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

package com.google.android.accessibility.talkback.recognition

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.view.ContextThemeWrapper
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.search.SettingsIndex
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveRecognitionHeadlessTest {

  @Test
  fun headlessPreferenceDefaultsToFalseAndSettingsFragmentIsIndexed() {
    val app = RuntimeEnvironment.getApplication()
    val prefs = SharedPreferencesUtils.getSharedPreferences(app)
    prefs.edit(commit = true) { clear() }
    assertFalse(LiveRecognition.isHeadless(prefs))

    shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA, true)
    shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_FLASH, true)
    FormFactorUtils.initialize(app)
    val themed: Context = ContextThemeWrapper(app, R.style.TalkBackSettings)
    val keys = SettingsIndex.build(themed).mapNotNull { it.key }.toSet()
    assertTrue(LiveRecognition.HEADLESS_PREF in keys)
    assertTrue(LiveRecognition.POINT_DIRECTION_PREF in keys)
    assertTrue(LiveRecognition.QUESTION_PREF in keys)
    assertTrue(LiveRecognitionSettingsFragment.KEY_OPEN in keys)
    assertTrue(LiveTorch.AUTO_PREF in keys)
  }

  @Test
  fun enginePlaysStartedAndStoppedSoundsOnActiveTransitions() {
    val app = RuntimeEnvironment.getApplication()
    val sensorManager = app.getSystemService(SensorManager::class.java)
    shadowOf(sensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_LIGHT))
    val played = mutableListOf<Int>()
    val owner =
      object : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
      }
    val engine =
      LiveRecognitionEngine(
        context = app,
        lifecycleOwner = owner,
        surfaceProvider = null,
        callbacks =
          object : LiveRecognitionEngine.Callbacks {
            override fun isRunningAllowed(): Boolean = true
            override fun onPlaySound(resId: Int) {
              played += resId
            }
            override fun onSpeak(text: String, interrupt: Boolean) {}
          },
      )

    // Use LIGHT mode so the test transitions active state without binding a physical camera.
    engine.toggle(RecognitionMode.LIGHT)
    assertTrue(engine.isActive())
    assertEquals(listOf(R.raw.live_recognition_started), played)
    engine.stopRecognition()
    assertEquals(
      listOf(R.raw.live_recognition_started, R.raw.live_recognition_stopped),
      played,
    )
    engine.close()
  }
}
