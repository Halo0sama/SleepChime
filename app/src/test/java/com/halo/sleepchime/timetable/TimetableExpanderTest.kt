package com.halo.sleepchime.timetable

import com.halo.sleepchime.core.model.CourseEvent
import com.halo.sleepchime.core.model.Timetable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 课程展开器单测：UNTIL 日界、隔周、EXDATE、多段去重、排序、最早课时间。 */
class TimetableExpanderTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun parseOne(icsEvent: String): CourseEvent =
        IcsParser(zone).parse(
            """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:WakeUpSchedule-test
            SUMMARY:测试课程
            $icsEvent
            END:VEVENT
            END:VCALENDAR
            """.trimIndent(),
        ).timetable.events.single()

    private fun timetables(): Timetable =
        IcsParser(zone).parse(
            """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:seg-1
            SUMMARY:高等数学
            DTSTART;TZID=Asia/Shanghai:20260831T081500
            DTEND;TZID=Asia/Shanghai:20260831T095500
            RRULE:FREQ=WEEKLY;UNTIL=20261004T160000Z;INTERVAL=1
            LOCATION:第二教学楼 201 教室
            DESCRIPTION:第1 - 2节\n第二教学楼 201 教室\n张伟
            END:VEVENT
            END:VCALENDAR
            """.trimIndent(),
        ).timetable

    @Test
    fun `UNTIL 是周日16点UTC - 只展开到周末 不多算一周`() {
        val event = parseOne(
            """
            DTSTART;TZID=Asia/Shanghai:20261130T081500
            DTEND;TZID=Asia/Shanghai:20261130T095500
            RRULE:FREQ=WEEKLY;UNTIL=20261206T160000Z;INTERVAL=1
            """.trimIndent().replace("\n", "\n            "),
        )
        val occurrences = TimetableExpander.expand(
            Timetable(events = listOf(event), timeZoneId = zone.id),
            LocalDate.of(2026, 11, 1),
            LocalDate.of(2026, 12, 31),
            zone,
        )
        assertEquals(listOf(LocalDate.of(2026, 11, 30)), occurrences.map { it.date })
    }

    @Test
    fun `INTERVAL=2 隔周展开`() {
        val event = parseOne(
            """
            DTSTART;TZID=Asia/Shanghai:20260831T081500
            DTEND;TZID=Asia/Shanghai:20260831T095500
            RRULE:FREQ=WEEKLY;INTERVAL=2;UNTIL=20260920T160000Z
            """.trimIndent().replace("\n", "\n            "),
        )
        val occurrences = TimetableExpander.expand(
            Timetable(events = listOf(event), timeZoneId = zone.id),
            LocalDate.of(2026, 8, 1),
            LocalDate.of(2026, 10, 31),
            zone,
        )
        assertEquals(
            listOf(LocalDate.of(2026, 8, 31), LocalDate.of(2026, 9, 14)),
            occurrences.map { it.date },
        )
    }

    @Test
    fun `EXDATE 整日排除对应 occurrence`() {
        val event = parseOne(
            """
            DTSTART;TZID=Asia/Shanghai:20260831T081500
            DTEND;TZID=Asia/Shanghai:20260831T095500
            RRULE:FREQ=WEEKLY;UNTIL=20261004T160000Z
            EXDATE;TZID=Asia/Shanghai:20260907T081500,20260921T081500
            """.trimIndent().replace("\n", "\n            "),
        )
        val occurrences = TimetableExpander.expand(
            Timetable(events = listOf(event), timeZoneId = zone.id),
            LocalDate.of(2026, 8, 31),
            LocalDate.of(2026, 10, 4),
            zone,
        )
        assertEquals(
            listOf(
                LocalDate.of(2026, 8, 31),
                LocalDate.of(2026, 9, 14),
                LocalDate.of(2026, 9, 28),
            ),
            occurrences.map { it.date },
        )
    }

    @Test
    fun `同一门课多段 RRULE 重叠时按 日期+时间+课程名 去重`() {
        val base = CourseEvent(
            id = "seg-a",
            summary = "大学物理",
            location = "理教 305",
            weekdays = setOf(DayOfWeek.WEDNESDAY),
            start = LocalTime.of(10, 15),
            end = LocalTime.of(11, 55),
            startDate = LocalDate.of(2026, 8, 31),
            endDate = LocalDate.of(2026, 9, 20),
            intervalWeeks = 1,
        )
        val overlap = base.copy(id = "seg-b", startDate = LocalDate.of(2026, 9, 7))
        val timetable = Timetable(events = listOf(base, overlap), timeZoneId = zone.id)
        val occurrences = TimetableExpander.expand(
            timetable,
            LocalDate.of(2026, 8, 31),
            LocalDate.of(2026, 9, 30),
            zone,
        )
        // 9/9、9/16 两段重叠，但只保留一条
        assertEquals(occurrences.size, occurrences.distinctBy { it.date to it.start }.size)
        assertTrue(occurrences.any { it.date == LocalDate.of(2026, 9, 9) })
    }

    @Test
    fun `多星期上课均展开且按日期时间排序`() {
        val event = CourseEvent(
            id = "multi",
            summary = "体育",
            weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
            start = LocalTime.of(16, 0),
            end = LocalTime.of(17, 40),
            startDate = LocalDate.of(2026, 8, 31),
            endDate = LocalDate.of(2026, 9, 13),
        )
        val occurrences = TimetableExpander.expand(
            Timetable(events = listOf(event), timeZoneId = zone.id),
            LocalDate.of(2026, 8, 31),
            LocalDate.of(2026, 9, 13),
            zone,
        )
        assertEquals(
            listOf(
                LocalDate.of(2026, 8, 31),
                LocalDate.of(2026, 9, 2),
                LocalDate.of(2026, 9, 7),
                LocalDate.of(2026, 9, 9),
            ),
            occurrences.map { it.date },
        )
        assertTrue(occurrences.zipWithNext().all { (a, b) -> a.date < b.date || (a.date == b.date && a.start <= b.start) })
    }

    @Test
    fun `节次标签从 DESCRIPTION 提取到 occurrence`() {
        val occurrences = TimetableExpander.expand(
            timetables(),
            LocalDate.of(2026, 8, 31),
            LocalDate.of(2026, 8, 31),
            zone,
        )
        val first = occurrences.single()
        assertEquals("第1-2节", first.periodLabel)
        assertEquals("第二教学楼 201 教室", first.location)
        assertEquals("seg-1", first.eventId)
    }

    @Test
    fun `earliestStartOn 取当天最早课 无课返回 null`() {
        val timetable = IcsParser(zone).parse(
            """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:morning
            SUMMARY:早课
            DTSTART;TZID=Asia/Shanghai:20260831T081500
            DTEND;TZID=Asia/Shanghai:20260831T095500
            END:VEVENT
            BEGIN:VEVENT
            UID:afternoon
            SUMMARY:下午课
            DTSTART;TZID=Asia/Shanghai:20260831T140000
            DTEND;TZID=Asia/Shanghai:20260831T154000
            END:VEVENT
            END:VCALENDAR
            """.trimIndent(),
        ).timetable
        assertEquals(LocalTime.of(8, 15), TimetableExpander.earliestStartOn(timetable, LocalDate.of(2026, 8, 31), zone))
        assertNull(TimetableExpander.earliestStartOn(timetable, LocalDate.of(2026, 9, 1), zone))
        assertEquals(2, TimetableExpander.occurrencesOn(timetable, LocalDate.of(2026, 8, 31), zone).size)
    }

    @Test
    fun `upcoming 按天范围展开且包含起止当日`() {
        val timetable = timetables() // 周一开始的每周一 08:15，共 5 次（8/31~9/28）
        val week = TimetableExpander.upcoming(timetable, LocalDate.of(2026, 8, 31), 7, zone)
        assertEquals(listOf(LocalDate.of(2026, 8, 31)), week.map { it.date })

        val month = TimetableExpander.upcoming(timetable, LocalDate.of(2026, 8, 31), 35, zone)
        assertEquals(5, month.size)
        assertEquals(LocalDate.of(2026, 8, 31), month.first().date)
        assertEquals(LocalDate.of(2026, 9, 28), month.last().date)
    }

    @Test
    fun `from 晚于 to 返回空 且不崩溃`() {
        assertEquals(
            emptyList<Any>(),
            TimetableExpander.expand(timetables(), LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1), zone),
        )
    }
}
