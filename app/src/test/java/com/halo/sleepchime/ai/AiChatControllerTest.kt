package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.OutputItem
import com.halo.sleepchime.ai.protocol.ResponsesRequest
import com.halo.sleepchime.ai.protocol.ResponsesResult
import com.halo.sleepchime.ai.protocol.ResponsesStreamEvent
import com.halo.sleepchime.ai.tools.AiToolExecutor
import com.halo.sleepchime.ai.tools.AiToolCatalog
import com.halo.sleepchime.ai.tools.ToolOutcome
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** AiChatController：流式/工具循环/停止/重试/清空/压缩/恢复（mock client，无网络）。 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AiChatControllerTest {

    private val fixedNow: Instant = Instant.parse("2026-10-18T15:12:00Z") // Asia/Shanghai 23:12 周日
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun TestScope.controller(
        client: ResponsesClient,
        toolExecutor: AiToolExecutor = FakeToolExecutor(),
        store: AiChatSessionStore = InMemoryAiChatSessionStore(),
        config: AiChatConfig = testConfig(),
    ): AiChatController = AiChatController(
        client = client,
        toolExecutor = toolExecutor,
        configProvider = { config },
        sessionStore = store,
        scope = this,
        clock = { fixedNow },
        zoneId = { shanghai },
    )

    // ------------------------------------------------------------------ 基本对话

    @Test
    fun `一轮对话：消息 用量 上下文 持久化 稳定前缀`() = runTest {
        val usage = tokenUsage(input = 1_000, cached = 800, output = 50)
        val client = FakeResponsesClient { _, _ -> messageResult("今晚 23:40 上床。", usage) }
        val store = InMemoryAiChatSessionStore()
        val controller = controller(client, store = store)

        controller.send("今晚几点睡？")
        advanceUntilIdle()

        val state = controller.state.value
        assertEquals(AiTurnPhase.IDLE, state.phase)
        assertEquals(2, state.messages.size)
        assertEquals(AiRole.USER, state.messages[0].role)
        assertEquals("今晚几点睡？", state.messages[0].text)
        assertEquals(AiRole.ASSISTANT, state.messages[1].role)
        assertEquals("今晚 23:40 上床。", state.messages[1].text)
        assertEquals(1, state.sessionUsage.requests)
        assertEquals(800L, state.sessionUsage.cachedTokens)
        assertEquals(0.8f, state.cacheHitRate!!, 0.0001f)

        // 请求：固定 instructions + 固定 tools + 用户消息尾部带当前时间
        val request = client.requests.single()
        assertEquals("deepseek-flash", request.model)
        assertEquals("auto", request.toolChoice)
        assertEquals("none", request.reasoningEffort)
        assertEquals(12, request.tools.size)
        assertTrue(request.stream)
        assertTrue(request.instructions.contains("Asia/Shanghai"))
        val userInput = request.input.first() as InputItem.UserText
        assertTrue(userInput.text.startsWith("今晚几点睡？"))
        assertTrue(userInput.text.contains("当前时间：2026-10-18 23:12 周日"))
        // 上下文 item 数：用户 + 助手
        assertEquals(2, state.context.itemCount)

        // 持久化
        assertNotNull(store.current())
        assertEquals(2, store.current()!!.messages.size)
        assertEquals(2, store.current()!!.contextItems.size)
    }

    @Test
    fun `非流式模式走 createResponse`() = runTest {
        val client = FakeResponsesClient { _, _ -> messageResult("好的。") }
        val controller = controller(client, config = testConfig(stream = false))
        controller.send("你好")
        advanceUntilIdle()
        assertEquals(AiTurnPhase.IDLE, controller.state.value.phase)
        assertEquals("好的。", controller.state.value.messages.last().text)
        assertEquals(1, client.requests.size)
        assertFalse(client.requests[0].stream)
    }

    @Test
    fun `流式增量更新 streamingText`() = runTest {
        val client = FakeResponsesClient { _, _ -> messageResult("你好！") }
        client.streamHandler = { _, _ ->
            listOf(
                ResponsesStreamEvent.TextDelta("你"),
                ResponsesStreamEvent.TextDelta("好"),
                ResponsesStreamEvent.Completed(messageResult("你好！")),
            )
        }
        val controller = controller(client)
        val seen = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.state.collect { seen += it.streamingText }
        }
        controller.send("hi")
        advanceUntilIdle()
        assertTrue(seen.contains("你"))
        assertTrue(seen.contains("你好"))
        assertEquals("你好！", controller.state.value.messages.last().text)
        assertEquals("", controller.state.value.streamingText)
    }

    // ------------------------------------------------------------------ 工具循环

    @Test
    fun `工具循环：function_call 执行后回传 function_call_output 再生成`() = runTest {
        val executor = FakeToolExecutor { call ->
            assertEquals("get_recommendation", call.name)
            ToolOutcome.success("""{"ok":true,"recommendation":{"bedtime":"23:40"}}""")
        }
        val client = FakeResponsesClient { index, _ ->
            if (index == 0) {
                resultOf(
                    OutputItem.FunctionCall("call_1", "get_recommendation", """{"daysAhead":2}"""),
                    usage = tokenUsage(input = 500, cached = 0, output = 20),
                )
            } else {
                messageResult("建议 23:40 上床。", tokenUsage(input = 800, cached = 600, output = 40))
            }
        }
        val controller = controller(client, toolExecutor = executor)
        controller.send("今晚几点睡")
        advanceUntilIdle()

        val state = controller.state.value
        assertEquals(AiTurnPhase.IDLE, state.phase)
        assertEquals(2, state.messages.size)
        val assistant = state.messages.last()
        assertEquals(1, assistant.toolCalls.size)
        assertEquals("get_recommendation", assistant.toolCalls[0].name)
        assertEquals(AiToolCallStatus.SUCCESS, assistant.toolCalls[0].status)
        assertTrue(assistant.toolCalls[0].output!!.contains("23:40"))
        assertEquals(1, executor.calls.size)
        assertEquals("""{"daysAhead":2}""", executor.calls[0].argumentsJson)

        // 第二轮请求：追加式前缀 + 原样 function_call item + function_call_output
        assertEquals(2, client.requests.size)
        val firstInput = client.requests[0].input
        val secondInput = client.requests[1].input
        assertEquals(firstInput, secondInput.take(firstInput.size))
        assertTrue(secondInput.any { it is InputItem.Raw && it.json.optString("type") == "function_call" })
        val outputItem = secondInput.filterIsInstance<InputItem.FunctionCallOutput>().single()
        assertEquals("call_1", outputItem.callId)
        assertTrue(outputItem.output.contains("23:40"))
        // 两轮用量累计
        assertEquals(2, state.sessionUsage.requests)
        assertEquals(600L, state.sessionUsage.cachedTokens)
    }

    @Test
    fun `工具执行失败：错误文本回传并继续对话`() = runTest {
        val executor = FakeToolExecutor { ToolOutcome.error("当前没有可取消的闹钟") }
        val client = FakeResponsesClient { index, _ ->
            if (index == 0) {
                resultOf(OutputItem.FunctionCall("call_1", "cancel_alarm", "{}"))
            } else {
                messageResult("现在没有闹钟可取消。")
            }
        }
        val controller = controller(client, toolExecutor = executor)
        controller.send("取消闹钟")
        advanceUntilIdle()

        val state = controller.state.value
        assertEquals(2, state.messages.size)
        val call = state.messages.last().toolCalls.single()
        assertEquals(AiToolCallStatus.ERROR, call.status)
        assertTrue(call.error!!.contains("没有可取消"))
        val output = client.requests[1].input.filterIsInstance<InputItem.FunctionCallOutput>().single()
        assertTrue(output.output.contains("没有可取消"))
    }

    @Test
    fun `工具执行抛异常也有兜底错误文本`() = runTest {
        val executor = FakeToolExecutor { throw RuntimeException("kaboom") }
        val client = FakeResponsesClient { index, _ ->
            if (index == 0) resultOf(OutputItem.FunctionCall("call_1", "get_settings", "{}"))
            else messageResult("查询失败了。")
        }
        val controller = controller(client, toolExecutor = executor)
        controller.send("看看设置")
        advanceUntilIdle()
        val call = controller.state.value.messages.last().toolCalls.single()
        assertEquals(AiToolCallStatus.ERROR, call.status)
        assertTrue(call.error!!.contains("工具执行异常"))
    }

    @Test
    fun `工具轮数超限后报错且不再执行副作用工具`() = runTest {
        val executor = FakeToolExecutor { ToolOutcome.success("""{"ok":true}""") }
        val client = FakeResponsesClient { _, _ ->
            resultOf(OutputItem.FunctionCall("call_1", "cancel_alarm", "{}"))
        }
        val controller = controller(client, toolExecutor = executor, config = testConfig(maxRounds = 2))
        controller.send("一直取消")
        advanceUntilIdle()
        val state = controller.state.value
        assertEquals(AiTurnPhase.IDLE, state.phase)
        assertEquals(AiErrorKind.TOOL_ROUNDS_EXCEEDED, state.error?.kind)
        assertTrue(state.error!!.retryable)
        // 第 1 轮的工具执行了；第 2 轮发现轮数用尽，不再执行（避免无限副作用）
        assertEquals(1, executor.calls.size)
    }

    // ------------------------------------------------------------------ 停止/重试/清空

    @Test
    fun `stop 保留已生成文本并标记 interrupted`() = runTest {
        val client = object : ResponsesClient {
            override suspend fun createResponse(request: ResponsesRequest): ResponsesResult =
                messageResult("unused")

            override fun streamResponse(request: ResponsesRequest) = flow {
                emit(ResponsesStreamEvent.TextDelta("你好"))
                awaitCancellation()
            }
        }
        val store = InMemoryAiChatSessionStore()
        val controller = controller(client, store = store)
        controller.send("hi")
        runCurrent()
        assertEquals(AiTurnPhase.STREAMING, controller.state.value.phase)
        assertEquals("你好", controller.state.value.streamingText)

        controller.stop()
        advanceUntilIdle()

        val state = controller.state.value
        assertEquals(AiTurnPhase.IDLE, state.phase)
        assertEquals("", state.streamingText)
        val last = state.messages.last()
        assertTrue(last.interrupted)
        assertTrue(last.text.contains("你好"))
        assertNotNull(store.current())
    }

    @Test
    fun `retry 重发最后一条用户消息并重建上下文尾部`() = runTest {
        val client = FakeResponsesClient { index, _ ->
            if (index == 0) throw AiException(AiErrors.network(java.io.IOException("offline")))
            else messageResult("这次成功了。")
        }
        val controller = controller(client)
        controller.send("今晚几点睡？")
        advanceUntilIdle()

        val failed = controller.state.value
        assertEquals(AiErrorKind.NETWORK, failed.error?.kind)
        assertTrue(failed.error!!.retryable)
        assertEquals(1, failed.messages.size) // 只有用户消息

        controller.retry()
        advanceUntilIdle()

        val retried = controller.state.value
        assertNull(retried.error)
        assertEquals(2, retried.messages.size)
        assertEquals("这次成功了。", retried.messages.last().text)
        assertEquals(2, client.requests.size)
        // 重试请求的 input 与第一次一致（半轮已从上下文截掉）
        assertEquals(client.requests[0].input, client.requests[1].input)
    }

    @Test
    fun `clear 清空消息 上下文 用量与磁盘`() = runTest {
        val client = FakeResponsesClient { _, _ -> messageResult("好的。") }
        val store = InMemoryAiChatSessionStore()
        val controller = controller(client, store = store)
        controller.send("hi")
        advanceUntilIdle()
        assertNotNull(store.current())

        controller.clear()
        advanceUntilIdle()

        val state = controller.state.value
        assertTrue(state.messages.isEmpty())
        assertEquals(AiUsage.ZERO, state.sessionUsage)
        assertEquals(0, state.context.itemCount)
        assertNull(store.current())
    }

    @Test
    fun `生成中 clear 不会留下中断消息`() = runTest {
        val client = object : ResponsesClient {
            override suspend fun createResponse(request: ResponsesRequest): ResponsesResult =
                messageResult("unused")

            override fun streamResponse(request: ResponsesRequest) = flow {
                emit(ResponsesStreamEvent.TextDelta("半截"))
                awaitCancellation()
            }
        }
        val controller = controller(client)
        controller.send("hi")
        runCurrent()
        assertEquals(1, controller.state.value.messages.size)

        controller.clear()
        advanceUntilIdle()
        assertTrue(controller.state.value.messages.isEmpty())
        assertEquals(AiTurnPhase.IDLE, controller.state.value.phase)
    }

    // ------------------------------------------------------------------ 恢复/错误/压缩

    @Test
    fun `ensureLoaded 恢复上次会话并在旧上下文后追加`() = runTest {
        val restoredItems = listOf(
            userItem("上次的问题"),
            assistantItem("上次的回答"),
        )
        val snapshot = AiSessionSnapshot(
            messages = listOf(
                AiChatMessage(1, AiRole.USER, "上次的问题", at = fixedNow.minusSeconds(60)),
                AiChatMessage(2, AiRole.ASSISTANT, "上次的回答", at = fixedNow.minusSeconds(30)),
            ),
            contextItems = restoredItems,
            sessionUsage = AiUsage(inputTokens = 500, cachedTokens = 200, outputTokens = 50, requests = 1),
            savedAt = fixedNow,
        )
        val store = InMemoryAiChatSessionStore(snapshot)
        val client = FakeResponsesClient { _, _ -> messageResult("新回答。") }
        val controller = controller(client, store = store)

        controller.ensureLoaded()
        assertEquals(2, controller.state.value.messages.size)
        assertEquals(1, controller.state.value.sessionUsage.requests)
        assertTrue(controller.state.value.loaded)

        controller.send("新问题")
        advanceUntilIdle()
        val request = client.requests.single()
        // 恢复的 2 条历史 + 本次新用户消息
        assertEquals(3, request.input.size)
        assertEquals(restoredItems, request.input.take(restoredItems.size))
        // 恢复的 2 条消息 + 新用户消息 + 新助手回答
        assertEquals(4, controller.state.value.messages.size)
    }

    @Test
    fun `缺少 API key 的错误可读且不可重试`() = runTest {
        val client = FakeResponsesClient { _, _ -> throw AiException(AiErrors.missingApiKey()) }
        val controller = controller(client, config = testConfig(stream = false))
        controller.send("hi")
        advanceUntilIdle()
        val error = controller.state.value.error!!
        assertEquals(AiErrorKind.MISSING_API_KEY, error.kind)
        assertFalse(error.retryable)
        assertTrue(error.message.contains("API Key"))
        assertTrue(controller.state.value.messages.size == 1)
    }

    @Test
    fun `设置里关闭 AI 时直接报 DISABLED 不发请求`() = runTest {
        val client = FakeResponsesClient { _, _ -> messageResult("不该到这里") }
        val controller = controller(client, config = testConfig(enabled = false))
        controller.send("hi")
        advanceUntilIdle()
        assertEquals(AiErrorKind.DISABLED, controller.state.value.error?.kind)
        assertTrue(client.requests.isEmpty())
        assertEquals(1, controller.state.value.messages.size) // 用户消息仍在
    }

    @Test
    fun `超预算时压缩旧轮次 摘要作为 input 首条 user 消息`() = runTest {
        val manyItems = buildList {
            repeat(12) { index ->
                add(userItem("旧问题$index " + "细节".repeat(60)))
                add(assistantItem("旧回答$index " + "内容".repeat(60)))
            }
        }
        val store = InMemoryAiChatSessionStore(
            AiSessionSnapshot(
                messages = emptyList(),
                contextItems = manyItems,
                memorySummary = null,
                savedAt = fixedNow,
            ),
        )
        val client = FakeResponsesClient { _, _ -> messageResult("新回答。") }
        val controller = controller(
            client,
            store = store,
            config = testConfig(budget = ContextBudget(maxInputTokens = 400, keepRecentTurns = 2)),
        )
        controller.ensureLoaded()
        controller.send("新问题")
        advanceUntilIdle()

        val state = controller.state.value
        assertNotNull(state.contextNotice)
        assertTrue(state.context.memorySummaryChars > 0)
        assertTrue(state.context.lastCompressed)
        val request = client.requests.single()
        val first = request.input.first()
        assertTrue(first is InputItem.UserText)
        assertTrue((first as InputItem.UserText).text.contains("【此前对话摘要】"))
        // instructions 不因压缩改变
        assertEquals(testConfig().baseInstructions, request.instructions)
    }

    @Test
    fun `seedDemoConversation 注入带工具卡的示例会话`() = runTest {
        val controller = controller(FakeResponsesClient())
        controller.seedDemoConversation()
        val state = controller.state.value
        assertEquals(2, state.messages.size)
        assertEquals(AiRole.ASSISTANT, state.messages.last().role)
        val toolCall = state.messages.last().toolCalls.single()
        assertEquals("get_recommendation", toolCall.name)
        assertEquals(AiToolCallStatus.SUCCESS, toolCall.status)
        assertEquals(1_420L, state.sessionUsage.cachedTokens)
        assertEquals(AiTurnPhase.IDLE, state.phase)
    }

    // ------------------------------------------------------------------ 上下文前缀稳定性

    @Test
    fun `多轮对话中 instructions 与 tools 逐字节不变`() = runTest {
        val client = FakeResponsesClient { _, _ -> messageResult("回答。") }
        val controller = controller(client)
        controller.send("第一问")
        advanceUntilIdle()
        controller.send("第二问")
        advanceUntilIdle()

        assertEquals(2, client.requests.size)
        val first = client.requests[0]
        val second = client.requests[1]
        assertEquals(first.instructions, second.instructions)
        assertEquals(
            first.tools.map { it.toJson().toString() },
            second.tools.map { it.toJson().toString() },
        )
        // 第二轮以第一轮 input 为前缀（只追加）
        assertEquals(first.input, second.input.take(first.input.size))
        // 工具集合固定 12 个
        assertEquals(AiToolCatalog.toolNames, second.tools.map { it.name })
    }

    @Test
    fun `工具输出过长时截断后回传模型`() = runTest {
        val huge = "x".repeat(10_000)
        val executor = FakeToolExecutor { ToolOutcome.success("{\"ok\":true,\"data\":\"$huge\"}") }
        val client = FakeResponsesClient { index, _ ->
            if (index == 0) resultOf(OutputItem.FunctionCall("call_1", "get_history", """{"days":7}"""))
            else messageResult("好了。")
        }
        val controller = controller(client, toolExecutor = executor)
        controller.send("查历史")
        advanceUntilIdle()
        val output = client.requests[1].input
            .filterIsInstance<InputItem.FunctionCallOutput>()
            .single()
        assertTrue(output.output.length <= 2_500)
        assertTrue(output.output.contains("已截断"))
    }

    @Test
    fun `JSON 错误响应体也会映射为可读错误`() = runTest {
        val client = FakeResponsesClient { _, _ ->
            resultOf(usage = tokenUsage()).copy(errorMessage = "max context length exceeded")
        }
        val controller = controller(client, config = testConfig(stream = false))
        controller.send("hi")
        advanceUntilIdle()
        val error = controller.state.value.error!!
        assertEquals(AiErrorKind.UPSTREAM, error.kind)
        assertTrue(error.message.contains("max context length exceeded"))
    }

    @Test
    fun `usage 缺失时预估上下文仍有值`() = runTest {
        val client = FakeResponsesClient { _, _ -> messageResult("ok", tokenUsage(0, 0, 0)) }
        val controller = controller(client)
        controller.send("hi")
        advanceUntilIdle()
        assertEquals(AiTurnPhase.IDLE, controller.state.value.phase)
        assertTrue(controller.state.value.context.estimatedInputTokens > 0)
        assertTrue(controller.state.value.context.prefixFingerprint.isNotEmpty())
    }

    @Test
    fun `自定义时钟与时区注入正确`() = runTest {
        val client = FakeResponsesClient { _, _ -> messageResult("好的") }
        val controller = controller(client)
        controller.send("hi")
        advanceUntilIdle()
        val userCtx = client.requests.single().input.first() as InputItem.UserText
        assertTrue(userCtx.text.contains("Asia/Shanghai"))
        assertTrue(userCtx.text.endsWith("）"))
    }

    @Test
    fun `factory 未使用的 StandardTestDispatcher 可用`() {
        // 防止测试文件未覆盖 dispatcher 类型（编译期约束）
        StandardTestDispatcher()
    }
}
