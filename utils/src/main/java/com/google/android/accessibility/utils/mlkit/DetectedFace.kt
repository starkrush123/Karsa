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

package com.google.android.accessibility.utils.mlkit

/**
 * Snapshot of a face detected inside the `:mlkit` process.
 * Unknown probabilities are stored as `-1f` and absent tracking IDs as `-1`.
 */
data class DetectedFace(
  val left: Int,
  val top: Int,
  val right: Int,
  val bottom: Int,
  val trackingId: Int = -1,
  val headEulerAngleX: Float = 0f,
  val headEulerAngleY: Float = 0f,
  val headEulerAngleZ: Float = 0f,
  val leftEyeOpenProbability: Float = -1f,
  val rightEyeOpenProbability: Float = -1f,
  val smilingProbability: Float = -1f,
)
