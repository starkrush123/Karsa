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

import android.graphics.Rect
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenRecognitionOverlayTest {

  private fun actionIds(el: VisualElement): Set<Int> {
    val context = RuntimeEnvironment.getApplication()
    val node = AccessibilityNodeInfoCompat.obtain()
    ScreenRecognitionOverlay.populateNode(
      context = context,
      el = el,
      overlayBounds = Rect(0, 0, 1080, 2400),
      stepLabel = "Normal",
      node = node,
    )
    return node.actionList.map { it.id }.toSet()
  }

  @Test
  fun nonSliderElementsExposeClickAndLongClickActions() {
    for (role in listOf(VisualRole.TEXT, VisualRole.IMAGE, VisualRole.BUTTON)) {
      val el =
        VisualElement(
          id = 1,
          bounds = Rect(10, 20, 200, 100),
          role = role,
          label = "Item",
        )
      val actions = actionIds(el)
      assertTrue("$role should expose ACTION_CLICK", AccessibilityActionCompat.ACTION_CLICK.id in actions)
      assertTrue("$role should expose ACTION_LONG_CLICK", AccessibilityActionCompat.ACTION_LONG_CLICK.id in actions)
    }
  }

  @Test
  fun sliderExposesClickAndScrollWithoutLongClick() {
    val slider =
      VisualElement(
        id = 2,
        bounds = Rect(50, 100, 500, 140),
        role = VisualRole.SLIDER_HORIZONTAL,
        label = "Volume",
        valuePercent = 50f,
      )
    val actions = actionIds(slider)
    assertTrue(AccessibilityActionCompat.ACTION_CLICK.id in actions)
    assertTrue(AccessibilityActionCompat.ACTION_SCROLL_FORWARD.id in actions)
    assertFalse(AccessibilityActionCompat.ACTION_LONG_CLICK.id in actions)
  }
}
