package com.halo.sleepchime.core.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 课程表数据（WakeUp .ics 导入后的规范化结果）。
 *
 * 设计目标：一个 [CourseEvent] 表示「一条 RRULE 规律 + 首末日期」的课程段；
 * 具体某一天的课由 [CourseOccurrence] 表示，展开逻辑在 timetable/ 包中。
 */
data class CourseEvent(
    val id: String,
    val summary: String,
    val location: String? = null,
    /** 每周几上课（WakeUp 的 RRULE WEEKLY 一般只有一个；支持多个）。 */
    val weekdays: Set<DayOfWeek>,
    val start: LocalTime,
    val end: LocalTime,
    val startDate: LocalDate,
    /** 含当天（UNTIL 已换算成本地日期）。 */
    val endDate: LocalDate,
    val intervalWeeks: Int = 1,
    /** 原始 DESCRIPTION，可能含「第X-Y节」等信息。 */
    val description: String? = null,
    /** EXDATE：被排除的日期（调课/停课），按本地日期整日排除。 */
    val excludedDates: Set<LocalDate> = emptySet(),
)

data class CourseOccurrence(
    val date: LocalDate,
    val start: LocalTime,
    val end: LocalTime,
    val summary: String,
    val location: String? = null,
    val periodLabel: String? = null,
    val eventId: String? = null,
) {
    fun startInstant(zone: ZoneId = ZoneId.systemDefault()): Instant =
        date.atTime(start).atZone(zone).toInstant()

    fun endInstant(zone: ZoneId = ZoneId.systemDefault()): Instant =
        date.atTime(end).atZone(zone).toInstant()
}

data class Timetable(
    val events: List<CourseEvent> = emptyList(),
    val sourceName: String? = null,
    val importedAt: Instant = Instant.now(),
    val timeZoneId: String = "Asia/Shanghai",
) {
    val courseCount: Int get() = events.distinctBy { it.summary }.size
}

/** 供 UI/状态使用的课程表摘要。 */
data class TimetableUi(
    val imported: Boolean = false,
    val sourceName: String? = null,
    val importedAt: Instant? = null,
    val courseCount: Int = 0,
    val upcoming: List<CourseOccurrence> = emptyList(),
    val lastError: String? = null,
)

data class ReminderUi(
    val enabled: Boolean = false,
    val leadMinutes: Int = 60,
    val nextReminderAt: Instant? = null,
    val nextRecommendedBedtime: Instant? = null,
)

data class AiUi(
    val enabled: Boolean = true,
    val model: String = "deepseek-flash",
    val hasApiKey: Boolean = false,
    val usingDefaultKey: Boolean = false,
    val lastError: String? = null,
)

data class XiaomiUi(
    val loggedIn: Boolean = false,
    val nickname: String? = null,
    val cloudHealthEnabled: Boolean = false,
    val lastSyncAt: Instant? = null,
    val lastError: String? = null,
    /** 云端最近 7 天夜间睡眠次数（来自本地缓存，不触网）。 */
    val cloudSleepNights: Int = 0,
    /** 最近一晚云端睡眠摘要，如「00:12–07:31 · 7h19m」。 */
    val cloudLastSleepText: String? = null,
)

/** 星期计划（UI/文案用）：把 Set<DayOfWeek> 转成稳定顺序。 */
fun Set<DayOfWeek>.sortedWeekdays(): List<DayOfWeek> = sortedBy { it.value }

fun Set<DayOfWeek>.shortLabel(): String {
    if (size == 7) return "每天"
    if (this == setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)) {
        return "工作日"
    }
    if (isEmpty()) return "关闭"
    val names = mapOf(
        DayOfWeek.MONDAY to "一", DayOfWeek.TUESDAY to "二", DayOfWeek.WEDNESDAY to "三",
        DayOfWeek.THURSDAY to "四", DayOfWeek.FRIDAY to "五", DayOfWeek.SATURDAY to "六",
        DayOfWeek.SUNDAY to "日",
    )
    return sortedWeekdays().joinToString("、") { "周" + (names[it] ?: "") }
}

fun Int.toDayOfWeekOrNull(): DayOfWeek? =
    if (this in 1..7) DayOfWeek.of(this) else null
