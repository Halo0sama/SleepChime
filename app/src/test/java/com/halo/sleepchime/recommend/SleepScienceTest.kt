package com.halo.sleepchime.recommend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 睡眠科学纯函数单测（周期对齐 / 规律性 / 置信度）。 */
class SleepScienceTest {

    // ---------------------------------------------------------------- 90min 周期对齐

    @Test
    fun `默认7小时对齐到5个周期750分钟`() {
        val alignment = SleepScience.alignToCycle(420)
        assertNotNull(alignment)
        requireNotNull(alignment)
        assertEquals(450, alignment.expectedSleepMinutes)
        assertEquals(5, alignment.cycles)
        assertEquals(30, alignment.bedtimeShiftMinutes)
    }

    @Test
    fun `8小时在容差内就近对齐到750分钟`() {
        val alignment = SleepScience.alignToCycle(480)
        requireNotNull(alignment)
        assertEquals(450, alignment.expectedSleepMinutes)
        assertEquals(-30, alignment.bedtimeShiftMinutes)
        assertEquals(5, alignment.cycles)
    }

    @Test
    fun `容差内没有周期边界时不做对齐`() {
        // 400 ± 30 = [370, 430]，90 的倍数是 360 / 450，都不在区间内
        assertNull(SleepScience.alignToCycle(400))
    }

    @Test
    fun `边界上的对齐 - 多睡15分钟`() {
        val alignment = SleepScience.alignToCycle(435)
        requireNotNull(alignment)
        assertEquals(450, alignment.expectedSleepMinutes)
        assertEquals(15, alignment.bedtimeShiftMinutes)
    }

    @Test
    fun `边界上的对齐 - 少睡30分钟`() {
        val alignment = SleepScience.alignToCycle(390)
        requireNotNull(alignment)
        assertEquals(360, alignment.expectedSleepMinutes)
        assertEquals(-30, alignment.bedtimeShiftMinutes)
    }

    @Test
    fun `正好是周期倍数时偏移0`() {
        val alignment = SleepScience.alignToCycle(450)
        requireNotNull(alignment)
        assertEquals(450, alignment.expectedSleepMinutes)
        assertEquals(0, alignment.bedtimeShiftMinutes)
    }

    @Test
    fun `容差为0时只有正好整数周期才对齐`() {
        assertNotNull(SleepScience.alignToCycle(450, toleranceMinutes = 0))
        assertNull(SleepScience.alignToCycle(420, toleranceMinutes = 0))
    }

    @Test
    fun `距离相同时优先较长睡眠`() {
        // 405 ± 45 = [360, 450]：360 与 450 距离都是 45，取 450（多睡）
        val alignment = SleepScience.alignToCycle(405, toleranceMinutes = 45)
        requireNotNull(alignment)
        assertEquals(450, alignment.expectedSleepMinutes)
    }

    @Test
    fun `非法目标时长返回null`() {
        assertNull(SleepScience.alignToCycle(0))
        assertNull(SleepScience.alignToCycle(-30))
    }

    // ---------------------------------------------------------------- 傍晚基准换算

    @Test
    fun `入睡时刻换算成18点后分钟数并支持跨午夜`() {
        assertEquals(330, SleepScience.eveningMinutes(java.time.LocalTime.of(23, 30)))
        assertEquals(450, SleepScience.eveningMinutes(java.time.LocalTime.of(1, 30)))
        assertEquals(0, SleepScience.eveningMinutes(java.time.LocalTime.of(18, 0)))
        assertEquals(1439, SleepScience.eveningMinutes(java.time.LocalTime.of(17, 59)))
    }

    @Test
    fun `傍晚分钟数可还原成时刻`() {
        listOf(
            java.time.LocalTime.of(18, 0),
            java.time.LocalTime.of(23, 30),
            java.time.LocalTime.of(0, 15),
            java.time.LocalTime.of(1, 30),
            java.time.LocalTime.of(17, 59),
        ).forEach { time ->
            val minutes = SleepScience.eveningMinutes(time)
            assertEquals(time, SleepScience.localTimeFromEveningMinutes(minutes))
        }
    }

    // ---------------------------------------------------------------- 规律性（需要 HistoryEntry 构造）

    private fun historyEntry(onsetAt: java.time.Instant, kind: com.halo.sleepchime.core.model.SleepKind) =
        com.halo.sleepchime.core.model.HistoryEntry(
            id = onsetAt.epochSecond,
            onsetAt = onsetAt,
            kind = kind,
            source = com.halo.sleepchime.core.model.DetectionSource.DND,
            targetMinutes = 420,
        )

    private val zone: java.time.ZoneId = java.time.ZoneId.of("Asia/Shanghai")
    private val now: java.time.Instant = java.time.Instant.parse("2026-10-18T14:00:00Z") // 22:00 CST

    private fun instantAt(time: String, dayOffset: Long): java.time.Instant =
        java.time.LocalDate.parse("2026-10-18").minusDays(dayOffset)
            .atTime(java.time.LocalTime.parse(time))
            .atZone(zone)
            .toInstant()

    @Test
    fun `规律性 - 5天都在23点入睡 中位数23点标准差0`() {
        val history = (1..5L).map { historyEntry(instantAt("23:00", it), com.halo.sleepchime.core.model.SleepKind.NIGHT) }
        val regularity = SleepScience.regularity(history, now, zone)
        assertNotNull(regularity)
        requireNotNull(regularity)
        assertEquals(5, regularity.sampleCount)
        assertEquals(300, regularity.medianMinutesAfterEvening) // 23:00 距 18:00 = 300 分钟
        assertEquals(0f, regularity.stdDevMinutes, 0.01f)
        assertEquals(java.time.LocalTime.of(23, 0), regularity.medianLocalTime)
    }

    @Test
    fun `规律性 - 跨午夜样本（23点与1点）中位数正确`() {
        val history = listOf(
            historyEntry(instantAt("23:00", 1), com.halo.sleepchime.core.model.SleepKind.NIGHT),
            historyEntry(instantAt("23:30", 2), com.halo.sleepchime.core.model.SleepKind.NIGHT),
            historyEntry(instantAt("00:30", 3), com.halo.sleepchime.core.model.SleepKind.NIGHT),
            historyEntry(instantAt("01:00", 4), com.halo.sleepchime.core.model.SleepKind.NIGHT),
        )
        val regularity = SleepScience.regularity(history, now, zone)
        requireNotNull(regularity)
        // 300(23:00), 330(23:30), 390(00:30), 420(01:00) → 中位数 (330+390)/2 = 360 → 00:00
        assertEquals(360, regularity.medianMinutesAfterEvening)
        assertEquals(java.time.LocalTime.of(0, 0), regularity.medianLocalTime)
    }

    @Test
    fun `规律性 - 样本不足3天返回null`() {
        val history = (1..2L).map { historyEntry(instantAt("23:00", it), com.halo.sleepchime.core.model.SleepKind.NIGHT) }
        assertNull(SleepScience.regularity(history, now, zone))
    }

    @Test
    fun `规律性 - 只统计近14天且排除白天小睡`() {
        val history = listOf(
            historyEntry(instantAt("23:00", 1), com.halo.sleepchime.core.model.SleepKind.NIGHT),
            historyEntry(instantAt("23:10", 2), com.halo.sleepchime.core.model.SleepKind.NIGHT),
            historyEntry(instantAt("23:20", 3), com.halo.sleepchime.core.model.SleepKind.NIGHT),
            // 超过 14 天的样本不参与
            historyEntry(instantAt("03:00", 20), com.halo.sleepchime.core.model.SleepKind.NIGHT),
            // 白天小睡不参与
            historyEntry(instantAt("13:00", 4), com.halo.sleepchime.core.model.SleepKind.NAP),
        )
        val regularity = SleepScience.regularity(history, now, zone)
        requireNotNull(regularity)
        assertEquals(3, regularity.sampleCount)
    }

    // ---------------------------------------------------------------- 置信度

    @Test
    fun `无历史 数据不足 置信度较低`() {
        val noHistory = SleepScience.confidence(hasClassConstraint = false, regularity = null, driftMinutes = null)
        assertTrue(noHistory <= 0.45f)
        assertTrue(noHistory >= 0.25f)
    }

    @Test
    fun `规律性好 与 有早课 提升置信度`() {
        val regularity = SleepScience.Regularity(sampleCount = 7, medianMinutesAfterEvening = 330, stdDevMinutes = 12f)
        val withHistory = SleepScience.confidence(true, regularity, driftMinutes = 10)
        val withoutHistory = SleepScience.confidence(false, null, driftMinutes = null)
        assertTrue(withHistory > withoutHistory)
        assertTrue(withHistory <= 0.95f)
    }

    @Test
    fun `作息漂移显著 降低置信度`() {
        val regularity = SleepScience.Regularity(sampleCount = 7, medianMinutesAfterEvening = 510, stdDevMinutes = 12f) // 02:30
        val stable = SleepScience.confidence(true, regularity, driftMinutes = 10)
        val drifted = SleepScience.confidence(true, regularity, driftMinutes = 180)
        assertTrue(drifted < stable)
        assertTrue(SleepScience.confidence(true, regularity, driftMinutes = 91) <
            SleepScience.confidence(true, regularity, driftMinutes = 61))
    }

    @Test
    fun `置信度始终在0到1之间`() {
        val extreme = SleepScience.Regularity(sampleCount = 30, medianMinutesAfterEvening = 900, stdDevMinutes = 200f)
        listOf(
            SleepScience.confidence(false, null, 999),
            SleepScience.confidence(true, extreme, 0),
            SleepScience.confidence(true, extreme, 500),
        ).forEach { score ->
            assertTrue("score=$score", score in 0f..1f)
        }
        assertFalse(SleepScience.confidence(true, null, null).isNaN())
    }
}
