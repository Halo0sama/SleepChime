package com.halo.sleepchime.ai

/**
 * DeepSeek Responses API 的退避重试策略（纯逻辑，便于 JVM 单测）。
 *
 * 规则：
 * - 只重试瞬时错误：408/425/429 与 5xx（以及网络异常）；401/402/400 等不重试。
 * - 指数退避：base * 2^(attempt-1)，封顶 [maxDelayMs]，叠加 ±[jitter] 抖动。
 * - 服务端返回 `Retry-After` 时优先使用（封顶 [maxDelayMs] * 2，避免被要求等太久）。
 * - [maxAttempts] 含首次请求：默认 3 = 首次 + 2 次重试。
 */
data class RetryPolicy(
    val maxAttempts: Int = 3,
    val baseDelayMs: Long = 400L,
    val maxDelayMs: Long = 8_000L,
    val jitter: Double = 0.2,
) {
    init {
        require(maxAttempts in 1..6) { "maxAttempts 需在 1..6" }
        require(baseDelayMs >= 0 && maxDelayMs >= baseDelayMs) { "退避参数非法" }
        require(jitter in 0.0..1.0) { "jitter 需在 0..1" }
    }

    fun isRetryableStatus(status: Int): Boolean =
        status == 408 || status == 425 || status == 429 || status in 500..599

    fun isRetryable(error: AiError): Boolean = error.retryable

    /** 还有没有下一次尝试机会（[attempt] 从 1 开始，表示刚失败的这次）。 */
    fun hasAttemptsLeft(attempt: Int): Boolean = attempt < maxAttempts

    /**
     * 计算第 [attempt] 次失败后的等待毫秒数。
     * [retryAfterMs] 来自响应头 `Retry-After`；[random] 可注入便于测试。
     */
    fun delayMs(
        attempt: Int,
        retryAfterMs: Long? = null,
        random: () -> Double = { Math.random() },
    ): Long {
        val safeAttempt = attempt.coerceAtLeast(1)
        if (retryAfterMs != null && retryAfterMs >= 0) {
            return retryAfterMs.coerceAtMost(maxDelayMs * 2)
        }
        val shift = (safeAttempt - 1).coerceAtMost(20)
        val exponential = (baseDelayMs shl shift).coerceAtMost(maxDelayMs)
        val jitterFactor = 1.0 + ((random() * 2.0) - 1.0) * jitter
        return (exponential * jitterFactor).toLong().coerceIn(0L, maxDelayMs * 2)
    }

    /** 解析 `Retry-After`（秒或 HTTP 日期）。解析不了返回 null。 */
    fun retryAfterMs(header: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
        val raw = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        raw.toLongOrNull()?.let { seconds -> return (seconds.coerceAtLeast(0) * 1000L) }
        return runCatching {
            val target = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
                .parse(raw, java.time.Instant::from)
                .toEpochMilli()
            (target - nowMillis).coerceAtLeast(0L)
        }.getOrNull()
    }
}
