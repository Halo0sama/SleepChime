package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.OutputItem
import com.halo.sleepchime.ai.protocol.ResponsesRequest
import com.halo.sleepchime.ai.protocol.ResponsesResult
import com.halo.sleepchime.ai.protocol.ResponsesStreamEvent
import com.halo.sleepchime.ai.protocol.ToolDefinition
import com.halo.sleepchime.ai.tools.AiToolExecutor
import com.halo.sleepchime.ai.tools.ToolCallRequest
import com.halo.sleepchime.ai.tools.ToolOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

/**
 * AI 睡眠管家的会话控制器：唯一的状态源 [state] + 动作入口。
 *
 * 职责：
 * 1. 一轮对话 = 用户消息 → [ResponsesRequest]（稳定前缀 + 追加式 input）→ 流式/非流式生成
 *    → function_call 本地执行（[AiToolExecutor]）→ function_call_output 回传 → 继续生成，
 *    最多 [AiChatConfig.maxRounds] 轮防死循环；
 * 2. 上下文由 [ChatContextManager] 管理：超预算压缩旧轮次为摘要（instructions 尾部），
 *    其余情况 append-only，保证 DeepSeek 前缀缓存命中；
 * 3. 用量统计：每轮 `usage.input_tokens/cached_tokens/output_tokens` 计入会话，
 *    暴露 [AiUsage.cacheHitRate] 给 UI；
 * 4. 本地会话持久化：每轮结束/失败/停止后保存到 [AiChatSessionStore]（DataStore），
 *    重启后 [ensureLoaded] 恢复并复用同样的稳定前缀；
 * 5. 动作：send / stop / retry / clear（+ 演示注入 seedDemoConversation）。
 *
 * 线程模型：构造时注入 [scope]（生产用 App 级 scope，测试用 TestScope）；
 * 所有状态更新通过 [MutableStateFlow] 完成，可在任意线程 collect。
 */
class AiChatController(
    private val client: ResponsesClient,
    private val toolExecutor: AiToolExecutor,
    private val configProvider: () -> AiChatConfig,
    private val sessionStore: AiChatSessionStore = InMemoryAiChatSessionStore(),
    private val summarizer: ConversationSummarizer? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clock: () -> Instant = { Instant.now() },
    private val zoneId: () -> ZoneId = { ZoneId.systemDefault() },
) {
    private val _state = MutableStateFlow(AiChatState())
    val state: StateFlow<AiChatState> = _state.asStateFlow()

    private val context: ChatContextManager by lazy { ChatContextManager(budget = configProvider().budget) }
    private val loadMutex = Mutex()

    private var loaded = false
    private var messageSeq = 0L
    private var turnJob: Job? = null
    private var turnGeneration = 0L

    // ================================================================== 生命周期

    /** 恢复上次会话（幂等；UI 进入聊天页时调用一次）。 */
    suspend fun ensureLoaded() {
        if (loaded) return
        loadMutex.withLock {
            if (loaded) return@withLock
            val snapshot = runCatching { sessionStore.load() }.getOrNull()
            if (snapshot != null) {
                context.restore(snapshot.contextItems, snapshot.memorySummary)
                messageSeq = snapshot.messages.maxOfOrNull { it.id } ?: 0L
            }
            // 先置 loaded，保证 contextStats 能按恢复后的 items 估算。
            loaded = true
            _state.update {
                if (snapshot == null) {
                    it.copy(loaded = true)
                } else {
                    it.copy(
                        messages = snapshot.messages,
                        sessionUsage = snapshot.sessionUsage,
                        lastTurnUsage = snapshot.messages.lastOrNull { m -> m.usage != null }?.usage,
                        context = contextStats(configProvider(), lastCompressed = false),
                        loaded = true,
                    )
                }
            }
        }
    }

    // ================================================================== 动作

    /** 发送一条用户消息（生成中忽略；空白忽略）。 */
    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (_state.value.phase != AiTurnPhase.IDLE) return
        val generation = ++turnGeneration
        turnJob = scope.launch {
            runTurn(userText = trimmed, appendUserMessage = true, generation = generation)
        }
    }

    /** 停止当前生成（已生成的部分保留为「已停止」消息）。 */
    fun stop() {
        turnJob?.cancel()
    }

    /** 重试最后一条用户消息（只针对最后一条请求；失败/中断/重新生成都可用）。 */
    fun retry() {
        if (_state.value.phase != AiTurnPhase.IDLE) return
        val lastUserIndex = _state.value.messages.indexOfLast { it.role == AiRole.USER }
        if (lastUserIndex < 0) return
        val userText = _state.value.messages[lastUserIndex].text
        _state.update {
            it.copy(
                messages = it.messages.take(lastUserIndex + 1),
                error = null,
                lastTurnUsage = null,
                contextNotice = null,
                streamingText = "",
                reasoningActive = false,
                activeToolCalls = emptyList(),
            )
        }
        context.truncateAfterLastUserText()
        val generation = ++turnGeneration
        turnJob = scope.launch {
            runTurn(userText = userText, appendUserMessage = false, generation = generation)
        }
    }

    /** 清空会话（消息 + 上下文 + 摘要 + 用量 + 磁盘文件）。 */
    fun clear() {
        turnGeneration++
        turnJob?.cancel()
        turnJob = null
        context.reset()
        messageSeq = 0
        _state.value = AiChatState(loaded = true)
        scope.launch { runCatching { sessionStore.clear() } }
    }

    /** UI 点掉「较早的对话已压缩」提示。 */
    fun dismissContextNotice() {
        _state.update { it.copy(contextNotice = null) }
    }

    /** UI 点掉错误卡（不重试时）。 */
    fun dismissError() {
        _state.update { it.copy(error = null) }
    }

    /**
     * QA/截图用：注入一段示例会话（不调用网络）。
     * 仅用于 S24/S25 无 key 时的演示，正常流程不会调用。
     */
    fun seedDemoConversation() {
        clear()
        messageSeq = 0
        val now = clock()
        val userText = "明天有早课吗？今晚该几点睡？"
        val toolCall = AiToolCallUi(
            id = "demo_call_1",
            name = "get_recommendation",
            argumentsJson = """{"daysAhead":2}""",
            status = AiToolCallStatus.SUCCESS,
            output = """{"ok":true,"recommendation":{"recommendedBedtime":"23:40","targetWake":"07:00"}}""",
            durationMs = 86,
            startedAt = now.minusSeconds(12),
        )
        val reply = "明早 8:00 有「高等数学」，建议 23:40 前上床、07:00 起床。\n\n" +
            "依据：① 8:00 早课 + 45 分钟起床缓冲 → 07:00 起床；② 目标睡眠 7 小时 + 15 分钟入睡潜伏期；" +
            "③ 推荐时间已按 90 分钟睡眠周期微调。"
        val usage = AiUsage(
            inputTokens = 1_800,
            cachedTokens = 1_420,
            outputTokens = 180,
            reasoningTokens = 96,
            requests = 2,
            durationMs = 1_400,
        )
        val userMessage = AiChatMessage(id = nextId(), role = AiRole.USER, text = userText, at = now.minusSeconds(30))
        val assistantMessage = AiChatMessage(
            id = nextId(),
            role = AiRole.ASSISTANT,
            text = reply,
            at = now,
            toolCalls = listOf(toolCall),
            usage = usage,
        )
        context.restore(
            restoredItems = listOf(InputItem.UserText(userText), InputItem.AssistantText(reply)),
            summary = null,
        )
        _state.update {
            it.copy(
                messages = listOf(userMessage, assistantMessage),
                phase = AiTurnPhase.IDLE,
                sessionUsage = usage,
                lastTurnUsage = usage,
                context = contextStats(configProvider()),
                loaded = true,
            )
        }
    }

    // ================================================================== 核心轮次

    private suspend fun runTurn(userText: String, appendUserMessage: Boolean, generation: Long) {
        ensureLoaded()
        val config = configProvider()
        val startedAtMs = System.currentTimeMillis()
        val turnStartedAt = clock()

        if (appendUserMessage) {
            val userMessage = AiChatMessage(id = nextId(), role = AiRole.USER, text = userText, at = turnStartedAt)
            _state.update {
                it.copy(
                    messages = it.messages + userMessage,
                    error = null,
                    contextNotice = null,
                    lastTurnUsage = null,
                    streamingText = "",
                    reasoningActive = false,
                    activeToolCalls = emptyList(),
                )
            }
            context.append(InputItem.UserText(AiInstructions.formatUserMessage(userText, turnStartedAt, zoneId())))
        } else {
            _state.update {
                it.copy(
                    error = null,
                    contextNotice = null,
                    streamingText = "",
                    reasoningActive = false,
                    activeToolCalls = emptyList(),
                )
            }
        }

        if (!config.enabled) {
            applyError(AiErrors.disabled(), generation)
            return
        }

        val toolCalls = mutableListOf<AiToolCallUi>()
        var turnUsage = AiUsage.ZERO
        try {
            // 1) 上下文预算：超限时把最旧轮次压缩进长期摘要（稳定前缀只在此时变化）。
            if (context.isOverBudget(config.baseInstructions, toolExecutor.tools)) {
                _state.update { it.copy(phase = AiTurnPhase.COMPRESSING) }
                val compression = context.compactIfNeeded(
                    baseInstructions = config.baseInstructions,
                    tools = toolExecutor.tools,
                    summarizer = summarizer,
                )
                if (compression.compressed) {
                    _state.update {
                        it.copy(
                            contextNotice = ContextCompression.NOTICE,
                            context = contextStats(config, lastCompressed = true),
                        )
                    }
                }
            }
            _state.update { it.copy(context = contextStats(config)) }

            // 2) 生成 + 工具循环（最多 maxRounds 次模型请求）。
            var round = 0
            while (true) {
                if (generation != turnGeneration) throw CancellationException("turn superseded")
                round++
                if (round > config.maxRounds) throw AiException(AiErrors.toolRoundsExceeded(config.maxRounds))
                _state.update {
                    it.copy(
                        phase = AiTurnPhase.WAITING,
                        streamingText = "",
                        reasoningActive = false,
                        activeToolCalls = toolCalls.toList(),
                    )
                }
                val request = buildRequest(config)
                val itemCountAtRequest = context.itemCount
                val roundStartedAtMs = System.currentTimeMillis()
                val result = executeRound(request, generation)
                val roundUsage = AiUsage.of(
                    usage = result.usage,
                    requests = 1,
                    durationMs = System.currentTimeMillis() - roundStartedAtMs,
                )
                turnUsage = turnUsage.plus(roundUsage)
                context.noteActualInputTokens(result.usage.inputTokens, itemCountAtRequest)
                _state.update {
                    it.copy(
                        sessionUsage = it.sessionUsage.plus(roundUsage),
                        lastTurnUsage = turnUsage,
                        context = contextStats(config),
                    )
                }
                appendResultToContext(result, config.echoReasoningItems)

                val functionCalls = result.functionCalls
                if (functionCalls.isEmpty()) {
                    val text = result.text.trim()
                    if (text.isEmpty()) throw AiException(AiErrors.upstream("模型没有返回内容"))
                    finishTurn(
                        generation = generation,
                        text = text,
                        toolCalls = toolCalls,
                        turnUsage = turnUsage,
                        startedAtMs = startedAtMs,
                        config = config,
                    )
                    return
                }
                if (round >= config.maxRounds) {
                    throw AiException(AiErrors.toolRoundsExceeded(config.maxRounds))
                }
                // 3) 顺序执行工具（副作用工具逐个执行，异常转错误文本继续对话）。
                for (call in functionCalls) {
                    if (generation != turnGeneration) throw CancellationException("turn superseded")
                    executeTool(call, toolCalls, generation)
                }
                _state.update {
                    it.copy(
                        phase = AiTurnPhase.WAITING,
                        context = contextStats(config),
                        activeToolCalls = toolCalls.toList(),
                    )
                }
            }
        } catch (e: CancellationException) {
            if (generation == turnGeneration) {
                withContext(NonCancellable) {
                    finishInterrupted(generation, toolCalls, turnUsage, startedAtMs, config)
                }
            }
            throw e
        } catch (e: AiException) {
            applyError(e.error, generation, toolCalls)
        } catch (t: Throwable) {
            applyError(AiErrors.unknown(t), generation, toolCalls)
        }
    }

    /** 执行一轮模型请求（流式或非流式），返回权威响应。 */
    private suspend fun executeRound(request: ResponsesRequest, generation: Long): ResponsesResult {
        if (!request.stream) {
            _state.update { it.copy(phase = AiTurnPhase.WAITING) }
            val result = client.createResponse(request)
            result.errorMessage?.let { throw AiException(AiErrors.upstream(it)) }
            if (!result.completed) throw AiException(AiErrors.interrupted())
            return result
        }
        _state.update { it.copy(phase = AiTurnPhase.STREAMING, streamingText = "", reasoningActive = false) }
        val buffer = StringBuilder()
        var completed: ResponsesResult? = null
        var failure: AiError? = null
        client.streamResponse(request).collect { event ->
            if (generation != turnGeneration) throw CancellationException("turn superseded")
            when (event) {
                is ResponsesStreamEvent.TextDelta -> {
                    buffer.append(event.delta)
                    _state.update { it.copy(streamingText = buffer.toString()) }
                }
                is ResponsesStreamEvent.ReasoningDelta -> {
                    if (!_state.value.reasoningActive) {
                        _state.update { it.copy(reasoningActive = true) }
                    }
                }
                is ResponsesStreamEvent.Completed -> completed = event.response
                is ResponsesStreamEvent.Failed -> failure = event.error
                else -> Unit
            }
        }
        failure?.let { throw AiException(it) }
        val result = completed ?: throw AiException(AiErrors.interrupted())
        result.errorMessage?.let { throw AiException(AiErrors.upstream(it)) }
        if (!result.completed) throw AiException(AiErrors.interrupted())
        return result
    }

    /** 把本轮响应的 output 追加进上下文（下一轮请求的前缀因此保持稳定）。 */
    private fun appendResultToContext(result: ResponsesResult, echoReasoning: Boolean) {
        for (item in result.output) {
            when (item) {
                is OutputItem.Reasoning -> {
                    if (echoReasoning) item.raw?.let { context.append(InputItem.Raw(it)) }
                }
                is OutputItem.Message -> {
                    if (item.text.isNotBlank()) context.append(InputItem.AssistantText(item.text))
                }
                is OutputItem.FunctionCall -> {
                    // research §2.2：把模型返回的 function_call item 原样回传（含 id/status），
                    // 只把 arguments 补成合法 JSON 字符串；mock/合成响应没有 raw 时补一个等价结构。
                    val raw = item.raw ?: JSONObject().apply {
                        put("type", "function_call")
                        if (item.callId.isNotBlank()) put("call_id", item.callId)
                        put("name", item.name)
                    }
                    raw.put("arguments", item.arguments.ifBlank { "{}" })
                    context.append(InputItem.Raw(raw))
                }
                is OutputItem.Unknown -> Unit
            }
        }
    }

    /** 执行一次 function call，并把它写回上下文（function_call_output）。 */
    private suspend fun executeTool(
        call: OutputItem.FunctionCall,
        toolCalls: MutableList<AiToolCallUi>,
        generation: Long,
    ) {
        val running = AiToolCallUi(
            id = call.callId.ifBlank { "call_${toolCalls.size + 1}" },
            name = call.name,
            argumentsJson = call.arguments.ifBlank { "{}" },
            status = AiToolCallStatus.RUNNING,
            startedAt = clock(),
        )
        toolCalls += running
        _state.update {
            it.copy(phase = AiTurnPhase.TOOL_CALL, activeToolCalls = toolCalls.toList())
        }
        val startedAtMs = System.currentTimeMillis()
        val outcome: ToolOutcome = try {
            toolExecutor.execute(
                ToolCallRequest(
                    callId = call.callId,
                    name = call.name,
                    argumentsJson = call.arguments,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: AiException) {
            ToolOutcome.error(e.error.message)
        } catch (t: Throwable) {
            ToolOutcome.error("工具执行异常：${AiErrors.sanitize(t.message ?: t.javaClass.simpleName, null)}")
        }
        if (generation != turnGeneration) throw CancellationException("turn superseded")
        val finished = running.copy(
            status = if (outcome.isError) AiToolCallStatus.ERROR else AiToolCallStatus.SUCCESS,
            output = if (outcome.isError) null else outcome.output,
            error = if (outcome.isError) outcome.output else null,
            durationMs = System.currentTimeMillis() - startedAtMs,
        )
        val index = toolCalls.indexOf(running)
        if (index >= 0) toolCalls[index] = finished else toolCalls += finished
        val outputForModel = outcome.output.let {
            if (it.length <= MAX_TOOL_OUTPUT_CHARS) it
            else it.take(MAX_TOOL_OUTPUT_CHARS) + "…（工具结果过长已截断）"
        }
        context.append(InputItem.FunctionCallOutput(call.callId, outputForModel))
        _state.update { it.copy(activeToolCalls = toolCalls.toList()) }
    }

    // ================================================================== 收尾

    private suspend fun finishTurn(
        generation: Long,
        text: String,
        toolCalls: List<AiToolCallUi>,
        turnUsage: AiUsage,
        startedAtMs: Long,
        config: AiChatConfig,
    ) {
        if (generation != turnGeneration) return
        val finalUsage = turnUsage.copy(durationMs = System.currentTimeMillis() - startedAtMs)
        val message = AiChatMessage(
            id = nextId(),
            role = AiRole.ASSISTANT,
            text = text,
            at = clock(),
            toolCalls = toolCalls.toList(),
            usage = finalUsage,
        )
        _state.update {
            it.copy(
                messages = it.messages + message,
                phase = AiTurnPhase.IDLE,
                streamingText = "",
                reasoningActive = false,
                activeToolCalls = emptyList(),
                error = null,
                lastTurnUsage = finalUsage,
                context = contextStats(config),
            )
        }
        persist()
    }

    private suspend fun finishInterrupted(
        generation: Long,
        toolCalls: List<AiToolCallUi>,
        turnUsage: AiUsage,
        startedAtMs: Long,
        config: AiChatConfig,
    ) {
        if (generation != turnGeneration) return
        val current = _state.value
        val partial = current.streamingText.trim()
        val cancelledCalls = toolCalls.map { call ->
            if (call.status == AiToolCallStatus.RUNNING) {
                call.copy(status = AiToolCallStatus.CANCELLED, error = "已停止")
            } else {
                call
            }
        }
        val message = AiChatMessage(
            id = nextId(),
            role = AiRole.ASSISTANT,
            text = partial.ifBlank { "（已停止）" },
            at = clock(),
            toolCalls = cancelledCalls,
            usage = turnUsage.takeIf { it.requests > 0 },
            interrupted = true,
        )
        _state.update {
            it.copy(
                messages = it.messages + message,
                phase = AiTurnPhase.IDLE,
                streamingText = "",
                reasoningActive = false,
                activeToolCalls = emptyList(),
                context = contextStats(config),
            )
        }
        persist()
    }

    private suspend fun applyError(error: AiError, generation: Long, toolCalls: List<AiToolCallUi> = emptyList()) {
        if (generation != turnGeneration) return
        val config = runCatching { configProvider() }.getOrDefault(AiChatConfig())
        val current = _state.value
        val partial = current.streamingText.trim()
        val hasSomethingToShow = partial.isNotEmpty() || toolCalls.isNotEmpty()
        val extraMessages = if (hasSomethingToShow) {
            listOf(
                AiChatMessage(
                    id = nextId(),
                    role = AiRole.ASSISTANT,
                    text = partial.ifBlank { "（生成中断）" },
                    at = clock(),
                    toolCalls = toolCalls.map { call ->
                        if (call.status == AiToolCallStatus.RUNNING) {
                            call.copy(status = AiToolCallStatus.CANCELLED, error = "已停止")
                        } else {
                            call
                        }
                    },
                    interrupted = true,
                ),
            )
        } else {
            emptyList()
        }
        _state.update {
            it.copy(
                messages = it.messages + extraMessages,
                phase = AiTurnPhase.IDLE,
                streamingText = "",
                reasoningActive = false,
                activeToolCalls = emptyList(),
                error = AiChatErrorInfo.from(error, clock()),
                context = contextStats(config),
            )
        }
        persist()
    }

    private suspend fun persist() {
        val current = _state.value
        if (!current.loaded) return
        val snapshot = AiSessionSnapshot(
            messages = current.messages,
            contextItems = context.itemsSnapshot(),
            memorySummary = context.memorySummary,
            sessionUsage = current.sessionUsage,
            savedAt = clock(),
        )
        runCatching { sessionStore.save(snapshot) }
    }

    // ================================================================== 请求/统计

    private fun buildRequest(config: AiChatConfig): ResponsesRequest {
        val instructions = context.resolvedInstructions(config.baseInstructions)
        val tools = toolExecutor.tools
        val request = ResponsesRequest(
            model = config.model,
            instructions = instructions,
            input = context.itemsSnapshot(),
            tools = tools,
            toolChoice = "auto",
            stream = config.stream,
            temperature = config.temperature,
            reasoningEffort = config.reasoningEffort,
        )
        val fingerprint = fingerprintPrefix(instructions, tools)
        _state.update { it.copy(context = contextStats(config, prefixFingerprint = fingerprint)) }
        return request
    }

    private fun contextStats(
        config: AiChatConfig,
        lastCompressed: Boolean? = null,
        prefixFingerprint: String? = null,
    ): AiContextStats {
        val current = _state.value.context
        return AiContextStats(
            estimatedInputTokens = if (loaded) {
                context.estimatedTotalTokens(config.baseInstructions, toolExecutor.tools)
            } else {
                current.estimatedInputTokens
            },
            maxInputTokens = config.budget.maxInputTokens,
            itemCount = context.itemCount,
            memorySummaryChars = context.memorySummary?.length ?: 0,
            lastCompressed = lastCompressed ?: current.lastCompressed,
            prefixFingerprint = prefixFingerprint ?: current.prefixFingerprint,
        )
    }

    private fun nextId(): Long = ++messageSeq

    /** 稳定前缀指纹（instructions + tools schema 的 SHA-256 前 8 位），QA 可验证缓存前缀。 */
    private fun fingerprintPrefix(instructions: String, tools: List<ToolDefinition>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(instructions.toByteArray(Charsets.UTF_8))
        for (tool in tools) {
            digest.update(0)
            digest.update(tool.toJson().toString().toByteArray(Charsets.UTF_8))
        }
        return digest.digest().take(4).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val MAX_TOOL_OUTPUT_CHARS = 2_400
    }
}
