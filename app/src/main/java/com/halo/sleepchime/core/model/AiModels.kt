package com.halo.sleepchime.core.model

/**
 * AI 睡眠管家相关设置（API key 的 UI 覆盖值；编译期默认 key 见 BuildConfig.DEEPSEEK_API_KEY）。
 */
data class AiSettings(
    val enabled: Boolean = true,
    val model: String = "deepseek-flash",
    /** 用户自定义 API key（空 = 使用编译期默认 key）。 */
    val apiKeyOverride: String = "",
    /** 是否展示缓存命中/用量统计。 */
    val showUsageStats: Boolean = true,
)

/** 一次 AI 对话的用量统计（用于 UI 小字与 QA 证据）。 */
data class AiUsage(
    val inputTokens: Long = 0,
    val cachedTokens: Long = 0,
    val outputTokens: Long = 0,
    val reasoningTokens: Long = 0,
    val requests: Int = 0,
) {
    val cacheHitRate: Float get() = if (inputTokens > 0) cachedTokens.toFloat() / inputTokens else 0f

    fun plus(other: AiUsage): AiUsage = AiUsage(
        inputTokens = inputTokens + other.inputTokens,
        cachedTokens = cachedTokens + other.cachedTokens,
        outputTokens = outputTokens + other.outputTokens,
        reasoningTokens = reasoningTokens + other.reasoningTokens,
        requests = requests + other.requests,
    )
}

/** 小米账号会话（云端健康数据，登录后由 sync/ 模块解密使用）。 */
data class XiaomiSession(
    val nickname: String? = null,
    val loginAtMillis: Long = 0L,
    /** 已登录标记；真实 cookie/token 单独加密存储，不放进可序列化模型。 */
    val hasCredentials: Boolean = false,
)
