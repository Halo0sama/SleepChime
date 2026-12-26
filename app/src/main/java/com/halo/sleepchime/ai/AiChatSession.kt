package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * 本地会话快照：重启 App 后恢复聊天记录 + 上下文 + 摘要 + 用量。
 *
 * 上下文 item 与 UI 消息分开保存：前者是发给模型的权威历史（决定缓存前缀），
 * 后者是展示用的消息（工具卡等）。版本号变化时旧文件直接忽略（不崩溃）。
 */
data class AiSessionSnapshot(
    val version: Int = VERSION,
    val messages: List<AiChatMessage> = emptyList(),
    val contextItems: List<InputItem> = emptyList(),
    val memorySummary: String? = null,
    val sessionUsage: AiUsage = AiUsage.ZERO,
    val savedAt: Instant = Instant.now(),
) {
    companion object {
        const val VERSION = 1
    }
}

/** 会话持久化入口（DataStore 实现；单测用 [InMemoryAiChatSessionStore]）。 */
interface AiChatSessionStore {
    suspend fun load(): AiSessionSnapshot?
    suspend fun save(snapshot: AiSessionSnapshot)
    suspend fun clear()
}

/** 内存实现：单测/演示模式。 */
class InMemoryAiChatSessionStore(
    private var snapshot: AiSessionSnapshot? = null,
) : AiChatSessionStore {
    override suspend fun load(): AiSessionSnapshot? = snapshot
    override suspend fun save(snapshot: AiSessionSnapshot) {
        this.snapshot = snapshot
    }
    override suspend fun clear() {
        snapshot = null
    }

    fun current(): AiSessionSnapshot? = snapshot
}

/** JSON 编解码（容错：单条坏数据跳过，不抛异常）。 */
object AiSessionCodec {

    fun encode(snapshot: AiSessionSnapshot): String {
        val root = JSONObject()
        root.put("version", snapshot.version)
        root.put("savedAt", snapshot.savedAt.toEpochMilli())
        root.put("messages", JSONArray(snapshot.messages.map { encodeMessage(it) }))
        root.put("contextItems", JSONArray(snapshot.contextItems.map { encodeInputItem(it) }))
        snapshot.memorySummary?.takeIf { it.isNotBlank() }?.let { root.put("memorySummary", it) }
        root.put("usage", encodeUsage(snapshot.sessionUsage))
        return root.toString()
    }

    fun decode(raw: String?): AiSessionSnapshot? {
        if (raw.isNullOrBlank()) return null
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (root.optInt("version", -1) != AiSessionSnapshot.VERSION) return null
        val messages = root.arrayOrNull("messages")?.let { array ->
            (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { runCatching { decodeMessage(it) }.getOrNull() }
            }
        }.orEmpty()
        val items = root.arrayOrNull("contextItems")?.let { array ->
            (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { runCatching { decodeInputItem(it) }.getOrNull() }
            }
        }.orEmpty()
        return AiSessionSnapshot(
            version = AiSessionSnapshot.VERSION,
            messages = messages,
            contextItems = items,
            memorySummary = root.stringOrNull("memorySummary")?.takeIf { it.isNotBlank() },
            sessionUsage = decodeUsage(root.objOrNull("usage")),
            savedAt = Instant.ofEpochMilli(root.optLong("savedAt", System.currentTimeMillis())),
        )
    }

    // ------------------------------------------------------------------ messages

    private fun encodeMessage(message: AiChatMessage): JSONObject = JSONObject().apply {
        put("id", message.id)
        put("role", message.role.name)
        put("text", message.text)
        put("at", message.at.toEpochMilli())
        put("interrupted", message.interrupted)
        if (message.toolCalls.isNotEmpty()) {
            put("toolCalls", JSONArray(message.toolCalls.map { encodeToolCall(it) }))
        }
        message.usage?.let { put("usage", encodeUsage(it)) }
    }

    private fun decodeMessage(json: JSONObject): AiChatMessage {
        val role = runCatching { AiRole.valueOf(json.optString("role")) }.getOrDefault(AiRole.ASSISTANT)
        val toolCalls = json.arrayOrNull("toolCalls")?.let { array ->
            (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { runCatching { decodeToolCall(it) }.getOrNull() }
            }
        }.orEmpty()
        return AiChatMessage(
            id = json.optLong("id", 0L),
            role = role,
            text = json.optString("text"),
            at = Instant.ofEpochMilli(json.optLong("at", 0L)),
            toolCalls = toolCalls,
            usage = json.objOrNull("usage")?.let { decodeUsage(it) },
            interrupted = json.optBoolean("interrupted", false),
        )
    }

    private fun encodeToolCall(call: AiToolCallUi): JSONObject = JSONObject().apply {
        put("id", call.id)
        put("name", call.name)
        put("argumentsJson", call.argumentsJson)
        put("status", call.status.name)
        call.output?.let { put("output", it) }
        call.error?.let { put("error", it) }
        put("durationMs", call.durationMs)
        put("startedAt", call.startedAt.toEpochMilli())
    }

    private fun decodeToolCall(json: JSONObject): AiToolCallUi = AiToolCallUi(
        id = json.optString("id"),
        name = json.optString("name"),
        argumentsJson = json.optString("argumentsJson"),
        status = runCatching { AiToolCallStatus.valueOf(json.optString("status")) }
            .getOrDefault(AiToolCallStatus.SUCCESS),
        output = json.stringOrNull("output"),
        error = json.stringOrNull("error"),
        durationMs = json.optLong("durationMs", 0L),
        startedAt = Instant.ofEpochMilli(json.optLong("startedAt", 0L)),
    )

    // ------------------------------------------------------------------ usage

    private fun encodeUsage(usage: AiUsage): JSONObject = JSONObject().apply {
        put("inputTokens", usage.inputTokens)
        put("cachedTokens", usage.cachedTokens)
        put("outputTokens", usage.outputTokens)
        put("reasoningTokens", usage.reasoningTokens)
        put("requests", usage.requests)
        put("durationMs", usage.durationMs)
    }

    private fun decodeUsage(json: JSONObject?): AiUsage {
        if (json == null) return AiUsage.ZERO
        return AiUsage(
            inputTokens = json.optLong("inputTokens", 0L),
            cachedTokens = json.optLong("cachedTokens", 0L),
            outputTokens = json.optLong("outputTokens", 0L),
            reasoningTokens = json.optLong("reasoningTokens", 0L),
            requests = json.optInt("requests", 0),
            durationMs = json.optLong("durationMs", 0L),
        )
    }

    // ------------------------------------------------------------------ context items

    internal fun encodeInputItem(item: InputItem): JSONObject = when (item) {
        is InputItem.UserText -> JSONObject().put("k", "user").put("text", item.text)
        is InputItem.AssistantText -> JSONObject().put("k", "assistant").put("text", item.text)
        is InputItem.FunctionCall -> JSONObject()
            .put("k", "fc")
            .put("callId", item.callId)
            .put("name", item.name)
            .put("arguments", item.arguments)
        is InputItem.FunctionCallOutput -> JSONObject()
            .put("k", "fco")
            .put("callId", item.callId)
            .put("output", item.output)
        is InputItem.Raw -> JSONObject().put("k", "raw").put("v", item.json)
    }

    internal fun decodeInputItem(json: JSONObject): InputItem? = when (json.optString("k")) {
        "user" -> InputItem.UserText(json.optString("text"))
        "assistant" -> InputItem.AssistantText(json.optString("text"))
        "fc" -> InputItem.FunctionCall(
            callId = json.optString("callId"),
            name = json.optString("name"),
            arguments = json.optString("arguments"),
        )
        "fco" -> InputItem.FunctionCallOutput(
            callId = json.optString("callId"),
            output = json.optString("output"),
        )
        "raw" -> json.objOrNull("v")?.let { InputItem.Raw(it) }
        else -> null
    }
}
