package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.ResponsesProtocol
import com.halo.sleepchime.ai.protocol.ResponsesRequest
import com.halo.sleepchime.ai.protocol.TokenUsage
import com.halo.sleepchime.ai.tools.AiToolCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Responses 请求序列化 + 响应解析 + 错误映射（纯 JVM，不需要网络）。 */
class ResponsesProtocolTest {

    @Test
    fun `请求体包含 model instructions input tools stream 等字段`() {
        val request = ResponsesRequest(
            model = "deepseek-flash",
            instructions = "SYS",
            input = listOf(
                InputItem.UserText("你好"),
                InputItem.FunctionCallOutput("call_1", """{"ok":true}"""),
            ),
            tools = AiToolCatalog.definitions.take(2),
            stream = true,
            temperature = 0.3,
            maxOutputTokens = 512,
            reasoningEffort = "low",
        )
        val json = JSONObject(request.toJsonString())
        assertEquals("deepseek-flash", json.getString("model"))
        assertEquals("SYS", json.getString("instructions"))
        assertEquals("auto", json.getString("tool_choice"))
        assertTrue(json.getBoolean("stream"))
        assertEquals(0.3, json.getDouble("temperature"), 0.0001)
        assertEquals(512, json.getInt("max_output_tokens"))
        assertEquals("low", json.getJSONObject("reasoning").getString("effort"))

        val input = json.getJSONArray("input")
        assertEquals(2, input.length())
        assertEquals("user", input.getJSONObject(0).getString("role"))
        assertEquals("你好", input.getJSONObject(0).getString("content"))
        assertEquals("function_call_output", input.getJSONObject(1).getString("type"))
        assertEquals("call_1", input.getJSONObject(1).getString("call_id"))

        val tools = json.getJSONArray("tools")
        assertEquals(2, tools.length())
        assertEquals("function", tools.getJSONObject(0).getString("type"))
        assertEquals(AiToolCatalog.toolNames[0], tools.getJSONObject(0).getString("name"))
        assertEquals("object", tools.getJSONObject(0).getJSONObject("parameters").getString("type"))
    }

    @Test
    fun `相同请求重复序列化逐字稳定（上下文缓存前缀）`() {
        val request = ResponsesRequest(
            model = "deepseek-flash",
            instructions = "STABLE",
            input = listOf(InputItem.UserText("hi"), InputItem.FunctionCall("c1", "get_settings", "{}")),
            tools = AiToolCatalog.definitions,
        )
        assertEquals(request.toJsonString(), request.toJsonString())
        // 工具顺序固定：catalog 声明顺序不会因 map 迭代改变
        assertEquals(AiToolCatalog.toolNames, AiToolCatalog.definitions.map { it.name })
    }

    @Test
    fun `Raw input item 原样回传`() {
        val raw = reasoningItem("想一想").put("extra", "keep")
        val json = InputItem.Raw(raw).toJson()
        assertEquals("reasoning", json.getString("type"))
        assertEquals("keep", json.getString("extra"))
    }

    @Test
    fun `解析完整响应：reasoning message function_call usage`() {
        val body = responseJson(
            reasoningItem("用户问几点睡，需要查推荐"),
            messageItem("建议 23:40 上床。"),
            functionCallItem("call_1", "get_recommendation", """{"daysAhead":2}"""),
            usage = usageJson(input = 1000, cached = 800, output = 100, reasoning = 60),
        )
        val result = ResponsesProtocol.parseResponse(body)
        assertEquals("resp_test", result.id)
        assertTrue(result.completed)
        assertEquals(3, result.output.size)
        assertEquals("建议 23:40 上床。", result.text)
        assertEquals(1, result.functionCalls.size)
        assertEquals("call_1", result.functionCalls[0].callId)
        assertEquals("get_recommendation", result.functionCalls[0].name)
        assertEquals("""{"daysAhead":2}""", result.functionCalls[0].arguments)
        assertEquals(1000L, result.usage.inputTokens)
        assertEquals(800L, result.usage.cachedTokens)
        assertEquals(60L, result.usage.reasoningTokens)
        assertEquals(0.8, result.usage.cacheHitRate, 0.0001)
    }

    @Test
    fun `function_call 的 arguments 是对象时序列化为字符串`() {
        val item = JSONObject()
            .put("type", "function_call")
            .put("call_id", "call_x")
            .put("name", "get_history")
            .put("arguments", JSONObject().put("days", 7))
        val parsed = ResponsesProtocol.parseOutputItem(item)
        assertEquals("""{"days":7}""", (parsed as com.halo.sleepchime.ai.protocol.OutputItem.FunctionCall).arguments)
    }

    @Test
    fun `call_id 缺失时回退 id 字段`() {
        val item = JSONObject()
            .put("type", "function_call")
            .put("id", "fc_fallback")
            .put("name", "get_settings")
            .put("arguments", "{}")
        val parsed = ResponsesProtocol.parseOutputItem(item)
        assertEquals("fc_fallback", (parsed as com.halo.sleepchime.ai.protocol.OutputItem.FunctionCall).callId)
    }

    @Test
    fun `响应体内嵌 error 时提取 message`() {
        val body = responseJson(status = "failed", error = JSONObject().put("message", "model not found"))
        val result = ResponsesProtocol.parseResponse(body)
        assertEquals("model not found", result.errorMessage)
        assertFalse(result.completed)
    }

    @Test
    fun `非法响应体抛 PROTOCOL 错误`() {
        val e = assertThrows(AiException::class.java) {
            ResponsesProtocol.parseResponseBody("<html>oops</html>")
        }
        assertEquals(AiErrorKind.PROTOCOL, e.error.kind)
        assertTrue(e.error.retryable)
    }

    @Test
    fun `usage 缺失时为 ZERO`() {
        val body = JSONObject().put("id", "x").put("status", "completed").put("output", org.json.JSONArray())
        val result = ResponsesProtocol.parseResponse(body)
        assertEquals(TokenUsage.ZERO, result.usage)
        assertNull(result.errorMessage)
    }

    @Test
    fun `HTTP 错误映射为中文可读错误且标记可重试性`() {
        val unauthorized = AiErrors.http(401, """{"error":{"message":"invalid api key"}}""", "sk-secret123456")
        assertEquals(AiErrorKind.UNAUTHORIZED, unauthorized.kind)
        assertFalse(unauthorized.retryable)
        assertEquals(401, unauthorized.statusCode)
        assertTrue(unauthorized.message.contains("401"))
        assertFalse(unauthorized.displayText().contains("sk-secret123456"))

        assertEquals(AiErrorKind.INSUFFICIENT_BALANCE, AiErrors.http(402, null, null).kind)
        assertEquals(AiErrorKind.RATE_LIMITED, AiErrors.http(429, null, null).kind)
        assertTrue(AiErrors.http(429, null, null).retryable)
        assertEquals(AiErrorKind.SERVER_ERROR, AiErrors.http(503, null, null).kind)
        assertTrue(AiErrors.http(503, null, null).retryable)
        assertEquals(AiErrorKind.BAD_REQUEST, AiErrors.http(400, """{"error":{"message":"bad"}}""", null).kind)
        assertFalse(AiErrors.http(400, null, null).retryable)
        assertTrue(AiErrors.http(400, """{"error":{"message":"bad"}}""", null).message.contains("bad"))
    }

    @Test
    fun `错误响应体 message 提取兼容嵌套与纯文本`() {
        assertEquals("bad key", AiErrors.apiErrorMessage("""{"error":{"message":"bad key"}}"""))
        assertEquals("plain failure", AiErrors.apiErrorMessage("plain failure"))
        assertNull(AiErrors.apiErrorMessage(null))
        assertNull(AiErrors.apiErrorMessage("   "))
    }

    @Test
    fun `脱敏移除 sk- 前缀 token 与 Bearer 与 api_key`() {
        val sanitized = AiErrors.sanitize(
            "key=sk-abcdef123456 header=Bearer abcdef123456 api_key=secretvalue",
            "sk-abcdef123456",
        )
        assertFalse(sanitized.contains("sk-abcdef123456"))
        assertFalse(sanitized.contains("abcdef123456"))
        assertFalse(sanitized.contains("secretvalue"))
        assertTrue(sanitized.contains("***"))
    }

    @Test
    fun `超过 400 字的错误细节被截断`() {
        val long = "x".repeat(1000)
        assertEquals(401, AiErrors.sanitize(long, null).length)
    }
}
