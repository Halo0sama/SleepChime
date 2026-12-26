package com.halo.sleepchime.recommend

import com.halo.sleepchime.core.model.AppSettings
import com.halo.sleepchime.core.model.CourseOccurrence
import com.halo.sleepchime.core.model.DetectionSource
import com.halo.sleepchime.core.model.HistoryEntry
import com.halo.sleepchime.core.model.RecommendationInput
import com.halo.sleepchime.core.model.SleepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** 推荐引擎单测：默认起床/早课约束/晚课/周期对齐/跨午夜/周日晚-周一早课/历史与漂移/置信度。 */
class RecommendationEngineImplTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val engine = RecommendationEngineImpl(zone)
    private val noCycle = AppSettings(cycleAlignment = false)

    // ---------------------------------------------------------------- helpers

    private fun instantAt(date: String, time: String): Instant =
        LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(zone).toInstant()

    private fun localOf(instant: Instant): LocalDateTime = instant.atZone(zone).toLocalDateTime()

    private fun occurrence(date: String, start: String, end: String, summary: String = "高等数学") =
        CourseOccurrence(
            date = LocalDate.parse(date),
            start = LocalTime.parse(start),
            end = LocalTime.parse(end),
            summary = summary,
        )

    private fun input(
        now: Instant,
        settings: AppSettings = noCycle,
        classes: List<CourseOccurrence> = emptyList(),
        history: List<HistoryEntry> = emptyList(),
        zoneId: String = zone.id,
    ) = RecommendationInput(now, settings, classes, history, zoneId)

    private fun historyEntry(onsetAt: Instant, kind: SleepKind = SleepKind.NIGHT) = HistoryEntry(
        id = onsetAt.epochSecond,
        onsetAt = onsetAt,
        kind = kind,
        source = DetectionSource.DND,
        targetMinutes = 420,
    )

    /** 最近 N 晚都在 time（如 23:00）入睡。 */
    private fun recentHistory(now: Instant, time: String, nights: Int): List<HistoryEntry> {
        val nowLocal = localOf(now)
        return (1..nights).map { dayOffset ->
            val date = nowLocal.toLocalDate().minusDays(dayOffset.toLong())
            historyEntry(date.atTime(LocalTime.parse(time)).atZone(zone).toInstant())
        }
    }

    // ---------------------------------------------------------------- 默认/无课

    @Test
    fun `无课推荐默认起床时间与上床时间`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = engine.recommend(input(now))
        assertNotNull(rec)
        requireNotNull(rec)
        assertEquals(LocalDate.parse("2026-10-20"), localOf(rec.targetWake).toLocalDate())
        assertEquals(LocalTime.of(7, 30), localOf(rec.targetWake).toLocalTime())
        assertEquals(LocalTime.of(0, 15), localOf(rec.recommendedBedtime).toLocalTime())
        assertEquals(420, rec.expectedSleepMinutes)
        assertEquals(420, rec.targetSleepMinutes)
        assertNull(rec.earliestClass)
        assertFalse(rec.cycleAligned)
        assertTrue(rec.reasons.first().contains("没有课"))
        assertTrue(rec.reasons.first().contains("07:30"))
        assertTrue(rec.confidence in 0f..1f)
    }

    @Test
    fun `推荐上床与起床之间包含潜伏期`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = requireNotNull(engine.recommend(input(now)))
        val sleepMinutes = java.time.Duration.between(rec.recommendedBedtime, rec.targetWake).toMinutes()
        assertEquals((rec.expectedSleepMinutes + noCycle.sleepLatencyMinutes).toLong(), sleepMinutes)
    }

    // ---------------------------------------------------------------- 早课约束

    @Test
    fun `有比默认更早的课 用课程开始减缓冲`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = engine.recommend(
            input(now, classes = listOf(occurrence("2026-10-20", "08:00", "09:40"))),
        )
        requireNotNull(rec)
        assertEquals(LocalTime.of(7, 15), localOf(rec.targetWake).toLocalTime())
        assertEquals(LocalTime.of(0, 0), localOf(rec.recommendedBedtime).toLocalTime())
        assertNotNull(rec.earliestClass)
        assertEquals("高等数学", rec.earliestClass?.summary)
        assertTrue(rec.reasons.first().contains("最早课"))
        assertTrue(rec.reasons.first().contains("08:00"))
    }

    @Test
    fun `早课缓冲刚好等于默认起床 仍按课程解释`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = requireNotNull(
            engine.recommend(input(now, classes = listOf(occurrence("2026-10-20", "08:15", "09:55", "大学物理")))),
        )
        assertEquals(LocalTime.of(7, 30), localOf(rec.targetWake).toLocalTime())
        assertTrue(rec.reasons.first().contains("提前 45 分钟"))
    }

    @Test
    fun `下午的课不会把起床时间推迟`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = requireNotNull(
            engine.recommend(input(now, classes = listOf(occurrence("2026-10-20", "14:00", "15:40", "程序设计")))),
        )
        assertEquals(LocalTime.of(7, 30), localOf(rec.targetWake).toLocalTime())
        assertTrue(rec.reasons.first().contains("较晚"))
        assertEquals("程序设计", rec.earliestClass?.summary)
    }

    @Test
    fun `有早课提高置信度`() {
        val now = instantAt("2026-10-19", "21:00")
        val noClass = requireNotNull(engine.recommend(input(now)))
        val withClass = requireNotNull(
            engine.recommend(input(now, classes = listOf(occurrence("2026-10-20", "08:00", "09:40")))),
        )
        assertTrue(withClass.confidence > noClass.confidence)
    }

    // ---------------------------------------------------------------- 周期对齐

    @Test
    fun `默认开启周期对齐 计划睡眠变成5个周期`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = requireNotNull(engine.recommend(input(now, settings = AppSettings())))
        assertTrue(rec.cycleAligned)
        assertEquals(450, rec.expectedSleepMinutes)
        assertEquals(LocalTime.of(23, 45), localOf(rec.recommendedBedtime).toLocalTime())
        assertTrue(rec.reasons.any { it.contains("90 分钟周期") })
    }

    @Test
    fun `关闭周期对齐时按设置时长`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = requireNotNull(engine.recommend(input(now, settings = AppSettings(cycleAlignment = false))))
        assertFalse(rec.cycleAligned)
        assertEquals(420, rec.expectedSleepMinutes)
        assertEquals(LocalTime.of(0, 15), localOf(rec.recommendedBedtime).toLocalTime())
        assertTrue(rec.reasons.any { it.contains("计划睡眠") })
    }

    @Test
    fun `自定义8小时目标 对齐到450分钟并说明少30分钟`() {
        val now = instantAt("2026-10-19", "21:00")
        val settings = AppSettings(cycleAlignment = true, nightMinutes = 480)
        val rec = requireNotNull(engine.recommend(input(now, settings = settings)))
        assertTrue(rec.cycleAligned)
        assertEquals(450, rec.expectedSleepMinutes)
        assertEquals(480, rec.targetSleepMinutes)
        assertTrue(rec.reasons.any { it.contains("少 30 分钟") })
    }

    @Test
    fun `周期无法对齐时回退到目标时长`() {
        val now = instantAt("2026-10-19", "21:00")
        val settings = AppSettings(cycleAlignment = true, nightMinutes = 400)
        val rec = requireNotNull(engine.recommend(input(now, settings = settings)))
        assertFalse(rec.cycleAligned)
        assertEquals(400, rec.expectedSleepMinutes)
    }

    // ---------------------------------------------------------------- 时间边界

    @Test
    fun `凌晨打开且倒推上床已过 返回null`() {
        // 2026-10-20 00:30：距默认 07:30 起床只有 7h；倒推上床 00:15 已过
        val now = instantAt("2026-10-20", "00:30")
        assertNull(engine.recommend(input(now)))
    }

    @Test
    fun `周日晚安排 周一早课`() {
        val now = instantAt("2026-10-18", "22:00") // 周日 22:00
        val rec = requireNotNull(
            engine.recommend(input(now, classes = listOf(occurrence("2026-10-19", "08:00", "09:40")))),
        )
        assertEquals(LocalDate.parse("2026-10-19"), localOf(rec.targetWake).toLocalDate())
        assertEquals(LocalTime.of(7, 15), localOf(rec.targetWake).toLocalTime())
        assertEquals(LocalDate.parse("2026-10-19"), localOf(rec.recommendedBedtime).toLocalDate())
        assertEquals(LocalTime.of(0, 0), localOf(rec.recommendedBedtime).toLocalTime())
        assertTrue(rec.recommendedBedtime.isAfter(now))
        assertTrue(rec.targetWake.isAfter(rec.recommendedBedtime))
    }

    @Test
    fun `跨午夜 - 上床时间在午夜之后仍正确`() {
        val now = instantAt("2026-10-19", "20:00")
        val rec = requireNotNull(engine.recommend(input(now, settings = AppSettings(cycleAlignment = false))))
        // 上床 00:15（次日）；本地日期与起床日相同
        assertEquals(LocalDate.parse("2026-10-20"), localOf(rec.recommendedBedtime).toLocalDate())
        assertEquals(LocalTime.of(0, 15), localOf(rec.recommendedBedtime).toLocalTime())
        assertTrue(rec.recommendedBedtime.isAfter(now))
    }

    @Test
    fun `timeZoneId 使用输入时区`() {
        val now = instantAt("2026-10-19", "21:00")
        val utcInput = input(now, zoneId = "UTC")
        val rec = requireNotNull(engine.recommend(utcInput))
        // 同一 now 下，UTC 的“明天 07:30” = 上海 15:30
        val wakeInShanghai = rec.targetWake.atZone(zone).toLocalDateTime()
        assertEquals(LocalTime.of(15, 30), wakeInShanghai.toLocalTime())
    }

    // ---------------------------------------------------------------- 历史/规律性

    @Test
    fun `规律历史提高置信度并展示平均入睡时间`() {
        val now = instantAt("2026-10-19", "21:00")
        val history = recentHistory(now, "23:00", 5)
        val rec = requireNotNull(engine.recommend(input(now, history = history)))
        val noHistory = requireNotNull(engine.recommend(input(now, history = emptyList())))
        assertTrue(rec.reasons.any { it.contains("近 5 天平均入睡 23:00") })
        assertTrue(rec.confidence > noHistory.confidence)
    }

    @Test
    fun `历史作息明显偏晚 给出作息漂移提示并降低置信度`() {
        val now = instantAt("2026-10-19", "21:00")
        val drifted = requireNotNull(
            engine.recommend(input(now, history = recentHistory(now, "03:00", 6))),
        )
        val regular = requireNotNull(
            engine.recommend(input(now, history = recentHistory(now, "23:00", 6))),
        )
        assertTrue(drifted.reasons.any { it.contains("作息漂移") })
        assertTrue(drifted.confidence < regular.confidence)
    }

    @Test
    fun `历史不足3天给数据不足提示`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = requireNotNull(engine.recommend(input(now, history = recentHistory(now, "23:00", 2))))
        assertTrue(rec.reasons.any { it.contains("历史睡眠数据不足") })
    }

    @Test
    fun `白天小睡历史不参与夜间规律性`() {
        val now = instantAt("2026-10-19", "21:00")
        val naps = (1..5).map { dayOffset ->
            val date = localOf(now).toLocalDate().minusDays(dayOffset.toLong())
            historyEntry(date.atTime(13, 0).atZone(zone).toInstant(), kind = SleepKind.NAP)
        }
        val rec = requireNotNull(engine.recommend(input(now, history = naps)))
        assertTrue(rec.reasons.any { it.contains("历史睡眠数据不足") })
    }

    // ---------------------------------------------------------------- 小睡建议与通用约束

    @Test
    fun `午后给出20分钟小睡建议`() {
        val now = instantAt("2026-10-19", "13:30")
        val rec = requireNotNull(engine.recommend(input(now)))
        assertEquals(20, rec.napSuggestionMinutes)
        assertTrue(rec.reasons.any { it.contains("小睡") })
    }

    @Test
    fun `夜间不主动建议小睡`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = requireNotNull(engine.recommend(input(now)))
        assertNull(rec.napSuggestionMinutes)
    }

    @Test
    fun `推荐理由至少3条 且置信度合法`() {
        val now = instantAt("2026-10-19", "21:00")
        val rec = requireNotNull(engine.recommend(input(now)))
        assertTrue("reasons=${rec.reasons}", rec.reasons.size >= 3)
        assertTrue(rec.confidence in 0f..1f)
        assertTrue(rec.recommendedBedtime.isBefore(rec.targetWake))
        assertTrue(rec.expectedSleepMinutes in 1..1440)
        assertEquals(now, rec.generatedAt)
    }

    @Test
    fun `异常输入不抛异常`() {
        val weirdSettings = AppSettings(nightMinutes = -100, sleepLatencyMinutes = -5, wakePrepMinutes = 9999)
        val rec = engine.recommend(
            RecommendationInput(
                now = instantAt("2026-10-19", "21:00"),
                settings = weirdSettings,
                upcomingClasses = emptyList(),
                history = emptyList(),
                timeZoneId = "Not/AZone",
            ),
        )
        // 不崩即可（fallback zone 生效，结果可为 null）
        assertTrue(rec == null || rec.expectedSleepMinutes > 0)
    }
}
