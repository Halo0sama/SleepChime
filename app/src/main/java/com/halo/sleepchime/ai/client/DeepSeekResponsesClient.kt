package com.halo.sleepchime.ai.client

import com.halo.sleepchime.ai.AiConnectionTestResult
import com.halo.sleepchime.ai.AiError
import com.halo.sleepchime.ai.AiErrors
import com.halo.sleepchime.ai.AiException
import com.halo.sleepchime.ai.RetryPolicy
import com.halo.sleepchime.ai.ResponsesClient
import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.ResponsesProtocol
import com.halo.sleepchime.ai.protocol.ResponsesRequest
import com.halo.sleepchime.ai.protocol.ResponsesResult
import com.halo.sleepchime.ai.protocol.ResponsesStreamEvent
import com.halo.sleepchime.ai.protocol.ResponsesStreamParser
import com.halo.sleepchime.ai.protocol.SseParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * DeepSeek Responses API 客户端（OkHttp 4）。
 *
 * 端点：`POST {baseUrl}/responses`，Header `Authorization: Bearer <key>`。
 * 实际请求体来自 [ResponsesRequest]（非流式 `stream:false` / 流式 `stream:true`）。
 *
 * 关键行为：
 * - 超时：连接 15s / 读 120s（[defaultHttpClient]）；
 * - 429 / 5xx / 网络异常按 [RetryPolicy] 指数退避重试（含 `Retry-After`）；
 * - 错误映射为中文 [AiError]（含 API 错误 JSON 里的 message），所有文本脱敏；
 * - **从不打印或持久化 API key**（本类不写任何日志）；key 每次请求通过
 *   [apiKeyProvider] 解析，支持用户在设置里随时替换；
 * - 流式读取支持取消：收集协程被 cancel 时立即 `call.cancel()`，不必等读超时。
 *
 * [baseUrl]/[httpClient]/[sleeper] 均可注入，便于单测（MockWebServer）。
 */
class DeepSeekResponsesClient(
    private val apiKeyProvider: () -> String?,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val retryPolicy: RetryPolicy = RetryPolicy(),
    /** 可注入的等待实现；单测传 `{}` 避免真实 sleep。 */
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val defaultModel: String = DEFAULT_MODEL,
) : ResponsesClient {

    // ------------------------------------------------------------------ 非流式

    override suspend fun createResponse(request: ResponsesRequest): ResponsesResult {
        hubResponse(request)?.let { return ResponsesProtocol.parseResponse(it) }
        val apiKey = requireApiKey()
        return executeCreate(request, apiKey)
    }

    private suspend fun executeCreate(
        request: ResponsesRequest,
        apiKey: String,
    ): ResponsesResult = withContext(Dispatchers.IO) {
        var attempt = 1
        var lastError: AiError? = null
        while (attempt <= retryPolicy.maxAttempts) {
            val call = buildCall(request.copy(stream = false), apiKey)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
            var retryAfterMs: Long? = null
            try {
                val response = call.execute()
                val body = response.body?.string().orEmpty()
                val status = response.code
                retryAfterMs = retryPolicy.retryAfterMs(response.header("Retry-After"))
                response.close()
                if (status in 200..299) {
                    val result = ResponsesProtocol.parseResponseBody(body)
                    result.errorMessage?.let { throw AiException(AiErrors.upstream(it)) }
                    return@withContext result
                }
                val error = AiErrors.http(status, body, apiKey)
                if (retryPolicy.isRetryable(error) && retryPolicy.hasAttemptsLeft(attempt)) {
                    lastError = error
                    sleeper(retryPolicy.delayMs(attempt, retryAfterMs))
                    attempt++
                    continue
                }
                throw AiException(error)
            } catch (e: AiException) {
                throw e
            } catch (e: IOException) {
                // 用户取消（stop/clear）时优先按协程取消处理，不做网络错误重试。
                currentCoroutineContext().ensureActive()
                val error = ioError(e)
                if (retryPolicy.isRetryable(error) && retryPolicy.hasAttemptsLeft(attempt)) {
                    lastError = error
                    sleeper(retryPolicy.delayMs(attempt, retryAfterMs))
                    attempt++
                    continue
                }
                throw AiException(error, e)
            } finally {
                cancelHandle?.dispose()
            }
        }
        throw AiException(lastError ?: AiErrors.unknown(IllegalStateException("请求未执行")))
    }

    // ------------------------------------------------------------------ 流式

    override fun streamResponse(request: ResponsesRequest): Flow<ResponsesStreamEvent> = flow {
        hubResponse(request)?.let {
            emit(ResponsesStreamEvent.Completed(ResponsesProtocol.parseResponse(it)))
            return@flow
        }
        val apiKey = requireApiKey()
        var attempt = 1
        var lastError: AiError? = null
        while (attempt <= retryPolicy.maxAttempts) {
            val call = buildCall(request.copy(stream = true), apiKey)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
            var emittedAny = false
            var retryAfterMs: Long? = null
            try {
                val response = call.execute()
                if (!response.isSuccessful) {
                    val body = response.body?.string().orEmpty()
                    val status = response.code
                    retryAfterMs = retryPolicy.retryAfterMs(response.header("Retry-After"))
                    response.close()
                    val error = AiErrors.http(status, body, apiKey)
                    if (retryPolicy.isRetryable(error) && retryPolicy.hasAttemptsLeft(attempt)) {
                        lastError = error
                        sleeper(retryPolicy.delayMs(attempt, retryAfterMs))
                        attempt++
                        continue
                    }
                    throw AiException(error)
                }
                val parser = SseParser()
                val body = response.body ?: throw AiException(AiErrors.protocol("流式响应为空"))
                response.use {
                    val source = body.source()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = source.readUtf8Line() ?: break
                        for (frame in parser.feed(line + "\n")) {
                            emittedAny = true
                            emit(ResponsesStreamParser.parse(frame))
                        }
                    }
                }
                for (frame in parser.finish()) {
                    emittedAny = true
                    emit(ResponsesStreamParser.parse(frame))
                }
                return@flow
            } catch (e: AiException) {
                throw e
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (emittedAny) {
                    // 已经吐给 UI 的内容无法安全重放，直接报中断。
                    throw AiException(AiErrors.interrupted(), e)
                }
                val error = ioError(e)
                if (retryPolicy.isRetryable(error) && retryPolicy.hasAttemptsLeft(attempt)) {
                    lastError = error
                    sleeper(retryPolicy.delayMs(attempt, retryAfterMs))
                    attempt++
                    continue
                }
                throw AiException(error, e)
            } finally {
                cancelHandle?.dispose()
            }
        }
        throw AiException(lastError ?: AiErrors.unknown(IllegalStateException("流式请求未执行")))
    }.flowOn(Dispatchers.IO)

    // ------------------------------------------------------------------ 测试连接

    /**
     * 设置页「测试连接」：发一个最小请求验证 key/网络/模型；不抛异常。
     * [apiKeyOverride] 用于测试「还没保存」的新 key。
     */
    suspend fun testConnection(
        model: String = defaultModel,
        apiKeyOverride: String? = null,
    ): AiConnectionTestResult {
        val started = System.currentTimeMillis()
        val key = apiKeyOverride?.trim().takeUnless { it.isNullOrBlank() }
            ?: apiKeyProvider()?.trim().orEmpty()
        if (key.isBlank()) {
            return AiConnectionTestResult(
                ok = false,
                model = model,
                durationMs = 0,
                error = AiErrors.missingApiKey(),
            )
        }
        val probe = ResponsesRequest(
            model = model,
            instructions = "你是连通性测试助手。只回复 ok，不要解释。",
            input = listOf(InputItem.UserText("ping")),
            tools = emptyList(),
            toolChoice = null,
            stream = false,
            maxOutputTokens = 64,
            // 测试连接不烧思考 token：research §4 实测 effort=none 直接出答案。
            reasoningEffort = "none",
        )
        return try {
            val hub = hubResponse(probe, taskOnly = true)
            val result = if(hub != null) ResponsesProtocol.parseResponse(hub) else executeCreate(probe, key)
            AiConnectionTestResult(
                ok = true,
                model = result.model ?: model,
                durationMs = System.currentTimeMillis() - started,
                usage = result.usage,
            )
        } catch (e: AiException) {
            AiConnectionTestResult(false, model, System.currentTimeMillis() - started, e.error)
        } catch (t: Throwable) {
            AiConnectionTestResult(false, model, System.currentTimeMillis() - started, AiErrors.unknown(t))
        }
    }

    // ------------------------------------------------------------------ 内部

    private suspend fun hubResponse(request: ResponsesRequest, taskOnly: Boolean = false): org.json.JSONObject? = withContext(Dispatchers.IO) {
        try {
            com.halo.skylark.sdk.HubClient.responses(request.toJson(), if(taskOnly) com.halo.skylark.sdk.HubContextMode.TASK_ONLY else com.halo.skylark.sdk.HubContextMode.SHARED)
        } catch(e: com.halo.skylark.sdk.HubException) {
            throw AiException(com.halo.sleepchime.ai.AiError(
                kind = com.halo.sleepchime.ai.AiErrorKind.HUB_CONNECTION,
                message = e.message ?: "云雀连接失败",
                retryable = e.retryable,
                detail = "${e.code} · ${e.diagnostic.optString("request_id")}",
            ), e)
        }
    }

    private fun requireApiKey(): String = apiKeyProvider()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: throw AiException(AiErrors.missingApiKey())

    private fun buildCall(request: ResponsesRequest, apiKey: String): Call {
        val body = request.toJsonString().toRequestBody(JSON_MEDIA_TYPE)
        val builder = Request.Builder()
            .url(endpoint())
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", if (request.stream) "text/event-stream" else "application/json")
            .header("Content-Type", "application/json")
            .header("User-Agent", USER_AGENT)
            .post(body)
        return httpClient.newCall(builder.build())
    }

    /** 允许 baseUrl 直接给到 `.../responses`（含自定义反代），否则自动补 `/responses`。 */
    internal fun endpoint(): String {
        val base = baseUrl.trim().trimEnd('/')
        return if (base.endsWith("/responses")) base else "$base$RESPONSES_PATH"
    }

    private fun ioError(e: IOException): AiError =
        if (e is SocketTimeoutException || e is InterruptedIOException) {
            AiErrors.timeout(e)
        } else {
            AiErrors.network(e)
        }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.deepseek.com"
        const val DEFAULT_MODEL = "deepseek-flash"
        const val RESPONSES_PATH = "/responses"
        const val USER_AGENT = "SleepChime/0.2 (Android)"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /** 连接 15s / 读 120s（流式读超时按“两次数据之间”计）。 */
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder().addInterceptor(com.halo.skylark.sdk.AiStats.interceptor())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
