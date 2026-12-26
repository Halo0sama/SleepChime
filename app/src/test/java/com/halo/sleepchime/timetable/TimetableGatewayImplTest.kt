package com.halo.sleepchime.timetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** TimetableGateway 实现与合成样例 asset 的回归测试。 */
class TimetableGatewayImplTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val gateway = TimetableGatewayImpl(IcsParser(zone))

    private val wakeupIcs = """
        BEGIN:VCALENDAR
        VERSION:2.0
        PRODID:-//YZune//WakeUpSchedule//EN
        BEGIN:VEVENT
        UID:WakeUpSchedule-gateway-test
        SUMMARY:线性代数
        DTSTART;TZID=Asia/Shanghai:20260831T081500
        DTEND;TZID=Asia/Shanghai:20260831T095500
        RRULE:FREQ=WEEKLY;UNTIL=20261004T160000Z;INTERVAL=1
        LOCATION:综合教学楼 411 教室
        DESCRIPTION:第1 - 2节\n综合教学楼 411 教室\n王强
        END:VEVENT
        END:VCALENDAR
    """.trimIndent()

    @Test
    fun `parseIcs 成功返回 Timetable`() {
        val timetable = gateway.parseIcs(wakeupIcs, "WakeUp")
        assertEquals(1, timetable.events.size)
        assertEquals("线性代数", timetable.events.single().summary)
        assertEquals("WakeUp", timetable.sourceName)
    }

    @Test
    fun `parseIcs 完全无法解析时抛 IllegalArgumentException 且信息可展示`() {
        val exception = assertThrows(IllegalArgumentException::class.java) {
            gateway.parseIcs("随便一段文本\n没有事件", "WakeUp")
        }
        assertTrue(exception.message.orEmpty().isNotBlank())
    }

    @Test
    fun `encode-decode 与 upcoming 委托正确`() {
        val timetable = gateway.parseIcs(wakeupIcs, "WakeUp")
        val decoded = gateway.decode(gateway.encode(timetable))
        assertNotNull(decoded)
        requireNotNull(decoded)
        assertEquals(timetable.events, decoded.events)

        val upcoming = gateway.upcoming(timetable, LocalDate.of(2026, 8, 31), 7, zone)
        assertEquals(1, upcoming.size)
        assertEquals(LocalDate.of(2026, 8, 31), upcoming.single().date)
        assertEquals(LocalTime.of(8, 15), upcoming.single().start)
    }

    @Test
    fun `parseWithDiagnostics 保留部分坏事件的诊断信息`() {
        val ics = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:good
            SUMMARY:好课
            DTSTART;TZID=Asia/Shanghai:20260831T081500
            DTEND;TZID=Asia/Shanghai:20260831T095500
            END:VEVENT
            BEGIN:VEVENT
            UID:bad
            SUMMARY:坏课
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val result = gateway.parseWithDiagnostics(ics)
        assertTrue(result.hasCourses)
        assertTrue(result.errors.any { it.contains("缺少 DTSTART") })
    }
}
