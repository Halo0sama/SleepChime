package com.halo.sleepchime.ai.client

import com.halo.sleepchime.ai.AiErrorKind
import com.halo.sleepchime.ai.AiException
import com.halo.sleepchime.ai.RetryPolicy
import com.halo.sleepchime.ai.messageItem
import com.halo.sleepchime.ai.responseJson
import com.halo.sleepchime.ai.usageJson
import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.ResponsesRequest
import com.halo.sleepchime.ai.protocol.ResponsesStreamEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** DeepSeekResponsesClient（OkHttp + MockWebServer）：请求结构/重试/错误映射/SSE/测试连接。 */
class DeepSeekResponsesClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun client(
        apiKey: String? = "sk-test-key",
        retry: RetryPolicy = RetryPolicy(maxAttempts = 1),
        delays: MutableList<Long>? = null,
    ): DeepSeekResponsesClient = DeepSeekResponsesClient(
        apiKeyProvider = { apiKey },
        baseUrl = server.url("/").toString(),
        retryPolicy = retry,
        sleeper = { ms -> delays?.add(ms) },
    )

    private fun request(stream: Boolean = false): ResponsesRequest = ResponsesRequest(
        model = "deepseek-flash",
        instructions = "SYS",
        input = listOf(InputItem.UserText("你好")),
        tools = com.halo.sleepchime.ai.tools.AiToolCatalog.definitions.take(2),
        stream = stream,
    )

    private fun sseBody(): String = buildString {
        append("event: response.created\n")
        append("""data: {"type":"response.created","response":{"id":"resp_1"}}""")
        append("\n\n")
        append("event: response.output_text.delta\n")
        append("""data: {"type":"response.output_text.delta","delta":"你"}""")
        append("\n\n")
        append("event: response.output_item.done\n")
        append(
            """data: {"type":"response.output_item.done","output_index":1,"item":${messageItem("你好")}}""",
        )
        append("\n\n")
        append("event: response.completed\n")
        append(
            """data: {"type":"response.completed","response":${responseJson(messageItem("你好"), usage = usageJson(input = 120, cached = 64, output = 8))}}""",
        )
        append("\n\n")
    }

    // ------------------------------------------------------------------ 非流式

    @Test
    fun `非流式请求的路径 鉴权 请求体正确`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(responseJson(messageItem("你好"), usage = usageJson(input = 100, cached = 40, output = 5)).toString()),
        )
        val result = client().createResponse(request())
        assertEquals("你好", result.text)
        assertEquals(40L, result.usage.cachedTokens)

        val recorded = server.takeRequest()
        assertEquals("/responses", recorded.path)
        assertEquals("POST", recorded.method)
        assertEquals("Bearer sk-test-key", recorded.getHeader("Authorization"))
        assertEquals("application/json", recorded.getHeader("Accept"))
        val body = JSONObject(recorded.body.readUtf8())
        assertEquals("deepseek-flash", body.getString("model"))
        assertEquals("SYS", body.getString("instructions"))
        assertFalse(body.getBoolean("stream"))
        assertEquals(2, body.getJSONArray("tools").length())
        assertEquals("auto", body.getString("tool_choice"))
    }

    @Test
    fun `endpoint 兼容 baseUrl 已含 responses`() {
        val base = DeepSeekResponsesClient(apiKeyProvider = { "k" }, baseUrl = "https://api.deepseek.com/responses")
        assertEquals("https://api.deepseek.com/responses", base.endpoint())
        val trailing = DeepSeekResponsesClient(apiKeyProvider = { "k" }, baseUrl = "https://api.deepseek.com/")
        assertEquals("https://api.deepseek.com/responses", trailing.endpoint())
    }

    @Test
    fun `429 按退避重试后成功`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(429)
                .setHeader("Retry-After", "0")
                .setBody("""{"error":{"message":"rate limited"}}"""),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson(messageItem("ok")).toString()))
        val delays = mutableListOf<Long>()
        val result = client(
            retry = RetryPolicy(maxAttempts = 2, baseDelayMs = 10, jitter = 0.0),
            delays = delays,
        ).createResponse(request())
        assertEquals("ok", result.text)
        assertEquals(2, server.requestCount)
        assertEquals(1, delays.size)
    }

    @Test
    fun `401 不重试并映射 UNAUTHORIZED`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"error":{"message":"invalid api key"}}"""),
        )
        val delays = mutableListOf<Long>()
        val error = try {
            client(retry = RetryPolicy(maxAttempts = 3, baseDelayMs = 1, jitter = 0.0), delays = delays)
                .createResponse(request())
            null
        } catch (e: AiException) {
            e
        }
        assertNotNull(error)
        assertEquals(AiErrorKind.UNAUTHORIZED, error!!.error.kind)
        assertFalse(error.error.retryable)
        assertEquals(1, server.requestCount)
        assertTrue(delays.isEmpty())
    }

    @Test
    fun `500 重试耗尽后返回 SERVER_ERROR`() = runBlocking {
        repeat(3) {
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"down"}}"""))
        }
        val delays = mutableListOf<Long>()
        val error = try {
            client(retry = RetryPolicy(maxAttempts = 3, baseDelayMs = 1, jitter = 0.0), delays = delays)
                .createResponse(request())
            null
        } catch (e: AiException) {
            e
        }
        assertNotNull(error)
        assertEquals(AiErrorKind.SERVER_ERROR, error!!.error.kind)
        assertTrue(error.error.retryable)
        assertEquals(3, server.requestCount)
        assertEquals(2, delays.size)
    }

    @Test
    fun `400 错误体 message 被带进可读文案`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"error":{"message":"model deepseek-flash not support tools"}}"""),
        )
        val error = try {
            client().createResponse(request())
            null
        } catch (e: AiException) {
            e
        }
        assertNotNull(error)
        assertEquals(AiErrorKind.BAD_REQUEST, error!!.error.kind)
        assertTrue(error.error.message.contains("not support tools"))
    }

    @Test
    fun `网络异常映射为 NETWORK 可重试`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val error = try {
            client(retry = RetryPolicy(maxAttempts = 1)).createResponse(request())
            null
        } catch (e: AiException) {
            e
        }
        assertNotNull(error)
        assertEquals(AiErrorKind.NETWORK, error!!.error.kind)
        assertTrue(error.error.retryable)
    }

    @Test
    fun `没有 API key 时不发请求并报 MISSING_API_KEY`() = runBlocking {
        val error = try {
            client(apiKey = null).createResponse(request())
            null
        } catch (e: AiException) {
            e
        }
        assertNotNull(error)
        assertEquals(AiErrorKind.MISSING_API_KEY, error!!.error.kind)
        assertEquals(0, server.requestCount)
    }

    // ------------------------------------------------------------------ 流式

    @Test
    fun `流式请求解析 SSE 事件并在 completed 收尾`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody()),
        )
        val events = withTimeout(10_000) {
            client().streamResponse(request(stream = true)).toList()
        }
        assertTrue(events.any { it is ResponsesStreamEvent.TextDelta && it.delta == "你" })
        val completed = events.filterIsInstance<ResponsesStreamEvent.Completed>().single()
        assertEquals("你好", completed.response.text)
        assertEquals(64L, completed.response.usage.cachedTokens)
        assertTrue(events.any { it is ResponsesStreamEvent.ItemDone })

        val recorded = server.takeRequest()
        assertEquals("text/event-stream", recorded.getHeader("Accept"))
        assertTrue(JSONObject(recorded.body.readUtf8()).getBoolean("stream"))
    }

    @Test
    fun `流式 500 在产出任何事件前重试成功`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"boom"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody()),
        )
        val events = withTimeout(10_000) {
            client(retry = RetryPolicy(maxAttempts = 2, baseDelayMs = 1, jitter = 0.0))
                .streamResponse(request(stream = true))
                .toList()
        }
        assertTrue(events.any { it is ResponsesStreamEvent.Completed })
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `流式 response_failed 事件映射为 Failed`() = runBlocking {
        val body = buildString {
            append("event: response.failed\n")
            append("""data: {"type":"response.failed","response":{"error":{"message":"internal"}}}""")
            append("\n\n")
        }
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(body),
        )
        val events = withTimeout(10_000) {
            client().streamResponse(request(stream = true)).toList()
        }
        val failed = events.filterIsInstance<ResponsesStreamEvent.Failed>().single()
        assertTrue(failed.error.message.contains("internal"))
    }

    // ------------------------------------------------------------------ 测试连接

    @Test
    fun `测试连接成功与失败`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson(messageItem("ok")).toString()))
        val ok = client().testConnection()
        assertTrue(ok.ok)
        assertEquals("deepseek-flash", ok.model)
        assertNull(ok.error)
        val recorded = server.takeRequest()
        val body = JSONObject(recorded.body.readUtf8())
        assertEquals("none", body.getJSONObject("reasoning").getString("effort"))
        assertEquals(64, body.getInt("max_output_tokens"))
        assertFalse(body.has("tools"))

        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"nope"}}"""))
        val fail = client().testConnection(apiKeyOverride = "sk-override")
        assertFalse(fail.ok)
        assertEquals(AiErrorKind.UNAUTHORIZED, fail.error?.kind)
        assertEquals("Bearer sk-override", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `测试连接没有 key 时直接失败无请求`() = runBlocking {
        val result = client(apiKey = null).testConnection()
        assertFalse(result.ok)
        assertEquals(AiErrorKind.MISSING_API_KEY, result.error?.kind)
        assertEquals(0, server.requestCount)
    }
}
