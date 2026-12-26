package com.halo.sleepchime.sync

import org.json.JSONObject
import org.json.JSONTokener

/**
 * 小米登录页在 Android WebView 里的渲染兼容层（纯逻辑，可 JVM 单测）。
 *
 * ## 背景（真机 + 模拟器实测，2026-10-18）
 * 小米账号扫码页（`account.xiaomi.com/fe/service/login/qrcode`）的移动端布局依赖
 * `html,body{height:100%}` + `#root{height:100%;overflow:auto}`。在本 App 的 WebView
 * 里（模拟器 WebView 145 / 真机 WebView 154 均如此），**布局视口高度异常为 0**：
 * `document.documentElement.getBoundingClientRect().height === 0`，连 `100vh` 也解析为 0，
 * 而 `window.innerHeight`/`clientHeight` 正常。结果 `#root` 高度 0 → 整页内容被裁掉，
 * 用户只看到纯黑空白，但 DOM/网络/JS 都是正常的。
 *
 * ## 修复
 * 1. WebView 设置按移动端页面语义配置（`useWideViewPort` / `loadWithOverviewMode`），
 *    让 meta viewport 正常生效（见 [com.halo.sleepchime.sync.XiaomiLoginActivity.configure]）；
 * 2. 页面提交/加载完成时注入 [viewportFixScript]：只在检测到 html 布局高度 < 1 时，
 *    把 html/body 高度强制为 `window.innerHeight`（该做法已在设备上用 CDP 验证可让
 *    扫码页完整渲染）；页面本身正常时脚本是 no-op，不影响其他页面；
 * 3. 用 [layoutProbeScript] 做白屏看门狗：修复后仍空白则显示可见错误 + 重试，
 *    不再静默黑屏。
 *
 * 安全：这里只操作 DOM 尺寸，不读取/记录页面内容与 cookie。
 */
object XiaomiWebEnvironment {

    /** 页面布局自检：返回 `{"h":<html布局高度>,"t":<body文本长度>}` 的 JSON 字符串。 */
    fun layoutProbeScript(): String =
        "(function(){try{var d=document.documentElement;var b=document.body;" +
            "return JSON.stringify({h:d?d.getBoundingClientRect().height:-1,t:b?b.innerText.length:0});" +
            "}catch(e){return '';}})()"

    /**
     * 幂等的「布局高度兜底」脚本：
     * - 页面正常（html 布局高度 > 1）→ 返回 `ok`，不改任何样式；
     * - 布局高度为 0（WebView 布局视口异常）→ 强制 html/body 高度为 innerHeight，返回 `fixed:<vh>`；
     * - 拿不到视口尺寸 → 返回 `skip`，交给白屏看门狗显示错误。
     */
    fun viewportFixScript(): String =
        "(function(){try{var d=document.documentElement;var vh=window.innerHeight||0;" +
            "if(!d||vh<=0)return 'skip';if(d.getBoundingClientRect().height>1)return 'ok';" +
            "d.style.setProperty('height',vh+'px','important');" +
            "if(document.body)document.body.style.setProperty('height',vh+'px','important');" +
            "return 'fixed:'+vh;}catch(e){return 'error';}})()"

    /** 布局探测结果。 */
    data class LayoutProbe(val layoutHeight: Float, val textLength: Int) {
        /** html 布局盒高度异常（WebView 布局视口 bug 的特征）。 */
        val isBroken: Boolean get() = layoutHeight < MIN_VISIBLE_LAYOUT_HEIGHT

        /** 又矮又没文本 = 真正的空白页。 */
        val isBlank: Boolean get() = isBroken && textLength <= 0
    }

    private const val MIN_VISIBLE_LAYOUT_HEIGHT = 1f

    /** 解析 [layoutProbeScript] 的返回值；兼容 evaluateJavascript 的 JSON 字符串包装。 */
    fun parseLayoutProbe(raw: String?): LayoutProbe? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "null") return null
        val decoded = unquoteJsString(text)
        return runCatching {
            val json = JSONObject(decoded)
            LayoutProbe(
                layoutHeight = json.optDouble("h", -1.0).toFloat(),
                textLength = json.optInt("t", 0),
            )
        }.getOrNull()
    }

    /** 白屏看门狗判定：修复后仍空白才提示用户（避免正常加载中的误报）。 */
    fun shouldShowBlankError(probe: LayoutProbe?): Boolean = probe?.isBlank == true

    /**
     * 去掉 `; wv` 与 `Version/4.0 `，得到标准 Chrome Android UA。
     * 小米部分页面会按 UA 区分 WebView/浏览器（桌面 UA 能渲染桌面版），这里做最小伪装；
     * 注意：UA 不是本次空白页的根因（根因是布局视口高度），保留为防御性处理。
     */
    fun vanillaChromeUserAgent(defaultUserAgent: String?): String? {
        val ua = defaultUserAgent?.trim().orEmpty()
        if (ua.isEmpty()) return null
        return ua.replace("; wv", "").replace("Version/4.0 ", "").trim()
    }

    /**
     * 脱敏 console 消息：截断 + 把疑似凭证（serviceToken/passToken/cookie 等）值替换成 ***。
     * console 文本来自页面自身，正常不会有 cookie，但防御性处理保证日志绝不泄露凭证。
     */
    fun redactConsole(message: String?, maxLength: Int = 200): String {
        val raw = message?.trim().orEmpty()
        if (raw.isEmpty()) return "(empty)"
        val masked = SUSPICIOUS_PAIR.replace(raw) { m ->
            "${m.groupValues[1]}=***"
        }
        val oneLine = masked.replace(Regex("\\s+"), " ")
        return if (oneLine.length <= maxLength) oneLine else oneLine.take(maxLength) + "…"
    }

    /** `name=value` 形式的疑似敏感键值对（只用于日志脱敏）。 */
    private val SUSPICIOUS_PAIR = Regex(
        "(?i)(serviceToken|passToken|ssecurity|cUserId|userId|deviceId|cookie|authorization|token)" +
            "\\s*[=:]\\s*[^;,\\s&\"']+",
    )

    private fun unquoteJsString(text: String): String {
        if (text.length < 2 || !text.startsWith("\"") || !text.endsWith("\"")) return text
        return runCatching { JSONTokener(text).nextValue() as? String ?: text }.getOrDefault(text)
    }
}
