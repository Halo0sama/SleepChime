package com.halo.sleepchime.timetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * ICS 解析器单测。样例格式对齐真机 WakeUp v2 导出（TZID=Asia/Shanghai、RRULE WEEKLY、
 * UNTIL=UTC 周日16:00、DESCRIPTION 第X-Y节、VALARM、折行、转义）。
 */
class IcsParserTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    // ---------------------------------------------------------------- helpers

    private fun calendar(
        vararg events: String,
        calendarName: String? = null,
        crlf: Boolean = false,
    ): String {
        val nl = if (crlf) "\r\n" else "\n"
        return buildString {
            append("BEGIN:VCALENDAR").append(nl)
            append("VERSION:2.0").append(nl)
            append("PRODID:-//YZune//WakeUpSchedule//EN").append(nl)
            if (calendarName != null) append("X-WR-CALNAME:").append(calendarName).append(nl)
            append("BEGIN:VTIMEZONE").append(nl)
            append("TZID:Asia/Shanghai").append(nl)
            append("BEGIN:STANDARD").append(nl)
            append("TZNAME:CST").append(nl)
            append("TZOFFSETFROM:+0800").append(nl)
            append("TZOFFSETTO:+0800").append(nl)
            append("DTSTART:19700101T000000").append(nl)
            append("END:STANDARD").append(nl)
            append("END:VTIMEZONE").append(nl)
            events.forEach { append(it).append(nl) }
            append("END:VCALENDAR").append(nl)
        }
    }

    private fun vevent(
        uid: String = "WakeUpSchedule-test-uid",
        summary: String = "高等数学",
        dtStart: String = "DTSTART;TZID=Asia/Shanghai:20260831T081500",
        dtEnd: String? = "DTEND;TZID=Asia/Shanghai:20260831T095500",
        rrule: String? = "RRULE:FREQ=WEEKLY;UNTIL=20260914T160000Z;INTERVAL=1",
        location: String? = "LOCATION:第二教学楼 201 教室",
        description: String? = "DESCRIPTION:第1 - 2节\\n第二教学楼 201 教室\\n张伟",
        extra: List<String> = emptyList(),
    ): String = buildString {
        append("BEGIN:VEVENT\n")
        append("DTSTAMP:20261018T065109Z\n")
        append("UID:").append(uid).append('\n')
        append("SUMMARY:").append(summary).append('\n')
        append(dtStart).append('\n')
        dtEnd?.let { append(it).append('\n') }
        rrule?.let { append(it).append('\n') }
        location?.let { append(it).append('\n') }
        extra.forEach { append(it).append('\n') }
        description?.let { append(it).append('\n') }
        append("BEGIN:VALARM\n")
        append("ACTION:DISPLAY\n")
        append("TRIGGER;RELATED=START:-PT20M\n")
        append("DESCRIPTION:").append(summary).append("@教室\\n\n")
        append("END:VALARM\n")
        append("END:VEVENT")
    }

    private fun parse(text: String, sourceName: String? = null): IcsParseResult =
        IcsParser(zone).parse(text, sourceName)

    // ---------------------------------------------------------------- 基础

    @Test
    fun `解析最小 WakeUp 事件 - 时间 星期 节次 教室`() {
        val result = parse(calendar(vevent()))
        assertTrue(result.errors.toString(), result.errors.isEmpty())
        assertEquals(1, result.timetable.events.size)
        val event = result.timetable.events.single()
        assertEquals("高等数学", event.summary)
        assertEquals("第二教学楼 201 教室", event.location)
        assertEquals(DayOfWeek.MONDAY, event.weekdays.single())
        assertEquals(LocalTime.of(8, 15), event.start)
        assertEquals(LocalTime.of(9, 55), event.end)
        assertEquals(LocalDate.of(2026, 8, 31), event.startDate)
        assertEquals(1, event.intervalWeeks)
        assertNotNull(event.description)
        assertEquals("第1-2节", PeriodLabels.fromDescription(event.description))
        assertEquals("Asia/Shanghai", result.timetable.timeZoneId)
        assertEquals("WakeUp", result.timetable.sourceName)
    }

    @Test
    fun `VTIMEZONE 里的 DTSTART 不会被当成课程`() {
        val result = parse(calendar(vevent()))
        // VTIMEZONE.STANDARD 的 DTSTART:19700101T000000 必须忽略
        assertEquals(1, result.timetable.events.size)
        assertTrue(result.timetable.events.none { it.startDate == LocalDate.of(1970, 1, 1) })
    }

    @Test
    fun `VALARM 的 DESCRIPTION 不会覆盖课程 DESCRIPTION`() {
        val result = parse(calendar(vevent()))
        val description = result.timetable.events.single().description.orEmpty()
        assertTrue("课程描述应来自 VEVENT 而非 VALARM: $description", description.startsWith("第1 - 2节"))
        assertFalse(description.contains("@"))
    }

    @Test
    fun `X-WR-CALNAME 作为来源名 但显式 sourceName 优先`() {
        val text = calendar(vevent(), calendarName = "2026 秋季课表")
        assertEquals("2026 秋季课表", parse(text).timetable.sourceName)
        assertEquals("手动命名", parse(text, sourceName = "手动命名").timetable.sourceName)
    }

    // ---------------------------------------------------------------- 折行/转义

    @Test
    fun `ICAL 折行 - LF 与 CRLF 的续行都能还原`() {
        val folded = vevent(location = "LOCATION:第二教学楼 201\n 教室（东区）")
        val result = parse(calendar(folded))
        assertEquals("第二教学楼 201教室（东区）", result.timetable.events.single().location)

        val crlf = calendar(folded, crlf = true)
        val crlfResult = parse(crlf)
        assertEquals("第二教学楼 201教室（东区）", crlfResult.timetable.events.single().location)
    }

    @Test
    fun `TEXT 转义 - 逗号 分号 反斜杠 换行`() {
        val event = vevent(
            summary = "程序设计\\,基础\\;进阶",
            description = "DESCRIPTION:第3 - 4节\\n信息楼 A301\\, 机房\\\\B 区",
        )
        val parsed = parse(calendar(event)).timetable.events.single()
        assertEquals("程序设计,基础;进阶", parsed.summary)
        assertEquals("第3 - 4节\n信息楼 A301, 机房\\B 区", parsed.description)
        assertEquals("第3-4节", PeriodLabels.fromDescription(parsed.description))
    }

    // ---------------------------------------------------------------- 时间格式

    @Test
    fun `UTC 时间换算成本地时间`() {
        val event = vevent(
            dtStart = "DTSTART:20260831T001500Z",
            dtEnd = "DTEND:20260831T015500Z",
        )
        val parsed = parse(calendar(event)).timetable.events.single()
        assertEquals(LocalDate.of(2026, 8, 31), parsed.startDate)
        assertEquals(LocalTime.of(8, 15), parsed.start)
        assertEquals(LocalTime.of(9, 55), parsed.end)
    }

    @Test
    fun `floating 时间按本机时区解释`() {
        val event = vevent(
            dtStart = "DTSTART:20260831T081500",
            dtEnd = "DTEND:20260831T095500",
        )
        val parsed = parse(calendar(event)).timetable.events.single()
        assertEquals(LocalTime.of(8, 15), parsed.start)
    }

    @Test
    fun `未知 TZID 回退本机时区并给 warning`() {
        val event = vevent(
            dtStart = "DTSTART;TZID=Mars/Phobos:20260831T081500",
            dtEnd = "DTEND;TZID=Mars/Phobos:20260831T095500",
        )
        val result = parse(calendar(event))
        assertEquals(LocalTime.of(8, 15), result.timetable.events.single().start)
        assertTrue(result.warnings.any { it.contains("未知 TZID") })
    }

    @Test
    fun `全天事件忽略并给 warning`() {
        val event = vevent(
            dtStart = "DTSTART;VALUE=DATE:20260831",
            dtEnd = "DTEND;VALUE=DATE:20260901",
        )
        val result = parse(calendar(event))
        assertFalse(result.hasCourses)
        assertTrue(result.warnings.any { it.contains("全天事件") })
    }

    // ---------------------------------------------------------------- RRULE

    @Test
    fun `UNTIL 是 UTC 周日16点 - endDate 不多算一周`() {
        val event = vevent(
            dtStart = "DTSTART;TZID=Asia/Shanghai:20261130T081500",
            dtEnd = "DTEND;TZID=Asia/Shanghai:20261130T095500",
            rrule = "RRULE:FREQ=WEEKLY;UNTIL=20261206T160000Z;INTERVAL=1",
        )
        val parsed = parse(calendar(event)).timetable.events.single()
        // 20261206T160000Z = 本地 2026-12-07 00:00；含当天语义应为 12-06
        assertEquals(LocalDate.of(2026, 12, 6), parsed.endDate)
    }

    @Test
    fun `interval 与 COUNT - endDate 为上界`() {
        val event = vevent(
            rrule = "RRULE:FREQ=WEEKLY;INTERVAL=2;COUNT=3",
        )
        val parsed = parse(calendar(event)).timetable.events.single()
        assertEquals(2, parsed.intervalWeeks)
        // 8/31 起每 2 周一次共 3 次 → 最后一次 9/28
        assertEquals(LocalDate.of(2026, 9, 28), parsed.endDate)
    }

    @Test
    fun `UNTIL 纯日期按当天结束`() {
        val event = vevent(rrule = "RRULE:FREQ=WEEKLY;UNTIL=20260914")
        val parsed = parse(calendar(event)).timetable.events.single()
        assertEquals(LocalDate.of(2026, 9, 14), parsed.endDate)
    }

    @Test
    fun `不支持的 FREQ 跳过该事件但不崩`() {
        val bad = vevent(uid = "bad", rrule = "RRULE:FREQ=DAILY;COUNT=3")
        val good = vevent(uid = "good")
        val result = parse(calendar(bad, good))
        assertEquals(1, result.timetable.events.size)
        assertEquals("good", result.timetable.events.single().id)
        assertTrue(result.errors.any { it.contains("RRULE 不受支持") })
    }

    @Test
    fun `没有 RRULE 视为单次事件`() {
        val event = vevent(rrule = null)
        val parsed = parse(calendar(event)).timetable.events.single()
        assertEquals(parsed.startDate, parsed.endDate)
    }

    @Test
    fun `容忍 UTF-8 BOM`() {
        val result = parse("\uFEFF" + calendar(vevent()))
        assertEquals(1, result.timetable.events.size)
        assertEquals("高等数学", result.timetable.events.single().summary)
    }

    @Test
    fun `DURATION 替代 DTEND`() {
        val event = vevent(dtEnd = null, extra = listOf("DURATION:PT1H40M"))
        val parsed = parse(calendar(event)).timetable.events.single()
        assertEquals(LocalTime.of(8, 15), parsed.start)
        assertEquals(LocalTime.of(9, 55), parsed.end)
    }

    // ---------------------------------------------------------------- EXDATE

    @Test
    fun `EXDATE 多个值与纯日期都能解析成本地日期`() {
        val event = vevent(
            extra = listOf(
                "EXDATE;TZID=Asia/Shanghai:20260907T081500,20260921T081500",
                "EXDATE;VALUE=DATE:20261005",
            ),
        )
        val parsed = parse(calendar(event)).timetable.events.single()
        assertEquals(
            setOf(LocalDate.of(2026, 9, 7), LocalDate.of(2026, 9, 21), LocalDate.of(2026, 10, 5)),
            parsed.excludedDates,
        )
    }

    // ---------------------------------------------------------------- 坏数据

    @Test
    fun `缺 DTSTART 的事件跳过 保留其它事件`() {
        val bad = """
            BEGIN:VEVENT
            UID:no-dtstart
            SUMMARY:没有开始时间
            END:VEVENT
        """.trimIndent().lines().joinToString("\n")
        val result = parse(calendar(bad, vevent()))
        assertEquals(1, result.timetable.events.size)
        assertTrue(result.errors.any { it.contains("缺少 DTSTART") })
    }

    @Test
    fun `空输入与乱码不抛异常并返回错误列表`() {
        val empty = parse("")
        assertFalse(empty.hasCourses)
        assertTrue(empty.errors.isNotEmpty())

        val garbage = parse("这不是 ICS 内容\n随便一些行\n:DATA:")
        assertFalse(garbage.hasCourses)
        assertTrue(garbage.errors.isNotEmpty())
        assertNotNull(garbage.diagnosticsText())
    }

    @Test
    fun `DTEND 早于 DTSTART 的事件跳过`() {
        val bad = vevent(
            dtStart = "DTSTART;TZID=Asia/Shanghai:20260831T101500",
            dtEnd = "DTEND;TZID=Asia/Shanghai:20260831T081500",
        )
        val result = parse(calendar(bad))
        assertFalse(result.hasCourses)
        assertTrue(result.errors.any { it.contains("DTEND 不晚于 DTSTART") })
    }

    @Test
    fun `同一门课多段 RRULE 解析为多个事件`() {
        val a = vevent(
            uid = "seg-1",
            dtStart = "DTSTART;TZID=Asia/Shanghai:20260831T081500",
            dtEnd = "DTEND;TZID=Asia/Shanghai:20260831T095500",
            rrule = "RRULE:FREQ=WEEKLY;UNTIL=20261004T160000Z;INTERVAL=1",
        )
        val b = vevent(
            uid = "seg-2",
            dtStart = "DTSTART;TZID=Asia/Shanghai:20261012T081500",
            dtEnd = "DTEND;TZID=Asia/Shanghai:20261012T095500",
            rrule = "RRULE:FREQ=WEEKLY;UNTIL=20261129T160000Z;INTERVAL=1",
        )
        val result = parse(calendar(a, b))
        assertEquals(2, result.timetable.events.size)
        assertEquals(1, result.timetable.courseCount)
        assertNull(result.errors.firstOrNull())
    }
}
