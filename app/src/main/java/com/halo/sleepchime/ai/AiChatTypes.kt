package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.TokenUsage
import java.time.Instant

/** 消息角色（工具卡嵌在 [AiRole.ASSISTANT] 消息里）。 */
enum class AiRole { USER, ASSISTANT }

/** 工具卡状态（UI 规范 §3.3：RUNNING / SUCCESS / ERROR / CANCELLED）。 */
enum class AiToolCallStatus { RUNNING, SUCCESS, ERROR, CANCELLED }

/** UI 上的一张工具调用卡（一次 function call 的生命周期）。 */
data class AiToolCallUi(
    val id: String,
    val name: String,
    val argumentsJson: String,
    val status: AiToolCallStatus = AiToolCallStatus.RUNNING,
    /** 成功时的工具输出（原始 JSON 字符串；UI 折叠展示）。 */
    val output: String? = null,
    /** 失败时的中文错误（UI 展开后展示）。 */
    val error: String? = null,
    val durationMs: Long = 0,
    val startedAt: Instant = Instant.now(),
)

/** 用量统计（单轮 / 整个会话）。[durationMs] 为整轮（含工具循环）耗时。 */
data class AiUsage(
    val inputTokens: Long = 0,
    val cachedTokens: Long = 0,
    val outputTokens: Long = 0,
    val reasoningTokens: Long = 0,
    /** 本轮发起的模型请求数（工具循环会 >1）。 */
    val requests: Int = 0,
    val durationMs: Long = 0,
) {
    val totalTokens: Long get() = inputTokens + outputTokens

    /** 缓存命中率 0..1（cachedTokens / inputTokens）。 */
    val cacheHitRate: Float
        get() = if (inputTokens > 0) cachedTokens.toFloat() / inputTokens.toFloat() else 0f

    fun plus(other: AiUsage): AiUsage = AiUsage(
        inputTokens = inputTokens + other.inputTokens,
        cachedTokens = cachedTokens + other.cachedTokens,
        outputTokens = outputTokens + other.outputTokens,
        reasoningTokens = reasoningTokens + other.reasoningTokens,
        requests = requests + other.requests,
        durationMs = durationMs + other.durationMs,
    )

    companion object {
        val ZERO = AiUsage()

        fun of(usage: TokenUsage, requests: Int = 1, durationMs: Long = 0): AiUsage = AiUsage(
            inputTokens = usage.inputTokens,
            cachedTokens = usage.cachedTokens,
            outputTokens = usage.outputTokens,
            reasoningTokens = usage.reasoningTokens,
            requests = requests,
            durationMs = durationMs,
        )
    }
}

/** 一条聊天消息。 */
data class AiChatMessage(
    val id: Long,
    val role: AiRole,
    val text: String,
    val at: Instant = Instant.now(),
    /** 本轮执行过的工具卡（按执行顺序；挂在助手消息上）。 */
    val toolCalls: List<AiToolCallUi> = emptyList(),
    /** 本轮用量（仅助手消息有；UI 底部用量小字）。 */
    val usage: AiUsage? = null,
    /** 用户点了「停止生成」/生成被中断。 */
    val interrupted: Boolean = false,
)

/** 错误卡内容（UI 规范 §3.7）。 */
data class AiChatErrorInfo(
    val kind: AiErrorKind,
    val message: String,
    val retryable: Boolean,
    val statusCode: Int? = null,
    val detail: String? = null,
    val at: Instant = Instant.now(),
) {
    companion object {
        fun from(error: AiError, at: Instant = Instant.now()): AiChatErrorInfo = AiChatErrorInfo(
            kind = error.kind,
            message = error.message,
            retryable = error.retryable,
            statusCode = error.statusCode,
            detail = error.detail,
            at = at,
        )
    }
}

/** 一轮对话的进行阶段（UI 用来显示「正在输入 / 正在执行工具」）。 */
enum class AiTurnPhase { IDLE, WAITING, STREAMING, TOOL_CALL, COMPRESSING }

/** 上下文/缓存统计（UI 副标题、设置页缓存命中率、QA 证据）。 */
data class AiContextStats(
    val estimatedInputTokens: Int = 0,
    val maxInputTokens: Int = 24_000,
    val itemCount: Int = 0,
    val memorySummaryChars: Int = 0,
    val lastCompressed: Boolean = false,
    /** 稳定前缀指纹（instructions+tools 的 SHA-256 前 8 位），用于验证缓存前缀没变。 */
    val prefixFingerprint: String = "",
) {
    val usageRatio: Float
        get() = if (maxInputTokens > 0) (estimatedInputTokens.toFloat() / maxInputTokens).coerceIn(0f, 1f) else 0f
}

/**
 * AI 睡眠管家的完整 UI 状态（单一状态源，UI 只读本对象）。
 *
 * 对应 UI 规范 §3：messages / streaming / toolCalls / error / usage。
 */
data class AiChatState(
    val messages: List<AiChatMessage> = emptyList(),
    val phase: AiTurnPhase = AiTurnPhase.IDLE,
    /** 当前流式增量文本（UI 拼接在气泡末尾；完成时并入 [messages]）。 */
    val streamingText: String = "",
    /** 是否收到过 reasoning 增量（UI 显示「正在思考…」）。 */
    val reasoningActive: Boolean = false,
    /** 当前轮正在执行/刚执行完的工具卡（实时状态）。 */
    val activeToolCalls: List<AiToolCallUi> = emptyList(),
    val error: AiChatErrorInfo? = null,
    /** 整个会话累计用量（顶栏/设置页展示）。 */
    val sessionUsage: AiUsage = AiUsage.ZERO,
    /** 最近一轮用量（消息底部小字）。 */
    val lastTurnUsage: AiUsage? = null,
    val context: AiContextStats = AiContextStats(),
    /** 轻提示：为节省上下文已压缩（UI bodySmall 显示后清除）。 */
    val contextNotice: String? = null,
    /** 是否已完成磁盘会话恢复（UI 在此之前显示加载态）。 */
    val loaded: Boolean = false,
) {
    val streaming: Boolean get() = phase != AiTurnPhase.IDLE

    val hasUsage: Boolean get() = sessionUsage.requests > 0

    /** 会话缓存命中率（无数据为 null，UI 显示「--」）。 */
    val cacheHitRate: Float? get() = if (hasUsage) sessionUsage.cacheHitRate else null

    /** 有历史用户消息且当前空闲时允许「重试」。 */
    val canRetry: Boolean
        get() = !streaming && error != null && messages.any { it.role == AiRole.USER }

    /** 最后一条用户消息文本（重试/调试用）。 */
    val lastUserText: String?
        get() = messages.lastOrNull { it.role == AiRole.USER }?.text
}

/**
 * 一次聊天运行配置（由 [AiChatFeature] 从 AppSettings 组装；测试可直接构造）。
 */
data class AiChatConfig(
    val enabled: Boolean = true,
    val model: String = "deepseek-flash",
    /** 工具循环最多轮数（防死循环）。 */
    val maxRounds: Int = 6,
    val budget: ContextBudget = ContextBudget(),
    val stream: Boolean = true,
    val temperature: Double? = null,
    /**
     * 思考强度。默认 `"none"`（research/v02-deepseek-api.md §4 实测：none → reasoning_tokens=0、
     * 无 reasoning item、首 token 更快更省）；复杂分析可显式传 low/high/max。
     */
    val reasoningEffort: String? = "none",
    /** 稳定系统提示词（不含当前日期/摘要；摘要由 context 追加）。 */
    val baseInstructions: String = AiInstructions.buildInstructions("Asia/Shanghai", emptyList()),
    /**
     * 是否把 reasoning item 原样回传给模型。默认 **false**：
     * research §2.2/§5.3 建议不存不传 reasoning（省 token、前缀更简单），
     * 且默认 effort=none 时本来就没有 reasoning item。
     */
    val echoReasoningItems: Boolean = false,
) {
    companion object {
        fun default(
            timeZoneId: String = "Asia/Shanghai",
            toolNames: List<String> = emptyList(),
            model: String = "deepseek-flash",
        ): AiChatConfig = AiChatConfig(
            model = model,
            baseInstructions = AiInstructions.buildInstructions(timeZoneId, toolNames),
        )
    }
}
