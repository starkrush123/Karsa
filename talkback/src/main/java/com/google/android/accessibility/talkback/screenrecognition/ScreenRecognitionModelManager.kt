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
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles
import com.google.android.accessibility.talkback.actor.gemini.local.ModelServer
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Manages background downloads and SHA-256 verification for Screen Recognition ONNX models.
 * Keeps only [filesDir] and [prefs] rather than holding a [Context] reference.
 */
class ScreenRecognitionModelManager private constructor(context: Context) {

  sealed interface State {
    data object Idle : State

    data class Downloading(
      val model: ScreenRecognitionModel,
      val bytesDownloaded: Long,
      val totalBytes: Long,
    ) : State

    data class Failed(val model: ScreenRecognitionModel, val failure: ModelFiles.Failure) : State
  }

  private val filesDir: File = context.applicationContext.filesDir
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context.applicationContext)
  val store = ScreenRecognitionModelStore(File(filesDir, MODELS_DIR))
  private val main = Handler(Looper.getMainLooper())
  private val worker =
    Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "screen-rec-download").apply { isDaemon = true }
    }
  private val client =
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .followRedirects(true)
      .build()
  private val listeners = CopyOnWriteArraySet<() -> Unit>()
  private val cancelRequested = AtomicBoolean(false)

  @Volatile private var currentState: State = State.Idle
  @Volatile private var currentCall: okhttp3.Call? = null

  val state: State
    get() = currentState

  fun addListener(listener: () -> Unit) {
    listeners.add(listener)
  }

  fun removeListener(listener: () -> Unit) {
    listeners.remove(listener)
  }

  fun download(model: ScreenRecognitionModel) {
    if (currentState is State.Downloading) return
    cancelRequested.set(false)
    updateState(State.Downloading(model, 0L, model.displaySizeBytes))
    worker.execute { runDownload(model) }
  }

  fun cancel() {
    cancelRequested.set(true)
    currentCall?.cancel()
  }

  fun delete(model: ScreenRecognitionModel) {
    val stateNow = currentState
    if (stateNow is State.Downloading && stateNow.model == model) {
      cancel()
    }
    store.delete(model)
    if (stateNow is State.Failed && stateNow.model == model) {
      updateState(State.Idle)
    } else {
      notifyListeners()
    }
  }

  private fun runDownload(model: ScreenRecognitionModel) {
    if (!store.ensureDir()) {
      updateState(State.Failed(model, ModelFiles.Failure.STORAGE))
      return
    }
    val requiredFree = model.displaySizeBytes + FREE_SPACE_MARGIN_BYTES
    val available =
      try {
        StatFs(filesDir.absolutePath).availableBytes
      } catch (_: RuntimeException) {
        Long.MAX_VALUE
      }
    if (available < requiredFree) {
      updateState(State.Failed(model, ModelFiles.Failure.LOW_SPACE))
      return
    }

    val companionFailure = downloadCompanionIfNeeded(model)
    if (companionFailure != null) {
      if (cancelRequested.get()) updateState(State.Idle)
      else updateState(State.Failed(model, companionFailure))
      return
    }

    val target = store.file(model)
    val part = ModelFiles.partFile(target)
    val url = ModelServer.url(prefs, model.url)
    val failure = downloadFile(url, part, model)
    if (cancelRequested.get()) {
      part.delete()
      updateState(State.Idle)
      return
    }
    if (failure != null) {
      updateState(State.Failed(model, failure))
      return
    }
    val installFailure = store.verifyAndInstallModel(part, model)
    if (installFailure != null) {
      LogUtils.e(TAG, "Failed to verify %s: %s", model.id, installFailure)
      updateState(State.Failed(model, installFailure))
      return
    }
    updateState(State.Idle)
  }

  private fun downloadCompanionIfNeeded(model: ScreenRecognitionModel): ModelFiles.Failure? {
    val companionUrl = model.companionUrl ?: return null
    val companionTarget = store.companionFile(model) ?: return null
    if (companionTarget.isFile && companionTarget.length() > 0L) return null
    val part = ModelFiles.partFile(companionTarget)
    val url = ModelServer.url(prefs, companionUrl)
    val request = Request.Builder().url(url).build()
    val call = client.newCall(request)
    currentCall = call
    return try {
      call.execute().use { response ->
        if (!response.isSuccessful) return ModelFiles.Failure.HTTP
        val body = response.body ?: return ModelFiles.Failure.NETWORK
        part.outputStream().use { out -> body.byteStream().copyTo(out) }
      }
      if (cancelRequested.get()) {
        part.delete()
        return ModelFiles.Failure.NETWORK
      }
      ModelFiles.moveIntoPlace(part, companionTarget)
    } catch (_: IOException) {
      part.delete()
      ModelFiles.Failure.NETWORK
    } finally {
      currentCall = null
    }
  }

  private fun downloadFile(
    url: String,
    part: File,
    model: ScreenRecognitionModel,
  ): ModelFiles.Failure? {
    val request = Request.Builder().url(url).build()
    val call = client.newCall(request)
    currentCall = call
    return try {
      call.execute().use { response ->
        if (!response.isSuccessful) return ModelFiles.Failure.HTTP
        val body = response.body ?: return ModelFiles.Failure.NETWORK
        val contentLength = body.contentLength().takeIf { it > 0 } ?: model.displaySizeBytes
        val buffer = ByteArray(BUFFER_BYTES)
        var downloaded = 0L
        var lastReported = 0L
        body.byteStream().use { input ->
          part.outputStream().use { output ->
            while (!cancelRequested.get()) {
              val read = input.read(buffer)
              if (read < 0) break
              output.write(buffer, 0, read)
              downloaded += read
              if (downloaded - lastReported >= PROGRESS_STEP_BYTES) {
                lastReported = downloaded
                updateState(State.Downloading(model, downloaded, contentLength))
              }
            }
          }
        }
        if (cancelRequested.get()) return ModelFiles.Failure.NETWORK
        updateState(State.Downloading(model, downloaded, contentLength))
      }
      null
    } catch (_: IOException) {
      part.delete()
      ModelFiles.Failure.NETWORK
    } finally {
      currentCall = null
    }
  }

  private fun updateState(next: State) {
    currentState = next
    notifyListeners()
  }

  private fun notifyListeners() {
    main.post {
      for (listener in listeners) {
        listener()
      }
    }
  }

  companion object {
    private const val TAG = "ScreenRecModelMgr"
    private const val MODELS_DIR = "screen_recognition_models"
    private const val BUFFER_BYTES = 32 * 1024
    private const val PROGRESS_STEP_BYTES = 256 * 1024L
    private const val FREE_SPACE_MARGIN_BYTES = 32 * 1024 * 1024L

    @Volatile private var instance: ScreenRecognitionModelManager? = null

    @JvmStatic
    fun get(context: Context): ScreenRecognitionModelManager =
      instance
        ?: synchronized(this) {
          instance ?: ScreenRecognitionModelManager(context).also { instance = it }
        }
  }
}
