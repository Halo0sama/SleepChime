package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.protocol.InputItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** 会话快照 JSON 编解码 + 内存 store（重启恢复、容错）。 */
class AiSessionCodecTest {

    private fun sampleSnapshot(): AiSessionSnapshot = AiSessionSnapshot(
        messages = listOf(
            AiChatMessage(
                id = 1,
                role = AiRole.USER,
                text = "今晚几点睡？",
                at = Instant.ofEpochMilli(1_700_000_000_000),
            ),
            AiChatMessage(
                id = 2,
                role = AiRole.ASSISTANT,
                text = "建议 23:40。",
                at = Instant.ofEpochMilli(1_700_000_001_000),
                toolCalls = listOf(
                    AiToolCallUi(
                        id = "call_1",
                        name = "get_recommendation",
                        argumentsJson = """{"daysAhead":2}""",
                        status = AiToolCallStatus.SUCCESS,
                        output = """{"ok":true}""",
                        durationMs = 86,
                        startedAt = Instant.ofEpochMilli(1_700_000_000_500),
                    ),
                ),
                usage = AiUsage(
                    inputTokens = 1_800,
                    cachedTokens = 1_420,
                    outputTokens = 180,
                    reasoningTokens = 0,
                    requests = 2,
                    durationMs = 1_400,
                ),
                interrupted = false,
            ),
        ),
        contextItems = listOf(
            userItem("今晚几点睡？"),
            assistantItem("建议 23:40。"),
            InputItem.FunctionCall("call_1", "get_recommendation", """{"daysAhead":2}"""),
            InputItem.FunctionCallOutput("call_1", """{"ok":true}"""),
            InputItem.Raw(reasoningItem("思考")),
        ),
        memorySummary = "用户偏好 23:30 前睡",
        sessionUsage = AiUsage(
            inputTokens = 3_000,
            cachedTokens = 2_944,
            outputTokens = 200,
            reasoningTokens = 0,
            requests = 3,
            durationMs = 4_200,
        ),
        savedAt = Instant.ofEpochMilli(1_700_000_002_000),
    )

    @Test
    fun `快照编解码往返保留消息 工具卡 用量 上下文 摘要`() {
        val original = sampleSnapshot()
        val decoded = AiSessionCodec.decode(AiSessionCodec.encode(original))
        assertNotNull(decoded)
        decoded!!
        assertEquals(original.messages, decoded.messages)
        assertEquals(original.sessionUsage, decoded.sessionUsage)
        assertEquals(original.memorySummary, decoded.memorySummary)
        assertEquals(original.savedAt, decoded.savedAt)
        assertEquals(original.contextItems.size, decoded.contextItems.size)
        assertEquals(
            original.contextItems.map { it.toJson().toString() },
            decoded.contextItems.map { it.toJson().toString() },
        )
    }

    @Test
    fun `损坏 JSON 或版本不符返回 null`() {
        assertNull(AiSessionCodec.decode(null))
        assertNull(AiSessionCodec.decode(""))
        assertNull(AiSessionCodec.decode("{not json"))
        assertNull(AiSessionCodec.decode("""{"version":999,"messages":[]}"""))
        assertNull(AiSessionCodec.decode("[]"))
    }

    @Test
    fun `坏消息或坏 item 被跳过 不影响其余恢复`() {
        val raw = """{
            "version":1,
            "savedAt":1700000000000,
            "messages":[
              {"id":1,"role":"USER","text":"hi","at":1700000000000},
              {"id":2,"role":"NOT_A_ROLE","text":"x","at":1700000000000},
              {"id":3,"role":"ASSISTANT","text":"ok","at":1700000000000}
            ],
            "contextItems":[
              {"k":"user","text":"hi"},
              {"k":"unknown_kind"},
              {"k":"assistant","text":"ok"}
            ],
            "memorySummary":"摘要"
        }"""
        val decoded = AiSessionCodec.decode(raw)!!
        assertEquals(3, decoded.messages.size)
        assertEquals(AiRole.ASSISTANT, decoded.messages[1].role) // 未知角色回退 ASSISTANT
        assertEquals(2, decoded.contextItems.size)
        assertEquals("摘要", decoded.memorySummary)
        assertEquals(AiUsage.ZERO, decoded.sessionUsage)
    }

    @Test
    fun `内存 store 保存 读取 清空`() {
        val store = InMemoryAiChatSessionStore()
        assertNull(runBlocking { store.load() })
        val snapshot = sampleSnapshot()
        runBlocking { store.save(snapshot) }
        val loaded = runBlocking { store.load() }
        assertEquals(snapshot.sessionUsage, loaded?.sessionUsage)
        runBlocking { store.clear() }
        assertNull(runBlocking { store.load() })
    }

    @Test
    fun `快照能恢复上下文并继续 append`() {
        val snapshot = sampleSnapshot()
        val manager = ChatContextManager()
        manager.restore(snapshot.contextItems, snapshot.memorySummary)
        assertEquals(snapshot.contextItems.size + 1, manager.itemCount) // + 摘要消息
        assertEquals(snapshot.memorySummary, manager.memorySummary)
        manager.append(userItem("新问题"))
        assertTrue(manager.itemsSnapshot().last() is InputItem.UserText)
        assertNotEquals(0, manager.itemsSnapshot().size)
    }
}
