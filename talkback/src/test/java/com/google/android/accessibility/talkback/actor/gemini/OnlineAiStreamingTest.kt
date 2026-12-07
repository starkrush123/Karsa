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

import android.graphics.Bitmap
import android.os.Looper
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.actor.gemini.DataFieldUtils.GeminiResponse
import com.google.android.accessibility.talkback.actor.gemini.GeminiActor.ErrorReason
import com.google.android.accessibility.talkback.actor.gemini.GeminiActor.FinishReason
import com.google.android.accessibility.talkback.actor.gemini.GeminiRestRequestPerformer.GeminiRestResponseCallback
import com.google.android.accessibility.talkback.actor.gemini.screenqa.OverviewResponse
import java.io.BufferedReader
import java.io.StringReader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnlineAiStreamingTest {
  @Before
  fun setUp() {
    AiServiceRequestPerformer.clearRememberedEndpointsForTest()
  }

  @Test
  fun geminiStreamUrlRewritesGenerateContentWithAltSse() {
    assertEquals(
      "https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:streamGenerateContent?alt=sse",
      OnlineAiHttpClient.toGeminiStreamUrl(
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:generateContent"
      ),
    )
  }

  @Test
  fun parseGeminiSseEmitsTextChunksAndSkipsThoughts() {
    val sse =
      """
      data: {"candidates":[{"content":{"parts":[{"text":"private","thought":true}]}}]}

      data: {"candidates":[{"content":{"parts":[{"text":"A red apple "}]}}]}

      data: {"candidates":[{"content":{"parts":[{"text":"on a table."}]},"finishReason":"STOP"}]}
      """
        .trimIndent()
    val chunks = mutableListOf<String>()
    val response = OnlineAiHttpClient.parseGeminiSse(BufferedReader(StringReader(sse)), chunks::add)
    assertEquals(listOf("A red apple ", "on a table."), chunks)
    assertEquals("A red apple on a table.", response.text())
    assertEquals(DataFieldUtils.FINISH_REASON_STOP, response.finishReason())
  }

  @Test
  fun parseChatSseEmitsOpenAiDeltasUntilDone() {
    val sse =
      """
      data: {"choices":[{"delta":{"role":"assistant","content":""},"finish_reason":null}]}

      data: {"choices":[{"delta":{"content":"First sentence. "},"finish_reason":null}]}

      data: {"choices":[{"delta":{"content":"Second sentence."},"finish_reason":"stop"}]}

      data: [DONE]
      """
        .trimIndent()
    val chunks = mutableListOf<String>()
    val response =
      OnlineAiHttpClient.parseChatSse(
        BufferedReader(StringReader(sse)),
        wantsJson = false,
        onChunk = chunks::add,
      )
    assertEquals(listOf("First sentence. ", "Second sentence."), chunks)
    assertEquals("First sentence. Second sentence.", response.text())
    assertEquals(DataFieldUtils.FINISH_REASON_STOP, response.finishReason())
  }

  @Test
  fun scaleDownIfNeededCapsLongEdgeAndLeavesSmallBitmapsAlone() {
    val small = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
    assertSame(small, DataFieldUtils.scaleDownIfNeeded(small, DataFieldUtils.MAX_UPLOAD_IMAGE_DIMENSION))
    small.recycle()

    val largePortrait = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
    val scaled =
      DataFieldUtils.scaleDownIfNeeded(largePortrait, DataFieldUtils.MAX_UPLOAD_IMAGE_DIMENSION)
    assertEquals(1568, scaled.height)
    assertEquals(706, scaled.width)
    scaled.recycle()
    largePortrait.recycle()
  }

  @Test
  fun geminiStreamingPerformerStreamsChunksAndCancelsActiveCall() {
    val activeCalls = mutableListOf<FakeCall>()
    var capturedListener: OnlineAiHttpClient.StreamListener? = null
    val performer =
      GeminiRestRequestPerformer(
        GeminiRestRequestPerformer.StreamTransport { _, _, _, _, listener ->
          capturedListener = listener
          FakeCall().also { activeCalls += it }
        },
        /* retryWhenBusy= */ true,
      )
    val chunks = mutableListOf<String>()
    val responses = mutableListOf<GeminiResponse>()
    performer.performRequest(
      listOf("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"),
      "key",
      JSONObject().put("contents", JSONArray()),
      object : GeminiRestResponseCallback {
        override fun onChunk(textDelta: String) {
          chunks += textDelta
        }

        override fun onResponse(response: GeminiResponse) {
          responses += response
        }

        override fun onFailure(failure: GeminiFailure) {}

        override fun onCancelled() {}
      },
    )

    capturedListener!!.onChunk("Hello ")
    capturedListener!!.onChunk("world.")
    capturedListener!!.onComplete(
      GeminiResponse.builder().setText("Hello world.").setFinishReason("STOP").build()
    )
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(listOf("Hello ", "world."), chunks)
    assertEquals(1, responses.size)
    assertEquals("Hello world.", responses.single().text())

    performer.cancelExistingRequestIfNeeded()
    assertTrue(activeCalls.single().canceled)
  }

  @Test
  fun aiServiceFallsBackToNonStreamingWhenServerRejectsStreamFlag() {
    val streamFlags = mutableListOf<Boolean>()
    val listeners = mutableListOf<OnlineAiHttpClient.StreamListener>()
    val performer =
      AiServiceRequestPerformer(
        RuntimeEnvironment.getApplication(),
        retryWhenBusy = true,
        queueOverride = null,
        streamTransport =
          AiServiceRequestPerformer.StreamTransport { _, _, body, _, stream, _, listener ->
            streamFlags += stream
            assertEquals(stream, body.optBoolean("stream", false))
            listeners += listener
            FakeCall()
          },
      )
    val responses = mutableListOf<GeminiResponse>()
    val validRequest =
      JSONObject()
        .put(
          "contents",
          JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "hi")))),
        )
    performer.performRequest(
      "https://example.com/v1",
      "custom-model",
      "key",
      validRequest,
      object : GeminiRestResponseCallback {
        override fun onResponse(response: GeminiResponse) {
          responses += response
        }

        override fun onFailure(failure: GeminiFailure) {}

        override fun onCancelled() {}
      },
    )

    assertEquals(listOf(true), streamFlags)
    listeners[0].onFailure(
      GeminiFailure.fromResponse(400, """{"error":{"message":"Streaming is not supported"}}""").fromAiService(),
      headers = null,
      emittedAnyChunk = false,
    )
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(listOf(true, false), streamFlags)
    listeners[1].onComplete(
      GeminiResponse.builder().setText("Fallback answer").setFinishReason("STOP").build()
    )
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals("Fallback answer", responses.single().text())

    // Next request to the same host and model skips streaming directly.
    performer.performRequest(
      "https://example.com/v1",
      "custom-model",
      "key",
      validRequest,
      object : GeminiRestResponseCallback {
        override fun onResponse(response: GeminiResponse) {}

        override fun onFailure(failure: GeminiFailure) {}

        override fun onCancelled() {}
      },
    )
    assertEquals(listOf(true, false, false), streamFlags)
  }

  @Test
  fun cloudPlainScreenOverviewSkipsJsonAndStreamsChunks() {
    var capturedRequest: JSONObject? = null
    val chunks = mutableListOf<String>()
    var result: OverviewResponse? = null
    val node =
      AccessibilityNodeInfoCompat.obtain().apply {
        packageName = "com.example.app"
        text = "Inbox"
        isVisibleToUser = true
      }
    ScreenOverviewRequester(
        style = { PromptStyle.CLOUD_PLAIN },
        performRequest = { postData, callback ->
          capturedRequest = postData
          callback.onChunk("This is an email inbox. ")
          callback.onChunk("Three unread messages appear.")
          callback.onResponse(
            GeminiResponse.builder()
              .setText("This is an email inbox. Three unread messages appear.")
              .setFinishReason(DataFieldUtils.FINISH_REASON_STOP)
              .build()
          )
        },
      )
      .requestOverview(
        GeminiCommand.ScreenOverview(
          screenshot = byteArrayOf(1),
          focusedNode = node,
          listener =
            object : GeminiResponseCallback<OverviewResponse> {
              override fun onChunk(textDelta: String) {
                chunks += textDelta
              }

              override fun onResponse(finishReason: FinishReason, response: OverviewResponse) {
                result = response
              }

              override fun onError(errorReason: ErrorReason) {}
            },
        ),
        JSONArray(),
      )

    assertFalse(capturedRequest!!.getJSONObject("generationConfig").has("responseMimeType"))
    assertEquals(listOf("This is an email inbox. ", "Three unread messages appear."), chunks)
    assertEquals(
      "This is an email inbox. Three unread messages appear.",
      (result as OverviewResponse.Success).overview.summary,
    )
  }

  private class FakeCall : OnlineAiHttpClient.Cancellable {
    var canceled = false

    override fun cancel() {
      canceled = true
    }
  }
}
