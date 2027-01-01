package com.google.android.accessibility.talkback.actor.gemini

import android.content.Context
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager
import com.google.android.accessibility.talkback.actor.gemini.local.OnDeviceAiSettings
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.io.IOException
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

  private val plainRoutes = android.util.LruCache<String, Boolean>(32)
  private fun key(route: Route) = route.url + "|" + route.model
  fun needsPlain(route: Route) = plainRoutes.get(key(route)) == true
  fun rememberPlain(route: Route) { plainRoutes.put(key(route), true) }

  class Route(val provider: AiProvider?, val host: String, val url: String, val model: String, val key: String)
  enum class Problem { CONNECTION, HTTP, EMPTY, TRUNCATED, REFUSED, FORMAT, LOCAL, TIMEOUT }
  class Answer(
    val text: String? = null,
    val tokens: Long? = null,
    val cost: BigDecimal? = null,
    val problem: Problem? = null,
    val status: Int = 0,
    val retryAfter: Long = 0,
  )

  fun route(image: Boolean, view: Boolean = false, fallback: Int = 0): Route? {
    val use = when {
      view -> if (image) AiUse.VIEW_IMAGE else AiUse.VIEW_TEXT
      image -> AiUse.AGENT_IMAGE
      else -> AiUse.AGENT_TEXT
    }
    if (OnDeviceAiSettings.isOnDevice(prefs)) {
      return if (LocalModelManager.get(app).isReady()) Route(null, "", "", "", "") else null
    }
    if (use.isChosenNotReady(prefs)) return null
    val provider = use.provider(prefs)
    if (provider == AiProvider.NONE || !provider.isReady(prefs)) return null
    if (provider == AiProvider.GEMINI) {
      val model = use.geminiChain(prefs).getOrNull(fallback) ?: return null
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

    fun ask(route: Route, prompt: String, jpeg: ByteArray?, view: Boolean = false, plain: Boolean = false, done: (Answer) -> Unit) {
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
          if (plain) body?.remove("generationConfig")
          if (body == null) {
            main.execute { if (!cancelled) done(Answer(problem = Problem.LOCAL)) }
            return@execute
          }
          if (route.provider == null) {
            main.execute {
              if (!cancelled) {
                runningLocal = true
                local.run(body, object : GeminiRestRequestPerformer.GeminiRestResponseCallback {
                  override fun onResponse(response: DataFieldUtils.GeminiResponse) = done(Answer(response.text()))
                  override fun onFailure(failure: GeminiFailure) = done(Answer(problem = Problem.LOCAL))
                  override fun onCancelled() = done(Answer(problem = Problem.LOCAL))
                })
              }
            }
          } else {
            val answer = try {
              send(route, body, view, plain)
            } catch (_: java.io.InterruptedIOException) {
              Answer(problem = Problem.TIMEOUT)
            } catch (_: IOException) {
              Answer(problem = Problem.CONNECTION)
            } catch (_: Exception) {
              Answer(problem = Problem.FORMAT)
            }
            main.execute { if (!cancelled) done(answer) }
          }
        }
      } catch (_: RuntimeException) {
        main.execute { if (!cancelled) done(Answer(problem = Problem.LOCAL)) }
      }
    }

    private fun send(route: Route, body: JSONObject, view: Boolean, plain: Boolean): Answer {
      val gemini = route.provider == AiProvider.GEMINI
      val request = Request.Builder().url(route.url)
      val json = if (gemini) {
        request.header("x-goog-api-key", route.key)
        body
      } else {
        request.header("Authorization", "Bearer " + route.key)
        AiService.toChatRequest(body, route.model).apply {
          if (body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").length() == 1 && plain) {
            getJSONArray("messages").getJSONObject(0).put("content",
              body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
          }
          if (!plain && route.provider == AiProvider.OPENROUTER) put("max_tokens", if (view) 4096 else 1024)
          if (!plain && route.provider in setOf(AiProvider.OPENAI, AiProvider.DEEPSEEK, AiProvider.MISTRAL)) {
            put("response_format", JSONObject().put("type", "json_object"))
          }
        }
      }
      val payload = json.toString().toRequestBody("application/json".toMediaType())
      val pending = http.newCall(request.post(payload).build())
      val timeoutKey = if (view) "av_view_timeout" else "av_agent_timeout"
      val seconds = prefs.getString(timeoutKey, null)?.toLongOrNull()?.coerceIn(15, 90) ?: 35L
      pending.timeout().timeout(seconds, TimeUnit.SECONDS)
      call = pending
      if (cancelled) return Answer(problem = Problem.CONNECTION)
      pending.execute().use { response ->
        if (!response.isSuccessful) return Answer(
          problem = Problem.HTTP, status = response.code,
          retryAfter = GeminiFailure.parseRetryAfterMs(response.headers.toMap())
        )
        val source = response.body.source()
        if (source.request(65537)) return Answer(problem = Problem.TRUNCATED)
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
      val choice = result.optJSONArray("choices")?.optJSONObject(0)
      val candidate = result.optJSONArray("candidates")?.optJSONObject(0)
      val reason = (candidate?.optString("finishReason") ?: choice?.optString("finish_reason")).orEmpty().lowercase()
      val message = choice?.optJSONObject("message")
      val tools = message?.optJSONArray("tool_calls")
      val arguments = if (tools?.length() == 1) {
        tools.optJSONObject(0)?.optJSONObject("function")?.takeIf { it.optString("name") == "next_step" }
          ?.optString("arguments")
      } else null
      val content = arguments ?: text
      val problem = when {
        reason in setOf("length", "max_tokens") -> Problem.TRUNCATED
        reason in setOf("content_filter", "safety", "recitation", "refusal", "prohibited_content") ||
          result.optJSONObject("promptFeedback")?.has("blockReason") == true ||
          (message != null && !message.isNull("refusal")) -> Problem.REFUSED
        result.has("error") || (tools != null && tools.length() > 0 && arguments == null) -> Problem.FORMAT
        content.isNullOrBlank() -> Problem.EMPTY
        else -> null
      }
      return Answer(content.takeIf { problem == null }, tokens, cost, problem, status = 200)

    }
  }
}
