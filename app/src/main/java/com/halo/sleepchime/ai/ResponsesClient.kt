package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.ResponsesRequest
import com.halo.sleepchime.ai.protocol.ResponsesResult
import com.halo.sleepchime.ai.protocol.ResponsesStreamEvent
import kotlinx.coroutines.flow.Flow

/**
 * DeepSeek Responses 客户端抽象。测试/演示可注入 mock 实现（[AiChatController] 只依赖本接口）。
 */
interface ResponsesClient {

    /** 非流式：一次请求返回完整响应。失败抛 [AiException]。 */
    suspend fun createResponse(request: ResponsesRequest): ResponsesResult

    /** 流式：返回 SSE 语义事件流（最后应有 `Completed`；失败可能是 `Failed` 或抛 [AiException]）。 */
    fun streamResponse(request: ResponsesRequest): Flow<ResponsesStreamEvent>
}

/** 「测试连接」结果（设置页用；不抛异常）。 */
data class AiConnectionTestResult(
    val ok: Boolean,
    val model: String,
    val durationMs: Long,
    val error: AiError? = null,
    val usage: com.halo.sleepchime.ai.protocol.TokenUsage? = null,
)
