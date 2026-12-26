package com.halo.sleepchime.sync

import org.json.JSONObject
import org.json.JSONTokener

/**
 * 小米登录的纯逻辑判定（不依赖 Android/WebView，全量可 JVM 单测）。
 *
 * 登录流程参考 `obsidian-minote-plugin/src/components/minoteLoginModel.ts`
 * 的 Electron 实现，等价映射到 Android WebView：
 * 1. 打开 `https://account.xiaomi.com/fe/service/login/qrcode`（可切账号密码登录）；
 * 2. 登录成功后账号服务会重定向到 `https://account.xiaomi.com/fe/service/account?cUserId=...`
 *    （或用 CookieManager 检查 account 域 cookie 是否出现 serviceToken + userId）；
 * 3. 随后加载 i.mi.com 的个人资料接口取昵称（失败用「小米账号」兜底）。
 */
object XiaomiLoginDetector {

    const val ACCOUNT_HOST = "account.xiaomi.com"
    const val ACCOUNT_ORIGIN = "https://account.xiaomi.com"
    const val IMI_HOST = "i.mi.com"
    const val IMI_ORIGIN = "https://i.mi.com"
    const val HLTH_HOST = "hlth.io.mi.com"
    const val HLTH_ORIGIN = "https://hlth.io.mi.com"

    /** 扫码登录页（页面内可切换为账号密码登录）。 */
    const val LOGIN_URL = "$ACCOUNT_ORIGIN/fe/service/login/qrcode"

    /**
     * 登录入口候选（按尝试顺序）：扫码页 → 账号首页 → 通用登录页。
     * 首选扫码页；后两个仅作为「首选入口加载失败/白屏」时的防御性 fallback。
     */
    val LOGIN_URL_FALLBACKS: List<String> = listOf(
        LOGIN_URL,
        "$ACCOUNT_ORIGIN/",
        "$ACCOUNT_ORIGIN/pass/serviceLogin?sid=i.mi.com",
    )

    /** 第 [attempt] 次加载使用的登录入口；越界/负数自动取模，永不抛异常。 */
    fun loginUrlFor(attempt: Int): String {
        val size = LOGIN_URL_FALLBACKS.size
        val index = ((attempt % size) + size) % size
        return LOGIN_URL_FALLBACKS[index]
    }

    /** i.mi.com 账号资料路径（昵称）。 */
    const val PROFILE_PATH = "/status/lite/profile"

    private const val ACCOUNT_CALLBACK_PATH_PREFIX = "/fe/service/account"

    // ---------------------------------------------------------------- 登录成功判定

    /**
     * 登录成功 URL：账号服务回调页 `https://account.xiaomi.com/fe/service/account?cUserId=...`。
     * cUserId 为空或缺参都不算成功。
     */
    fun isLoginSuccessUrl(url: String?): Boolean {
        val raw = url?.trim().orEmpty()
        if (!raw.startsWith("$ACCOUNT_ORIGIN/")) return false
        val rest = raw.substring(ACCOUNT_ORIGIN.length)
        val path = rest.substringBefore('?').substringBefore('#')
        if (!path.startsWith(ACCOUNT_CALLBACK_PATH_PREFIX)) return false
        val query = rest.substringAfter('?', "").substringBefore('#')
        return !queryParam(query, "cUserId").isNullOrBlank()
    }

    /**
     * 登录 cookie 判定：account.xiaomi.com 的 cookie 同时出现 `serviceToken` 与
     * `userId`（或 `cUserId`）视为登录完成。这是「页面没导航但登录态已种下」的兜底，
     * 比只看 URL 更可靠。
     */
    fun cookieHasLogin(cookieHeader: String?): Boolean {
        val cookie = cookieHeader?.trim().orEmpty()
        if (cookie.isEmpty()) return false
        val hasServiceToken = cookieValue(cookie, "serviceToken") != null
        val hasUserId = cookieValue(cookie, "userId") != null || cookieValue(cookie, "cUserId") != null
        return hasServiceToken && hasUserId
    }

    // ---------------------------------------------------------------- 昵称 / profile

    /** 当前时间戳对应的 profile URL（i.mi.com 要求带 ts 参数）。 */
    fun profileUrl(nowMillis: Long): String = "$IMI_ORIGIN$PROFILE_PATH?ts=$nowMillis"

    /** 是否是 i.mi.com 的 profile 请求 URL（路径精确匹配，query 忽略）。 */
    fun isProfileUrl(url: String?): Boolean {
        val raw = url?.trim().orEmpty()
        if (!raw.startsWith("$IMI_ORIGIN/")) return false
        val path = raw.substring(IMI_ORIGIN.length).substringBefore('?').substringBefore('#')
        return path == PROFILE_PATH
    }

    /** 兼容是否属于小米账号域（用于 WebView cookie 抓取分流）。 */
    fun isAccountHost(host: String?): Boolean = host?.trim()?.equals(ACCOUNT_HOST, ignoreCase = true) == true

    fun isHlthHost(host: String?): Boolean = host?.trim()?.equals(HLTH_HOST, ignoreCase = true) == true

    fun isIMiHost(host: String?): Boolean = host?.trim()?.equals(IMI_HOST, ignoreCase = true) == true

    /**
     * 从 profile 响应体提取昵称；支持 `{"data":{"nickname":"..."}}`（小米笔记/云服务
     * 常见结构）、`{"nickname":"..."}`、`{"result":{"nickname":...}}` 等变体。
     * 解析失败返回 null（调用方用「小米账号」兜底）。
     */
    fun extractNickname(body: String?): String? {
        val raw = body?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null") return null
        return runCatching {
            val root = JSONTokener(raw).nextValue()
            readNickname(root)
        }.getOrNull()
    }

    // ---------------------------------------------------------------- 脱敏辅助

    /**
     * 脱敏 cookie 摘要：只展示长度与 cookie 名，绝不输出值。
     * 用于日志/QA 报告。
     */
    fun maskCookie(cookieHeader: String?): String {
        val cookie = cookieHeader?.trim().orEmpty()
        if (cookie.isEmpty()) return "empty"
        val names = cookie.split(';')
            .mapNotNull { part -> part.substringBefore('=', "").trim().takeIf { it.isNotEmpty() } }
        return "len=${cookie.length}, names=$names"
    }

    /** 解析 query 参数（纯字符串，不做 URL 解码；cUserId 等参数为数字/ASCII）。 */
    fun queryParam(query: String?, name: String): String? {
        val q = query?.trim().orEmpty()
        if (q.isEmpty() || name.isEmpty()) return null
        return q.split('&').asSequence()
            .map { it.substringBefore('=') to it.substringAfter('=', "") }
            .firstOrNull { it.first == name }
            ?.second
    }

    // ---------------------------------------------------------------- 内部

    private fun cookieValue(cookieHeader: String, name: String): String? =
        cookieHeader.split(';').asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
            .firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }
            ?.second
            ?.takeIf { it.isNotEmpty() }

    private fun readNickname(value: Any?): String? {
        if (value !is JSONObject) return null
        for (key in NICKNAME_KEYS) {
            val nickname = value.optString(key, "").trim()
            if (nickname.isNotEmpty()) return nickname
        }
        for (key in NESTED_KEYS) {
            val nested = value.optJSONObject(key) ?: continue
            readNickname(nested)?.let { return it }
        }
        return null
    }

    private val NICKNAME_KEYS = listOf("nickname", "miliaoNick", "userName")
    private val NESTED_KEYS = listOf("data", "D", "result")
}
