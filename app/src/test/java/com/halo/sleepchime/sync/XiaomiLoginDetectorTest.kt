package com.halo.sleepchime.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 登录判定纯逻辑测试：登录成功 URL、账号 cookie、profile 昵称解析。
 * 参考 minote 的 Electron 实现（`minoteLoginModel.ts`）：成功回调
 * `https://account.xiaomi.com/fe/service/account?cUserId=*`。
 */
class XiaomiLoginDetectorTest {

    // ---------------------------------------------------------------- 登录成功 URL

    @Test
    fun `account 回调 URL 含 cUserId 判定登录成功`() {
        assertTrue(
            XiaomiLoginDetector.isLoginSuccessUrl(
                "https://account.xiaomi.com/fe/service/account?cUserId=FAKE123&_group=DEFAULT&sid=i.mi.com",
            ),
        )
        assertTrue(
            XiaomiLoginDetector.isLoginSuccessUrl(
                "https://account.xiaomi.com/fe/service/account?cUserId=FAKE123",
            ),
        )
    }

    @Test
    fun `登录页 URL 不算成功`() {
        assertFalse(XiaomiLoginDetector.isLoginSuccessUrl(XiaomiLoginDetector.LOGIN_URL))
        assertFalse(
            XiaomiLoginDetector.isLoginSuccessUrl(
                "https://account.xiaomi.com/pass/serviceLogin?sid=i.mi.com",
            ),
        )
    }

    @Test
    fun `非小米账号域名的 cUserId 不算成功`() {
        assertFalse(
            XiaomiLoginDetector.isLoginSuccessUrl(
                "https://evil.example.com/fe/service/account?cUserId=FAKE123",
            ),
        )
        assertFalse(
            XiaomiLoginDetector.isLoginSuccessUrl(
                "https://account.xiaomi.com.evil.example.com/fe/service/account?cUserId=1",
            ),
        )
    }

    @Test
    fun `cUserId 为空或缺参不算成功`() {
        assertFalse(
            XiaomiLoginDetector.isLoginSuccessUrl(
                "https://account.xiaomi.com/fe/service/account?cUserId=",
            ),
        )
        assertFalse(
            XiaomiLoginDetector.isLoginSuccessUrl(
                "https://account.xiaomi.com/fe/service/account?sid=i.mi.com",
            ),
        )
        assertFalse(XiaomiLoginDetector.isLoginSuccessUrl(null))
        assertFalse(XiaomiLoginDetector.isLoginSuccessUrl(""))
    }

    // ---------------------------------------------------------------- 登录 cookie

    @Test
    fun `cookie 同时含 serviceToken 与 userId 判定已登录`() {
        assertTrue(
            XiaomiLoginDetector.cookieHasLogin(
                "cUserId=FAKE; serviceToken=FAKE-TOKEN; userId=1234567; channel=mi",
            ),
        )
        // userId 也可能是 cUserId 的别名，两者任一 + serviceToken 即可
        assertTrue(
            XiaomiLoginDetector.cookieHasLogin("serviceToken=FAKE-TOKEN; cUserId=FAKE"),
        )
    }

    @Test
    fun `cookie 只有 serviceToken 或只有 userId 不算已登录`() {
        assertFalse(XiaomiLoginDetector.cookieHasLogin("serviceToken=FAKE-TOKEN"))
        assertFalse(XiaomiLoginDetector.cookieHasLogin("userId=1234567"))
        assertFalse(XiaomiLoginDetector.cookieHasLogin("serviceToken=; userId="))
        assertFalse(XiaomiLoginDetector.cookieHasLogin(""))
        assertFalse(XiaomiLoginDetector.cookieHasLogin(null))
    }

    @Test
    fun `cookie 名称大小写与多余空白容错`() {
        assertTrue(
            XiaomiLoginDetector.cookieHasLogin(
                " ServiceToken = FAKE-TOKEN ;  userId = 1234567 ;",
            ),
        )
    }

    // ---------------------------------------------------------------- 登录入口 fallback

    @Test
    fun `登录入口 fallback 顺序与取模`() {
        assertEquals(3, XiaomiLoginDetector.LOGIN_URL_FALLBACKS.size)
        assertEquals(XiaomiLoginDetector.LOGIN_URL, XiaomiLoginDetector.loginUrlFor(0))
        assertEquals(XiaomiLoginDetector.loginUrlFor(1), XiaomiLoginDetector.loginUrlFor(4))
        assertTrue(XiaomiLoginDetector.loginUrlFor(1).startsWith("https://account.xiaomi.com/"))
        assertTrue(XiaomiLoginDetector.loginUrlFor(2).startsWith("https://account.xiaomi.com/"))
        // 负数/越界不崩溃，按取模回绕
        assertEquals(XiaomiLoginDetector.loginUrlFor(0), XiaomiLoginDetector.loginUrlFor(-3))
        assertEquals(XiaomiLoginDetector.loginUrlFor(2), XiaomiLoginDetector.loginUrlFor(-1))
    }

    // ---------------------------------------------------------------- profile / 昵称

    @Test
    fun `profile URL 构造带时间戳且可识别`() {
        val url = XiaomiLoginDetector.profileUrl(1792300000000L)
        assertEquals("https://i.mi.com/status/lite/profile?ts=1792300000000", url)
        assertTrue(XiaomiLoginDetector.isProfileUrl(url))
        assertTrue(XiaomiLoginDetector.isProfileUrl("https://i.mi.com/status/lite/profile?ts=1&x=2"))
        assertFalse(XiaomiLoginDetector.isProfileUrl("https://i.mi.com/note/full/page?ts=1"))
        assertFalse(XiaomiLoginDetector.isProfileUrl("https://example.com/status/lite/profile?ts=1"))
        assertFalse(XiaomiLoginDetector.isProfileUrl(null))
    }

    @Test
    fun `昵称解析支持 data 嵌套与顶层两种结构`() {
        assertEquals(
            "小米测试用户",
            XiaomiLoginDetector.extractNickname("""{"data":{"nickname":"小米测试用户"}}"""),
        )
        assertEquals(
            "顶层昵称",
            XiaomiLoginDetector.extractNickname("""{"nickname":"顶层昵称","other":1}"""),
        )
        assertEquals(
            "嵌套结果",
            XiaomiLoginDetector.extractNickname("""{"result":{"miliaoNick":"嵌套结果"}}"""),
        )
    }

    @Test
    fun `昵称解析对空值坏 JSON 返回 null`() {
        assertNull(XiaomiLoginDetector.extractNickname(null))
        assertNull(XiaomiLoginDetector.extractNickname(""))
        assertNull(XiaomiLoginDetector.extractNickname("not-json"))
        assertNull(XiaomiLoginDetector.extractNickname("""{"data":{"nickname":""}}"""))
        assertNull(XiaomiLoginDetector.extractNickname("""{"code":401}"""))
    }

    @Test
    fun `脱敏 cookie 摘要不包含明文值`() {
        val masked = XiaomiLoginDetector.maskCookie("serviceToken=SECRET-TOKEN; userId=123")
        assertFalse(masked.contains("SECRET-TOKEN"))
        assertFalse(masked.contains("123"))
        assertTrue(masked.contains("len="))
        assertTrue(masked.contains("serviceToken"))
        assertEquals("empty", XiaomiLoginDetector.maskCookie(null))
    }

    @Test
    fun `queryParam 解析与缺失返回`() {
        assertEquals("FAKE123", XiaomiLoginDetector.queryParam("cUserId=FAKE123&sid=i.mi.com", "cUserId"))
        assertNull(XiaomiLoginDetector.queryParam("cUserId=", "cUserId")?.takeIf { it.isNotEmpty() })
        assertNull(XiaomiLoginDetector.queryParam("sid=i.mi.com", "cUserId"))
        assertNull(XiaomiLoginDetector.queryParam(null, "cUserId"))
    }
}
