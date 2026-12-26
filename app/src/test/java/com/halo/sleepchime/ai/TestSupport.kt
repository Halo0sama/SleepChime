package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import com.halo.sleepchime.ai.protocol.OutputItem
import com.halo.sleepchime.ai.protocol.ResponsesRequest
import com.halo.sleepchime.ai.protocol.ResponsesResult
import com.halo.sleepchime.ai.protocol.ResponsesStreamEvent
import com.halo.sleepchime.ai.protocol.TokenUsage
import com.halo.sleepchime.ai.protocol.ToolDefinition
import com.halo.sleepchime.ai.tools.AiToolCatalog
import com.halo.sleepchime.ai.tools.AiToolExecutor
import com.halo.sleepchime.ai.tools.ToolCallRequest
import com.halo.sleepchime.ai.tools.ToolOutcome
import com.halo.sleepchime.core.facade.SleepChimeFacade
import com.halo.sleepchime.core.model.AppUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import org.json.JSONArray
import org.json.JSONObject

// ============================================================ JSON fixtures

fun usageJson(input: Long = 100, cached: Long = 0, output: Long = 20, reasoning: Long = 0): JSONObject =
    JSONObject().apply {
        put("input_tokens", input)
        put("input_tokens_details", JSONObject().put("cached_tokens", cached))
        put("output_tokens", output)
        put("output_tokens_details", JSONObject().put("reasoning_tokens", reasoning))
        put("total_tokens", input + output)
    }

fun messageItem(text: String, id: String = "msg_1"): JSONObject = JSONObject().apply {
    put("type", "message")
    put("id", id)
    put("status", "completed")
    put("role", "assistant")
    put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text)))
}

fun reasoningItem(text: String, id: String = "rs_1"): JSONObject = JSONObject().apply {
    put("type", "reasoning")
    put("id", id)
    put("status", "completed")
    put("summary", JSONArray())
    put("content", JSONArray().put(JSONObject().put("type", "reasoning_text").put("text", text)))
    put("encrypted_content", "enc_$id")
}

fun functionCallItem(
    callId: String,
    name: String,
    arguments: String,
    id: String = "fc_1",
): JSONObject = JSONObject().apply {
    put("type", "function_call")
    put("id", id)
    put("call_id", callId)
    put("name", name)
    put("arguments", arguments)
    put("status", "completed")
}

fun responseJson(
    vararg output: JSONObject,
    usage: JSONObject = usageJson(),
    status: String = "completed",
    error: JSONObject? = null,
): JSONObject = JSONObject().apply {
    put("id", "resp_test")
    put("object", "response")
    put("model", "deepseek-flash")
    put("status", status)
    put("output", JSONArray().apply { output.forEach { put(it) } })
    put("usage", usage)
    error?.let { put("error", it) }
}

fun tokenUsage(input: Long = 100, cached: Long = 0, output: Long = 20, reasoning: Long = 0): TokenUsage =
    TokenUsage(inputTokens = input, cachedTokens = cached, outputTokens = output, reasoningTokens = reasoning)

fun resultOf(
    vararg output: OutputItem,
    usage: TokenUsage = tokenUsage(),
): ResponsesResult = ResponsesResult(
    id = "resp_test",
    model = "deepseek-flash",
    status = "completed",
    output = output.toList(),
    usage = usage,
)

fun messageResult(text: String, usage: TokenUsage = tokenUsage()): ResponsesResult =
    resultOf(OutputItem.Message(text), usage = usage)

fun userItem(text: String): InputItem = InputItem.UserText(text)

fun assistantItem(text: String): InputItem = InputItem.AssistantText(text)

// ============================================================ fakes

/**
 * 可编排的 ResponsesClient：
 * - [onRequest] 按请求序号返回结果（非流式与流式共用）；
 * - [streamHandler] 可自定义流式事件（不设置则直接 Completed）。
 */
class FakeResponsesClient(
    private val onRequest: (Int, ResponsesRequest) -> ResponsesResult = { _, _ -> messageResult("好的。") },
) : ResponsesClient {

    val requests = mutableListOf<ResponsesRequest>()
    var streamHandler: ((Int, ResponsesRequest) -> List<ResponsesStreamEvent>)? = null
    private var count = 0

    override suspend fun createResponse(request: ResponsesRequest): ResponsesResult {
        val index = count++
        requests += request
        return onRequest(index, request)
    }

    override fun streamResponse(request: ResponsesRequest): Flow<ResponsesStreamEvent> {
        val index = count++
        requests += request
        val result = onRequest(index, request)
        return flow {
            val handler = streamHandler
            if (handler != null) {
                handler(index, request).forEach { emit(it) }
            } else {
                emit(ResponsesStreamEvent.TextDelta(result.text))
                emit(ResponsesStreamEvent.Completed(result))
            }
        }
    }
}

class FakeToolExecutor(
    override val tools: List<ToolDefinition> = AiToolCatalog.definitions,
    private val handler: suspend (ToolCallRequest) -> ToolOutcome = { ToolOutcome.success("""{"ok":true}""") },
) : AiToolExecutor {
    val calls = mutableListOf<ToolCallRequest>()

    override suspend fun execute(call: ToolCallRequest): ToolOutcome {
        calls += call
        return handler(call)
    }
}

/** 只读 mock facade：记录调用参数，返回可配置 JSON。 */
open class FakeFacade : SleepChimeFacade {

    override val state: StateFlow<AppUiState> = MutableStateFlow(AppUiState())

    var snapshotResult: String = """{"ok":true,"phase":"IDLE","dndActive":false,"todayWouldRing":true,"weekdays":"每天","settings":{"nightMinutes":420},"ai":{"enabled":true}}"""
    var updateSettingsResult: String = """{"ok":true}"""
    var manualSleepResult: String = """{"ok":true,"phase":"ARMED","ringAt":"2026-10-19T07:00:00Z"}"""
    var sleepTimerResult: String = """{"ok":true,"armed":true,"phase":"ARMED","kind":"NAP","minutes":120,"ringAt":"2026-10-30T07:22:00Z","message":"已开始小睡计时，120 分钟后叫醒你"}"""
    var cancelResult: String = """{"ok":true,"phase":"IDLE"}"""
    var snoozeResult: String = """{"ok":true,"phase":"ARMED"}"""
    var weekdayResult: String = """{"ok":true,"weekdays":"MON,TUE"}"""
    var reminderResult: String = """{"ok":true,"enabled":true}"""
    var historyResult: String = """{"ok":true,"entries":[]}"""
    var recommendationResult: String = """{"ok":true,"recommendation":null}"""
    var timetableResult: String = """{"ok":true,"timetable":{"imported":false}}"""
    var healthResult: String = """{"ok":true,"healthConnect":{"status":"READY"}}"""

    val calls = mutableListOf<String>()
    var lastSettingsPatch: String? = null
    var lastManualSleepOffset: Long? = null
    /** 最近一次 toolStartSleepTimer 调用：(kind, minutes, offsetMinutes)。 */
    var lastSleepTimer: Triple<String?, Int?, Long>? = null
    var lastSnoozeMinutes: Int? = null
    var lastWeekdays: String? = null
    var lastReminder: Pair<Boolean, Int?>? = null
    var lastHistoryDays: Int? = null
    var lastRecommendationDaysAhead: Int? = null
    var lastTimetableDaysAhead: Int? = null

    override fun snapshotJson(): String {
        calls += "snapshotJson"
        return snapshotResult
    }

    override fun toolUpdateSettings(patchJson: String): String {
        calls += "toolUpdateSettings"
        lastSettingsPatch = patchJson
        return updateSettingsResult
    }

    override fun toolManualSleep(offsetMinutes: Long): String {
        calls += "toolManualSleep"
        lastManualSleepOffset = offsetMinutes
        return manualSleepResult
    }

    override fun toolStartSleepTimer(kind: String?, minutes: Int?, offsetMinutes: Long): String {
        calls += "toolStartSleepTimer"
        lastSleepTimer = Triple(kind, minutes, offsetMinutes)
        return sleepTimerResult
    }

    override fun toolCancelAlarm(): String {
        calls += "toolCancelAlarm"
        return cancelResult
    }

    override fun toolSnoozeAlarm(minutes: Int): String {
        calls += "toolSnoozeAlarm"
        lastSnoozeMinutes = minutes
        return snoozeResult
    }

    override fun toolSetWeekdaySchedule(days: String): String {
        calls += "toolSetWeekdaySchedule"
        lastWeekdays = days
        return weekdayResult
    }

    override fun toolSetBedtimeReminder(enabled: Boolean, leadMinutes: Int?): String {
        calls += "toolSetBedtimeReminder"
        lastReminder = enabled to leadMinutes
        return reminderResult
    }

    override fun toolGetHistory(days: Int): String {
        calls += "toolGetHistory"
        lastHistoryDays = days
        return historyResult
    }

    override fun toolGetTimetable(daysAhead: Int): String {
        calls += "toolGetTimetable"
        lastTimetableDaysAhead = daysAhead
        return timetableResult
    }

    override fun toolGetRecommendation(daysAhead: Int): String {
        calls += "toolGetRecommendation"
        lastRecommendationDaysAhead = daysAhead
        return recommendationResult
    }

    override suspend fun toolGetHealthSummary(): String {
        calls += "toolGetHealthSummary"
        return healthResult
    }

    override fun refreshRecommendation() {
        calls += "refreshRecommendation"
    }
}

/** controller 测试用配置：小预算、指定轮数。 */
fun testConfig(
    enabled: Boolean = true,
    maxRounds: Int = 6,
    budget: ContextBudget = ContextBudget(maxInputTokens = 24_000),
    stream: Boolean = true,
    model: String = "deepseek-flash",
): AiChatConfig = AiChatConfig(
    enabled = enabled,
    model = model,
    maxRounds = maxRounds,
    budget = budget,
    stream = stream,
    baseInstructions = AiInstructions.buildInstructions("Asia/Shanghai", AiToolCatalog.toolNames),
)
