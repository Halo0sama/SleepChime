package com.halo.sleepchime.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 登录页 WebView 兼容层纯逻辑测试。
 *
 * 背景：小屏实测（真机 WebView 154 / 模拟器 WebView 145）本 App 的 WebView 布局视口高度
 * 会异常为 0，小米登录页 `html,body{height:100%}` 布局被解析成 0 → 整页裁掉（纯黑空白）。
 * 修复 = WebView 移动端设置 + 页面加载后注入幂等高度兜底脚本 + 白屏看门狗。
 */
class XiaomiWebEnvironmentTest {

    private val webViewUa =
        "Mozilla/5.0 (Linux; Android 17; sdk_gphone64_arm64 Build/CE2A.260420.019; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/145.0.7632.218 " +
            "Mobile Safari/537.36"

    private val chromeMobileUa =
        "Mozilla/5.0 (Linux; Android 17; sdk_gphone64_arm64 Build/CE2A.260420.019) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.7632.218 Mobile Safari/537.36"

    // ---------------------------------------------------------------- UA

    @Test
    fun `WebView UA 去掉 wv 与 Version 标记`() {
        val chrome = XiaomiWebEnvironment.vanillaChromeUserAgent(webViewUa)
        assertTrue(chrome != null)
        assertFalse(chrome!!.contains("; wv"))
        assertFalse(chrome.contains("Version/4.0"))
        assertTrue(chrome.contains("Chrome/145.0.7632.218"))
        assertTrue(chrome.contains("Mobile Safari/537.36"))
    }

    @Test
    fun `普通 Chrome UA 保持原样`() {
        assertEquals(chromeMobileUa, XiaomiWebEnvironment.vanillaChromeUserAgent(chromeMobileUa))
    }

    @Test
    fun `null 空白 UA 返回 null`() {
        assertNull(XiaomiWebEnvironment.vanillaChromeUserAgent(null))
        assertNull(XiaomiWebEnvironment.vanillaChromeUserAgent("   "))
    }

    // ---------------------------------------------------------------- 注入脚本

    @Test
    fun `布局探测脚本读取 html 布局高度与 body 文本长度`() {
        val script = XiaomiWebEnvironment.layoutProbeScript()
        assertTrue(script.contains("document.documentElement"))
        assertTrue(script.contains("getBoundingClientRect().height"))
        assertTrue(script.contains("innerText.length"))
        assertTrue(script.contains("JSON.stringify"))
    }

    @Test
    fun `布局兜底脚本只在布局高度异常时设置高度`() {
        val script = XiaomiWebEnvironment.viewportFixScript()
        assertTrue(script.contains("getBoundingClientRect().height>1"))
        assertTrue(script.contains("window.innerHeight"))
        assertTrue(script.contains("setProperty('height'"))
        // 页面正常时应返回 ok（no-op），不修改任何样式
        assertTrue(script.contains("'ok'"))
    }

    // ---------------------------------------------------------------- 探测结果解析

    @Test
    fun `解析 evaluateJavascript 返回的被转义 JSON 字符串`() {
        val raw = "\"{\\\"h\\\":0,\\\"t\\\":344}\""
        val probe = XiaomiWebEnvironment.parseLayoutProbe(raw)
        assertTrue(probe != null)
        assertEquals(0f, probe!!.layoutHeight, 0.01f)
        assertEquals(344, probe.textLength)
        assertTrue(probe.isBroken)
        assertFalse(probe.isBlank)
    }

    @Test
    fun `解析正常页面的探测结果`() {
        val probe = XiaomiWebEnvironment.parseLayoutProbe("{\"h\":737.5,\"t\":344}")
        assertTrue(probe != null)
        assertEquals(737.5f, probe!!.layoutHeight, 0.01f)
        assertFalse(probe.isBroken)
        assertFalse(probe.isBlank)
    }

    @Test
    fun `非法探测返回值返回 null 不崩溃`() {
        assertNull(XiaomiWebEnvironment.parseLayoutProbe(null))
        assertNull(XiaomiWebEnvironment.parseLayoutProbe(""))
        assertNull(XiaomiWebEnvironment.parseLayoutProbe("null"))
        assertNull(XiaomiWebEnvironment.parseLayoutProbe("not-a-json"))
    }

    // ---------------------------------------------------------------- 空白判定

    @Test
    fun `空白判定要求布局高度异常且没有文本`() {
        assertTrue(XiaomiWebEnvironment.LayoutProbe(0f, 0).isBlank)
        // 高度异常但有文本：说明已部分渲染（会被裁切），不算完全空白
        assertFalse(XiaomiWebEnvironment.LayoutProbe(0f, 344).isBlank)
        assertFalse(XiaomiWebEnvironment.LayoutProbe(737f, 0).isBlank)
    }

    @Test
    fun `白屏看门狗判定`() {
        assertTrue(XiaomiWebEnvironment.shouldShowBlankError(XiaomiWebEnvironment.LayoutProbe(0f, 0)))
        assertFalse(XiaomiWebEnvironment.shouldShowBlankError(XiaomiWebEnvironment.LayoutProbe(0f, 344)))
        assertFalse(XiaomiWebEnvironment.shouldShowBlankError(XiaomiWebEnvironment.LayoutProbe(737f, 0)))
        assertFalse(XiaomiWebEnvironment.shouldShowBlankError(null))
    }

    // ---------------------------------------------------------------- console 脱敏

    @Test
    fun `console 日志脱敏凭证值并截断`() {
        val masked = XiaomiWebEnvironment.redactConsole(
            "fetch failed serviceToken=SECRET123 userId=42 Uncaught TypeError at main.js:1",
        )
        assertFalse(masked.contains("SECRET123"))
        assertFalse(masked.contains("userId=42"))
        assertTrue(masked.contains("serviceToken=***"))
        assertTrue(masked.contains("Uncaught TypeError"))

        val long = XiaomiWebEnvironment.redactConsole("x".repeat(1000))
        assertTrue(long.length <= 201)
        assertEquals("(empty)", XiaomiWebEnvironment.redactConsole(null))
    }
}
