package com.halo.sleepchime.ai

import org.json.JSONObject

/**
 * AI 管家错误分类。UI 依据 [AiErrorKind] 决定错误卡文案与「重试」按钮，
 * [AiError.message] 已经是中文可展示文案，[AiError.detail] 只放脱敏后的技术细节。
 */
enum class AiErrorKind {
    /** The linked hub is unavailable or has rejected this operation. */
    HUB_CONNECTION,
    /** 设置里关闭了「AI 睡眠管家」。 */
    DISABLED,
    /** 没有配置 API key（内置 key 为空且用户未覆盖）。 */
    MISSING_API_KEY,
    /** 401/403：key 无效或无权限。 */
    UNAUTHORIZED,
    /** 402：账户余额不足。 */
    INSUFFICIENT_BALANCE,
    /** 429：限速/并发受限。 */
    RATE_LIMITED,
    /** 400/404/422：请求参数问题。 */
    BAD_REQUEST,
    /** 5xx：服务端错误。 */
    SERVER_ERROR,
    /** 网络不可达/超时。 */
    NETWORK,
    /** 协议错误（响应不是预期 JSON / 流式响应中断）。 */
    PROTOCOL,
    /** 生成被中断（流式连接提前结束）。 */
    INTERRUPTED,
    /** 工具调用轮数超限（防死循环）。 */
    TOOL_ROUNDS_EXCEEDED,
    /** 服务端在响应体内返回的业务错误。 */
    UPSTREAM,
    UNKNOWN,
}

/**
 * 一次失败的完整描述。[message] 面向用户，[detail] 面向日志/展开（已脱敏），
 * [retryable] 表示「重试」按钮是否有意义。
 */
data class AiError(
    val kind: AiErrorKind,
    val message: String,
    val retryable: Boolean = false,
    val statusCode: Int? = null,
    val detail: String? = null,
) {
    /** 可展示的组合文本（错误卡正文 + 小字细节）。 */
    fun displayText(): String = detail
        ?.takeIf { it.isNotBlank() && !message.contains(it) }
        ?.let { "$message\n$it" }
        ?: message
}

/** 以异常形式在 client / controller 内部传播；controller 统一转成 [AiChatErrorInfo]。 */
class AiException(val error: AiError, cause: Throwable? = null) :
    Exception(error.message, cause)

/**
 * 错误构造与 HTTP 映射。所有进入 [AiError] 的文本都会被 [sanitize] 处理，
 * 保证 API key / Bearer token 不会出现在 UI、日志或会话持久化里。
 */
object AiErrors {

    private const val MAX_DETAIL = 400

    fun disabled(): AiError = AiError(
        kind = AiErrorKind.DISABLED,
        message = "睡眠管家还没开启，请在「设置 → AI 睡眠管家」中启用。",
        retryable = false,
    )

    fun missingApiKey(): AiError = AiError(
        kind = AiErrorKind.MISSING_API_KEY,
        message = "没有可用的 DeepSeek API Key。请在「设置 → AI 睡眠管家」里填写 Key。",
        retryable = false,
    )

    /** 把 HTTP 状态码 + 响应体映射成用户可读错误（不含 key/请求头）。 */
    fun http(status: Int, body: String?, apiKey: String?): AiError {
        val apiMessage = apiErrorMessage(body)?.let { sanitize(it, apiKey) }
        return when (status) {
            401, 403 -> AiError(
                kind = AiErrorKind.UNAUTHORIZED,
                message = "DeepSeek API Key 无效或无权限（HTTP $status），请在设置中检查 Key。",
                retryable = false,
                statusCode = status,
                detail = apiMessage,
            )
            402 -> AiError(
                kind = AiErrorKind.INSUFFICIENT_BALANCE,
                message = "DeepSeek 账户余额不足（HTTP 402），请充值或更换 Key。",
                retryable = false,
                statusCode = status,
                detail = apiMessage,
            )
            408, 425 -> AiError(
                kind = AiErrorKind.NETWORK,
                message = "请求超时（HTTP $status），请检查网络后重试。",
                retryable = true,
                statusCode = status,
                detail = apiMessage,
            )
            429 -> AiError(
                kind = AiErrorKind.RATE_LIMITED,
                message = "请求太频繁，请稍后再试。（HTTP 429）",
                retryable = true,
                statusCode = status,
                detail = apiMessage,
            )
            400, 404, 409, 413, 422 -> AiError(
                kind = AiErrorKind.BAD_REQUEST,
                message = "请求未被 DeepSeek 接受（HTTP $status）" +
                    (apiMessage?.let { "：$it" } ?: "。"),
                retryable = false,
                statusCode = status,
                detail = apiMessage,
            )
            in 500..599 -> AiError(
                kind = AiErrorKind.SERVER_ERROR,
                message = "管家暂时不可用（服务错误 $status），稍后再试。",
                retryable = true,
                statusCode = status,
                detail = apiMessage,
            )
            else -> AiError(
                kind = AiErrorKind.UNKNOWN,
                message = "请求失败（HTTP $status），请稍后重试。",
                retryable = status >= 500,
                statusCode = status,
                detail = apiMessage,
            )
        }
    }

    fun network(t: Throwable): AiError = AiError(
        kind = AiErrorKind.NETWORK,
        message = "网络连接失败，检查网络后重试。",
        retryable = true,
        detail = sanitize("${t.javaClass.simpleName}: ${t.message.orEmpty()}", null),
    )

    fun timeout(t: Throwable): AiError = AiError(
        kind = AiErrorKind.NETWORK,
        message = "请求 DeepSeek 超时，请检查网络或稍后重试。",
        retryable = true,
        detail = sanitize("${t.javaClass.simpleName}: ${t.message.orEmpty()}", null),
    )

    fun protocol(detail: String?): AiError = AiError(
        kind = AiErrorKind.PROTOCOL,
        message = "管家返回的数据无法解析，请重试。",
        retryable = true,
        detail = detail?.let { sanitize(it, null) },
    )

    fun interrupted(): AiError = AiError(
        kind = AiErrorKind.INTERRUPTED,
        message = "生成中断，可重试或继续提问。",
        retryable = true,
    )

    fun upstream(message: String?, statusCode: Int? = null): AiError = AiError(
        kind = AiErrorKind.UPSTREAM,
        message = message?.takeIf { it.isNotBlank() }?.let { "管家服务返回错误：${sanitize(it, null)}" }
            ?: "管家服务返回错误，请稍后重试。",
        retryable = true,
        statusCode = statusCode,
        detail = null,
    )

    fun toolRoundsExceeded(maxRounds: Int): AiError = AiError(
        kind = AiErrorKind.TOOL_ROUNDS_EXCEEDED,
        message = "这轮对话里工具调用次数过多（上限 $maxRounds 轮），已停止。可以换个更具体的问法。",
        retryable = true,
    )

    fun unknown(t: Throwable): AiError = AiError(
        kind = AiErrorKind.UNKNOWN,
        message = "管家出了点问题，请稍后重试。",
        retryable = true,
        detail = sanitize("${t.javaClass.simpleName}: ${t.message.orEmpty()}", null),
    )

    /** 从 DeepSeek 错误响应体里提取 message（兼容 `{"error":{"message"}}` 与顶层 message）。 */
    fun apiErrorMessage(body: String?): String? {
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return null
        val parsed = runCatching { JSONObject(text) }.getOrNull()
        val message = parsed?.let { root ->
            root.optJSONObject("error")?.let { err ->
                err.stringOrNull("message") ?: err.stringOrNull("type")
            } ?: root.stringOrNull("message")
        }
        return message?.takeIf { it.isNotBlank() } ?: text.take(MAX_DETAIL)
    }

    /**
     * 脱敏：移除具体 key、`sk-...` 形式的 token 与 `Bearer ...`，并截断超长内容。
     * 所有可能进入日志/UI/持久化的文本都应经过这里。
     */
    fun sanitize(text: String, apiKey: String?): String {
        var out = text
        if (!apiKey.isNullOrBlank() && apiKey.length >= 8) {
            out = out.replace(apiKey, "***")
        }
        out = out.replace(Regex("""sk-[A-Za-z0-9._\-]{6,}"""), "sk-***")
        out = out.replace(Regex("""(?i)bearer\s+[A-Za-z0-9._\-]{6,}"""), "Bearer ***")
        out = out.replace(Regex("""(?i)api[_-]?key\s*[:=]\s*[^\s,;"']{4,}"""), "api_key=***")
        return if (out.length > MAX_DETAIL) out.take(MAX_DETAIL) + "…" else out
    }
}

/** org.json 的取值小工具（`optString` 对缺失值返回 ""，这里区分 null）。 */
internal fun JSONObject.stringOrNull(key: String): String? =
    if (has(key) && !isNull(key)) optString(key, null) else null

internal fun JSONObject.intOrNull(key: String): Int? =
    if (has(key) && !isNull(key)) optInt(key) else null

internal fun JSONObject.longOr(key: String, fallback: Long): Long =
    if (has(key) && !isNull(key)) optLong(key, fallback) else fallback

internal fun JSONObject.boolOr(key: String, fallback: Boolean): Boolean =
    if (has(key) && !isNull(key)) optBoolean(key, fallback) else fallback

internal fun JSONObject.objOrNull(key: String): JSONObject? =
    if (has(key) && !isNull(key)) optJSONObject(key) else null

internal fun JSONObject.arrayOrNull(key: String): org.json.JSONArray? =
    if (has(key) && !isNull(key)) optJSONArray(key) else null
