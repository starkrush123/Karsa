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

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages on-demand download, verification, and lifecycle of the MediaPipe EfficientDet-Lite0
 * int8 object detection model (~4.6 MB). After download, object detection works fully offline.
 */
internal object ObjectModelManager {
  private const val TAG = "ObjectModelManager"
  const val MODEL_FILENAME = "efficientdet_lite0_int8.tflite"
  const val MODEL_URL =
    "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite"
  const val EXPECTED_SHA256 =
    "0720bf247bd76e6594ea28fa9c6f7c5242be774818997dbbeffc4da460c723bb"
  const val APPROX_SIZE_BYTES = 4_602_795L

  private val client by lazy {
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .build()
  }

  private val downloading = AtomicBoolean(false)
  @Volatile private var activeCall: Call? = null

  fun modelFile(context: Context): File =
    File(File(context.filesDir, "karsa_camera/models"), MODEL_FILENAME)

  fun isDownloaded(context: Context): Boolean {
    val file = modelFile(context)
    return file.isFile && file.length() > 1_000_000L
  }

  fun deleteModel(context: Context): Boolean {
    cancelDownload()
    return modelFile(context).delete()
  }

  fun cancelDownload() {
    activeCall?.cancel()
    activeCall = null
    downloading.set(false)
  }

  fun isDownloading(): Boolean = downloading.get()

  /** Downloads and SHA-256 verifies the model on a background thread. */
  fun download(
    context: Context,
    onProgress: (percent: Int) -> Unit,
    onResult: (Result<File>) -> Unit,
  ) {
    if (!downloading.compareAndSet(false, true)) return
    val target = modelFile(context)
    val part = File(target.parentFile, "$MODEL_FILENAME.part")
    Thread(
      {
        try {
          target.parentFile?.mkdirs()
          val request = Request.Builder().url(MODEL_URL).build()
          val call = client.newCall(request)
          activeCall = call
          call.execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty response body")
            val total = if (body.contentLength() > 0) body.contentLength() else APPROX_SIZE_BYTES
            val digest = MessageDigest.getInstance("SHA-256")
            var readTotal = 0L
            var lastPercent = -1
            body.byteStream().use { input ->
              FileOutputStream(part).use { out ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                  val n = input.read(buffer)
                  if (n <= 0) break
                  out.write(buffer, 0, n)
                  digest.update(buffer, 0, n)
                  readTotal += n
                  val pct = ((readTotal * 100L) / total).toInt().coerceIn(0, 100)
                  if (pct != lastPercent) {
                    lastPercent = pct
                    onProgress(pct)
                  }
                }
              }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualHash.equals(EXPECTED_SHA256, ignoreCase = true)) {
              part.delete()
              throw IOException("Checksum mismatch")
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
              part.copyTo(target, overwrite = true)
              part.delete()
            }
          }
          onResult(Result.success(target))
        } catch (e: Exception) {
          part.delete()
          Log.w(TAG, "Object model download failed: ${e.message}")
          onResult(Result.failure(e))
        } finally {
          activeCall = null
          downloading.set(false)
        }
      },
      "karsa-camera-model-dl",
    ).start()
  }
}

/** Thin wrapper around MediaPipe [ObjectDetector] loaded from the downloaded `.tflite` file. */
internal class OnDeviceObjectDetector(private val context: Context) {
  private var detector: ObjectDetector? = null
  private var lastError: String? = null

  fun isReady(): Boolean = detector != null

  @Synchronized
  fun lastErrorMessage(): String? = lastError

  @Synchronized
  fun ensureLoaded(): Boolean {
    if (detector != null) return true
    if (lastError != null) return false
    if (!ObjectModelManager.isDownloaded(context)) return false
    val file = ObjectModelManager.modelFile(context)
    return try {
      val mapped =
        FileInputStream(file).channel.use { channel ->
          channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size())
        }
      val baseOptions = BaseOptions.builder().setModelAssetBuffer(mapped).build()
      val options =
        ObjectDetector.ObjectDetectorOptions.builder()
          .setBaseOptions(baseOptions)
          .setRunningMode(RunningMode.IMAGE)
          .setScoreThreshold(0.40f)
          .setMaxResults(8)
          .build()
      detector = ObjectDetector.createFromOptions(context, options)
      lastError = null
      true
    } catch (e: Throwable) {
      lastError = "${e.javaClass.simpleName}: ${e.message.orEmpty()}"
      Log.w(TAG, "Object detector init failed: $lastError")
      false
    }
  }

  /** Detects COCO objects in an upright [bitmap]. Safe to call on a background worker thread. */
  @Synchronized
  fun detect(bitmap: Bitmap): List<DetectedObjectBox> {
    val active = detector ?: return emptyList()
    return try {
      val mpImage = BitmapImageBuilder(bitmap).build()
      val result = active.detect(mpImage)
      result.detections().mapNotNull { det ->
        val top = det.categories().maxByOrNull { it.score() } ?: return@mapNotNull null
        val box = det.boundingBox()
        DetectedObjectBox(
          label = top.categoryName().orEmpty(),
          score = top.score(),
          left = box.left.toInt(),
          top = box.top.toInt(),
          right = box.right.toInt(),
          bottom = box.bottom.toInt(),
        )
      }
    } catch (e: Throwable) {
      Log.w(TAG, "Object detection failed: ${e.javaClass.simpleName}")
      emptyList()
    }
  }

  @Synchronized
  fun resetFailure() {
    lastError = null
  }

  @Synchronized
  fun close() {
    try {
      detector?.close()
    } catch (_: Throwable) {
    }
    detector = null
  }

  private companion object {
    const val TAG = "OnDeviceObjectDetector"
  }
}
