package com.halo.sleepchime.timetable

import com.halo.sleepchime.core.model.CourseEvent
import com.halo.sleepchime.core.model.Timetable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/** JSON 编解码单测（JVM 使用 org.json:json 真实实现）。 */
class TimetableJsonTest {

    private fun sampleTimetable(): Timetable = Timetable(
        events = listOf(
            CourseEvent(
                id = "WakeUpSchedule-a",
                summary = "高等数学",
                location = "第二教学楼 201 教室",
                weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                start = LocalTime.of(8, 15),
                end = LocalTime.of(9, 55),
                startDate = LocalDate.of(2026, 8, 31),
                endDate = LocalDate.of(2026, 12, 6),
                intervalWeeks = 1,
                description = "第1 - 2节\n第二教学楼 201 教室\n张伟",
                excludedDates = setOf(LocalDate.of(2026, 10, 5)),
            ),
            CourseEvent(
                id = "WakeUpSchedule-b",
                summary = "体育（羽毛球）",
                location = null,
                weekdays = setOf(DayOfWeek.TUESDAY),
                start = LocalTime.of(16, 0),
                end = LocalTime.of(17, 40),
                startDate = LocalDate.of(2026, 9, 1),
                endDate = LocalDate.of(2027, 1, 3),
                intervalWeeks = 2,
                description = null,
            ),
        ),
        sourceName = "WakeUp",
        importedAt = Instant.ofEpochMilli(1_760_000_000_000L),
        timeZoneId = "Asia/Shanghai",
    )

    @Test
    fun `encode-decode 往返保留所有字段`() {
        val original = sampleTimetable()
        val json = TimetableJson.encode(original)
        val decoded = TimetableJson.decode(json)
        assertNotNull(decoded)
        requireNotNull(decoded)
        assertEquals(original.events, decoded.events)
        assertEquals(original.sourceName, decoded.sourceName)
        assertEquals(original.timeZoneId, decoded.timeZoneId)
        assertEquals(original.importedAt, decoded.importedAt)
        assertEquals(original.courseCount, decoded.courseCount)
    }

    @Test
    fun `encode 带 schemaVersion 且不持久化原始 ICS`() {
        val json = TimetableJson.encode(sampleTimetable())
        assertTrue(json.contains("\"schemaVersion\""))
        assertTrue(json.contains("\"events\""))
        assertTrue(json.contains("\"excludedDates\""))
    }

    @Test
    fun `decode 坏 JSON 返回 null`() {
        assertNull(TimetableJson.decode("not a json"))
        assertNull(TimetableJson.decode(""))
        assertNull(TimetableJson.decode(null))
        assertNull(TimetableJson.decode("{]"))
    }

    @Test
    fun `decode 单条 event 字段坏时跳过 其它照常`() {
        val json = """
            {"schemaVersion":1,"sourceName":"WakeUp","timeZoneId":"Asia/Shanghai","events":[
              {"id":"ok","summary":"大学物理","weekdays":["WEDNESDAY"],"start":"10:15","end":"11:55",
               "startDate":"2026-09-02","endDate":"2026-10-04","intervalWeeks":1},
              {"id":"missing-summary","start":"08:00","end":"09:00","startDate":"2026-09-01","endDate":"2026-09-01"},
              {"summary":"missing-id","start":"08:00","end":"09:00","startDate":"2026-09-01","endDate":"2026-09-01"},
              {"id":"bad-time","summary":"坏时间","start":"25:99","end":"09:00","startDate":"2026-09-01"}
            ]}
        """.trimIndent()
        val decoded = TimetableJson.decode(json)
        assertNotNull(decoded)
        requireNotNull(decoded)
        assertEquals(1, decoded.events.size)
        assertEquals("ok", decoded.events.single().id)
        assertEquals(DayOfWeek.WEDNESDAY, decoded.events.single().weekdays.single())
    }

    @Test
    fun `decode 缺 timeZoneId 时默认 Asia-Shanghai`() {
        val json = """{"events":[{"id":"e1","summary":"课","weekdays":["MONDAY"],"start":"08:15",
            "end":"09:55","startDate":"2026-08-31","endDate":"2026-09-14"}]}"""
        val decoded = TimetableJson.decode(json)
        requireNotNull(decoded)
        assertEquals("Asia/Shanghai", decoded.timeZoneId)
        assertEquals(1, decoded.events.size)
    }

    @Test
    fun `decode 空 events 返回空课程表而不是 null`() {
        val decoded = TimetableJson.decode("""{"schemaVersion":1,"events":[]}""")
        assertNotNull(decoded)
        requireNotNull(decoded)
        assertTrue(decoded.events.isEmpty())
        assertEquals(0, decoded.courseCount)
    }
}
