package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.ToolDefinition

/**
 * 粗粒度 token 估算（用于上下文预算，不追求精确）：
 * 字符数 / 4，向上取整。中英文混排时略低估，controller 还会用上一轮真实
 * `usage.input_tokens` 校正（[ChatContextManager.noteActualInputTokens]）。
 */
class AiTokenEstimator {

    /**
     * 工具定义 token 估算缓存：schema 是静态的，但 [ChatContextManager] 在压缩循环里
     * 会反复估算；若每次都 `JSONObject.toString()` 12 个 schema，会把 CPU 拖满
     * （Lead 用 jstack 抓到过 100% CPU）。按 list 身份缓存，工具集不变就只算一次。
     */
    private var cachedToolsRef: List<ToolDefinition>? = null
    private var cachedToolsTokens: Int = 0

    fun estimate(text: String?): Int {
        if (text.isNullOrEmpty()) return 0
        return (text.length + 3) / 4
    }

    /**
     * 单个 input item 的估算：消息/tool 调用/结果都直接按**已有字符串长度**算，
     * 不做 JSON 序列化（避免大对象/深层结构开销）；Raw item 才序列化并带大小上限。
     */
    fun estimate(item: InputItem): Int = when (item) {
        is InputItem.UserText -> estimate(item.text) + ROLE_OVERHEAD_TOKENS
        is InputItem.AssistantText -> estimate(item.text) + ROLE_OVERHEAD_TOKENS
        is InputItem.FunctionCall ->
            estimate(item.name) + estimate(item.arguments) + CALL_OVERHEAD_TOKENS
        is InputItem.FunctionCallOutput -> estimate(item.output) + OUTPUT_OVERHEAD_TOKENS
        is InputItem.Raw -> estimateRaw(item)
    }

    fun estimate(items: List<InputItem>): Int = items.sumOf { estimate(it) }

    fun estimateTool(tool: ToolDefinition): Int = estimate(tool.toJson().toString())

    fun estimateTools(tools: List<ToolDefinition>): Int {
        val cached = cachedToolsRef
        if (cached != null && cached === tools) return cachedToolsTokens
        val value = tools.sumOf { estimateTool(it) }
        cachedToolsRef = tools
        cachedToolsTokens = value
        return value
    }

    /** instructions + tools schema + input items 的估算总和。 */
    fun estimateRequest(
        instructions: String,
        tools: List<ToolDefinition>,
        items: List<InputItem>,
    ): Int = estimate(instructions) + estimateTools(tools) + estimate(items)

    private fun estimateRaw(item: InputItem.Raw): Int {
        val json = item.json
        // 防超大/异常结构：先看字段数，超过上限直接按上限估算，不再序列化。
        if (json.length() > RAW_MAX_FIELDS) return RAW_CAP_TOKENS
        val text = runCatching { json.toString() }.getOrNull() ?: return RAW_CAP_TOKENS
        return estimate(text).coerceAtMost(RAW_CAP_TOKENS)
    }

    private companion object {
        const val ROLE_OVERHEAD_TOKENS = 2
        const val CALL_OVERHEAD_TOKENS = 8
        const val OUTPUT_OVERHEAD_TOKENS = 4
        const val RAW_MAX_FIELDS = 64
        const val RAW_CAP_TOKENS = 2_000
    }
}
