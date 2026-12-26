package com.halo.sleepchime.timetable

import com.halo.sleepchime.core.model.CourseEvent
import com.halo.sleepchime.core.model.CourseOccurrence
import com.halo.sleepchime.core.model.Timetable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * 课程表展开器：把 [CourseEvent]（RRULE 连续段）展开成具体日期的 [CourseOccurrence]。
 *
 * 关键规则：
 * - 以 DTSTART 所在 ISO 周（周一）为锚，每 [CourseEvent.intervalWeeks] 周取一周；
 * - 日期边界用 [CourseEvent.startDate]/[CourseEvent.endDate]（UNTIL 已在解析时换算成本地
 *   “含当天”的日期，并处理了 WakeUp「周日 16:00Z = 本地周一 00:00」的日界）；
 * - [CourseEvent.excludedDates]（EXDATE）整日排除；
 * - 同一门课的多段 RRULE 展开口按 (date,start,end,summary) 去重，保留非空 periodLabel/location；
 * - 结果按日期+开始时间排序，纯 JVM 实现，可直接给推荐引擎/UI 用。
 */
object TimetableExpander {

    /** 防御异常数据：单段最多展开 120 周（≈ 两个半学期）。 */
    private const val MAX_WEEKS = 120

    fun expand(
        timetable: Timetable,
        from: LocalDate,
        to: LocalDate,
        zone: ZoneId = zoneOf(timetable),
    ): List<CourseOccurrence> {
        if (to.isBefore(from)) return emptyList()
        val merged = LinkedHashMap<OccurrenceKey, CourseOccurrence>()
        for (event in timetable.events) {
            expandEvent(event, from, to, merged)
        }
        return merged.values.sortedWith(
            compareBy({ it.date }, { it.start }, { it.end }, { it.summary }),
        )
    }

    /** 从 [fromDate] 起 [days] 天内的课程（upcoming = 便于 UI/推荐直接调用）。 */
    fun upcoming(
        timetable: Timetable,
        fromDate: LocalDate,
        days: Int,
        zone: ZoneId = zoneOf(timetable),
    ): List<CourseOccurrence> {
        val span = days.coerceIn(1, 366).toLong()
        return expand(timetable, fromDate, fromDate.plusDays(span - 1), zone)
    }

    /** 某一天的全部课程（已排序）。 */
    fun occurrencesOn(
        timetable: Timetable,
        date: LocalDate,
        zone: ZoneId = zoneOf(timetable),
    ): List<CourseOccurrence> = expand(timetable, date, date, zone)

    /** 某一天最早一节课的开始时间；当天无课返回 null（E3 推荐引擎用）。 */
    fun earliestStartOn(
        timetable: Timetable,
        date: LocalDate,
        zone: ZoneId = zoneOf(timetable),
    ): LocalTime? = occurrencesOn(timetable, date, zone).minOfOrNull { it.start }

    fun zoneOf(timetable: Timetable): ZoneId =
        runCatching { ZoneId.of(timetable.timeZoneId) }.getOrDefault(ZoneId.systemDefault())

    // ---------------------------------------------------------------- internals

    private data class OccurrenceKey(
        val date: LocalDate,
        val start: LocalTime,
        val end: LocalTime,
        val summary: String,
    )

    private fun expandEvent(
        event: CourseEvent,
        from: LocalDate,
        to: LocalDate,
        out: MutableMap<OccurrenceKey, CourseOccurrence>,
    ) {
        if (event.startDate.isAfter(to) || event.endDate.isBefore(from)) return
        if (event.startDate.isAfter(event.endDate)) return
        val interval = event.intervalWeeks.coerceAtLeast(1)
        val weekdays = event.weekdays.ifEmpty { setOf(event.startDate.dayOfWeek) }
        val anchorMonday = event.startDate
            .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

        var weekIndex = 0
        while (weekIndex <= MAX_WEEKS) {
            val weekStart = anchorMonday.plusWeeks(weekIndex.toLong() * interval)
            // 锚点周已经晚于范围上界，后面不会有课了
            if (weekStart.isAfter(to.plusWeeks(1))) return
            for (weekday in weekdays) {
                val date = weekStart.plusDays((weekday.value - 1).toLong())
                if (date.isBefore(event.startDate) || date.isAfter(event.endDate)) continue
                if (date.isBefore(from) || date.isAfter(to)) continue
                if (date in event.excludedDates) continue
                val occurrence = CourseOccurrence(
                    date = date,
                    start = event.start,
                    end = event.end,
                    summary = event.summary,
                    location = event.location,
                    periodLabel = PeriodLabels.fromDescription(event.description),
                    eventId = event.id,
                )
                val key = OccurrenceKey(date, event.start, event.end, event.summary)
                val existing = out[key]
                out[key] = if (existing == null) {
                    occurrence
                } else {
                    // 同一门课多段 RRULE 重叠：保留已出现的信息，补齐缺失的 location/periodLabel
                    existing.copy(
                        location = existing.location ?: occurrence.location,
                        periodLabel = existing.periodLabel ?: occurrence.periodLabel,
                        eventId = existing.eventId ?: occurrence.eventId,
                    )
                }
            }
            weekIndex++
        }
    }
}
