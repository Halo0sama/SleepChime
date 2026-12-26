package com.halo.sleepchime.sync

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 小米健康云协议纯逻辑测试：登录 payload 解析 / cookie 工具 / 时间窗 / 错误分类。
 */
class MiFitnessCloudProtocolTest {

    // ---------------------------------------------------------------- 登录 payload

    @Test
    fun `解析 &&&START&&& 登录响应`() {
        val text = "&&&START&&&" +
            "{\"cUserId\":\"synthetic\",\"passToken\":\"synthetic-pass-token\",\"userId\":123456789," +
            "\"ssecurity\":\"ABEiM0RVZneImaq7zN3u/w==\"," +
            "\"location\":\"https://sts-hlth.io.mi.com/sts?ticket=synthetic\",\"code\":0}"
        val payload = MiFitnessCloudProtocol.parseLoginPayload(text)
        assertNotNull(payload)
        assertEquals(0, payload!!.code)
        assertEquals("123456789", payload.userId)
        assertEquals("synthetic-pass-token", payload.passToken)
        assertEquals("ABEiM0RVZneImaq7zN3u/w==", payload.ssecurityB64)
        assertTrue(payload.location!!.startsWith("https://sts-hlth.io.mi.com/"))
    }

    @Test
    fun `解析登录失败 code 与坏格式`() {
        val failed = MiFitnessCloudProtocol.parseLoginPayload("&&&START&&&{\"code\":70016,\"message\":\"bad\"}")
        assertNotNull(failed)
        assertEquals(70016, failed!!.code)

        assertNull(MiFitnessCloudProtocol.parseLoginPayload(null))
        assertNull(MiFitnessCloudProtocol.parseLoginPayload(""))
        assertNull(MiFitnessCloudProtocol.parseLoginPayload("{\"code\":0}"))
        assertNull(MiFitnessCloudProtocol.parseLoginPayload("&&&START&&&not-json"))
    }

    // ---------------------------------------------------------------- cookie 工具

    @Test
    fun `解析 cookie 头与取值`() {
        val cookie = "cUserId=synthetic; passToken=old-token; userId=123456789; serviceToken=abc"
        val parsed = MiFitnessCookie.parse(cookie)
        assertEquals(setOf("cUserId", "passToken", "userId", "serviceToken"), parsed.keys)
        assertEquals("old-token", MiFitnessCookie.value(cookie, "passToken"))
        assertEquals("123456789", MiFitnessCookie.value(cookie, "userId"))
        assertNull(MiFitnessCookie.value(cookie, "ssecurity"))
        assertTrue(MiFitnessCookie.parse(null).isEmpty())
    }

    @Test
    fun `替换 cookie 值保留其它字段与顺序`() {
        val cookie = "cUserId=synthetic; passToken=old-token; userId=123456789"
        val rotated = MiFitnessCookie.replaceValue(cookie, "passToken", "new-token")
        assertEquals("cUserId=synthetic; passToken=new-token; userId=123456789", rotated)
        assertEquals("new-token", MiFitnessCookie.value(rotated, "passToken"))
        assertEquals("123456789", MiFitnessCookie.value(rotated, "userId"))

        assertEquals("cUserId=synthetic; userId=1; x=2", MiFitnessCookie.replaceValue("cUserId=synthetic; userId=1", "x", "2"))
        assertEquals(cookie, MiFitnessCookie.replaceValue(cookie, "passToken", "  "))
        assertEquals("passToken=only", MiFitnessCookie.replaceValue("", "passToken", "only"))
    }

    @Test
    fun `cookie join 序列化`() {
        val joined = MiFitnessCookie.join(linkedMapOf("cUserId" to "a", "serviceToken" to "b", "empty" to ""))
        assertEquals("cUserId=a; serviceToken=b", joined)
    }

    // ---------------------------------------------------------------- 时间窗

    @Test
    fun `时间窗按中国区日界取近 N 天`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = Instant.parse("2026-10-19T07:00:00Z") // 中国区 15:00
        val range = MiFitnessCloudProtocol.timeRange(7, now.toEpochMilli(), zone)
        val expectedStart = Instant.parse("2026-10-12T16:00:00Z").epochSecond // 10-13 00:00 +08
        val expectedEnd = Instant.parse("2026-10-19T15:59:59Z").epochSecond // 10-19 23:59:59 +08
        assertEquals(expectedStart, range.first)
        assertEquals(expectedEnd, range.last)
    }

    @Test
    fun `时间窗天数收口到 1 到 90`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = Instant.parse("2026-10-19T07:00:00Z").toEpochMilli()
        val oneDay = MiFitnessCloudProtocol.timeRange(0, now, zone)
        val ninetyDays = MiFitnessCloudProtocol.timeRange(999, now, zone)
        assertEquals(86_399L, oneDay.last - oneDay.first)
        assertEquals(90 * 86_400L - 1L, ninetyDays.last - ninetyDays.first)
    }

    // ---------------------------------------------------------------- 错误分类

    @Test
    fun `认证错误 code 与文案识别`() {
        assertTrue(MiFitnessCloudProtocol.isAuthErrorCode(401, ""))
        assertTrue(MiFitnessCloudProtocol.isAuthErrorCode(403, ""))
        assertTrue(MiFitnessCloudProtocol.isAuthErrorCode(-6, ""))
        assertTrue(MiFitnessCloudProtocol.isAuthErrorCode(-10001, ""))
        assertTrue(MiFitnessCloudProtocol.isAuthErrorCode(0, "auth fail"))
        assertTrue(MiFitnessCloudProtocol.isAuthErrorCode(0, "Invalid pass token"))
        assertFalse(MiFitnessCloudProtocol.isAuthErrorCode(0, "ok"))
        assertFalse(MiFitnessCloudProtocol.isAuthErrorCode(500, "server error"))
        assertFalse(MiFitnessCloudProtocol.isAuthErrorCode(0, null))
    }
}
