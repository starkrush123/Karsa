package com.google.android.accessibility.talkback.actor.gemini

import android.content.Context
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager
import com.google.android.accessibility.talkback.actor.gemini.local.OnDeviceAiSettings
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.math.BigDecimal
import java.util.Base64
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class AgentModel(
  context: Context,
  private val worker: ExecutorService,
  client: OkHttpClient?,
  private val main: Executor,
) {
  private val app = context.applicationContext
  private val prefs = SharedPreferencesUtils.getSharedPreferences(app)
  private val local by lazy {
    val manager = LocalModelManager.get(app)
    LocalGemmaRunner(manager::llm, manager::currentLlm, worker, OnlineAiHttpClient.client.dispatcher.executorService, main) {}
  }
  private val http by lazy {
    (client ?: OnlineAiHttpClient.client).newBuilder().retryOnConnectionFailure(false).followRedirects(false)
      .callTimeout(35, TimeUnit.SECONDS).build()
  }

  class Route(val provider: AiProvider?, val host: String, val url: String, val model: String, val key: String)
  class Answer(val text: String?, val tokens: Long? = null, val cost: BigDecimal? = null)

  fun route(image: Boolean): Route? {
    val use = if (image) AiUse.AGENT_IMAGE else AiUse.AGENT_TEXT
    if (OnDeviceAiSettings.isOnDevice(prefs)) {
      return if (LocalModelManager.get(app).isReady()) Route(null, "", "", "", "") else null
    }
    val provider = use.provider(prefs)
    if (provider == AiProvider.NONE || !provider.isReady(prefs)) return null
    if (provider == AiProvider.GEMINI) {
      val model = use.geminiChain(prefs).first()
      val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
      return Route(provider, "generativelanguage.googleapis.com", url, model,
        GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY))
    }
    return Route(provider, AiService.host(prefs, use), AiService.chatUrl(AiService.address(prefs, use)),
      use.model(prefs), AiService.apiKey(prefs, use))
  }

  inner class RequestJob {
    @Volatile private var cancelled = false
    @Volatile private var call: Call? = null
    private var runningLocal = false

    fun cancel() {
      cancelled = true
      call?.cancel()
      if (runningLocal) local.cancel()
    }

    fun ask(route: Route, prompt: String, jpeg: ByteArray?, done: (Answer?) -> Unit) {
      try {
        worker.execute {
          if (cancelled) return@execute
          val body =
            runCatching {
              val parts = JSONArray().put(JSONObject().put("text", prompt))
              if (jpeg != null) {
                val data = JSONObject().put("mimeType", "image/jpeg").put("data", Base64.getEncoder().encodeToString(jpeg))
                parts.put(JSONObject().put("inlineData", data))
              }
              JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            }.getOrNull()
          if (body == null) {
            main.execute { if (!cancelled) done(null) }
            return@execute
          }
          if (route.provider == null) {
            main.execute {
              if (!cancelled) {
                runningLocal = true
                local.run(body, object : GeminiRestRequestPerformer.GeminiRestResponseCallback {
                  override fun onResponse(response: DataFieldUtils.GeminiResponse) = done(Answer(response.text()))
                  override fun onFailure(failure: GeminiFailure) = done(null)
                  override fun onCancelled() = done(null)
                })
              }
            }
          } else {
            val answer = runCatching { send(route, body) }.getOrNull()
            main.execute { if (!cancelled) done(answer) }
          }
        }
      } catch (_: RuntimeException) {
        main.execute { if (!cancelled) done(null) }
      }
    }

    private fun send(route: Route, body: JSONObject): Answer? {
      val gemini = route.provider == AiProvider.GEMINI
      val request = Request.Builder().url(route.url)
      val json = if (gemini) {
        request.header("x-goog-api-key", route.key)
        body
      } else {
        request.header("Authorization", "Bearer " + route.key)
        AiService.toChatRequest(body, route.model).apply {
          if (route.provider == AiProvider.OPENROUTER) put("max_tokens", 512)
        }
      }
      val payload = json.toString().toRequestBody("application/json".toMediaType())
      val pending = http.newCall(request.post(payload).build())
      call = pending
      if (cancelled) return null
      pending.execute().use { response ->
        if (!response.isSuccessful) return null
        val source = response.body.source()
        if (source.request(65537)) return null
        return decode(route.provider, JSONObject(source.readUtf8()))
      }
    }
  }

  companion object {
    fun decode(provider: AiProvider?, result: JSONObject): Answer {
      val gemini = provider == AiProvider.GEMINI
      val usage = result.optJSONObject(if (gemini) "usageMetadata" else "usage")
      val tokens = usage?.optLong(if (gemini) "totalTokenCount" else "total_tokens", -1)?.takeIf { it >= 0 }
      val cost = if (provider == AiProvider.OPENROUTER)
        usage?.optString("cost")?.toBigDecimalOrNull()?.takeIf { it.scale() in -10..20 && it.signum() >= 0 }
      else null
      val text = runCatching {
        if (gemini) DataFieldUtils.parseGeminiResponse(result).text()
        else AiService.parseChatResponse(result, false).text()
      }.getOrNull()
      return Answer(text, tokens, cost)
    }
  }
}
