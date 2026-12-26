package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.OutputItem
import com.halo.sleepchime.ai.protocol.ResponsesStreamEvent
import com.halo.sleepchime.ai.protocol.ResponsesStreamParser
import com.halo.sleepchime.ai.protocol.SseParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SSE 帧解析 + 语义事件映射（DeepSeek Responses 流式，无 [DONE]）。 */
class SseParserTest {

    @Test
    fun `解析基本帧与 event 字段`() {
        val parser = SseParser()
        val frames = parser.feed("event: response.output_text.delta\ndata: {\"delta\":\"你好\"}\n\n")
        assertEquals(1, frames.size)
        assertEquals("response.output_text.delta", frames[0].event)
        assertEquals("""{"delta":"你好"}""", frames[0].data)
    }

    @Test
    fun `chunk 被任意切分仍能解析出完整帧`() {
        val parser = SseParser()
        val frames = mutableListOf<com.halo.sleepchime.ai.protocol.SseFrame>()
        val raw = "event: response.output_text.delta\ndata: {\"a\":1}\n\nevent: response.output_text.delta\ndata: {\"b\":2}\n\n"
        for (chunk in raw.chunked(7)) {
            frames += parser.feed(chunk)
        }
        frames += parser.finish()
        assertEquals(2, frames.size)
        assertEquals("""{"a":1}""", frames[0].data)
        assertEquals("""{"b":2}""", frames[1].data)
    }

    @Test
    fun `多行 data 用换行拼接`() {
        val parser = SseParser()
        val frames = parser.feed("data: line1\ndata: line2\n\n")
        assertEquals("line1\nline2", frames[0].data)
    }

    @Test
    fun `CRLF 注释行 BOM 都能容忍`() {
        val parser = SseParser()
        val frames = parser.feed("\uFEFF: keep-alive\r\nevent: response.created\r\ndata: {\"id\":\"r1\"}\r\n\r\n")
        assertEquals(1, frames.size)
        assertEquals("response.created", frames[0].event)
        assertEquals("""{"id":"r1"}""", frames[0].data)
    }

    @Test
    fun `结尾没有空行时 finish 兜底 flush`() {
        val parser = SseParser()
        assertTrue(parser.feed("event: response.completed\ndata: {\"x\":1}").isEmpty())
        val frames = parser.finish()
        assertEquals(1, frames.size)
        assertEquals("response.completed", frames[0].event)
        assertTrue(parser.finish().isEmpty())
    }

    @Test
    fun `只有 event 没有 data 不产生帧`() {
        val parser = SseParser()
        assertTrue(parser.feed("event: ping\n\n").isEmpty())
    }

    // ------------------------------------------------------------ 事件映射

    @Test
    fun `output_text 增量映射为 TextDelta`() {
        val event = ResponsesStreamParser.parse(
            com.halo.sleepchime.ai.protocol.SseFrame(
                event = null,
                data = """{"type":"response.output_text.delta","delta":"今晚"}""",
            ),
        )
        assertEquals(ResponsesStreamEvent.TextDelta("今晚"), event)
    }

    @Test
    fun `reasoning 增量映射为 ReasoningDelta（含别名）`() {
        val primary = ResponsesStreamParser.parse(
            com.halo.sleepchime.ai.protocol.SseFrame(
                null,
                """{"type":"response.reasoning_text.delta","delta":"思考中"}""",
            ),
        )
        assertEquals(ResponsesStreamEvent.ReasoningDelta("思考中"), primary)
        val alias = ResponsesStreamParser.parse(
            com.halo.sleepchime.ai.protocol.SseFrame(
                null,
                """{"type":"response.reasoning_summary_text.delta","delta":"摘要"}""",
            ),
        )
        assertEquals(ResponsesStreamEvent.ReasoningDelta("摘要"), alias)
    }

    @Test
    fun `function_call_arguments 增量映射`() {
        val event = ResponsesStreamParser.parse(
            com.halo.sleepchime.ai.protocol.SseFrame(
                null,
                """{"type":"response.function_call_arguments.delta","item_id":"fc_1","delta":"{\"days\""}""",
            ),
        )
        assertEquals(ResponsesStreamEvent.FunctionCallArgsDelta("fc_1", "{\"days\""), event)
    }

    @Test
    fun `output_item_done 解析出完整 function_call`() {
        val data = """{"type":"response.output_item.done","output_index":1,"item":
            {"type":"function_call","call_id":"call_1","name":"get_history","arguments":"{\"days\":7}"}}"""
        val event = ResponsesStreamParser.parse(com.halo.sleepchime.ai.protocol.SseFrame(null, data))
        assertTrue(event is ResponsesStreamEvent.ItemDone)
        val item = (event as ResponsesStreamEvent.ItemDone).item
        assertEquals(1, event.outputIndex)
        assertEquals("call_1", (item as OutputItem.FunctionCall).callId)
        assertEquals("get_history", item.name)
    }

    @Test
    fun `response_completed 给出权威响应与 usage`() {
        val completed = responseJson(
            messageItem("好的"),
            usage = usageJson(input = 500, cached = 300, output = 30),
        )
        val data = org.json.JSONObject()
            .put("type", "response.completed")
            .put("response", completed)
            .toString()
        val event = ResponsesStreamParser.parse(com.halo.sleepchime.ai.protocol.SseFrame(null, data))
        assertTrue(event is ResponsesStreamEvent.Completed)
        val result = (event as ResponsesStreamEvent.Completed).response
        assertEquals("好的", result.text)
        assertEquals(300L, result.usage.cachedTokens)
    }

    @Test
    fun `response_failed 与 error 事件映射为可重试失败`() {
        val failed = ResponsesStreamParser.parse(
            com.halo.sleepchime.ai.protocol.SseFrame(
                null,
                """{"type":"response.failed","response":{"error":{"message":"internal boom"}}}""",
            ),
        )
        assertTrue(failed is ResponsesStreamEvent.Failed)
        assertTrue((failed as ResponsesStreamEvent.Failed).error.message.contains("internal boom"))
        assertTrue(failed.error.retryable)

        val error = ResponsesStreamParser.parse(
            com.halo.sleepchime.ai.protocol.SseFrame(
                "error",
                """{"type":"error","code":"rate_limit","message":"too many"}""",
            ),
        )
        assertTrue(error is ResponsesStreamEvent.Failed)
        assertEquals(AiErrorKind.UPSTREAM, (error as ResponsesStreamEvent.Failed).error.kind)
    }

    @Test
    fun `response_incomplete 提示截断`() {
        val event = ResponsesStreamParser.parse(
            com.halo.sleepchime.ai.protocol.SseFrame(
                null,
                """{"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"}}}""",
            ),
        )
        assertTrue(event is ResponsesStreamEvent.Failed)
        assertTrue((event as ResponsesStreamEvent.Failed).error.message.contains("截断"))
    }

    @Test
    fun `未知事件与非法 JSON 不崩溃`() {
        val unknown = ResponsesStreamParser.parse(
            com.halo.sleepchime.ai.protocol.SseFrame(null, """{"type":"response.some.new.event"}"""),
        )
        assertEquals(ResponsesStreamEvent.Ignored("response.some.new.event"), unknown)
        val invalid = ResponsesStreamParser.parse(
            com.halo.sleepchime.ai.protocol.SseFrame(null, "[DONE]"),
        )
        assertTrue(invalid is ResponsesStreamEvent.Ignored)
    }
}
