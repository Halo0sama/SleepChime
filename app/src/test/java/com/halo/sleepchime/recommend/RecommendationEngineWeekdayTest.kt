package com.halo.sleepchime.recommend

import com.halo.sleepchime.core.model.AppSettings
import com.halo.sleepchime.core.model.CourseOccurrence
import com.halo.sleepchime.core.model.DetectionSource
import com.halo.sleepchime.core.model.HistoryEntry
import com.halo.sleepchime.core.model.RecommendationInput
import com.halo.sleepchime.core.model.SleepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * v0.2.1：推荐引擎「按星期不同睡眠时长」（weekdayNightMinutes）单测。
 *
 * 语义（与 core 契约一致）：目标睡眠取**起床日（wakeDate）**的 `nightMinutesFor(day)`；
 * 周五夜入睡 → 周六起床取周六设置。空 map = 完全沿用 nightMinutes（旧行为）。
 */
class RecommendationEngineWeekdayTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val engine = RecommendationEngineImpl(zone)
    private val noCycle = AppSettings(cycleAlignment = false)

    // ---------------------------------------------------------------- helpers

    private fun instantAt(date: String, time: String): Instant =
        LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(zone).toInstant()

    private fun localOf(instant: Instant): LocalDateTime = instant.atZone(zone).toLocalDateTime()

    private fun input(
        now: Instant,
        settings: AppSettings,
        classes: List<CourseOccurrence> = emptyList(),
        history: List<HistoryEntry> = emptyList(),
    ) = RecommendationInput(now, settings, classes, history, zone.id)

    private fun occurrence(date: String, start: String, end: String, summary: String = "早课") =
        CourseOccurrence(
            date = LocalDate.parse(date),
            start = LocalTime.parse(start),
            end = LocalTime.parse(end),
            summary = summary,
        )

    private fun historyEntry(onsetAt: Instant, kind: SleepKind = SleepKind.NIGHT) = HistoryEntry(
        id = onsetAt.epochSecond,
        onsetAt = onsetAt,
        kind = kind,
        source = DetectionSource.DND,
        targetMinutes = 420,
    )

    // ---------------------------------------------------------------- 空 map = 旧行为

    @Test
    fun `空map 完全沿用nightMinutes（旧行为不变）`() {
        val rec = requireNotNull(engine.recommend(input(instantAt("2026-10-19", "21:00"), noCycle)))
        assertEquals(420, rec.targetSleepMinutes)
        assertEquals(420, rec.expectedSleepMinutes)
        assertTrue(rec.reasons.none { it.contains("按周设置") })
    }

    // ---------------------------------------------------------------- 起床日语义

    @Test
    fun `周六起床取周六的8小时 - 周五夜入睡`() {
        // 2026-10-23 是周五；入睡 21:00，起床目标周六 07:30
        val now = instantAt("2026-10-23", "21:00")
        val settings = noCycle.copy(weekdayNightMinutes = mapOf(DayOfWeek.SATURDAY to 480))
        val rec = requireNotNull(engine.recommend(input(now, settings)))

        assertEquals(DayOfWeek.SATURDAY, localOf(rec.targetWake).dayOfWeek)
        assertEquals(480, rec.targetSleepMinutes)
        assertEquals(480, rec.expectedSleepMinutes)
        // 上床 = 周六 07:30 - 8h15m = 周五 23:15（跨午夜，取的是周六的时长）
        assertEquals(LocalDate.parse("2026-10-23"), localOf(rec.recommendedBedtime).toLocalDate())
        assertEquals(LocalTime.of(23, 15), localOf(rec.recommendedBedtime).toLocalTime())
        assertEquals(
            (480 + settings.sleepLatencyMinutes).toLong(),
            Duration.between(rec.recommendedBedtime, rec.targetWake).toMinutes(),
        )
    }

    @Test
    fun `周一工作日短睡6小时`() {
        // 2026-10-18 是周日；入睡 21:00，起床目标周一 07:30
        val now = instantAt("2026-10-18", "21:00")
        val settings = noCycle.copy(weekdayNightMinutes = mapOf(DayOfWeek.MONDAY to 360))
        val rec = requireNotNull(engine.recommend(input(now, settings)))

        assertEquals(DayOfWeek.MONDAY, localOf(rec.targetWake).dayOfWeek)
        assertEquals(360, rec.targetSleepMinutes)
        // 上床 = 周一 07:30 - 6h15m = 周一 01:15（跨午夜）
        assertEquals(LocalDate.parse("2026-10-19"), localOf(rec.recommendedBedtime).toLocalDate())
        assertEquals(LocalTime.of(1, 15), localOf(rec.recommendedBedtime).toLocalTime())
    }

    @Test
    fun `map只影响对应星期 其它天回退nightMinutes`() {
        val settings = noCycle.copy(
            weekdayNightMinutes = mapOf(DayOfWeek.MONDAY to 360, DayOfWeek.SATURDAY to 480),
        )
        // 周日晚 → 周一早：取周一 360
        val mondayWake = requireNotNull(engine.recommend(input(instantAt("2026-10-18", "21:00"), settings)))
        assertEquals(360, mondayWake.targetSleepMinutes)
        // 周二晚 → 周三早：周三未配置 → 回退 420
        val wednesdayWake = requireNotNull(engine.recommend(input(instantAt("2026-10-20", "21:00"), settings)))
        assertEquals(420, wednesdayWake.targetSleepMinutes)
        assertTrue(wednesdayWake.reasons.none { it.contains("按周设置") })
    }

    // ---------------------------------------------------------------- 与早课/对齐组合

    @Test
    fun `有早课时按起床日取周设置`() {
        val now = instantAt("2026-10-18", "21:00") // 周日
        val settings = noCycle.copy(weekdayNightMinutes = mapOf(DayOfWeek.MONDAY to 360))
        val rec = requireNotNull(
            engine.recommend(
                input(now, settings, classes = listOf(occurrence("2026-10-19", "08:00", "09:40"))),
            ),
        )
        // 早课 08:00 → 起床 07:15；周一目标 6h → 上床 01:00
        assertEquals(LocalTime.of(7, 15), localOf(rec.targetWake).toLocalTime())
        assertEquals(360, rec.targetSleepMinutes)
        assertEquals(LocalTime.of(1, 0), localOf(rec.recommendedBedtime).toLocalTime())
        assertNotNull(rec.earliestClass)
    }

    @Test
    fun `按周设置与90分钟周期对齐组合 - 周六8小时对齐到450`() {
        val now = instantAt("2026-10-23", "21:00") // 周五
        val settings = AppSettings(
            cycleAlignment = true,
            weekdayNightMinutes = mapOf(DayOfWeek.SATURDAY to 480),
        )
        val rec = requireNotNull(engine.recommend(input(now, settings)))

        assertTrue(rec.cycleAligned)
        assertEquals(480, rec.targetSleepMinutes) // 目标仍是周六设置的 8h
        assertEquals(450, rec.expectedSleepMinutes) // 对齐到 5 个周期
        // 上床 = 周六 07:30 - 7h45m = 周五 23:45
        assertEquals(LocalTime.of(23, 45), localOf(rec.recommendedBedtime).toLocalTime())
        assertTrue(rec.reasons.any { it.contains("90 分钟周期") })
    }

    @Test
    fun `按周设置与90分钟周期对齐 - 工作日无法对齐时回退目标值`() {
        val now = instantAt("2026-10-18", "21:00")
        val settings = AppSettings(
            cycleAlignment = true,
            weekdayNightMinutes = mapOf(DayOfWeek.MONDAY to 400),
        )
        val rec = requireNotNull(engine.recommend(input(now, settings)))
        // 400 ± 30 = [370, 430] 没有 90 的倍数（360/450 都在范围外）→ 不对齐，按 400
        assertTrue(!rec.cycleAligned)
        assertEquals(400, rec.targetSleepMinutes)
        assertEquals(400, rec.expectedSleepMinutes)
    }

    @Test
    fun `按周对齐与自定义latency组合`() {
        val now = instantAt("2026-10-23", "21:00")
        val settings = noCycle.copy(
            weekdayNightMinutes = mapOf(DayOfWeek.SATURDAY to 480),
            sleepLatencyMinutes = 30,
        )
        val rec = requireNotNull(engine.recommend(input(now, settings)))
        // cycleAlignment=false，上床 = 周六 07:30 - (480+30 分钟) = 周五 23:00
        assertEquals(LocalTime.of(23, 0), localOf(rec.recommendedBedtime).toLocalTime())
        assertEquals(
            (480 + settings.sleepLatencyMinutes).toLong(),
            Duration.between(rec.recommendedBedtime, rec.targetWake).toMinutes(),
        )
    }

    // ---------------------------------------------------------------- reasons 文案

    @Test
    fun `配置了按周时 reasons 添加简短说明`() {
        val now = instantAt("2026-10-23", "21:00")
        val settings = noCycle.copy(weekdayNightMinutes = mapOf(DayOfWeek.SATURDAY to 480))
        val rec = requireNotNull(engine.recommend(input(now, settings)))
        val reasons = rec.reasons.joinToString("|")
        assertTrue("reasons=$reasons", reasons.contains("按周设置"))
        assertTrue("reasons=$reasons", reasons.contains("周六"))
        assertTrue("reasons=$reasons", reasons.contains("8 小时"))
        // 原有理由仍在（>=3 条）
        assertTrue(rec.reasons.size >= 3)
    }

    @Test
    fun `未配置的起床日不出现按周说明`() {
        val now = instantAt("2026-10-18", "21:00") // 周日晚 → 周一，未配置
        val settings = noCycle.copy(weekdayNightMinutes = mapOf(DayOfWeek.SATURDAY to 480))
        val rec = requireNotNull(engine.recommend(input(now, settings)))
        assertTrue(rec.reasons.none { it.contains("按周设置") })
        assertEquals(420, rec.targetSleepMinutes)
    }

    // ---------------------------------------------------------------- 历史/边界

    @Test
    fun `历史不足时按周设置仍生效并保留数据不足提示`() {
        val now = instantAt("2026-10-23", "21:00")
        val settings = noCycle.copy(weekdayNightMinutes = mapOf(DayOfWeek.SATURDAY to 480))
        val history = listOf(historyEntry(instantAt("2026-10-22", "23:00"))) // 仅 1 条
        val rec = requireNotNull(engine.recommend(input(now, settings, history = history)))
        assertEquals(480, rec.targetSleepMinutes)
        assertTrue(rec.reasons.any { it.contains("历史睡眠数据不足") })
        assertTrue(rec.reasons.any { it.contains("按周设置") })
    }

    @Test
    fun `非法map值被coerce到合理范围`() {
        val now = instantAt("2026-10-23", "21:00") // 周五 → 周六起床
        // core `nightMinutesFor` 下限 60 分钟；engine 再防御一次（60..720）
        val tooSmall = noCycle.copy(weekdayNightMinutes = mapOf(DayOfWeek.SATURDAY to 0))
        val recSmall = requireNotNull(engine.recommend(input(now, tooSmall)))
        assertEquals(60, recSmall.targetSleepMinutes)

        val negative = noCycle.copy(weekdayNightMinutes = mapOf(DayOfWeek.SATURDAY to -100))
        val recNegative = requireNotNull(engine.recommend(input(now, negative)))
        assertEquals(60, recNegative.targetSleepMinutes)
    }

    @Test
    fun `按周配置不影响早醒后的null语义`() {
        // 凌晨 02:00（默认 07:30 起床前，且晚于倒推上床 01:15）→ null，即使按周设置更短
        val now = instantAt("2026-10-24", "02:00") // 周六凌晨
        val settings = noCycle.copy(weekdayNightMinutes = mapOf(DayOfWeek.SATURDAY to 360))
        assertNull(engine.recommend(input(now, settings)))
    }

    @Test
    fun `空map时 targetSleepMinutes 与 expectedSleepMinutes 相等（无对齐）`() {
        val rec = requireNotNull(engine.recommend(input(instantAt("2026-10-19", "21:00"), noCycle)))
        assertEquals(rec.expectedSleepMinutes, rec.targetSleepMinutes)
        assertEquals(420, rec.targetSleepMinutes)
    }
}
