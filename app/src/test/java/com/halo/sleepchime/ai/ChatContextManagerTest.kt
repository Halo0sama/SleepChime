package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.ResponsesRequest
import com.halo.sleepchime.ai.protocol.ResponsesResult
import com.halo.sleepchime.ai.tools.AiToolCatalog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 上下文预算/压缩/前缀稳定性（JVM 纯逻辑）。 */
class ChatContextManagerTest {

    private val tools = AiToolCatalog.definitions
    private val baseInstructions =
        AiInstructions.buildInstructions("Asia/Shanghai", AiToolCatalog.toolNames)

    private fun manager(
        maxTokens: Int = 24_000,
        keepRecentTurns: Int = 2,
        minKeepRecentTurns: Int = 1,
    ) = ChatContextManager(
        budget = ContextBudget(
            maxInputTokens = maxTokens,
            keepRecentTurns = keepRecentTurns,
            minKeepRecentTurns = minKeepRecentTurns,
        ),
    )

    private fun turn(index: Int, size: Int = 200): List<InputItem> = listOf(
        userItem("用户问题$index " + "问题".repeat(size / 2)),
        assistantItem("回答$index " + "内容".repeat(size / 2)),
    )

    @Test
    fun `预算内不压缩 前缀保持稳定`() {
        val context = manager()
        repeat(3) { context.appendAll(turn(it)) }
        assertEquals(6, context.itemCount)
        assertFalse(context.isOverBudget(baseInstructions, tools))
        val compression = runBlocking { context.compactIfNeeded(baseInstructions, tools) }
        assertFalse(compression.compressed)
        assertNull(context.memorySummary)
        // 不压缩 → instructions/items 都逐字不变（缓存前缀稳定）
        assertEquals(baseInstructions, context.resolvedInstructions(baseInstructions))
        assertEquals(6, context.itemsSnapshot().size)
        assertTrue(context.itemsSnapshot().none { it is InputItem.UserText && it.text.contains("此前对话摘要") })
    }

    @Test
    fun `append-only 时已有 items 前缀不变`() {
        val context = manager()
        context.append(userItem("第一问"))
        val snapshotBefore = context.itemsSnapshot()
        context.append(assistantItem("第一答"))
        context.append(userItem("第二问"))
        val after = context.itemsSnapshot()
        assertEquals(snapshotBefore, after.take(snapshotBefore.size))
    }

    @Test
    fun `超预算压缩旧轮次为摘要 摘要放在 input 首条 user 消息`() {
        val context = manager(maxTokens = 300, keepRecentTurns = 2)
        repeat(5) { context.appendAll(turn(it)) }
        assertTrue(context.isOverBudget(baseInstructions, tools))

        val compression = runBlocking { context.compactIfNeeded(baseInstructions, tools) }
        assertTrue(compression.compressed)
        assertTrue(compression.removedItems > 0)
        assertNotNull(context.memorySummary)
        assertTrue(context.memorySummary!!.contains("用户问题0"))
        assertTrue(context.itemCount < 10)
        assertTrue(compression.estimatedAfter <= compression.estimatedBefore)

        val snapshot = context.itemsSnapshot()
        // 摘要作为第一条 user 消息
        val first = snapshot.first()
        assertTrue(first is InputItem.UserText)
        assertTrue((first as InputItem.UserText).text.contains("【此前对话摘要】"))
        // 最近一轮原文保留
        assertTrue(snapshot.any { it is InputItem.UserText && it.text.contains("用户问题4") })
        // instructions 不因压缩改变（缓存前缀稳定）
        assertEquals(baseInstructions, context.resolvedInstructions(baseInstructions))
    }

    @Test
    fun `真实 input tokens 校正估算 触发压缩`() {
        // instructions + tools schema 本身就占不少 token，这里以本地估算为基准加余量。
        val localEstimate = manager().let { probe ->
            repeat(2) { probe.appendAll(turn(it)) }
            probe.estimatedTotalTokens(baseInstructions, tools)
        }
        val context = manager(maxTokens = localEstimate + 50, keepRecentTurns = 1)
        repeat(2) { context.appendAll(turn(it)) }
        assertFalse(context.isOverBudget(baseInstructions, tools))
        // 真实 usage 比本地估算大得多（中文字符/4 低估）→ 触发压缩
        context.noteActualInputTokens(localEstimate + 2_000L, context.itemCount)
        assertTrue(context.isOverBudget(baseInstructions, tools))
        val compression = runBlocking { context.compactIfNeeded(baseInstructions, tools) }
        assertTrue(compression.compressed)
    }

    @Test
    fun `单轮超长时丢弃 reasoning 并截断工具输出`() {
        val context = manager(maxTokens = 200, keepRecentTurns = 2)
        context.append(userItem("问题"))
        context.append(InputItem.Raw(reasoningItem("很长很长的思考过程")))
        context.append(InputItem.FunctionCallOutput("call_1", "x".repeat(3_000)))
        val compression = runBlocking { context.compactIfNeeded(baseInstructions, tools) }
        assertTrue(compression.compressed)
        val items = context.itemsSnapshot()
        assertFalse(items.any { it is InputItem.Raw })
        val output = items.filterIsInstance<InputItem.FunctionCallOutput>().first().output
        assertTrue(output.length < 3_000)
        assertTrue(output.length <= 400) // 截断后必须 ≤ 阈值，否则压缩循环会死循环
    }

    @Test
    fun `自定义摘要器收到 warm 前缀上下文并批量压缩旧轮次`() {
        // 预算：保留最近 2 轮时刚好不超，于是只触发一次批量压缩（3 个旧轮次一次压完）。
        val budgetForTwoTurns = manager().let { probe ->
            repeat(2) { probe.appendAll(turn(it)) }
            probe.estimatedTotalTokens(baseInstructions, tools)
        }
        var calls = 0
        var captured: SummarizerContext? = null
        val custom = object : ConversationSummarizer {
            override suspend fun summarize(context: SummarizerContext): String {
                calls++
                captured = context
                assertTrue(context.oldItems.isNotEmpty())
                return "自定义摘要：用户偏好早睡"
            }
        }
        val context = manager(maxTokens = budgetForTwoTurns + 10)
        repeat(5) { context.appendAll(turn(it)) }
        val compression = runBlocking { context.compactIfNeeded(baseInstructions, tools, custom) }
        assertTrue(compression.compressed)
        assertEquals(1, calls) // 批量压缩：一次摘要调用
        assertEquals("自定义摘要：用户偏好早睡", context.memorySummary)
        assertEquals(6, captured!!.oldItems.size) // 3 个旧轮次 = 6 items
        // warm 前缀：instructions 原样 + tools 原样 + 完整 input
        assertEquals(baseInstructions, captured!!.warmInstructions)
        assertTrue(captured!!.warmTools.isNotEmpty())
        assertTrue(captured!!.warmItems.isNotEmpty())
        assertNull(captured!!.previousSummary)
        // 只保留最近 2 轮原文
        assertEquals(4 + 1, context.itemCount) // 4 items + 摘要消息
    }

    @Test
    fun `多次压缩会累积摘要`() {
        val context = manager(maxTokens = 150, keepRecentTurns = 1)
        repeat(3) { context.appendAll(turn(it)) }
        runBlocking { context.compactIfNeeded(baseInstructions, tools) }
        val firstSummary = context.memorySummary
        assertNotNull(firstSummary)
        repeat(3) { context.appendAll(turn(it + 3)) }
        runBlocking { context.compactIfNeeded(baseInstructions, tools) }
        assertNotNull(context.memorySummary)
        assertNotEquals(firstSummary, context.memorySummary)
    }

    @Test
    fun `truncateAfterLastUserText 删除未完成的响应`() {
        val context = manager()
        context.append(userItem("q1"))
        context.append(assistantItem("a1"))
        context.append(userItem("q2"))
        context.append(InputItem.FunctionCall("call_1", "get_settings", "{}"))
        context.append(InputItem.FunctionCallOutput("call_1", """{"ok":true}"""))
        val removed = context.truncateAfterLastUserText()
        assertEquals(2, removed)
        assertEquals(3, context.itemCount)
        assertTrue(context.itemsSnapshot().last() is InputItem.UserText)
    }

    @Test
    fun `restore 与 reset`() {
        val context = manager()
        context.restore(listOf(userItem("hi"), assistantItem("hello")), "旧摘要")
        assertEquals(3, context.itemCount) // 摘要消息 + 2 条历史
        assertEquals("旧摘要", context.memorySummary)
        val first = context.itemsSnapshot().first()
        assertTrue(first is InputItem.UserText && first.text.contains("旧摘要"))
        context.reset()
        assertEquals(0, context.itemCount)
        assertNull(context.memorySummary)
        assertTrue(context.itemsSnapshot().isEmpty())
    }

    @Test
    fun `本地摘要确定性且受长度限制`() {
        val summarizer = LocalConversationSummarizer(maxChars = 100)
        val items = listOf(
            userItem("用户想调作息 " + "细节".repeat(50)),
            assistantItem("建议晚上十一点睡 " + "理由".repeat(50)),
            InputItem.FunctionCall("c1", "update_settings", """{"nightMinutes":420}"""),
            InputItem.FunctionCallOutput("c1", """{"ok":true}"""),
        )
        val first = runBlocking {
            summarizer.summarize(SummarizerContext(previousSummary = null, oldItems = items))
        }
        val second = runBlocking {
            summarizer.summarize(SummarizerContext(previousSummary = null, oldItems = items))
        }
        assertEquals(first, second)
        assertTrue(first.length <= 100)
        assertTrue(first.contains("工具调用 update_settings") || first.contains("用户："))
    }

    @Test
    fun `模型摘要器失败时回退本地摘要 并重放 warm 前缀`() {
        var capturedRequest: ResponsesRequest? = null
        val failingClient = object : ResponsesClient {
            override suspend fun createResponse(request: ResponsesRequest): ResponsesResult {
                capturedRequest = request
                throw AiException(AiErrors.network(java.io.IOException("boom")))
            }

            override fun streamResponse(request: ResponsesRequest) =
                throw UnsupportedOperationException()
        }
        val summarizer = ModelConversationSummarizer(failingClient)
        val context = SummarizerContext(
            previousSummary = "旧摘要",
            oldItems = listOf(userItem("hi")),
            warmInstructions = baseInstructions,
            warmTools = tools,
            warmItems = listOf(userItem("hi"), assistantItem("hello")),
        )
        val text = runBlocking { summarizer.summarize(context) }
        assertTrue(text.isNotEmpty())
        assertFalse(text.contains("boom"))
        // 重放 warm 前缀 + 尾部压缩指令：instructions/tools 不变，最后一条是 user 指令
        assertNotNull(capturedRequest)
        assertEquals(baseInstructions, capturedRequest!!.instructions)
        assertTrue(capturedRequest!!.tools.isNotEmpty())
        assertTrue(capturedRequest!!.input.last() is InputItem.UserText)
        assertTrue((capturedRequest!!.input.last() as InputItem.UserText).text.contains("压缩"))
        assertEquals("none", capturedRequest!!.reasoningEffort)
    }

    @Test
    fun `模型摘要器成功时使用模型摘要`() {
        val client = FakeResponsesClient { _, _ -> messageResult("用户目标：工作日 23:30 前睡。") }
        val summarizer = ModelConversationSummarizer(client)
        val context = SummarizerContext(
            previousSummary = null,
            oldItems = listOf(userItem("我一般几点睡比较好")),
            warmInstructions = baseInstructions,
            warmTools = tools,
            warmItems = listOf(userItem("我一般几点睡比较好")),
        )
        val text = runBlocking { summarizer.summarize(context) }
        assertEquals("用户目标：工作日 23:30 前睡。", text)
        assertEquals(1, client.requests.size)
        assertEquals(baseInstructions, client.requests[0].instructions)
        assertTrue(client.requests[0].stream.not())
    }
}
