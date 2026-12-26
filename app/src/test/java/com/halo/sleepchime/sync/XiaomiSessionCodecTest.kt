package com.halo.sleepchime.sync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话 JSON 编解码测试（纯 JVM，不含真实凭证）。
 *
 * 重点：坏数据绝不崩溃；空 cookie / 缺字段归一化为「未登录」；脱敏摘要不泄露明文。
 */
class XiaomiSessionCodecTest {

    private val fullSession = XiaomiSession(
        loggedIn = true,
        accountCookie = "serviceToken=FAKE-SERVICE-TOKEN; userId=1234567; cUserId=FAKE-USER",
        hlthCookie = "hlth_fake=1; some_other=2",
        iMiCookie = "i_mi_fake=3",
        nickname = "小米测试用户",
        savedAt = 1792300000000L,
    )

    // ---------------------------------------------------------------- 往返

    @Test
    fun `完整会话编码解码往返一致`() {
        val encoded = XiaomiSessionCodec.encode(fullSession)
        val decoded = XiaomiSessionCodec.decode(encoded)
        assertEquals(fullSession, decoded)
    }

    @Test
    fun `编码后的 JSON 字段齐全且可被外部解析`() {
        val json = JSONObject(XiaomiSessionCodec.encode(fullSession))
        assertTrue(json.getBoolean("loggedIn"))
        assertEquals("小米测试用户", json.getString("nickname"))
        assertEquals(1792300000000L, json.getLong("savedAt"))
        assertTrue(json.getString("accountCookie").contains("serviceToken="))
    }

    // ---------------------------------------------------------------- 容错

    @Test
    fun `空字符串与 null 解码为未登录空会话`() {
        assertEquals(XiaomiSession.EMPTY, XiaomiSessionCodec.decode(null))
        assertEquals(XiaomiSession.EMPTY, XiaomiSessionCodec.decode(""))
        assertEquals(XiaomiSession.EMPTY, XiaomiSessionCodec.decode("   "))
        assertEquals(XiaomiSession.EMPTY, XiaomiSessionCodec.decode("null"))
    }

    @Test
    fun `坏 JSON 解码不崩溃且视为未登录`() {
        val decoded = XiaomiSessionCodec.decode("{not-a-json")
        assertFalse(decoded.loggedIn)
        assertNull(decoded.accountCookie)
    }

    @Test
    fun `缺少 accountCookie 时 loggedIn 归一化为 false`() {
        // 模拟旧版本/手工篡改留下的坏数据：标记已登录但没有凭证
        val bad = XiaomiSession(loggedIn = true, hlthCookie = "h=1", savedAt = 1L)
        val decoded = XiaomiSessionCodec.decode(XiaomiSessionCodec.encode(bad))
        assertFalse(decoded.loggedIn)
        assertEquals("h=1", decoded.hlthCookie)
    }

    @Test
    fun `空白字段归一化为 null`() {
        val session = XiaomiSession(
            loggedIn = true,
            accountCookie = " serviceToken=t; userId=1 ",
            hlthCookie = "   ",
            iMiCookie = "",
            nickname = "  ",
            savedAt = -5L,
        )
        val decoded = XiaomiSessionCodec.decode(XiaomiSessionCodec.encode(session))
        assertTrue(decoded.loggedIn)
        assertEquals("serviceToken=t; userId=1", decoded.accountCookie)
        assertNull(decoded.hlthCookie)
        assertNull(decoded.iMiCookie)
        assertNull(decoded.nickname)
        assertEquals(0L, decoded.savedAt)
    }

    @Test
    fun `deliberately truncated JSON 解码为未登录`() {
        val encoded = XiaomiSessionCodec.encode(fullSession)
        val truncated = encoded.substring(0, encoded.length / 2)
        assertFalse(XiaomiSessionCodec.decode(truncated).loggedIn)
    }

    // ---------------------------------------------------------------- 脱敏

    @Test
    fun `脱敏摘要不包含 cookie 明文`() {
        val summary = XiaomiSessionCodec.redactedSummary(fullSession)
        assertFalse(summary.contains("FAKE-SERVICE-TOKEN"))
        assertFalse(summary.contains("hlth_fake"))
        assertFalse(summary.contains("i_mi_fake"))
        assertFalse(summary.contains("小米测试用户"))
        assertTrue(summary.contains("loggedIn=true"))
        assertTrue(summary.contains("accountCookie=len="))
        assertTrue(summary.contains("nickname=present"))
    }

    @Test
    fun `未登录会话的脱敏摘要标记 none`() {
        val summary = XiaomiSessionCodec.redactedSummary(XiaomiSession.EMPTY)
        assertTrue(summary.contains("loggedIn=false"))
        assertTrue(summary.contains("accountCookie=none"))
        assertTrue(summary.contains("nickname=null"))
    }

    @Test
    fun `sanitize 幂等`() {
        val once = XiaomiSessionCodec.sanitize(fullSession)
        val twice = XiaomiSessionCodec.sanitize(once)
        assertEquals(once, twice)
        assertNotNull(twice.accountCookie)
    }
}
