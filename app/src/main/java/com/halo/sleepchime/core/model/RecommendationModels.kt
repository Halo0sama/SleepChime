package com.halo.sleepchime.core.model

import java.time.Instant
import java.time.LocalTime

/**
 * 作息推荐结果。由 recommend/ 的推荐引擎计算（睡眠科学 + 课程表 + 历史作息）。
 */
data class SleepRecommendation(
    /** 建议上床时间（已含入睡潜伏期）。 */
    val recommendedBedtime: Instant,
    /** 建议起床时间（含起床到出门/上课的缓冲）。 */
    val targetWake: Instant,
    /** 次日最早的课（没有则 null）。 */
    val earliestClass: CourseOccurrence? = null,
    val expectedSleepMinutes: Int,
    val targetSleepMinutes: Int,
    /** 0..1 */
    val confidence: Float,
    val cycleAligned: Boolean = false,
    val reasons: List<String> = emptyList(),
    /** 白天小睡建议（分钟），null 表示不建议。 */
    val napSuggestionMinutes: Int? = null,
    val generatedAt: Instant = Instant.now(),
) {
    val expectedSleepHours: Float get() = expectedSleepMinutes / 60f
}

/**
 * 睡前提醒计划。
 */
data class ReminderPlan(
    val remindAt: Instant,
    val recommendedBedtime: Instant,
    val targetWake: Instant,
    val leadMinutes: Int,
    val title: String = "该准备睡觉了",
    val body: String = "",
)

/** 推荐引擎输入（纯数据，便于 JVM 单测）。 */
data class RecommendationInput(
    val now: Instant,
    val settings: AppSettings,
    /** 今天及未来若干天的课程（已展开）。 */
    val upcomingClasses: List<CourseOccurrence>,
    /** 最近若干天的历史（按时间倒序）。 */
    val history: List<HistoryEntry>,
    val timeZoneId: String = "Asia/Shanghai",
) {
    companion object {
        fun empty(now: Instant = Instant.now(), settings: AppSettings = AppSettings()) =
            RecommendationInput(now, settings, emptyList(), emptyList())
    }
}

/** 无课程日子的默认起床时间在 AppSettings.fallbackWakeTime。 */
fun AppSettings.defaultWakeTime(): LocalTime = fallbackWakeTime
