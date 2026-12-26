package com.halo.sleepchime.ai.protocol

import com.halo.sleepchime.ai.AiErrors
import com.halo.sleepchime.ai.arrayOrNull
import com.halo.sleepchime.ai.boolOr
import com.halo.sleepchime.ai.intOrNull
import com.halo.sleepchime.ai.longOr
import com.halo.sleepchime.ai.objOrNull
import com.halo.sleepchime.ai.stringOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * DeepSeek Responses API 的协议模型（OpenAI Responses 兼容）。
 *
 * 设计要点（对应 2026-10 实测）：
 * - 请求体：`{"model","instructions","input","tools","tool_choice","stream",...}`；
 * - `input` 为 item 列表：user/assistant 消息、`function_call`、`function_call_output`，
 *   以及原样回传的 reasoning item（保证工具续轮与上下文缓存前缀稳定）；
 * - 响应体 `output[]`：reasoning / message / function_call；`usage` 含
 *   `input_tokens_details.cached_tokens` 与 `output_tokens_details.reasoning_tokens`；
 * - 无状态（不支持 previous_response_id/store），工具结果靠下一轮 input 回传。
 */
data class TokenUsage(
    val inputTokens: Long = 0,
    val cachedTokens: Long = 0,
    val outputTokens: Long = 0,
    val reasoningTokens: Long = 0,
) {
    /** 缓存命中率：cachedTokens / inputTokens（0..1）。 */
    val cacheHitRate: Double
        get() = if (inputTokens > 0) cachedTokens.toDouble() / inputTokens.toDouble() else 0.0

    operator fun plus(other: TokenUsage): TokenUsage = TokenUsage(
        inputTokens = inputTokens + other.inputTokens,
        cachedTokens = cachedTokens + other.cachedTokens,
        outputTokens = outputTokens + other.outputTokens,
        reasoningTokens = reasoningTokens + other.reasoningTokens,
    )

    companion object {
        val ZERO = TokenUsage()

        fun fromJson(json: JSONObject?): TokenUsage {
            if (json == null) return ZERO
            val inputDetails = json.objOrNull("input_tokens_details")
            val outputDetails = json.objOrNull("output_tokens_details")
            return TokenUsage(
                inputTokens = json.longOr("input_tokens", 0),
                cachedTokens = inputDetails?.longOr("cached_tokens", 0) ?: 0,
                outputTokens = json.longOr("output_tokens", 0),
                reasoningTokens = outputDetails?.longOr("reasoning_tokens", 0) ?: 0,
            )
        }
    }
}

/** function tool 定义（DeepSeek：`{"type":"function","name","description","parameters"}`）。 */
data class ToolDefinition(
    val name: String,
    val description: String,
    val parameters: JSONObject,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", "function")
        put("name", name)
        put("description", description)
        put("parameters", parameters)
    }
}

/**
 * 请求 input 数组里的一项。
 * 消息用 `{role, content}` 简化形式；工具调用/结果用 Responses 的 item 形式；
 * [Raw] 用于把模型返回的 reasoning item 原样放回上下文（保留 encrypted_content）。
 */
sealed interface InputItem {
    fun toJson(): JSONObject

    data class UserText(val text: String) : InputItem {
        override fun toJson(): JSONObject =
            JSONObject().put("role", "user").put("content", text)
    }

    data class AssistantText(val text: String) : InputItem {
        override fun toJson(): JSONObject =
            JSONObject().put("role", "assistant").put("content", text)
    }

    data class FunctionCall(
        val callId: String,
        val name: String,
        val arguments: String,
    ) : InputItem {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("type", "function_call")
            put("call_id", callId)
            put("name", name)
            put("arguments", arguments)
        }
    }

    data class FunctionCallOutput(val callId: String, val output: String) : InputItem {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("type", "function_call_output")
            put("call_id", callId)
            put("output", output)
        }
    }

    /** 原样回传的 response.output item（reasoning 等）。 */
    data class Raw(val json: JSONObject) : InputItem {
        override fun toJson(): JSONObject = json
    }
}

/** 一次 Responses 请求。字段顺序固定，保证上下文缓存前缀稳定。 */
data class ResponsesRequest(
    val model: String,
    val instructions: String,
    val input: List<InputItem>,
    val tools: List<ToolDefinition> = emptyList(),
    val toolChoice: String? = "auto",
    val stream: Boolean = false,
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
    /** 思考强度：`minimal|low|medium|high` 等，null 表示用服务端默认。 */
    val reasoningEffort: String? = null,
    /** 可选：显式缓存键（实测字段名 prompt_cache_key；服务端不支持时忽略）。 */
    val promptCacheKey: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("model", model)
        put("instructions", instructions)
        put("input", JSONArray(input.map { it.toJson() }))
        if (tools.isNotEmpty()) put("tools", JSONArray(tools.map { it.toJson() }))
        toolChoice?.let { put("tool_choice", it) }
        put("stream", stream)
        temperature?.let { put("temperature", it) }
        maxOutputTokens?.let { put("max_output_tokens", it) }
        reasoningEffort?.let { put("reasoning", JSONObject().put("effort", it)) }
        promptCacheKey?.let { put("prompt_cache_key", it) }
    }

    fun toJsonString(): String = toJson().toString()
}

/** 响应 `output[]` 里的一项。 */
sealed interface OutputItem {
    val raw: JSONObject?

    data class Reasoning(
        val text: String,
        override val raw: JSONObject? = null,
    ) : OutputItem

    data class Message(
        val text: String,
        val role: String? = null,
        override val raw: JSONObject? = null,
    ) : OutputItem

    data class FunctionCall(
        val callId: String,
        val name: String,
        /** 原始 JSON 字符串（可能为空/非法，工具层负责校验）。 */
        val arguments: String,
        override val raw: JSONObject? = null,
    ) : OutputItem

    data class Unknown(
        val type: String,
        override val raw: JSONObject? = null,
    ) : OutputItem
}

/** 一次完整（非流式或 `response.completed`）响应的解析结果。 */
data class ResponsesResult(
    val id: String? = null,
    val model: String? = null,
    val status: String? = null,
    val output: List<OutputItem> = emptyList(),
    val usage: TokenUsage = TokenUsage.ZERO,
    /** 响应体内嵌错误（正常是 null；错误状态码由 client 映射）。 */
    val errorMessage: String? = null,
    val incompleteReason: String? = null,
) {
    val text: String
        get() = output.filterIsInstance<OutputItem.Message>()
            .map { it.text }
            .filter { it.isNotBlank() }
            .joinToString("\n")

    val functionCalls: List<OutputItem.FunctionCall>
        get() = output.filterIsInstance<OutputItem.FunctionCall>()

    val completed: Boolean get() = status == null || status == "completed"
}

/** Responses 请求/响应的 JSON 编解码。 */
object ResponsesProtocol {

    fun parseResponseBody(body: String): ResponsesResult {
        val json = runCatching { JSONObject(body) }.getOrElse {
            throw com.halo.sleepchime.ai.AiException(AiErrors.protocol("响应不是合法 JSON"))
        }
        return parseResponse(json)
    }

    fun parseResponse(json: JSONObject): ResponsesResult {
        val output = mutableListOf<OutputItem>()
        val outputArray = json.arrayOrNull("output")
        if (outputArray != null) {
            for (i in 0 until outputArray.length()) {
                val item = outputArray.optJSONObject(i) ?: continue
                output += parseOutputItem(item)
            }
        }
        val errorMessage = json.objOrNull("error")?.let { err ->
            err.stringOrNull("message") ?: err.stringOrNull("type")
        }
        val incomplete = json.objOrNull("incomplete_details")?.stringOrNull("reason")
            ?: json.stringOrNull("status")?.takeIf { it == "incomplete" }?.let { "incomplete" }
        return ResponsesResult(
            id = json.stringOrNull("id"),
            model = json.stringOrNull("model"),
            status = json.stringOrNull("status"),
            output = output,
            usage = TokenUsage.fromJson(json.objOrNull("usage")),
            errorMessage = errorMessage,
            incompleteReason = incomplete,
        )
    }

    fun parseOutputItem(json: JSONObject): OutputItem {
        val type = json.stringOrNull("type") ?: "unknown"
        return when (type) {
            "reasoning" -> OutputItem.Reasoning(
                text = extractReasoningText(json),
                raw = json,
            )
            "message" -> OutputItem.Message(
                text = extractMessageText(json),
                role = json.stringOrNull("role"),
                raw = json,
            )
            "function_call" -> OutputItem.FunctionCall(
                callId = json.stringOrNull("call_id") ?: json.stringOrNull("id").orEmpty(),
                name = json.stringOrNull("name").orEmpty(),
                arguments = rawArguments(json),
                raw = json,
            )
            else -> OutputItem.Unknown(type = type, raw = json)
        }
    }

    /** reasoning item 的文本可能来自 content[]（reasoning_text）或 summary[]。 */
    private fun extractReasoningText(json: JSONObject): String {
        val parts = mutableListOf<String>()
        json.arrayOrNull("content")?.forEachObject { part ->
            val text = part.stringOrNull("text") ?: part.stringOrNull("reasoning_text")
            if (!text.isNullOrBlank()) parts += text
        }
        json.arrayOrNull("summary")?.forEachObject { part ->
            val text = part.stringOrNull("text")
            if (!text.isNullOrBlank()) parts += text
        }
        return parts.joinToString("\n")
    }

    /** message item 的文本来自 content[] 里各 output_text/text part。 */
    private fun extractMessageText(json: JSONObject): String {
        val content = json.opt("content")
        if (content is String) return content
        val parts = mutableListOf<String>()
        json.arrayOrNull("content")?.forEachObject { part ->
            val text = part.stringOrNull("text")
            if (!text.isNullOrBlank()) parts += text
        }
        return parts.joinToString("\n")
    }

    private fun rawArguments(json: JSONObject): String {
        if (!json.has("arguments") || json.isNull("arguments")) return ""
        val value = json.opt("arguments")
        return when (value) {
            is String -> value
            is JSONObject -> value.toString()
            is JSONArray -> value.toString()
            else -> value.toString()
        }
    }

    private inline fun JSONArray.forEachObject(block: (JSONObject) -> Unit) {
        for (i in 0 until length()) {
            optJSONObject(i)?.let(block)
        }
    }
}
