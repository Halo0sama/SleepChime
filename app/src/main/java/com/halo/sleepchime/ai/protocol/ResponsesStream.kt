package com.halo.sleepchime.ai.protocol

import com.halo.sleepchime.ai.AiError
import com.halo.sleepchime.ai.AiErrorKind
import com.halo.sleepchime.ai.objOrNull
import com.halo.sleepchime.ai.stringOrNull
import org.json.JSONObject

/**
 * Responses SSE 语义事件。controller 只关心：
 * - [TextDelta]：增量文本（拼接到 UI 流式气泡）；
 * - [ReasoningDelta]：思考过程增量（UI 显示「正在思考」）；
 * - [ItemDone]：一个 output item 完成（function_call 的完整参数以 Completed 里的为准，这里供调试）；
 * - [Completed]：本轮最终响应（含 output/usage，权威数据）；
 * - [Failed]：服务端错误/截断。
 */
sealed interface ResponsesStreamEvent {
    data class TextDelta(val delta: String) : ResponsesStreamEvent
    data class ReasoningDelta(val text: String) : ResponsesStreamEvent
    data class FunctionCallArgsDelta(val itemId: String?, val delta: String) : ResponsesStreamEvent
    data class ItemDone(val outputIndex: Int, val item: OutputItem) : ResponsesStreamEvent
    data class Completed(val response: ResponsesResult) : ResponsesStreamEvent
    data class Failed(val error: AiError) : ResponsesStreamEvent
    data class Ignored(val type: String) : ResponsesStreamEvent
}

/**
 * 把 SSE 帧映射成 [ResponsesStreamEvent]。对未知事件类型保持宽容（[ResponsesStreamEvent.Ignored]），
 * 这样 DeepSeek 后续新增事件不会让客户端崩溃。
 */
object ResponsesStreamParser {

    fun parse(frame: SseFrame): ResponsesStreamEvent {
        val data = runCatching { JSONObject(frame.data) }.getOrNull()
            ?: return ResponsesStreamEvent.Ignored(frame.event ?: "unparseable")
        val type = data.stringOrNull("type") ?: frame.event ?: "unknown"
        return when (type) {
            "response.output_text.delta" -> ResponsesStreamEvent.TextDelta(
                data.stringOrNull("delta").orEmpty(),
            )

            "response.reasoning_text.delta",
            "response.reasoning_summary_text.delta",
            "response.reasoning.delta",
            -> ResponsesStreamEvent.ReasoningDelta(
                data.stringOrNull("delta").orEmpty(),
            )

            "response.function_call_arguments.delta" -> ResponsesStreamEvent.FunctionCallArgsDelta(
                itemId = data.stringOrNull("item_id"),
                delta = data.stringOrNull("delta").orEmpty(),
            )

            "response.output_item.done" -> {
                val item = data.objOrNull("item")
                if (item == null) {
                    ResponsesStreamEvent.Ignored(type)
                } else {
                    ResponsesStreamEvent.ItemDone(
                        outputIndex = data.optInt("output_index", 0),
                        item = ResponsesProtocol.parseOutputItem(item),
                    )
                }
            }

            "response.completed" -> {
                val response = data.objOrNull("response") ?: data
                ResponsesStreamEvent.Completed(ResponsesProtocol.parseResponse(response))
            }

            "response.incomplete" -> {
                val reason = data.objOrNull("response")
                    ?.objOrNull("incomplete_details")
                    ?.stringOrNull("reason")
                ResponsesStreamEvent.Failed(
                    AiError(
                        kind = AiErrorKind.UPSTREAM,
                        message = if (reason == "max_output_tokens") {
                            "回复达到最大输出长度被截断，可以让我继续说完或换个问法。"
                        } else {
                            "管家的回复不完整（${reason ?: "incomplete"}），请重试。"
                        },
                        retryable = true,
                    ),
                )
            }

            "response.failed" -> {
                val errorJson = data.objOrNull("response")?.objOrNull("error")
                    ?: data.objOrNull("error")
                val message = errorJson?.stringOrNull("message")
                    ?: data.stringOrNull("message")
                ResponsesStreamEvent.Failed(errorJson.errorFromJson(message))
            }

            "error" -> {
                val errorJson = data.objOrNull("error")
                val message = errorJson?.stringOrNull("message") ?: data.stringOrNull("message")
                ResponsesStreamEvent.Failed(errorJson.errorFromJson(message))
            }

            else -> ResponsesStreamEvent.Ignored(type)
        }
    }

    private fun JSONObject?.errorFromJson(fallbackMessage: String?): AiError {
        val message = fallbackMessage?.takeIf { it.isNotBlank() }
            ?: this?.stringOrNull("message")?.takeIf { it.isNotBlank() }
            ?: "管家服务返回错误，请稍后重试。"
        val code = this?.stringOrNull("code")?.toIntOrNull()
        return AiError(
            kind = AiErrorKind.UPSTREAM,
            message = "管家服务返回错误：$message",
            retryable = true,
            statusCode = code,
        )
    }
}
