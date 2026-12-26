package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.OutputItem
import com.halo.sleepchime.ai.protocol.ResponsesProtocol
import com.halo.sleepchime.ai.protocol.ResponsesRequest
import com.halo.sleepchime.ai.protocol.ToolDefinition

/**
 * 一次压缩所需的上下文。按 DSH 实践，[warmInstructions]/[warmTools]/[warmItems] 是
 * 「上一次路由请求的前缀原样重放」——摘要请求 = warm 前缀 + 尾部一条 user 压缩指令，
 * 这样压缩调用本身也能命中前缀缓存，且不会因为新写 system prompt 破坏缓存语义。
 */
data class SummarizerContext(
    val previousSummary: String?,
    val oldItems: List<InputItem>,
    /** 稳定 instructions（原样重放，可为空：本地摘要不需要）。 */
    val warmInstructions: String? = null,
    /** 工具定义（即使摘要不调用工具也要带上，保持 token 序列一致）。 */
    val warmTools: List<ToolDefinition> = emptyList(),
    /** 完整历史 input（含摘要消息；为空时退化为 [oldItems]）。 */
    val warmItems: List<InputItem> = emptyList(),
)

/**
 * 上下文压缩器：把一段较旧的对话 item 压成中文摘要。
 * 默认用本地启发式 [LocalConversationSummarizer]（零成本、确定性）；
 * 可选 [ModelConversationSummarizer]（warm 前缀 + 尾部指令，多花一次模型调用）。
 */
interface ConversationSummarizer {
    suspend fun summarize(context: SummarizerContext): String
}

/**
 * 本地摘要：把旧对话渲染成「用户/管家/工具调用/工具结果」行，截断到 [maxChars]。
 *
 * 特点：确定性（同样输入同样输出，便于单测），不消耗 token；信息有损，
 * 保留最近的若干行（越新的信息越重要）。
 */
class LocalConversationSummarizer(
    private val maxChars: Int = 1500,
    private val maxUserChars: Int = 80,
    private val maxAssistantChars: Int = 120,
    private val maxToolArgsChars: Int = 60,
    private val maxToolOutputChars: Int = 120,
) : ConversationSummarizer {

    override suspend fun summarize(context: SummarizerContext): String {
        val fresh = renderTranscript(context.oldItems)
        return fit(
            listOfNotNull(
                context.previousSummary?.trim()?.takeIf { it.isNotEmpty() },
                fresh.takeIf { it.isNotEmpty() },
            ).joinToString("\n"),
        )
    }

    /** 把 items 渲染成便于摘要的纯文本（也用于模型摘要器的降级/调试）。 */
    fun renderTranscript(items: List<InputItem>): String = items.mapNotNull { renderLine(it) }
        .joinToString("\n")
        .trim()

    private fun renderLine(item: InputItem): String? = when (item) {
        is InputItem.UserText -> "用户：${concise(item.text, maxUserChars)}"
        is InputItem.AssistantText -> "管家：${concise(item.text, maxAssistantChars)}"
        is InputItem.FunctionCall ->
            "工具调用 ${item.name}(${concise(item.arguments, maxToolArgsChars)})"
        is InputItem.FunctionCallOutput ->
            "工具结果：${concise(item.output, maxToolOutputChars)}"
        is InputItem.Raw -> when (val parsed = ResponsesProtocol.parseOutputItem(item.json)) {
            is OutputItem.Message -> "管家：${concise(parsed.text, maxAssistantChars)}"
            is OutputItem.FunctionCall ->
                "工具调用 ${parsed.name}(${concise(parsed.arguments, maxToolArgsChars)})"
            // reasoning item 不进入摘要（浪费字数且对用户无意义）。
            else -> null
        }
    }

    private fun concise(text: String, maxChars: Int): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        return if (flat.length <= maxChars) flat else flat.take(maxChars) + "…"
    }

    private fun fit(text: String): String {
        if (text.length <= maxChars) return text
        val lines = text.lines()
        val kept = ArrayDeque<String>()
        var used = 0
        for (i in lines.indices.reversed()) {
            val line = lines[i]
            if (used + line.length + 1 > maxChars) break
            kept.addFirst(line)
            used += line.length + 1
        }
        return if (kept.isEmpty()) text.takeLast(maxChars) else kept.joinToString("\n")
    }
}

/**
 * 可选的「模型摘要」：按 DSH 实践重放 warm 请求前缀（instructions + tools + 完整历史），
 * 在 input 末尾追加一条 user 压缩指令再请求；失败/超时/空结果时回退到本地摘要。
 *
 * 注意：即使摘要模型不调用工具也带 [SummarizerContext.warmTools]，保持 token 序列一致。
 */
class ModelConversationSummarizer(
    private val client: ResponsesClient,
    private val model: String = "deepseek-flash",
    private val fallback: LocalConversationSummarizer = LocalConversationSummarizer(),
    private val maxSummaryChars: Int = 600,
) : ConversationSummarizer {

    override suspend fun summarize(context: SummarizerContext): String {
        val warmItems = context.warmItems.ifEmpty { context.oldItems }
        if (warmItems.isEmpty() && context.oldItems.isEmpty()) return context.previousSummary.orEmpty()
        val instructions = context.warmInstructions
            ?: "你是中文对话压缩器，只输出摘要正文，保持事实准确。"
        val input = buildList {
            addAll(warmItems)
            add(InputItem.UserText(context.previousSummary?.let { previous ->
                "${AiInstructions.COMPACTION_INSTRUCTION}\n\n【已有摘要】\n$previous"
            } ?: AiInstructions.COMPACTION_INSTRUCTION))
        }
        val request = ResponsesRequest(
            model = model,
            instructions = instructions,
            input = input,
            // warm 前缀的一部分：即使不调用工具也带上，避免 token 序列与缓存前缀错位。
            tools = context.warmTools,
            toolChoice = null,
            stream = false,
            maxOutputTokens = 700,
            reasoningEffort = "none",
        )
        return runCatching {
            val text = client.createResponse(request).text.trim()
            if (text.isBlank()) fallback.summarize(context)
            else text.take(maxSummaryChars)
        }.getOrElse {
            fallback.summarize(context)
        }
    }
}
