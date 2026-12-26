package com.halo.sleepchime.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 退避重试策略（纯逻辑）。 */
class RetryPolicyTest {

    private val policy = RetryPolicy(maxAttempts = 3, baseDelayMs = 400, maxDelayMs = 8_000, jitter = 0.2)

    @Test
    fun `瞬时错误才重试`() {
        assertTrue(policy.isRetryableStatus(408))
        assertTrue(policy.isRetryableStatus(429))
        assertTrue(policy.isRetryableStatus(500))
        assertTrue(policy.isRetryableStatus(503))
        assertFalse(policy.isRetryableStatus(400))
        assertFalse(policy.isRetryableStatus(401))
        assertFalse(policy.isRetryableStatus(402))
        assertFalse(policy.isRetryableStatus(200))
    }

    @Test
    fun `尝试次数与剩余次数`() {
        assertTrue(policy.hasAttemptsLeft(1))
        assertTrue(policy.hasAttemptsLeft(2))
        assertFalse(policy.hasAttemptsLeft(3))
        assertEquals(3, RetryPolicy().maxAttempts)
    }

    @Test
    fun `指数退避并带抖动`() {
        // 无抖动（random=0.5 → factor=1.0）
        val noJitter: () -> Double = { 0.5 }
        assertEquals(400L, policy.delayMs(1, random = noJitter))
        assertEquals(800L, policy.delayMs(2, random = noJitter))
        assertEquals(1600L, policy.delayMs(3, random = noJitter))
        // 上限（attempt=4 → 3200；attempt=8 → 封顶 8000）
        assertEquals(8000L, policy.delayMs(8, random = noJitter))
        // 抖动范围：±20%
        assertEquals(480L, policy.delayMs(1, random = { 1.0 }))
        assertEquals(320L, policy.delayMs(1, random = { 0.0 }))
        assertTrue(policy.delayMs(3, random = { 1.0 }) >= 1600)
    }

    @Test
    fun `Retry-After 优先于指数退避`() {
        assertEquals(2_000L, policy.delayMs(1, retryAfterMs = 2_000))
        assertEquals(1_500L, policy.delayMs(5, retryAfterMs = 1_500))
        // 过大的 Retry-After 被压到 maxDelay*2
        assertEquals(16_000L, policy.delayMs(1, retryAfterMs = 120_000))
    }

    @Test
    fun `解析 Retry-After 秒数与 HTTP 日期`() {
        assertEquals(3_000L, policy.retryAfterMs("3"))
        assertEquals(0L, policy.retryAfterMs("0"))
        assertEquals(0L, policy.retryAfterMs("-5"))
        assertNull(policy.retryAfterMs(null))
        assertNull(policy.retryAfterMs("abc"))
        assertNull(policy.retryAfterMs(""))

        val future = Instant.now().plusSeconds(30)
        val header = DateTimeFormatter.RFC_1123_DATE_TIME.format(future.atZone(ZoneId.of("GMT")))
        val parsed = policy.retryAfterMs(header, nowMillis = Instant.now().toEpochMilli())
        assertTrue(parsed != null && parsed in 20_000L..40_000L)
    }
}

/** token 估算（字符 / 4）。 */
class TokenEstimatorTest {

    private val estimator = AiTokenEstimator()

    @Test
    fun `字符数除以四向上取整`() {
        assertEquals(0, estimator.estimate(""))
        assertEquals(0, estimator.estimate(null))
        assertEquals(1, estimator.estimate("a"))
        assertEquals(1, estimator.estimate("abcd"))
        assertEquals(2, estimator.estimate("abcde"))
        assertEquals(2, estimator.estimate("今晚几点睡"))
    }

    @Test
    fun `请求估算等于 instructions 加 tools 加 items`() {
        val instructions = "系统提示词"
        val tools = com.halo.sleepchime.ai.tools.AiToolCatalog.definitions
        val items = listOf(userItem("你好"), assistantItem("晚安"))
        val expected = estimator.estimate(instructions) +
            estimator.estimateTools(tools) +
            estimator.estimate(items)
        assertEquals(expected, estimator.estimateRequest(instructions, tools, items))
        assertTrue(expected > 0)
        assertTrue(estimator.estimateTools(tools) > 100)
    }
}

/** 系统提示词稳定性 + 时间注入位置。 */
class AiInstructionsTest {

    private val toolNames = com.halo.sleepchime.ai.tools.AiToolCatalog.toolNames

    @Test
    fun `提示词包含角色 工具规则 边界 隐私 时区`() {
        val prompt = AiInstructions.buildInstructions("Asia/Shanghai", toolNames)
        assertTrue(prompt.contains("睡眠管家"))
        assertTrue(prompt.contains("先查状态再建议"))
        assertTrue(prompt.contains("不要编造"))
        assertTrue(prompt.contains("复述"))
        assertTrue(prompt.contains("隐私"))
        assertTrue(prompt.contains("Asia/Shanghai"))
        assertTrue(prompt.contains("get_sleep_state"))
        assertTrue(prompt.contains("get_health_summary"))
        // 稳定前缀里不能有动态日期，否则缓存永远不命中。
        assertFalse(prompt.contains("当前时间："))
        assertEquals(prompt, AiInstructions.buildInstructions("Asia/Shanghai", toolNames))
    }

    @Test
    fun `长期摘要作为独立 user 消息 不改动 instructions`() {
        val message = AiInstructions.summaryMessageText("用户通常 23:30 睡")
        assertTrue(message.startsWith("【此前对话摘要】"))
        assertTrue(message.contains("用户通常 23:30 睡"))
        assertTrue(AiInstructions.COMPACTION_INSTRUCTION.contains("压缩"))
        val base = AiInstructions.buildInstructions("Asia/Shanghai", toolNames)
        assertFalse(base.contains("此前对话摘要"))
    }

    @Test
    fun `当前时间附在用户消息末尾 且不影响历史前缀`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val early = Instant.parse("2026-10-18T15:12:00Z") // 23:12 +08
        val late = Instant.parse("2026-10-18T16:00:00Z") // 次日 00:00 +08
        val first = AiInstructions.formatUserMessage("今晚几点睡？", early, zone)
        val second = AiInstructions.formatUserMessage("今晚几点睡？", late, zone)

        assertTrue(first.startsWith("今晚几点睡？"))
        assertTrue(first.endsWith("）"))
        assertTrue(first.contains("当前时间：2026-10-18 23:12 周日"))
        assertTrue(first.contains("时区 Asia/Shanghai"))
        // 时间不同只影响消息末尾，历史前缀（消息正文）逐字一致。
        assertEquals(
            first.substringBefore("（当前时间"),
            second.substringBefore("（当前时间"),
        )
    }

    @Test
    fun `displayNow 输出可读时间`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val text = AiInstructions.displayNow(Instant.parse("2026-10-19T01:30:00Z"), zone)
        assertEquals("2026-10-19 09:30 周一", text)
    }

    @Test
    fun `睡眠计时行为约定写入 system prompt（E18）`() {
        val prompt = AiInstructions.buildInstructions("Asia/Shanghai", toolNames)
        assertTrue(prompt.contains("set_manual_sleep"))
        assertTrue(prompt.contains("2 小时"))
        assertTrue(prompt.contains("ringAt"))
        assertTrue(prompt.contains("默认时长"))
        assertTrue(prompt.contains("不要再次确认"))
        assertTrue(prompt.contains("不要擅自改短或改长"))
        assertEquals("v02.2", AiInstructions.PROMPT_VERSION)
    }
}
