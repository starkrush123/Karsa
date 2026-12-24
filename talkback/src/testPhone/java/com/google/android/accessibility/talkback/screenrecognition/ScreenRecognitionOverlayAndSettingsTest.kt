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

package com.google.android.accessibility.talkback.screenrecognition

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenRecognitionOverlayAndSettingsTest {

  private val context: Context
    get() = RuntimeEnvironment.getApplication()

  @Test
  fun perAppSettingsAndSliderStepsPersistProperly() {
    val prefs = context.getSharedPreferences("sr_test", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()

    assertFalse(ScreenRecognitionSettings.isEnabledForApp(prefs, "com.example.eq"))
    assertTrue(ScreenRecognitionSettings.toggleForApp(prefs, "com.example.eq"))
    assertTrue(ScreenRecognitionSettings.isEnabledForApp(prefs, "com.example.eq"))
    assertFalse(ScreenRecognitionSettings.toggleForApp(prefs, "com.example.eq"))

    assertEquals(ScreenRecognitionSettings.STEP_NORMAL, ScreenRecognitionSettings.sliderStep(prefs))
    assertEquals(ScreenRecognitionSettings.STEP_COARSE, ScreenRecognitionSettings.nextSliderStep(ScreenRecognitionSettings.STEP_NORMAL))
    assertEquals(ScreenRecognitionSettings.STEP_FINE, ScreenRecognitionSettings.nextSliderStep(ScreenRecognitionSettings.STEP_COARSE))
    assertEquals(ScreenRecognitionSettings.STEP_NORMAL, ScreenRecognitionSettings.nextSliderStep(ScreenRecognitionSettings.STEP_FINE))
  }

  @Test
  fun sliderDragVectorsMoveAlongCorrectAxis() {
    val verticalEq =
      VisualElement(
        id = 1,
        bounds = Rect(100, 200, 160, 600),
        role = VisualRole.SLIDER_VERTICAL,
        label = "60 Hz",
        valuePercent = 50f,
        thumbX = 130,
        thumbY = 400,
      )
    val up = ScreenRecognitionTouchBridge.computeSliderDrag(verticalEq, 10f)
    assertEquals(130f, up.startX, 0.1f)
    assertEquals(400f, up.startY, 0.1f)
    assertTrue("Increasing vertical EQ must drag up", up.endY < up.startY)

    val horiz =
      VisualElement(
        id = 2,
        bounds = Rect(100, 700, 500, 760),
        role = VisualRole.SLIDER_HORIZONTAL,
        label = "Volume",
        valuePercent = 50f,
        thumbX = 300,
        thumbY = 730,
      )
    val right = ScreenRecognitionTouchBridge.computeSliderDrag(horiz, 10f)
    assertTrue("Increasing horizontal slider must drag right", right.endX > right.startX)

    val knob =
      VisualElement(
        id = 3,
        bounds = Rect(200, 200, 300, 300),
        role = VisualRole.SLIDER_ROTARY,
        label = "Gain",
        valuePercent = 50f,
      )
    val knobUp = ScreenRecognitionTouchBridge.computeSliderDrag(knob, 10f)
    assertTrue("Increasing rotary knob must drag up", knobUp.endY < knobUp.startY)
  }

  @Test
  fun overlayNodePopulationAndHitTestingMapSeekBarAndSmallestBox() {
    val container = VisualElement(1, Rect(0, 0, 500, 500), VisualRole.BUTTON, "Card")
    val innerSlider =
      VisualElement(
        id = 2,
        bounds = Rect(80, 100, 140, 400),
        role = VisualRole.SLIDER_VERTICAL,
        label = "60 Hz",
        valueText = "+3 dB",
        valuePercent = 65f,
      )
    val elements = listOf(container, innerSlider)

    assertEquals(2, ScreenRecognitionOverlay.findVirtualViewAtScreen(elements, 110, 250))
    assertEquals(1, ScreenRecognitionOverlay.findVirtualViewAtScreen(elements, 450, 450))

    val node = AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain())
    ScreenRecognitionOverlay.populateNode(context, innerSlider, Rect(0, 0, 500, 900), "Normal", node)
    assertEquals("android.widget.SeekBar", node.className.toString())
    assertEquals("60 Hz", node.contentDescription.toString())
    assertTrue(node.isScrollable)
    assertEquals(65f, node.rangeInfo.current, 0.01f)
    assertTrue(node.stateDescription.toString().contains("+3 dB"))
  }

  @Test
  @Config(sdk = [29])
  fun screenRecognitionHiddenBelowAndroid11() {
    assertFalse(ScreenRecognitionController.isSupported())
  }
}
