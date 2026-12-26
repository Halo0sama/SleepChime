package com.halo.sleepchime.sync

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 小米健康云协议常量与纯逻辑（登录 payload 解析 / cookie 工具 / 时间范围 / 错误分类）。
 *
 * 协议文档：`docs/research/v021-xiaomi-cloud-protocol.md`（Lead 已用真实账号验证通）。
 * 安全：本对象只处理内存字符串，不写日志、不落盘；cookie/token 的持久化由
 * [XiaomiSessionStore] 负责（App 私有 SharedPreferences）。
 */
object MiFitnessCloudProtocol {

    /** 换票入口：用已保存的 account.xiaomi.com cookie 换 ssecurity + 服务 cookie。 */
    const val LOGIN_URL = "https://account.xiaomi.com/pass/serviceLogin?_json=true&sid=miothealth"

    /** 中国区健康云 host（协议验证通过）。 */
    const val DATA_BASE_URL = "https://hlth.io.mi.com"

    /** 数据接口路径（固定）。 */
    const val DATA_PATH = "/app/v1/data/get_fitness_data_by_time"

    /** 登录响应 JSON 前缀。 */
    const val LOGIN_PREFIX = "&&&START&&&"

    /** 中国区数据按 UTC+8 日界。 */
    const val DEFAULT_ZONE_ID = "Asia/Shanghai"

    /** 登录/数据请求的浏览器 UA（服务端对 UA 不敏感，保留为审计友好值）。 */
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; 23127PN0CC) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    /** 拉取的数据 key（sleep 必做，steps/heart_rate 有则解析）。 */
    val DATA_KEYS: List<String> = listOf("sleep", "steps", "heart_rate")

    /** 单次分页安全上限（防止服务端游标异常导致死循环）。 */
    const val MAX_PAGES = 50

    /** 登录跳转 location 允许的 host 后缀（防 SSRF/凭据泄漏；独立复核 checklist #3）。 */
    val ALLOWED_LOCATION_HOST_SUFFIXES: List<String> = listOf("xiaomi.com", "mi.com", "io.mi.com")

    /**
     * 校验登录返回的 `location`（服务票据跳转地址）：
     * 仅允许 `https://` 且 host 属于 [ALLOWED_LOCATION_HOST_SUFFIXES] 的子域；
     * 测试环境可用 [allowHttpForTest] + 自定义后缀白名单。
     */
    fun isAllowedLocationUrl(
        url: String?,
        allowedHostSuffixes: List<String> = ALLOWED_LOCATION_HOST_SUFFIXES,
        allowHttpForTest: Boolean = false,
    ): Boolean {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase().orEmpty()
        val https = scheme == "https" || (allowHttpForTest && scheme == "http")
        if (!https) return false
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return false
        return allowedHostSuffixes.any { suffix ->
            val normalized = suffix.lowercase().trim().trimStart('.')
            normalized.isNotEmpty() && (host == normalized || host.endsWith(".$normalized"))
        }
    }

    // ---------------------------------------------------------------- 登录 payload

    /** 换票响应（`&&&START&&&` 后的 JSON）。 */
    data class LoginPayload(
        val code: Int,
        /** 数字/字符串都可能，统一转字符串。 */
        val userId: String?,
        /** 可能轮换，必须写回本地会话。 */
        val passToken: String?,
        /** base64 编码的 ssecurity（16B 左右）。 */
        val ssecurityB64: String?,
        /** 服务票据跳转地址（sts-hlth.io.mi.com/...）。 */
        val location: String?,
        val message: String?,
    )

    /** 解析 `&&&START&&&{...}`；格式不符返回 null。 */
    fun parseLoginPayload(text: String?): LoginPayload? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty() || !raw.startsWith(LOGIN_PREFIX)) return null
        val jsonText = raw.substring(LOGIN_PREFIX.length).trim()
        if (jsonText.isEmpty()) return null
        return runCatching {
            val json = JSONObject(jsonText)
            LoginPayload(
                code = json.optInt("code", 0),
                userId = json.opt("userId")?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                passToken = json.optString("passToken", "").trim().takeIf { it.isNotEmpty() },
                ssecurityB64 = json.optString("ssecurity", "").trim().takeIf { it.isNotEmpty() },
                location = json.optString("location", "").trim().takeIf { it.isNotEmpty() },
                message = json.optString("message", "").trim().takeIf { it.isNotEmpty() },
            )
        }.getOrNull()
    }

    // ---------------------------------------------------------------- 错误分类

    private val AUTH_ERROR_MARKERS = listOf(
        "authentication failed",
        "invalid credential",
        "invalid pass token",
        "invalid passtoken",
        "login required",
        "not logged in",
        "session expired",
        "unauthorized",
        "auth fail",
    )

    /** `code` 是否表示登录态失效（需要重新登录一次）。 */
    fun isAuthErrorCode(code: Int, message: String?): Boolean {
        if (code in AUTH_ERROR_CODES) return true
        return isAuthErrorMessage(message)
    }

    fun isAuthErrorMessage(message: String?): Boolean {
        val normalized = message?.lowercase().orEmpty()
        return AUTH_ERROR_MARKERS.any { normalized.contains(it) }
    }

    private val AUTH_ERROR_CODES = setOf(401, 403, -6, -10001)

    // ---------------------------------------------------------------- 时间范围

    /**
     * 计算数据查询时间窗（秒级 Unix）：结束 = 今天 23:59:59，开始 = 近 [days] 天的第一天 00:00:00
     * （中国区 UTC+8 日界）。`days` 会被收口到 1..90。
     */
    fun timeRange(days: Int, nowMillis: Long, zone: ZoneId = ZoneId.of(DEFAULT_ZONE_ID)): LongRange {
        val safeDays = days.coerceIn(1, 90).toLong()
        val today: ZonedDateTime = Instant.ofEpochMilli(nowMillis).atZone(zone)
        val start = today.toLocalDate().minusDays(safeDays - 1).atStartOfDay(zone)
        val end = today.toLocalDate().atTime(23, 59, 59).atZone(zone)
        return start.toEpochSecond()..end.toEpochSecond()
    }
}

/**
 * Cookie 头工具（`userId=...; passToken=...; serviceToken=...`）。
 *
 * 只做字符串解析/替换，不打印；passToken 轮换时用 [replaceValue] 保留其它 cookie 字段。
 */
object MiFitnessCookie {

    /** 解析 cookie 头为 name→value（忽略非法片段）。 */
    fun parse(cookieHeader: String?): Map<String, String> {
        val raw = cookieHeader?.trim().orEmpty()
        if (raw.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (part in raw.split(';')) {
            val segment = part.trim()
            if (segment.isEmpty() || !segment.contains('=')) continue
            val name = segment.substringBefore('=').trim()
            val value = segment.substringAfter('=', "").trim()
            if (name.isNotEmpty()) result[name] = value
        }
        return result
    }

    fun value(cookieHeader: String?, name: String): String? =
        parse(cookieHeader)[name]?.takeIf { it.isNotEmpty() }

    /** 替换/新增某个 cookie 值，保持其余字段与顺序；value 为空时不动。 */
    fun replaceValue(cookieHeader: String?, name: String, newValue: String?): String {
        val replacement = newValue?.trim().orEmpty()
        if (replacement.isEmpty() || name.isEmpty()) return cookieHeader.orEmpty()
        val raw = cookieHeader?.trim().orEmpty()
        if (raw.isEmpty()) return "$name=$replacement"
        val parts = raw.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        var found = false
        val updated = parts.map { segment ->
            val key = segment.substringBefore('=').trim()
            if (key.equals(name, ignoreCase = true)) {
                found = true
                "$key=$replacement"
            } else {
                segment
            }
        }.toMutableList()
        if (!found) updated.add("$name=$replacement")
        return updated.joinToString("; ")
    }

    /** cookie 值合法性（防注入：拒绝空、分号、控制字符与超长值）。 */
    fun isValidValue(value: String?): Boolean {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > 4_096) return false
        if (raw.contains(';')) return false
        return raw.none { it.code < 0x20 || it.code == 0x7f }
    }

    /** 把 name→value 序列化成 Cookie 头。 */
    fun join(values: Map<String, String>): String =
        values.entries.filter { it.key.isNotEmpty() && it.value.isNotEmpty() }
            .joinToString("; ") { "${it.key}=${it.value}" }
}
