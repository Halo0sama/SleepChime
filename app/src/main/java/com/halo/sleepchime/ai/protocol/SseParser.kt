package com.halo.sleepchime.ai.protocol

/**
 * 一条完整的 SSE 事件帧。多行 `data:` 已用换行拼接；[event] 是 `event:` 字段。
 */
data class SseFrame(
    val event: String?,
    val data: String,
    val id: String? = null,
)

/**
 * 增量 SSE 解析器：喂任意大小的 chunk（可能把一行/一帧切开），吐出完整帧。
 *
 * 兼容：
 * - `\r\n` / `\n` / 只有最后一帧没有结尾空行（[finish] 时兜底 flush）；
 * - 多行 `data:`（按 SSE 规范用 `\n` 拼接）；
 * - 注释行（以 `:` 开头，包括 `: ping`）；
 * - 开头的 UTF-8 BOM。
 *
 * DeepSeek Responses 流式没有 `[DONE]` 标记，结束由 `response.completed` 事件表示；
 * 这里只做帧解析，语义事件见 [ResponsesStreamParser]。
 */
class SseParser {

    private val lines = StringBuilder()
    private var pendingEvent: String? = null
    private var pendingId: String? = null
    private val dataLines = mutableListOf<String>()
    private var firstChunk = true
    private var flushedTail = false

    /** 喂入一个 chunk，返回其中已经完整的帧（可能为空）。 */
    fun feed(chunk: String): List<SseFrame> {
        if (chunk.isEmpty()) return emptyList()
        var text = chunk
        if (firstChunk) {
            firstChunk = false
            if (text.startsWith('\uFEFF')) text = text.substring(1)
        }
        val frames = mutableListOf<SseFrame>()
        for (ch in text) {
            when (ch) {
                '\n' -> {
                    val line = lines.toString()
                    lines.setLength(0)
                    handleLine(line.removeSuffix("\r"), frames)
                }
                else -> lines.append(ch)
            }
        }
        return frames
    }

    /**
     * 流结束：如果还有未以空行结束的最后一帧，也解析出来。
     * 可重复调用（第二次返回空）。
     */
    fun finish(): List<SseFrame> {
        if (flushedTail) return emptyList()
        flushedTail = true
        val frames = mutableListOf<SseFrame>()
        if (lines.isNotEmpty()) {
            val line = lines.toString().removeSuffix("\r")
            lines.setLength(0)
            handleLine(line, frames)
        }
        dispatch(frames)
        return frames
    }

    /** 复用解析器（例如网络重试后重新读取时）。 */
    fun reset() {
        lines.setLength(0)
        pendingEvent = null
        pendingId = null
        dataLines.clear()
        firstChunk = true
        flushedTail = false
    }

    private fun handleLine(line: String, frames: MutableList<SseFrame>) {
        if (line.isEmpty()) {
            dispatch(frames)
            return
        }
        if (line.startsWith(":")) return // 注释/心跳
        val (field, value) = splitField(line)
        when (field) {
            "event" -> pendingEvent = value
            "data" -> dataLines += value
            "id" -> pendingId = value
            // retry 等字段忽略：重试策略由 client 的 RetryPolicy 决定。
            else -> Unit
        }
    }

    /** 拆分 "field: value" / "field:value" / "field"。 */
    private fun splitField(line: String): Pair<String, String> {
        val colon = line.indexOf(':')
        if (colon < 0) return line to ""
        val field = line.substring(0, colon)
        var value = line.substring(colon + 1)
        if (value.startsWith(' ')) value = value.substring(1)
        return field to value
    }

    private fun dispatch(frames: MutableList<SseFrame>) {
        if (dataLines.isNotEmpty()) {
            frames += SseFrame(
                event = pendingEvent,
                data = dataLines.joinToString("\n"),
                id = pendingId,
            )
        }
        pendingEvent = null
        pendingId = null
        dataLines.clear()
    }
}
