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

import java.io.Closeable
import java.io.File

/** Raw float tensors returned by an ONNX session run. */
class OnnxOutput(val values: FloatArray, val shape: LongArray)

/** Abstraction over ONNX Runtime so wear builds compile without pulling in native ONNX libs. */
interface OnnxModelSession : Closeable {
  /** Runs the loaded model with a single NCHW float32 input tensor and returns named outputs. */
  fun runSingleInput(
    inputName: String,
    input: FloatArray,
    inputShape: LongArray,
  ): Map<String, OnnxOutput>
}

interface OnnxInferenceBackend {
  val isSupported: Boolean

  fun openSession(modelFile: File, threads: Int): OnnxModelSession?
}

/** Provides the flavor-specific ONNX Runtime backend (real on phone, stub on wear). */
object OnnxInferenceBackendFactory {
  fun create(): OnnxInferenceBackend = PhoneOnnxInferenceBackend()
}
