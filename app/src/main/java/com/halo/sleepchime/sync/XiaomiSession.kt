package com.halo.sleepchime.sync

import org.json.JSONObject

/**
 * 小米账号会话（内存模型）。
 *
 * 安全约定：cookie / token 属于账号级敏感凭证，**禁止**写入 logcat、崩溃上报、
 * 调试 JSON 或仓库；只允许落在 App 私有 SharedPreferences（[XiaomiSessionStore]）。
 * 需要展示状态时用 [XiaomiSessionCodec.redactedSummary]（只含长度/字段名）。
 */
data class XiaomiSession(
    /** 是否处于已登录状态（必须同时存在 account.xiaomi.com 的登录 cookie）。 */
    val loggedIn: Boolean = false,
    /** account.xiaomi.com 域 cookie（serviceToken / userId / cUserId 等）。 */
    val accountCookie: String? = null,
    /** hlth.io.mi.com 域 cookie（登录态下加载该域名根页时种下，可能为空）。 */
    val hlthCookie: String? = null,
    /** i.mi.com 域 cookie（昵称等账号信息查询用，可能为空）。 */
    val iMiCookie: String? = null,
    /** 展示昵称；拿不到时为 null，UI 用「小米账号」兜底。 */
    val nickname: String? = null,
    /** 会话保存时间（epoch millis），0 表示未保存过。 */
    val savedAt: Long = 0L,
) {
    val hasAccountCookie: Boolean get() = !accountCookie.isNullOrBlank()

    companion object {
        val EMPTY = XiaomiSession()
    }
}

/**
 * 会话 JSON 编解码（纯逻辑，可在 JVM 单测里直接跑）。
 *
 * 编码结果只包含必要字段；解码对坏数据/旧版本数据保持宽容：解析失败、字段缺失、
 * cookie 为空都归一化成「未登录」，绝不抛异常。
 */
object XiaomiSessionCodec {

    private const val KEY_LOGGED_IN = "loggedIn"
    private const val KEY_ACCOUNT_COOKIE = "accountCookie"
    private const val KEY_HLTH_COOKIE = "hlthCookie"
    private const val KEY_IMI_COOKIE = "iMiCookie"
    private const val KEY_NICKNAME = "nickname"
    private const val KEY_SAVED_AT = "savedAt"

    fun encode(session: XiaomiSession): String {
        val normalized = sanitize(session)
        val json = JSONObject()
        json.put(KEY_LOGGED_IN, normalized.loggedIn)
        normalized.accountCookie?.let { json.put(KEY_ACCOUNT_COOKIE, it) }
        normalized.hlthCookie?.let { json.put(KEY_HLTH_COOKIE, it) }
        normalized.iMiCookie?.let { json.put(KEY_IMI_COOKIE, it) }
        normalized.nickname?.let { json.put(KEY_NICKNAME, it) }
        json.put(KEY_SAVED_AT, normalized.savedAt)
        return json.toString()
    }

    /** 宽容解码：任何异常都返回 [XiaomiSession.EMPTY]，保证登录状态读取不会崩 App。 */
    fun decode(json: String?): XiaomiSession {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null") return XiaomiSession.EMPTY
        return runCatching {
            val obj = JSONObject(raw)
            sanitize(
                XiaomiSession(
                    loggedIn = obj.optBoolean(KEY_LOGGED_IN, false),
                    accountCookie = obj.optString(KEY_ACCOUNT_COOKIE, ""),
                    hlthCookie = obj.optString(KEY_HLTH_COOKIE, ""),
                    iMiCookie = obj.optString(KEY_IMI_COOKIE, ""),
                    nickname = obj.optString(KEY_NICKNAME, ""),
                    savedAt = obj.optLong(KEY_SAVED_AT, 0L),
                ),
            )
        }.getOrDefault(XiaomiSession.EMPTY)
    }

    /**
     * 归一化：去空白、空串转 null；loggedIn 只有在持有 account cookie 时才允许为 true
     * （避免「标记已登录但没有凭证」的坏状态）。
     */
    fun sanitize(session: XiaomiSession): XiaomiSession {
        val accountCookie = session.accountCookie.clean()
        val nickname = session.nickname.clean()
        return XiaomiSession(
            loggedIn = session.loggedIn && accountCookie != null,
            accountCookie = accountCookie,
            hlthCookie = session.hlthCookie.clean(),
            iMiCookie = session.iMiCookie.clean(),
            nickname = nickname,
            savedAt = session.savedAt.coerceAtLeast(0L),
        )
    }

    /**
     * 脱敏摘要：只展示「是否有 cookie + 长度」，不包含 cookie 明文。
     * 用于 logcat/QA 报告/调试面板。
     */
    fun redactedSummary(session: XiaomiSession): String {
        val s = sanitize(session)
        return buildString {
            append("loggedIn=").append(s.loggedIn)
            append(", nickname=").append(if (s.nickname == null) "null" else "present")
            append(", accountCookie=").append(lengthLabel(s.accountCookie))
            append(", hlthCookie=").append(lengthLabel(s.hlthCookie))
            append(", iMiCookie=").append(lengthLabel(s.iMiCookie))
            append(", savedAt=").append(s.savedAt)
        }
    }

    private fun lengthLabel(value: String?): String =
        if (value.isNullOrBlank()) "none" else "len=${value.length}"

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
}
