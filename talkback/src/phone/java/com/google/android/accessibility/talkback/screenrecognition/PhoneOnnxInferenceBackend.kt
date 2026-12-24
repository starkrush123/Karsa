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

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.nio.FloatBuffer

/** Phone-flavor ONNX Runtime backend backed by CPU/XNNPACK inference. */
internal class PhoneOnnxInferenceBackend : OnnxInferenceBackend {
  override val isSupported: Boolean = true

  override fun openSession(modelFile: File, threads: Int): OnnxModelSession? {
    if (!modelFile.isFile) return null
    return try {
      val env = OrtEnvironment.getEnvironment()
      val options = OrtSession.SessionOptions()
      options.setIntraOpNumThreads(threads.coerceIn(1, 4))
      options.setInterOpNumThreads(1)
      options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
      try {
        options.addXnnpack(emptyMap())
      } catch (e: OrtException) {
        LogUtils.w(TAG, "XNNPACK unavailable, falling back to CPU EP: %s", e)
      } catch (e: LinkageError) {
        LogUtils.w(TAG, "XNNPACK link error, falling back to CPU EP: %s", e)
      }
      val session = env.createSession(modelFile.absolutePath, options)
      PhoneOnnxSession(env, session, options)
    } catch (e: Throwable) {
      LogUtils.e(TAG, "Failed to open ONNX model %s: %s", modelFile.name, e)
      null
    }
  }

  private class PhoneOnnxSession(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val options: OrtSession.SessionOptions,
  ) : OnnxModelSession {
    @Synchronized
    override fun runSingleInput(
      inputName: String,
      input: FloatArray,
      inputShape: LongArray,
    ): Map<String, OnnxOutput> {
      val actualInputName =
        if (session.inputNames.contains(inputName)) inputName
        else session.inputNames.firstOrNull() ?: inputName
      val buffer = FloatBuffer.wrap(input)
      OnnxTensor.createTensor(env, buffer, inputShape).use { tensor ->
        session.run(mapOf(actualInputName to tensor)).use { result ->
          val outputs = LinkedHashMap<String, OnnxOutput>(result.size())
          for (entry in result) {
            val value = entry.value as? OnnxTensor ?: continue
            val info = value.info
            val shape = info.shape ?: continue
            val floatBuf = value.floatBuffer ?: continue
            val copy = FloatArray(floatBuf.remaining())
            floatBuf.get(copy)
            outputs[entry.key] = OnnxOutput(copy, shape)
          }
          return outputs
        }
      }
    }

    @Synchronized
    override fun close() {
      try {
        session.close()
      } catch (_: Throwable) {}
      try {
        options.close()
      } catch (_: Throwable) {}
    }
  }

  companion object {
    private const val TAG = "PhoneOnnxBackend"
  }
}
