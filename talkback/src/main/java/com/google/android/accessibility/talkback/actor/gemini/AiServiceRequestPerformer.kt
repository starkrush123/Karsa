/*
 * Copyright 2026 Backtalk contributors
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

package com.google.android.accessibility.talkback.actor.gemini

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.android.volley.DefaultRetryPolicy
import com.android.volley.Request
import com.android.volley.RequestQueue
import com.android.volley.toolbox.JsonObjectRequest
import com.google.android.accessibility.talkback.actor.gemini.GeminiRestRequestPerformer.GeminiRestResponseCallback
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONException
import org.json.JSONObject

/** Sends Gemini requests to the [AiService] the user set up for [use], as chat requests. */
internal class AiServiceRequestPerformer
@JvmOverloads
constructor(
  context: Context,
  private val retryWhenBusy: Boolean = true,
  private val queueOverride: RequestQueue? = null,
  private val use: AiUse = AiUse.GENERAL,
  private val streamTransport: StreamTransport? =
    if (queueOverride == null) {
      StreamTransport { url, apiKey, body, wantsJson, stream, timeoutMs, listener ->
        OnlineAiHttpClient.streamChat(url, apiKey, body, wantsJson, stream, timeoutMs, listener)
      }
    } else {
      null
    },
) {
  fun interface StreamTransport {
    fun stream(
      url: String,
      apiKey: String,
      body: JSONObject,
      wantsJson: Boolean,
      stream: Boolean,
      timeoutMs: Int,
      listener: OnlineAiHttpClient.StreamListener,
    ): OnlineAiHttpClient.Cancellable
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private val retryToken = Any()
  private val requestTag = Any()
  private val cancelGeneration = AtomicLong()
  private val retryGeneration = AtomicLong()
  private val activeCall = AtomicReference<OnlineAiHttpClient.Cancellable?>()

  /**
   * Reports a failure found before sending, after [performRequest] returns, as Volley reports its
   * failures. The caller starts the progress tone after the request is made, so a failure reported
   * during the call would stop the tone before it starts.
   */
  private fun failLater(callback: GeminiRestResponseCallback, failure: GeminiFailure, gen: Long) {
    mainHandler.postAtTime(
      { if (gen == cancelGeneration.get()) callback.onFailure(failure) },
      retryToken,
      SystemClock.uptimeMillis(),
    )
  }

  fun performRequest(
    address: String,
    model: String,
    apiKey: String,
    geminiRequest: JSONObject,
    callback: GeminiRestResponseCallback,
  ) {
    val gen = cancelGeneration.get()
    val retryGen = retryGeneration.get()
    if (!AiService.isValidAddress(address)) {
      failLater(callback, GeminiFailure.other("The AI service address must start with https"), gen)
      return
    }
    val wantsJson = AiService.wantsJson(geminiRequest)
    val endpointKey = endpointKey(address, model)
    val shouldStream =
      streamTransport != null && !wantsJson && !endpointsWithoutStreaming.contains(endpointKey)
    val chatRequest =
      try {
        AiService.toChatRequest(geminiRequest, model, stream = shouldStream)
      } catch (e: JSONException) {
        failLater(callback, GeminiFailure.other("Could not make the request: $e"), gen)
        return
      }
    send(
      address,
      model,
      apiKey,
      chatRequest,
      wantsJson,
      shouldStream,
      callback,
      0,
      SystemClock.uptimeMillis(),
      gen,
      retryGen,
    )
  }

  private fun send(
    address: String,
    model: String,
    apiKey: String,
    chatRequest: JSONObject,
    wantsJson: Boolean,
    streaming: Boolean,
    callback: GeminiRestResponseCallback,
    round: Int,
    firstAt: Long,
    gen: Long,
    retryGen: Long,
  ) {
    if (gen != cancelGeneration.get()) return
    val attemptTimeoutMs =
      if (round == 0) {
        TIMEOUT_MS
      } else {
        val elapsedMs = maxOf(0L, SystemClock.uptimeMillis() - firstAt)
        maxOf(1_000, minOf(TIMEOUT_MS, (MAX_RETRY_TOTAL_MS - elapsedMs).toInt()))
      }
    val transport = streamTransport
    if (transport != null) {
      activeCall.getAndSet(null)?.cancel()
      val call =
        transport.stream(
          AiService.chatUrl(address),
          apiKey,
          chatRequest,
          wantsJson,
          streaming,
          attemptTimeoutMs,
          object : OnlineAiHttpClient.StreamListener {
            override fun onChunk(delta: String) {
              mainHandler.post {
                if (gen == cancelGeneration.get()) {
                  callback.onChunk(delta)
                }
              }
            }

            override fun onComplete(response: DataFieldUtils.GeminiResponse) {
              mainHandler.post {
                if (gen == cancelGeneration.get()) {
                  callback.onResponse(response)
                }
              }
            }

            override fun onFailure(
              failure: GeminiFailure,
              headers: Map<String, String>?,
              emittedAnyChunk: Boolean,
            ) {
              mainHandler.post {
                if (gen == cancelGeneration.get()) {
                  handleFailure(
                    address,
                    model,
                    apiKey,
                    chatRequest,
                    wantsJson,
                    streaming,
                    failure,
                    headers,
                    emittedAnyChunk,
                    callback,
                    round,
                    firstAt,
                    gen,
                    retryGen,
                  )
                }
              }
            }
          },
        )
      activeCall.set(call)
      if (gen != cancelGeneration.get()) call.cancel()
      return
    }

    val queue = queueOverride ?: return
    val request =
      object :
        JsonObjectRequest(
          Request.Method.POST,
          AiService.chatUrl(address),
          chatRequest,
          { response ->
            if (gen == cancelGeneration.get()) {
              try {
                callback.onResponse(AiService.parseChatResponse(response, wantsJson))
              } catch (e: JSONException) {
                callback.onFailure(GeminiFailure.other("Could not read the answer: $e"))
              }
            }
          },
          { error ->
            if (gen == cancelGeneration.get()) {
              val failure = GeminiFailure.fromVolleyError(error).fromAiService()
              val headers = error.networkResponse?.headers
              handleFailure(
                address,
                model,
                apiKey,
                chatRequest,
                wantsJson,
                streaming = false,
                failure,
                headers,
                emittedAnyChunk = false,
                callback,
                round,
                firstAt,
                gen,
                retryGen,
              )
            }
          },
        ) {
        override fun getHeaders(): MutableMap<String, String> {
          val headers = HashMap(super.getHeaders())
          // Sent in a header rather than the address, which Volley and the system log.
          if (apiKey.isNotEmpty()) headers["Authorization"] = "Bearer $apiKey"
          return headers
        }
      }
    request.tag = requestTag
    request.retryPolicy =
      DefaultRetryPolicy(attemptTimeoutMs, MAX_RETRIES, DefaultRetryPolicy.DEFAULT_BACKOFF_MULT)
    queue.add(request)
  }

  private fun handleFailure(
    address: String,
    model: String,
    apiKey: String,
    chatRequest: JSONObject,
    wantsJson: Boolean,
    streaming: Boolean,
    failure: GeminiFailure,
    headers: Map<String, String>?,
    emittedAnyChunk: Boolean,
    callback: GeminiRestResponseCallback,
    round: Int,
    firstAt: Long,
    gen: Long,
    retryGen: Long,
  ) {
    if (emittedAnyChunk) {
      callback.onFailure(failure)
      return
    }
    if (streaming && rejectedStreamingSetting(failure)) {
      LogUtils.w(TAG, "AI service rejected streaming, retrying non-streaming: %s", failure.logMessage)
      rememberNoStreaming(endpointKey(address, model))
      val nonStreamingRequest = withoutStreamFlag(chatRequest)
      send(
        address,
        model,
        apiKey,
        nonStreamingRequest,
        wantsJson,
        streaming = false,
        callback,
        round,
        firstAt,
        gen,
        retryGen,
      )
      return
    }
    val now = SystemClock.uptimeMillis()
    val elapsedMs = maxOf(0L, now - firstAt)
    val retryAfterMs = GeminiFailure.parseRetryAfterMs(headers)
    val delayMs =
      if (round < BUSY_RETRY_DELAYS_MS.size) {
        maxOf(BUSY_RETRY_DELAYS_MS[round], retryAfterMs)
      } else {
        0L
      }
    val nextStartElapsedMs = elapsedMs + delayMs
    if (
      retryWhenBusy &&
        retryGen == retryGeneration.get() &&
        isRetryable(failure.statusCode, headers) &&
        round < BUSY_RETRY_DELAYS_MS.size &&
        nextStartElapsedMs <= RETRY_WINDOW_MS &&
        MAX_RETRY_TOTAL_MS - nextStartElapsedMs >= MIN_RETRY_TIMEOUT_MS
    ) {
      LogUtils.w(TAG, "AI service busy, retrying in %d ms: %s", delayMs, failure.logMessage)
      mainHandler.postAtTime(
        {
          if (gen == cancelGeneration.get() && retryGen == retryGeneration.get()) {
            send(
              address,
              model,
              apiKey,
              chatRequest,
              wantsJson,
              streaming,
              callback,
              round + 1,
              firstAt,
              gen,
              retryGen,
            )
          }
        },
        retryToken,
        now + delayMs,
      )
    } else {
      callback.onFailure(failure)
    }
  }

  fun cancel() {
    cancelGeneration.incrementAndGet()
    retryGeneration.incrementAndGet()
    mainHandler.removeCallbacksAndMessages(retryToken)
    activeCall.getAndSet(null)?.cancel()
    queueOverride?.cancelAll(requestTag)
  }

  /** Stops pending and future retries while letting an already-sent initial request finish. */
  fun cancelRetries() {
    retryGeneration.incrementAndGet()
    mainHandler.removeCallbacksAndMessages(retryToken)
  }

  private fun isRetryable(statusCode: Int, headers: Map<String, String>?): Boolean {
    if (statusCode == 502 || statusCode == 503 || statusCode == 529) return true
    return GeminiFailure.hasRetryAfter(headers) && (statusCode == 429 || statusCode >= 500)
  }

  private fun withoutStreamFlag(request: JSONObject): JSONObject {
    val copy = JSONObject()
    val keys = request.keys()
    while (keys.hasNext()) {
      val key = keys.next()
      if (key != "stream") copy.put(key, request.get(key))
    }
    return copy
  }

  internal companion object {
    const val TAG = "AiServiceRequest"
    // Services that run large models on demand can take longer than Gemini to answer.
    const val TIMEOUT_MS = 60_000
    const val MAX_RETRY_TOTAL_MS = 35_000L
    const val MIN_RETRY_TIMEOUT_MS = 8_000L
    // Retrying a request that timed out sends and pays for the same slow request again.
    const val MAX_RETRIES = 0
    val BUSY_RETRY_DELAYS_MS = longArrayOf(1_000L, 2_000L, 4_000L)
    const val RETRY_WINDOW_MS = 20_000L
    private const val MAX_REMEMBERED_ENDPOINTS = 64
    private val endpointsWithoutStreaming = ConcurrentHashMap.newKeySet<String>()

    fun rejectedStreamingSetting(failure: GeminiFailure): Boolean =
      (failure.statusCode == 400 || failure.statusCode == 422) &&
        failure.message.lowercase(Locale.ROOT).contains("stream")

    private fun endpointKey(address: String, model: String): String =
      "${address.trim().trimEnd('/').lowercase(Locale.ROOT)}|${model.trim()}"

    private fun rememberNoStreaming(key: String) {
      if (endpointsWithoutStreaming.size >= MAX_REMEMBERED_ENDPOINTS) {
        endpointsWithoutStreaming.clear()
      }
      endpointsWithoutStreaming.add(key)
    }

    internal fun clearRememberedEndpointsForTest() {
      endpointsWithoutStreaming.clear()
    }
  }
}
