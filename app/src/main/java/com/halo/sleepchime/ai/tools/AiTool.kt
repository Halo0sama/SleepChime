package com.halo.sleepchime.ai.tools

import com.halo.sleepchime.ai.protocol.ToolDefinition

/** 一次 function call 的执行请求。[argumentsJson] 是模型给的原始参数串（可能非法）。 */
data class ToolCallRequest(
    val callId: String,
    val name: String,
    val argumentsJson: String,
)

/** 工具执行结果。[output] 是回传给模型的 function_call_output 字符串（JSON 优先）。 */
data class ToolOutcome(
    val output: String,
    val isError: Boolean = false,
) {
    companion object {
        fun success(output: String): ToolOutcome = ToolOutcome(output, isError = false)

        fun error(message: String): ToolOutcome = ToolOutcome(
            output = org.json.JSONObject().put("ok", false).put("error", message).toString(),
            isError = true,
        )
    }
}

/**
 * 工具执行器。controller 只依赖本接口（工具定义 + 执行），
 * 生产实现是 [AiToolRegistry]（委托给 core 的 SleepChimeFacade），测试可注入 fake。
 */
interface AiToolExecutor {
    val tools: List<ToolDefinition>

    suspend fun execute(call: ToolCallRequest): ToolOutcome
}
