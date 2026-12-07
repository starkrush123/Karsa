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

package com.google.android.accessibility.talkback.actor.gemini

import android.util.Pair
import com.google.android.accessibility.talkback.actor.gemini.DataFieldUtils.GeminiResponse
import com.google.android.accessibility.talkback.network.NetworkForeground
import com.google.common.collect.ImmutableList
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONException
import org.json.JSONObject

/**
 * Shared HTTP/2 + SSE streaming client for online AI requests (Gemini REST and OpenAI-compatible
 * chat completions). Reuses persistent TLS connections across requests to minimize handshake
 * latency and holds a [NetworkForeground] lease while each request runs.
 */
internal object OnlineAiHttpClient {
  private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  private const val MAX_ERROR_BYTES = 64 * 1024
  private const val MAX_ACCUMULATED_CHARS = 64 * 1024

  val client: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectionPool(ConnectionPool(5, 2, TimeUnit.MINUTES))
      .connectTimeout(15, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .retryOnConnectionFailure(true)
      .build()
  }

  /** Converts a Gemini `:generateContent` URL to its SSE streaming equivalent. */
  @JvmStatic
  fun toGeminiStreamUrl(url: String): String {
    if (url.contains(":streamGenerateContent")) return url
    val replaced = url.replace(":generateContent", ":streamGenerateContent")
    return if ('?' in replaced) "$replaced&alt=sse" else "$replaced?alt=sse"
  }

  /** Handle returned by streaming requests so callers can cancel an in-flight call. */
  fun interface Cancellable {
    fun cancel()
  }

  /** Receives incremental chunks and final result or failure of an online streaming call. */
  interface StreamListener {
    /** Called on a worker thread when a non-empty text delta arrives. */
    fun onChunk(delta: String)

    /** Called on a worker thread when the stream finishes cleanly. */
    fun onComplete(response: GeminiResponse)

    /** Called on a worker thread when the call fails before completion. */
    fun onFailure(
      failure: GeminiFailure,
      headers: Map<String, String>?,
      emittedAnyChunk: Boolean,
    )
  }

  /**
   * Executes a Gemini REST streaming POST on [client]'s dispatcher and returns a [Cancellable]
   * handle. Falls back to parsing a single JSON body if the server does not return SSE.
   */
  @JvmStatic
  fun streamGemini(
    url: String,
    apiKey: String,
    body: JSONObject,
    timeoutMs: Int,
    listener: StreamListener,
  ): Cancellable {
    val headers = buildMap {
      put("Accept", "text/event-stream")
      if (apiKey.isNotEmpty()) put("x-goog-api-key", apiKey)
    }
    return enqueue(
      url = toGeminiStreamUrl(url),
      headers = headers,
      body = body,
      timeoutMs = timeoutMs,
      fromAiService = false,
      parser = ::readGeminiResponse,
      listener = listener,
    )
  }

  /**
   * Executes an OpenAI-compatible chat completions POST with optional SSE streaming and returns a
   * [Cancellable] handle. Falls back to parsing a single JSON body if the server returns JSON.
   */
  @JvmStatic
  fun streamChat(
    url: String,
    apiKey: String,
    body: JSONObject,
    wantsJson: Boolean,
    stream: Boolean,
    timeoutMs: Int,
    listener: StreamListener,
  ): Cancellable {
    val headers = buildMap {
      if (stream) put("Accept", "text/event-stream")
      if (apiKey.isNotEmpty()) put("Authorization", "Bearer $apiKey")
    }
    return enqueue(
      url = url,
      headers = headers,
      body = body,
      timeoutMs = timeoutMs,
      fromAiService = true,
      parser = { response, onChunk -> readChatResponse(response, wantsJson, onChunk) },
      listener = listener,
    )
  }

  private fun enqueue(
    url: String,
    headers: Map<String, String>,
    body: JSONObject,
    timeoutMs: Int,
    fromAiService: Boolean,
    parser: (Response, (String) -> Unit) -> GeminiResponse,
    listener: StreamListener,
  ): Cancellable {
    val requestBuilder = Request.Builder().url(url)
    for ((k, v) in headers) {
      requestBuilder.header(k, v)
    }
    // Serialize the JSON body on OkHttp's network thread rather than the main thread.
    val requestBody =
      object : RequestBody() {
        override fun contentType(): MediaType = JSON_MEDIA_TYPE

        override fun writeTo(sink: BufferedSink) {
          sink.writeUtf8(body.toString())
        }
      }
    val request = requestBuilder.post(requestBody).build()
    val callClient =
      client.newBuilder()
        .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .build()
    val call = callClient.newCall(request)
    val lease = NetworkForeground.acquire()
    call.enqueue(
      object : okhttp3.Callback {
        override fun onFailure(call: Call, e: IOException) {
          lease.release()
          if (call.isCanceled()) return
          val base = failureFromIOException(e)
          listener.onFailure(
            if (fromAiService) base.fromAiService() else base,
            headers = null,
            emittedAnyChunk = false,
          )
        }

        override fun onResponse(call: Call, response: Response) {
          var emittedAnyChunk = false
          try {
            response.use { res ->
              if (call.isCanceled()) return
              val headerMap = headersMap(res)
              if (!res.isSuccessful) {
                val errorText = readBoundedError(res)
                val base = GeminiFailure.fromResponse(res.code, errorText)
                listener.onFailure(
                  if (fromAiService) base.fromAiService() else base,
                  headers = headerMap,
                  emittedAnyChunk = false,
                )
                return
              }
              val parsed =
                parser(res) { delta ->
                  if (!call.isCanceled() && delta.isNotEmpty()) {
                    emittedAnyChunk = true
                    listener.onChunk(delta)
                  }
                }
              if (!call.isCanceled()) {
                listener.onComplete(parsed)
              }
            }
          } catch (e: IOException) {
            if (!call.isCanceled()) {
              val base = failureFromIOException(e)
              listener.onFailure(
                if (fromAiService) base.fromAiService() else base,
                headers = null,
                emittedAnyChunk = emittedAnyChunk,
              )
            }
          } catch (e: JSONException) {
            if (!call.isCanceled()) {
              val base = GeminiFailure.other("Could not read the answer: $e")
              listener.onFailure(
                if (fromAiService) base.fromAiService() else base,
                headers = null,
                emittedAnyChunk = emittedAnyChunk,
              )
            }
          } finally {
            lease.release()
          }
        }
      }
    )
    return Cancellable { call.cancel() }
  }

  internal fun failureFromIOException(e: IOException): GeminiFailure {
    val msg = e.message ?: e.javaClass.simpleName
    return if (e is SocketTimeoutException || e.cause is SocketTimeoutException) {
      GeminiFailure(GeminiFailure.Kind.TIMEOUT, message = msg)
    } else {
      GeminiFailure(GeminiFailure.Kind.NO_CONNECTION, message = msg)
    }
  }

  private fun readGeminiResponse(response: Response, onChunk: (String) -> Unit): GeminiResponse {
    val contentType = response.header("Content-Type").orEmpty()
    val body = response.body
    if (!contentType.contains("text/event-stream", ignoreCase = true)) {
      val parsed = DataFieldUtils.parseGeminiResponse(JSONObject(body.string()))
      parsed.text()?.takeIf { it.isNotEmpty() }?.let(onChunk)
      return parsed
    }
    return parseGeminiSse(
      BufferedReader(InputStreamReader(body.byteStream(), StandardCharsets.UTF_8)),
      onChunk,
    )
  }

  /** Parses a Gemini `streamGenerateContent?alt=sse` event stream. */
  @Throws(IOException::class, JSONException::class)
  internal fun parseGeminiSse(
    reader: BufferedReader,
    onChunk: (String) -> Unit,
  ): GeminiResponse {
    val text = StringBuilder()
    var finishReason: String? = null
    var blockReason: String? = null
    val safetyRatings = mutableListOf<Pair<String, String>>()

    forEachSseData(reader) { data ->
      val chunk = JSONObject(data)
      if (chunk.has("promptFeedback")) {
        val feedback = chunk.optJSONObject("promptFeedback")
        if (feedback != null && feedback.has("blockReason")) {
          blockReason = feedback.optString("blockReason").ifEmpty { blockReason }
        }
      }
      val candidates = chunk.optJSONArray("candidates")
      if (candidates != null && candidates.length() > 0) {
        val candidate = candidates.getJSONObject(0)
        val finish = candidate.optString("finishReason")
        if (finish.isNotEmpty()) finishReason = finish
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
        if (parts != null) {
          for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            val delta = part.optString("text")
            if (delta.isNotEmpty() && text.length < MAX_ACCUMULATED_CHARS) {
              val remaining = MAX_ACCUMULATED_CHARS - text.length
              val bounded = if (delta.length > remaining) delta.substring(0, remaining) else delta
              text.append(bounded)
              onChunk(bounded)
            }
          }
        }
        val ratings = candidate.optJSONArray("safetyRatings")
        if (ratings != null && safetyRatings.size < 16) {
          for (i in 0 until ratings.length()) {
            val rating = ratings.optJSONObject(i) ?: continue
            val category = rating.optString("category")
            val probability = rating.optString("probability")
            if (probability == "LOW" || probability == "MEDIUM" || probability == "HIGH") {
              safetyRatings.add(Pair(category, probability))
            }
          }
        }
      }
    }

    val builder = GeminiResponse.builder().setSafetyRatings(ImmutableList.copyOf(safetyRatings))
    if (text.isNotEmpty()) builder.setText(text.toString())
    if (blockReason != null) builder.setBlockReason(blockReason!!)
    val resolvedFinish =
      finishReason
        ?: if (text.isNotEmpty() && blockReason == null) DataFieldUtils.FINISH_REASON_STOP
        else DataFieldUtils.FINISH_REASON_UNSPECIFIED
    builder.setFinishReason(resolvedFinish)
    return builder.build()
  }

  private fun readChatResponse(
    response: Response,
    wantsJson: Boolean,
    onChunk: (String) -> Unit,
  ): GeminiResponse {
    val contentType = response.header("Content-Type").orEmpty()
    val body = response.body
    if (!contentType.contains("text/event-stream", ignoreCase = true)) {
      val parsed = AiService.parseChatResponse(JSONObject(body.string()), wantsJson)
      if (!wantsJson) parsed.text()?.takeIf { it.isNotEmpty() }?.let(onChunk)
      return parsed
    }
    return parseChatSse(
      BufferedReader(InputStreamReader(body.byteStream(), StandardCharsets.UTF_8)),
      wantsJson,
      onChunk,
    )
  }

  /** Parses an OpenAI-compatible `text/event-stream` chat completion stream. */
  @Throws(IOException::class, JSONException::class)
  internal fun parseChatSse(
    reader: BufferedReader,
    wantsJson: Boolean,
    onChunk: (String) -> Unit,
  ): GeminiResponse {
    val raw = StringBuilder()
    var finishReason = "stop"

    forEachSseData(reader) { data ->
      val chunk = JSONObject(data)
      val choices = chunk.optJSONArray("choices") ?: return@forEachSseData
      if (choices.length() == 0) return@forEachSseData
      val choice = choices.getJSONObject(0)
      val finish = choice.optString("finish_reason")
      if (finish.isNotEmpty() && finish != "null") finishReason = finish
      val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message")
      val piece = delta?.let { AiService.extractContentText(it.opt("content")) }.orEmpty()
      if (piece.isNotEmpty() && raw.length < MAX_ACCUMULATED_CHARS) {
        val remaining = MAX_ACCUMULATED_CHARS - raw.length
        val bounded = if (piece.length > remaining) piece.substring(0, remaining) else piece
        raw.append(bounded)
        if (!wantsJson) onChunk(bounded)
      }
    }

    val rawText = raw.toString()
    val finalText = if (wantsJson) LocalGemmaRunner.extractJson(rawText) else rawText.trim()
    val builder = GeminiResponse.builder()
    if (finalText.isNotEmpty()) builder.setText(finalText)
    val finished = finishReason == "stop" || finishReason == "length"
    builder.setFinishReason(
      when {
        finished && finalText.isNotEmpty() -> DataFieldUtils.FINISH_REASON_STOP
        finished -> AiService.FINISH_EMPTY
        else -> finishReason.uppercase()
      }
    )
    return builder.build()
  }

  /**
   * Reads Server-Sent Event `data:` payloads from [reader], supporting multi-line data events and
   * terminating cleanly on `[DONE]` or EOF.
   */
  private fun forEachSseData(reader: BufferedReader, onEvent: (String) -> Unit) {
    val eventData = StringBuilder()
    fun dispatch(): Boolean {
      if (eventData.isEmpty()) return true
      val payload = eventData.toString().trim()
      eventData.setLength(0)
      if (payload.isEmpty()) return true
      if (payload == "[DONE]") return false
      onEvent(payload)
      return true
    }

    while (true) {
      val line = reader.readLine() ?: break
      if (line.isEmpty()) {
        if (!dispatch()) return
        continue
      }
      if (line.startsWith(":")) continue
      if (line.startsWith("data:")) {
        val value = line.substring(5).removePrefix(" ")
        if (eventData.isNotEmpty()) eventData.append('\n')
        eventData.append(value)
      }
    }
    dispatch()
  }

  private fun headersMap(response: Response): Map<String, String> {
    val map = HashMap<String, String>()
    for (i in 0 until response.headers.size) {
      map[response.headers.name(i)] = response.headers.value(i)
    }
    return map
  }

  private fun readBoundedError(response: Response): String? {
    val body = response.body
    return try {
      val bytes = body.byteStream().use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (out.size() < MAX_ERROR_BYTES) {
          val read = input.read(buf, 0, minOf(buf.size, MAX_ERROR_BYTES - out.size()))
          if (read < 0) break
          out.write(buf, 0, read)
        }
        out.toByteArray()
      }
      bytes.toString(StandardCharsets.UTF_8)
    } catch (_: IOException) {
      null
    }
  }
}
