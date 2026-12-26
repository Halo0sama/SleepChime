package com.halo.sleepchime.core.model

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 小米健康云端快照（已通过真实账号验证的 Mi Fitness 中国区云协议）。
 *
 * 数据来自 `hlth.io.mi.com/app/v1/data/get_fitness_data_by_time` 的 sleep/steps/heart_rate；
 * 只保存在本机（App 私有缓存），用于设置页状态与「云雀」AI 的 health_summary 上下文。
 */
data class XiaomiCloudSnapshot(
    val syncedAt: Instant,
    /** 本次拉取的日期范围（天）。 */
    val days: Int = 7,
    val sleepSessions: List<CloudSleepSession> = emptyList(),
    val stepsTotal: Long? = null,
    val stepsDays: Int = 0,
    val avgHeartRateBpm: Int? = null,
    val latestHeartRateBpm: Int? = null,
    val latestHeartRateAt: Instant? = null,
    /** 给 AI 的稳定 JSON 摘要（不含 cookie/token；云端可读中文日期）。 */
    val rawSummaryJson: String = "{}",
) {
    /** 夜间睡眠次数（不含小睡）。 */
    val sleepNights: Int get() = sleepSessions.count { !it.isNap }

    /** 最近一次夜间睡眠（按开始时间倒序取最新）。 */
    fun lastNight(zone: ZoneId = ZoneId.systemDefault()): CloudSleepSession? =
        sleepSessions.filter { !it.isNap }.maxByOrNull { it.start }

    /** 最近一晚摘要，如「昨晚 00:12–07:31 · 7h19m」，无数据返回 null。 */
    fun lastSleepText(zone: ZoneId = ZoneId.systemDefault()): String? {
        val s = lastNight(zone) ?: return null
        val fmt = DateTimeFormatter.ofPattern("HH:mm")
        val start = s.start.atZone(zone).format(fmt)
        val end = s.end.atZone(zone).format(fmt)
        val h = s.durationMinutes / 60
        val m = s.durationMinutes % 60
        val dur = if (m == 0) "${h}h" else "${h}h${m}m"
        return "$start–$end · $dur"
    }
}

data class CloudSleepSession(
    val start: Instant,
    val end: Instant,
    val durationMinutes: Int,
    val deepMinutes: Int = 0,
    val lightMinutes: Int = 0,
    val awakeMinutes: Int = 0,
    val remMinutes: Int = 0,
    val isNap: Boolean = false,
    val score: Int? = null,
) {
    val startEpochSecond: Long get() = start.epochSecond
    val endEpochSecond: Long get() = end.epochSecond
}
