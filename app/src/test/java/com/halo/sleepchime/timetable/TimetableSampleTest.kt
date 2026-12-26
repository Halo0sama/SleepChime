package com.halo.sleepchime.timetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 合成样例 asset 的回归测试（`app/src/main/assets/timetable-sample.ics`）。
 *
 * 样例是 WakeUp 格式的**合成数据**（11 门虚构课程 / 46 个 VEVENT，含折行、转义、
 * VALARM、EXDATE、多段 RRULE），用于 QA 导入演示；这些断言保证 asset 与解析器同步演进。
 */
class TimetableSampleTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun assetText(): String {
        val candidates = listOf(
            File("src/main/assets/${TimetableSample.FILE_NAME}"),
            File("app/src/main/assets/${TimetableSample.FILE_NAME}"),
            File(System.getProperty("user.dir") ?: ".", "src/main/assets/${TimetableSample.FILE_NAME}"),
        )
        for (file in candidates) {
            if (file.isFile) return file.readText()
        }
        fail("找不到 timetable-sample.ics（当前目录=${System.getProperty("user.dir")}）")
        error("unreachable")
    }

    private fun parseAsset(): IcsParseResult =
        TimetableSample.parse(assetText(), IcsParser(zone))

    @Test
    fun `样例 asset 解析为 46 事件 11 门课 且无错误`() {
        val result = parseAsset()
        assertEquals("errors=${result.errors} warnings=${result.warnings}", emptyList<String>(), result.errors)
        assertEquals("warnings=${result.warnings}", emptyList<String>(), result.warnings)
        assertEquals(46, result.timetable.events.size)
        assertEquals(11, result.timetable.courseCount)
        assertEquals(TimetableSample.SOURCE_NAME, result.timetable.sourceName)
        assertEquals("Asia/Shanghai", result.timetable.timeZoneId)
    }

    @Test
    fun `样例覆盖学期边界时间`() {
        val timetable = parseAsset().timetable
        assertEquals(LocalDate.of(2026, 8, 31), timetable.events.minOf { it.startDate })
        assertTrue(timetable.events.maxOf { it.endDate } <= LocalDate.of(2027, 2, 1))
        assertEquals(10, timetable.events.count { it.intervalWeeks == 2 })
    }

    @Test
    fun `样例折行 LOCATION 正确还原`() {
        val timetable = parseAsset().timetable
        val programDesign = timetable.events.first { it.summary == "程序设计基础" }
        val location = programDesign.location.orEmpty()
        assertTrue("location=$location", location.contains("计算机机房"))
        assertTrue("location=$location", location.contains("靠近消防通道"))
        assertTrue("反转义后的逗号: $location", location.contains(","))
    }

    @Test
    fun `样例转义分号课程名正确还原`() {
        val timetable = parseAsset().timetable
        assertTrue(timetable.events.any { it.summary == "职业规划;就业指导" })
        assertFalse(timetable.events.any { it.summary.contains("\\;") })
    }

    @Test
    fun `样例 EXDATE 生效 - 国庆周一无高等数学`() {
        val timetable = parseAsset().timetable
        val monday = TimetableExpander.occurrencesOn(timetable, LocalDate.of(2026, 10, 5), zone)
        assertFalse("10/5 高等数学应被 EXDATE 排除", monday.any { it.summary == "高等数学 A" })
        assertTrue(monday.any { it.summary == "中国近现代史纲要" })
    }

    @Test
    fun `样例 EXDATE 生效 - 国庆周四无程序设计但化学实验照常`() {
        val timetable = parseAsset().timetable
        val thursday = TimetableExpander.occurrencesOn(timetable, LocalDate.of(2026, 10, 1), zone)
        assertFalse(thursday.any { it.summary == "程序设计基础" })
        assertTrue(thursday.any { it.summary == "大学化学实验" })
    }

    @Test
    fun `样例首周展开 11 节课且按时间排序`() {
        val timetable = parseAsset().timetable
        val week1 = TimetableExpander.upcoming(timetable, LocalDate.of(2026, 8, 31), 7, zone)
        assertEquals(11, week1.size)
        assertTrue(week1.zipWithNext().all { (a, b) -> a.date < b.date || (a.date == b.date && a.start <= b.start) })
        assertTrue(
            week1.any {
                it.date == LocalDate.of(2026, 8, 31) &&
                    it.start == LocalTime.of(8, 15) &&
                    it.summary == "高等数学 A" &&
                    it.periodLabel == "第1-2节"
            },
        )
        assertTrue(week1.any { it.date == LocalDate.of(2026, 8, 31) && it.start == LocalTime.of(14, 0) })
        assertTrue(week1.any { it.date == LocalDate.of(2026, 9, 4) && it.summary == "艺术鉴赏" })
    }

    @Test
    fun `样例 JSON 往返后展开结果一致`() {
        val timetable = parseAsset().timetable
        val decoded = TimetableJson.decode(TimetableJson.encode(timetable))
        assertNotNull(decoded)
        requireNotNull(decoded)
        assertEquals(timetable.events, decoded.events)
        assertEquals(
            TimetableExpander.upcoming(timetable, LocalDate.of(2026, 8, 31), 14, zone),
            TimetableExpander.upcoming(decoded, LocalDate.of(2026, 8, 31), 14, zone),
        )
    }
}
