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

package com.google.android.accessibility.talkback.camera

import com.google.android.accessibility.utils.mlkit.DetectedFace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidedFramingEngineTest {
  @Test
  fun singleCenteredFaceReady() {
    val face = DetectedFace(left = 200, top = 160, right = 440, bottom = 360, headEulerAngleY = 2f, leftEyeOpenProbability = 0.9f, rightEyeOpenProbability = 0.9f)
    val fb = GuidedFramingEngine.evaluateFaces(listOf(face), 640, 640, isFrontCamera = false, hasUltraWide = false, checkEyesAndPose = true)
    assertTrue(fb.readyToCapture)
    assertEquals(GuidedAction.READY, fb.action)
    assertEquals(1, fb.subjectCount)
  }

  @Test
  fun frontCameraFlipsHorizontalGuidance() {
    // Raw box on left edge of front sensor appears mirrored on user's right side.
    val face = DetectedFace(left = 5, top = 180, right = 180, bottom = 360, leftEyeOpenProbability = 0.9f, rightEyeOpenProbability = 0.9f)
    val fb = GuidedFramingEngine.evaluateFaces(listOf(face), 640, 640, isFrontCamera = true, hasUltraWide = false, checkEyesAndPose = true)
    assertEquals(GuidedAction.MOVE_RIGHT, fb.action)
  }

  @Test
  fun crowdedGroupSuggestsUltraWideWhenAvailable() {
    val faces = listOf(
      DetectedFace(left = 10, top = 200, right = 250, bottom = 420),
      DetectedFace(left = 380, top = 200, right = 630, bottom = 420),
    )
    val fb = GuidedFramingEngine.evaluateFaces(faces, 640, 640, isFrontCamera = false, hasUltraWide = true, checkEyesAndPose = false)
    assertEquals(GuidedAction.SWITCH_ULTRAWIDE, fb.action)
    assertTrue(fb.suggestUltraWide)
    assertEquals(2, fb.subjectCount)
  }

  @Test
  fun closedEyesBlockAutoCaptureWhenEnabled() {
    val face = DetectedFace(left = 200, top = 160, right = 440, bottom = 360, leftEyeOpenProbability = 0.1f, rightEyeOpenProbability = 0.9f)
    val fb = GuidedFramingEngine.evaluateFaces(listOf(face), 640, 640, isFrontCamera = false, hasUltraWide = false, checkEyesAndPose = true)
    assertFalse(fb.readyToCapture)
    assertEquals(GuidedAction.OPEN_EYES, fb.action)
  }

  @Test
  fun objectTargetFiltersToRequestedLabel() {
    val objects = listOf(
      DetectedObjectBox("chair", 0.9f, 100, 100, 540, 540),
      DetectedObjectBox("cup", 0.8f, 220, 220, 420, 420),
    )
    val fb = GuidedFramingEngine.evaluateObjects(objects, 640, 640, targetLabel = "cup")
    assertEquals("cup", fb.subjectLabel)
    assertTrue(fb.readyToCapture)
  }

  @Test
  fun frontCameraFlipsObjectHorizontalGuidance() {
    val objects = listOf(DetectedObjectBox("cup", 0.9f, 5, 180, 220, 420))
    val fb = GuidedFramingEngine.evaluateObjects(objects, 640, 640, isFrontCamera = true)
    assertEquals(GuidedAction.MOVE_RIGHT, fb.action)
  }

  @Test
  fun countdownTriggersAfterThreeSeconds() {
    val controller = FramingSessionController()
    val ready = FramingFeedback(GuidedAction.READY, 1f, true, 1)
    val t0 = controller.update(ready, phoneMoving = false, autoCaptureMode = AutoCaptureMode.COUNTDOWN, nowMs = 1000L)
    assertEquals(3, t0.countdownValue)
    val t2 = controller.update(ready, phoneMoving = false, autoCaptureMode = AutoCaptureMode.COUNTDOWN, nowMs = 2100L)
    assertEquals(2, t2.countdownValue)
    val t1 = controller.update(ready, phoneMoving = false, autoCaptureMode = AutoCaptureMode.COUNTDOWN, nowMs = 3100L)
    assertEquals(1, t1.countdownValue)
    val fire = controller.update(ready, phoneMoving = false, autoCaptureMode = AutoCaptureMode.COUNTDOWN, nowMs = 4100L)
    assertTrue(fire.triggerCapture)
  }
}
