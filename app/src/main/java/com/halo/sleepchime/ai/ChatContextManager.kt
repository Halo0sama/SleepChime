package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.ToolDefinition

/** 上下文预算（可按会话覆盖）。默认 24k tokens，保留最近 3 轮完整对话。 */
data class ContextBudget(
    val maxInputTokens: Int = 24_000,
    /** 压缩后保留最近几轮完整对话（一轮 = 一条用户消息及其后的工具调用/结果）。 */
    val keepRecentTurns: Int = 3,
    /** 允许压缩到的最少轮数（防止把当前问题也压掉）。 */
    val minKeepRecentTurns: Int = 1,
)

/** 一次压缩的结果（controller 据此在 UI 显示「较早的对话已压缩」提示）。 */
data class ContextCompression(
    val compressed: Boolean = false,
    val removedItems: Int = 0,
    val summaryChanged: Boolean = false,
    val estimatedBefore: Int = 0,
    val estimatedAfter: Int = 0,
) {
    companion object {
        const val NOTICE = "为节省上下文，较早的对话已压缩。"
    }
}

/**
 * 会话上下文管理（对齐 research/v02-dsh-cache-notes.md 的 8 条缓存规则）：
 *
 * 1. **稳定前缀**：`instructions` 由 [AiInstructions] 生成后**永远不改**（含时区、
 *    角色规则、工具名；不含日期/摘要等易变内容），`tools` 顺序/内容冻结；
 * 2. **只追加不改写**：对话 item 只在尾部 append；
 * 3. **易变信息放尾部**：当前时间由 controller 附在用户消息末尾；
 * 4. **摘要不是 system**：长期摘要作为 **input 最前面的 user 消息**（[summaryMessage]），
 *    压缩时替换该头部消息、保留最近若干轮原文 —— instructions 保持一致，
 *    缓存只在压缩处失效一次；
 * 5. **真实用量校正**：上一轮 `usage.input_tokens` 作为估算下界，避免「字符/4」低估中文；
 * 6. 重试/停止时 [truncateAfterLastUserText] 清掉未完成半轮。
 *
 * 本类不做 I/O、不依赖 Android，可在 JVM 单测直接验证前缀稳定性与压缩行为。
 */
class ChatContextManager(
    private val budget: ContextBudget = ContextBudget(),
    private val estimator: AiTokenEstimator = AiTokenEstimator(),
    private val localSummarizer: LocalConversationSummarizer = LocalConversationSummarizer(),
) {
    /** 对话 item（不含摘要消息；摘要由 [memorySummary] 单独维护并拼到 input 最前）。 */
    private val items = mutableListOf<InputItem>()
    private var lastActualInputTokens: Long = 0
    private var lastRequestItemCount: Int = -1

    /** 长期记忆摘要（压缩产生；重启后从会话文件恢复）。 */
    var memorySummary: String? = null
        private set

    /** 当前 input 的 item 数（含摘要消息）。 */
    val itemCount: Int get() = items.size + if (hasSummary) 1 else 0

    private val hasSummary: Boolean get() = !memorySummary.isNullOrBlank()

    /** 摘要消息（压缩后放在 input 最前的 user 消息；无摘要为 null）。 */
    fun summaryMessage(): InputItem.UserText? =
        memorySummary?.takeIf { it.isNotBlank() }?.let { InputItem.UserText(AiInstructions.summaryMessageText(it)) }

    /** 本次请求要发送的完整 input（摘要消息 + 追加式历史）。 */
    fun itemsSnapshot(): List<InputItem> = buildList {
        summaryMessage()?.let { add(it) }
        addAll(items)
    }

    fun append(item: InputItem) {
        items += item
    }

    fun appendAll(newItems: List<InputItem>) {
        items += newItems
    }

    fun reset() {
        items.clear()
        memorySummary = null
        lastActualInputTokens = 0
        lastRequestItemCount = -1
    }

    fun restore(restoredItems: List<InputItem>, summary: String?) {
        items.clear()
        items += restoredItems
        memorySummary = summary?.takeIf { it.isNotBlank() }
        lastActualInputTokens = 0
        lastRequestItemCount = -1
    }

    /**
     * 记录上一轮请求的真实 input tokens。[itemCountAtRequest] 是发请求时
     * [itemCount] 的快照，用于估算之后追加 item 的增量。
     */
    fun noteActualInputTokens(tokens: Long, itemCountAtRequest: Int = itemCount) {
        if (tokens <= 0) return
        lastActualInputTokens = tokens
        lastRequestItemCount = itemCountAtRequest
    }

    /** instructions 不因压缩而改变（缓存前缀稳定）；保留此方法便于 controller 统一调用。 */
    fun resolvedInstructions(baseInstructions: String): String = baseInstructions

    /** 当前估算的输入 token 总数（含真实用量校正）。 */
    fun estimatedTotalTokens(baseInstructions: String, tools: List<ToolDefinition>): Int {
        val snapshot = itemsSnapshot()
        val local = estimator.estimateRequest(baseInstructions, tools, snapshot)
        if (lastActualInputTokens <= 0 || lastRequestItemCount < 0) return local
        val appended = if (snapshot.size > lastRequestItemCount) {
            estimator.estimate(snapshot.subList(lastRequestItemCount, snapshot.size))
        } else {
            0
        }
        return maxOf(local, (lastActualInputTokens + appended).toInt())
    }

    fun isOverBudget(baseInstructions: String, tools: List<ToolDefinition>): Boolean =
        estimatedTotalTokens(baseInstructions, tools) > budget.maxInputTokens

    /**
     * 超预算时压缩最旧的完整轮次：
     * - 从最旧一轮开始，把该轮 item 压成摘要（本地或模型），摘要替换 input 头部的
     *   「此前对话摘要」消息；
     * - 保留最近 [ContextBudget.keepRecentTurns] 轮原文，必要时压到
     *   [ContextBudget.minKeepRecentTurns] 轮；
     * - 单轮就超预算时退化为丢弃 reasoning item + 截断超大工具输出。
     */
    suspend fun compactIfNeeded(
        baseInstructions: String,
        tools: List<ToolDefinition>,
        summarizer: ConversationSummarizer? = null,
    ): ContextCompression {
        val estimatedBefore = estimatedTotalTokens(baseInstructions, tools)
        if (estimatedBefore <= budget.maxInputTokens) {
            return ContextCompression(estimatedBefore = estimatedBefore)
        }

        val effectiveSummarizer = summarizer ?: localSummarizer
        var removedItems = 0
        var summaryChanged = false

        // 两阶段压缩（DSH「压缩低频、批量」）：
        // ① 一次性把超出 keepRecentTurns 的旧轮次全部压成一条摘要（只调一次摘要器）；
        // ② 仍超预算时再降到 minKeepRecentTurns；仍超才做条目级裁剪。
        var targetKeepTurns = budget.keepRecentTurns.coerceAtLeast(budget.minKeepRecentTurns)
        val minKeepTurns = budget.minKeepRecentTurns.coerceAtLeast(1)
        while (estimatedTotalTokens(baseInstructions, tools) > budget.maxInputTokens) {
            val turns = splitTurns(items)
            if (turns.size > targetKeepTurns) {
                // 批量压缩：一次摘要调用处理所有旧轮次（成本低、语义连贯）。
                val oldTurns = turns.dropLast(targetKeepTurns)
                val oldItems = oldTurns.flatten()
                // warm 前缀原样重放：instructions + tools + 当前完整 input（含旧摘要消息）。
                val warmItems = itemsSnapshot()
                val summary = runCatching {
                    effectiveSummarizer.summarize(
                        SummarizerContext(
                            previousSummary = memorySummary,
                            oldItems = oldItems,
                            warmInstructions = baseInstructions,
                            warmTools = tools,
                            warmItems = warmItems,
                        ),
                    )
                }.getOrElse {
                    localSummarizer.summarize(
                        SummarizerContext(previousSummary = memorySummary, oldItems = oldItems),
                    )
                }
                if (!summary.isNullOrBlank() && summary != memorySummary) {
                    memorySummary = summary
                    summaryChanged = true
                }
                repeat(oldItems.size) { items.removeAt(0) }
                removedItems += oldItems.size
                lastActualInputTokens = 0
                lastRequestItemCount = -1
                continue
            }
            if (targetKeepTurns > minKeepTurns) {
                // 保留轮数仍太多，继续压到下限（下一轮循环触发批量压缩）。
                targetKeepTurns = minKeepTurns
                continue
            }
            // 没有可压缩的完整轮次：先丢 reasoning，再截断超大工具输出。
            val dropped = dropReasoningItems()
            removedItems += dropped
            if (dropped > 0) continue
            val truncated = truncateToolOutputs(AggressiveToolOutputChars)
            removedItems += truncated
            if (truncated > 0) continue
            break // 单条消息本身超预算：交给 API 报错，不无限循环。
        }

        return ContextCompression(
            compressed = removedItems > 0 || summaryChanged,
            removedItems = removedItems,
            summaryChanged = summaryChanged,
            estimatedBefore = estimatedBefore,
            estimatedAfter = estimatedTotalTokens(baseInstructions, tools),
        )
    }

    /**
     * 失败重试/停止后：删除最后一条用户消息之后的所有 item
     * （工具调用结果、未完成的 assistant 输出），保留用户问题本身。
     * 返回删除条数。
     */
    fun truncateAfterLastUserText(): Int {
        val index = items.indexOfLast { it is InputItem.UserText }
        if (index < 0) return 0
        val removed = items.size - index - 1
        while (items.size > index + 1) items.removeAt(items.size - 1)
        lastActualInputTokens = 0
        lastRequestItemCount = -1
        return removed
    }

    // ------------------------------------------------------------------ 内部

    private fun splitTurns(list: List<InputItem>): List<List<InputItem>> {
        val turns = mutableListOf<MutableList<InputItem>>()
        for (item in list) {
            if (turns.isEmpty()) {
                turns += mutableListOf(item)
            } else if (item is InputItem.UserText) {
                turns += mutableListOf(item)
            } else {
                turns.last().add(item)
            }
        }
        return turns
    }

    private fun dropReasoningItems(): Int {
        val before = items.size
        items.removeAll { it is InputItem.Raw }
        return before - items.size
    }

    private fun truncateToolOutputs(maxChars: Int): Int {
        var changed = 0
        for (i in items.indices) {
            val item = items[i]
            if (item !is InputItem.FunctionCallOutput) continue
            if (item.output.length <= maxChars) continue
            // 注意：截断后的结果必须 ≤ maxChars，否则下一轮循环会反复截断同一项 → 死循环。
            val budget = (maxChars - TRUNCATED_SUFFIX.length).coerceAtLeast(0)
            items[i] = item.copy(output = item.output.take(budget) + TRUNCATED_SUFFIX)
            changed++
        }
        return changed
    }

    private companion object {
        const val AggressiveToolOutputChars = 400
        const val TRUNCATED_SUFFIX = "…（已截断）"
    }
}
