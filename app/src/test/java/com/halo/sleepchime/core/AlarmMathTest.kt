package com.halo.sleepchime.core

import com.halo.sleepchime.core.model.AlarmPlan
import com.halo.sleepchime.core.model.AppSettings
import com.halo.sleepchime.core.model.DetectionSource
import com.halo.sleepchime.core.model.SleepKind
import com.halo.sleepchime.core.model.classifySleepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * core/AlarmMath.kt 的 JVM 单元测试（纯计算，无 Android 依赖）。
 *
 * 覆盖：夜/昼分类、目标时长、闹钟计划、演示模式、手环校准、早醒判断、倒计时/时长格式化。
 * 时区固定为 Asia/Shanghai，避免 CI/本机时区不同导致 flaky。
 */
class AlarmMathTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val settings = AppSettings()

    /** 本地时间 → Instant 的小工具（固定时区）。 */
    private fun at(time: String, date: String = "2026-10-17"): Instant =
        LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(zone).toInstant()

    // ---------------------------------------------------------------- 夜/昼分类

    @Test
    fun `夜间窗口内 19点 到 次日 7点 之前算 NIGHT`() {
        assertEquals(SleepKind.NIGHT, AlarmMath.kindFor(at("19:00"), settings, zone))
        assertEquals(SleepKind.NIGHT, AlarmMath.kindFor(at("23:30"), settings, zone))
        assertEquals(SleepKind.NIGHT, AlarmMath.kindFor(at("00:05", "2026-10-18"), settings, zone))
        assertEquals(SleepKind.NIGHT, AlarmMath.kindFor(at("06:59"), settings, zone))
    }

    @Test
    fun `夜间窗口外算 NAP`() {
        assertEquals(SleepKind.NAP, AlarmMath.kindFor(at("07:00"), settings, zone))
        assertEquals(SleepKind.NAP, AlarmMath.kindFor(at("12:30"), settings, zone))
        assertEquals(SleepKind.NAP, AlarmMath.kindFor(at("18:59"), settings, zone))
    }

    @Test
    fun `自定义夜间窗口生效`() {
        val custom = settings.copy(
            nightStart = LocalTime.of(22, 0),
            nightEnd = LocalTime.of(6, 0),
        )
        assertEquals(SleepKind.NAP, AlarmMath.kindFor(at("21:30"), custom, zone))
        assertEquals(SleepKind.NIGHT, AlarmMath.kindFor(at("22:00"), custom, zone))
        assertEquals(SleepKind.NIGHT, AlarmMath.kindFor(at("05:59"), custom, zone))
        assertEquals(SleepKind.NAP, AlarmMath.kindFor(at("06:00"), custom, zone))
    }

    @Test
    fun `classifySleepKind 与 kindFor 一致（模型扩展函数）`() {
        val onset = at("23:00")
        assertEquals(
            onset.classifySleepKind(settings.nightStart, settings.nightEnd),
            AlarmMath.kindFor(onset, settings, zone),
        )
    }

    // ---------------------------------------------------------------- 目标时长

    @Test
    fun `目标时长 夜间7小时 白天1小时`() {
        assertEquals(7 * 60, AlarmMath.targetMinutes(SleepKind.NIGHT, settings))
        assertEquals(60, AlarmMath.targetMinutes(SleepKind.NAP, settings))
    }

    @Test
    fun `目标时长随设置变化`() {
        val custom = settings.copy(nightMinutes = 6 * 60 + 30, dayMinutes = 45)
        assertEquals(390, AlarmMath.targetMinutes(SleepKind.NIGHT, custom))
        assertEquals(45, AlarmMath.targetMinutes(SleepKind.NAP, custom))
    }

    // ---------------------------------------------------------------- 闹钟计划

    @Test
    fun `夜间入睡 闹钟在7小时后`() {
        val onset = at("23:00")
        val plan = AlarmMath.planFor(onset, DetectionSource.DND, settings, zone)
        assertEquals(SleepKind.NIGHT, plan.kind)
        assertEquals(420, plan.targetMinutes)
        assertEquals(onset.plusSeconds(7 * 3600), plan.ringAt)
        assertEquals(DetectionSource.DND, plan.source)
        assertFalse(plan.calibrated)
        assertEquals(Duration.ofHours(7), plan.duration)
        assertEquals(420L, plan.durationMinutes)
    }

    @Test
    fun `白天入睡 闹钟在1小时后`() {
        val onset = at("13:00")
        val plan = AlarmMath.planFor(onset, DetectionSource.MANUAL, settings, zone)
        assertEquals(SleepKind.NAP, plan.kind)
        assertEquals(60, plan.targetMinutes)
        assertEquals(onset.plusSeconds(60 * 60), plan.ringAt)
        assertEquals(DetectionSource.MANUAL, plan.source)
    }

    @Test
    fun `手动我睡了 走同一套夜昼规则`() {
        val night = AlarmMath.manualPlan(at("23:30"), settings)
        assertEquals(DetectionSource.MANUAL, night.source)
        assertEquals(SleepKind.NIGHT, night.kind)
        assertEquals(7 * 60, night.targetMinutes)

        val day = AlarmMath.manualPlan(at("13:30"), settings)
        assertEquals(DetectionSource.MANUAL, day.source)
        assertEquals(SleepKind.NAP, day.kind)
        assertEquals(60, day.targetMinutes)
    }

    @Test
    fun `默认夜间入睡时刻 是当天 nightStart`() {
        val day = LocalDate.parse("2026-10-17")
        val onset = AlarmMath.defaultNightOnset(settings, day, zone)
        assertEquals(at("19:00", "2026-10-17"), onset)
    }

    // ---------------------------------------------------------------- 演示模式

    @Test
    fun `演示模式 用秒级短倒计时 不用小时`() {
        val custom = settings.copy(demo = settings.demo.copy(enabled = true, alarmAfterSeconds = 60))
        val onset = at("23:00")
        val plan = AlarmMath.planFor(onset, DetectionSource.DEMO, custom, zone)
        assertEquals(onset.plusSeconds(60), plan.ringAt)
        // 目标时长仍记录真实产品时长（7h），只影响 ringAt
        assertEquals(420, plan.targetMinutes)
        assertEquals(SleepKind.NIGHT, plan.kind)
    }

    @Test
    fun `演示秒数被限制在 5 到 3600`() {
        val tooShort = settings.copy(demo = settings.demo.copy(enabled = true, alarmAfterSeconds = 1))
        val tooLong = settings.copy(demo = settings.demo.copy(enabled = true, alarmAfterSeconds = 999_999))
        val onset = at("12:00")
        assertEquals(onset.plusSeconds(5), AlarmMath.planFor(onset, DetectionSource.DEMO, tooShort, zone).ringAt)
        assertEquals(onset.plusSeconds(3600), AlarmMath.planFor(onset, DetectionSource.DEMO, tooLong, zone).ringAt)
    }

    @Test
    fun `演示关闭时忽略 alarmAfterSeconds`() {
        val custom = settings.copy(demo = settings.demo.copy(enabled = false, alarmAfterSeconds = 30))
        val onset = at("12:00")
        assertEquals(onset.plusSeconds(60 * 60), AlarmMath.planFor(onset, DetectionSource.DEMO, custom, zone).ringAt)
    }

    // ---------------------------------------------------------------- 手环校准

    @Test
    fun `手环比勿扰触发早 计划前移且保持有效时长`() {
        val dndAt = at("23:30")
        val plan = AlarmMath.planFor(dndAt, DetectionSource.DND, settings, zone)
        val bandOnset = dndAt.minusSeconds(25 * 60) // 手环真实入睡早 25 分钟
        val now = dndAt.plusSeconds(60) // 25 分钟后拿到记录
        val calibrated = AlarmMath.calibrate(plan, bandOnset, now)

        assertNotNull(calibrated)
        requireNotNull(calibrated)
        assertEquals(bandOnset, calibrated.onsetAt)
        assertEquals(DetectionSource.HEALTH_CONNECT, calibrated.source)
        assertTrue(calibrated.calibrated)
        // 有效时长不变（7h），所以响铃时间提前了 25 分钟，且仍在未来
        assertEquals(Duration.ofHours(7), Duration.between(calibrated.onsetAt, calibrated.ringAt))
        assertEquals(plan.ringAt.minusSeconds(25 * 60), calibrated.ringAt)
        assertEquals(420, calibrated.targetMinutes)
    }

    @Test
    fun `手环比勿扰晚 不校准`() {
        val dndAt = at("23:30")
        val plan = AlarmMath.planFor(dndAt, DetectionSource.DND, settings, zone)
        val laterBand = dndAt.plusSeconds(10 * 60)
        assertNull(AlarmMath.calibrate(plan, laterBand, dndAt.plusSeconds(11 * 60)))
    }

    @Test
    fun `手环早于勿扰超过 180 分钟 不校准（防止数据错位）`() {
        val dndAt = at("23:30")
        val plan = AlarmMath.planFor(dndAt, DetectionSource.DND, settings, zone)
        assertNull(AlarmMath.calibrate(plan, dndAt.minusSeconds(181 * 60), dndAt))
        assertNotNull(AlarmMath.calibrate(plan, dndAt.minusSeconds(180 * 60), dndAt))
    }

    @Test
    fun `校准后的响铃时间已过去 不重排（绝不追溯响铃）`() {
        val dndAt = at("13:00")
        val plan = AlarmMath.planFor(dndAt, DetectionSource.MANUAL, settings, zone) // 14:00 响
        // 入睡后 118 分钟才拿到记录：手环说 13:00 入睡，7h 已过 —— 这里用白天 1h：
        // bandOnset 提前 59 分钟 → 新响铃 = 13:59+? 计算：plan 14:00 响，band 12:01 入睡，
        // 有效时长 1h ⇒ 新 ringAt 13:01，已过去 ⇒ null。
        val bandOnset = dndAt.minusSeconds(59 * 60)
        val now = at("14:30")
        assertNull(AlarmMath.calibrate(plan, bandOnset, now))
    }

    @Test
    fun `已由 HealthConnect 生成的计划 不再校准（避免反复前移）`() {
        val plan = AlarmMath.planFor(at("12:00"), DetectionSource.HEALTH_CONNECT, settings, zone)
        assertNull(AlarmMath.calibrate(plan, at("11:00"), at("12:30")))
    }

    @Test
    fun `演示模式的短时长在校准后保持短倒计时`() {
        val custom = settings.copy(demo = settings.demo.copy(enabled = true, alarmAfterSeconds = 60))
        val dndAt = at("23:00")
        val plan = AlarmMath.planFor(dndAt, DetectionSource.DND, custom, zone) // ringAt = 23:01
        val bandOnset = dndAt.minusSeconds(30) // 手环早 30 秒（分钟差 0，仍在允许范围）
        // 演示模式时长只有 60s，默认 minLeadSeconds=60 会拒绝重排；
        // 演示/验收场景传 minLeadSeconds=0 来验证「校准后仍是 60s 短倒计时」。
        val calibrated = AlarmMath.calibrate(plan, bandOnset, dndAt, minLeadSeconds = 0)
        assertNotNull(calibrated)
        requireNotNull(calibrated)
        assertEquals(Duration.ofSeconds(60), Duration.between(calibrated.onsetAt, calibrated.ringAt))
    }

    @Test
    fun `校准最小提前量 60 秒 不满足则不重排`() {
        val onset = at("12:00")
        val plan = AlarmMath.planFor(onset, DetectionSource.DND, settings, zone) // ringAt 13:00
        // now = 12:59:30，新 ringAt = 13:00（不变），距 now 只有 30s < 60s ⇒ null
        val bandOnset = onset // lag=0，有效时长 1h ⇒ newRingAt = 13:00
        assertNull(AlarmMath.calibrate(plan, bandOnset, at("12:59:30")))
        assertNotNull(AlarmMath.calibrate(plan, bandOnset, at("12:58:00")))
    }

    // ---------------------------------------------------------------- 早醒判断

    @Test
    fun `早醒时距响铃足够久 需要安排宽限检查`() {
        val plan = AlarmMath.planFor(at("23:00"), DetectionSource.DND, settings, zone) // 次日 06:00 响
        val enabled = settings.copy(autoCancelOnWake = true, wakeGraceMinutes = 15)
        assertTrue(AlarmMath.shouldCheckEarlyWake(plan, at("01:00", "2026-10-18"), enabled))
    }

    @Test
    fun `早醒时距响铃不足宽限 不安排检查`() {
        val plan = AlarmMath.planFor(at("23:00"), DetectionSource.DND, settings, zone) // 次日 06:00 响
        val enabled = settings.copy(autoCancelOnWake = true, wakeGraceMinutes = 15)
        // 05:50 醒（距 06:00 只剩 10 分钟），15 分钟宽限会越过响铃 → 不算“早醒”
        assertFalse(AlarmMath.shouldCheckEarlyWake(plan, at("05:50", "2026-10-18"), enabled))
    }

    @Test
    fun `默认设置 autoCancelOnWake 关闭 不自动取消`() {
        assertFalse(settings.autoCancelOnWake)
        val plan = AlarmMath.planFor(at("23:00"), DetectionSource.DND, settings, zone)
        assertFalse(AlarmMath.shouldCheckEarlyWake(plan, at("01:00", "2026-10-18"), settings))
    }

    @Test
    fun `距离响铃20分钟内视为临近响铃`() {
        val plan = AlarmMath.planFor(at("12:00"), DetectionSource.MANUAL, settings, zone) // 13:00 响
        assertTrue(AlarmMath.isCloseToAlarm(plan, at("12:45")))
        assertTrue(AlarmMath.isCloseToAlarm(plan, at("12:40")))
        assertFalse(AlarmMath.isCloseToAlarm(plan, at("12:30")))
        assertFalse(AlarmMath.isCloseToAlarm(plan, at("11:00")))
    }

    // ---------------------------------------------------------------- 格式化

    @Test
    fun `倒计时格式化 小时分钟秒 与 分钟秒`() {
        assertEquals("0:00", AlarmMath.formatCountdown(0))
        assertEquals("0:09", AlarmMath.formatCountdown(9))
        assertEquals("0:59", AlarmMath.formatCountdown(59))
        assertEquals("1:00", AlarmMath.formatCountdown(60))
        assertEquals("59:59", AlarmMath.formatCountdown(3599))
        assertEquals("1:00:00", AlarmMath.formatCountdown(3600))
        assertEquals("6:42:10", AlarmMath.formatCountdown(6 * 3600 + 42 * 60 + 10))
        assertEquals("7:00:00", AlarmMath.formatCountdown(7 * 3600))
    }

    @Test
    fun `倒计时负数按 0 显示`() {
        assertEquals("0:00", AlarmMath.formatCountdown(-1))
        assertEquals("0:00", AlarmMath.formatCountdown(-9999))
    }

    @Test
    fun `时长格式化 小时 分钟 混合`() {
        assertEquals("7 小时", AlarmMath.formatMinutes(420))
        assertEquals("1 小时", AlarmMath.formatMinutes(60))
        assertEquals("45 分钟", AlarmMath.formatMinutes(45))
        assertEquals("1 小时 30 分", AlarmMath.formatMinutes(90))
        assertEquals("2 小时 5 分", AlarmMath.formatMinutes(125))
        assertEquals("1 分钟", AlarmMath.formatMinutes(1))
        assertEquals("0 小时", AlarmMath.formatMinutes(0)) // 当前实现按整小时格式化的边界行为
    }

    // ---------------------------------------------------------------- 星期计划（v0.2）

    @Test
    fun `夜睡 响铃日在次日 按响铃日判断星期`() {
        val settings = settings.copy(alarmWeekdays = setOf(java.time.DayOfWeek.SATURDAY))
        // 周五 23:30 入睡 → 周六 06:30 响铃；周六允许 → true
        val fridayNight = at("23:30", "2026-10-16")
        val plan = AlarmMath.planFor(fridayNight, DetectionSource.DND, settings, zone)
        assertEquals(java.time.DayOfWeek.SATURDAY, AlarmMath.ringWeekday(plan, zone))
        assertTrue(AlarmMath.isRingingDayAllowed(plan, settings, zone))
        // 只允许周日 → 不允许
        assertFalse(AlarmMath.isRingingDayAllowed(plan, settings.copy(alarmWeekdays = setOf(java.time.DayOfWeek.SUNDAY)), zone))
    }

    @Test
    fun `白天小睡默认不受星期限制`() {
        val settings = settings.copy(
            alarmWeekdays = setOf(java.time.DayOfWeek.MONDAY),
            napAlarmsAlwaysOn = true,
        )
        val plan = AlarmMath.planFor(at("13:00"), DetectionSource.MANUAL, settings, zone)
        assertTrue(AlarmMath.isRingingDayAllowed(plan, settings, zone))
        // 关掉例外后按星期判断
        val strict = settings.copy(napAlarmsAlwaysOn = false)
        // 找到一个不在周一的白天 onset（以固定日期构造）
        val tuesdayNap = at("13:00", "2026-10-20")
        val tuesdayPlan = AlarmMath.planFor(tuesdayNap, DetectionSource.MANUAL, strict, zone)
        assertFalse(AlarmMath.isRingingDayAllowed(tuesdayPlan, strict, zone))
    }

    @Test
    fun `星期文案与跳过说明`() {
        val all = java.time.DayOfWeek.entries.toSet()
        assertEquals("每天", AlarmMath.formatWeekdays(all))
        assertEquals("关闭", AlarmMath.formatWeekdays(emptySet()))
        val weekdays = setOf(
            java.time.DayOfWeek.MONDAY, java.time.DayOfWeek.TUESDAY,
            java.time.DayOfWeek.WEDNESDAY, java.time.DayOfWeek.THURSDAY,
            java.time.DayOfWeek.FRIDAY,
        )
        assertEquals("工作日", AlarmMath.formatWeekdays(weekdays))
        val settings2 = settings.copy(alarmWeekdays = setOf(java.time.DayOfWeek.SUNDAY))
        val plan = AlarmMath.planFor(at("23:30"), DetectionSource.DND, settings2, zone)
        assertTrue(AlarmMath.describeSkippedDay(plan, zone).contains("不在响铃计划内"))
    }

    // ---------------------------------------------------------------- v0.2.5 显式定时

    @Test
    fun `显式午睡 120 分钟按用户要求设置`() {
        val now = at("13:20")
        val plan = AlarmMath.customPlan(now, SleepKind.NAP, 120)
        assertEquals(SleepKind.NAP, plan.kind)
        assertEquals(120, plan.targetMinutes)
        assertEquals(now.plusSeconds(120 * 60L), plan.ringAt)
        assertEquals(DetectionSource.MANUAL, plan.source)
    }

    @Test
    fun `显式定时 非法分钟数被 clamp`() {
        val now = at("23:00")
        assertEquals(5, AlarmMath.customPlan(now, SleepKind.NIGHT, -10).targetMinutes)
        assertEquals(12 * 60, AlarmMath.customPlan(now, SleepKind.NIGHT, 9999).targetMinutes)
    }

    // ---------------------------------------------------------------- v0.2.1 按星期不同时长

    @Test
    fun `空覆盖时沿用全局夜间时长（与旧行为一致）`() {
        val plan = AlarmMath.planFor(at("23:00", "2026-10-16"), DetectionSource.DND, settings, zone)
        assertEquals(7 * 60, plan.targetMinutes)
        assertEquals(SleepKind.NIGHT, plan.kind)
    }

    @Test
    fun `周五夜睡按周六覆盖时长 8 小时`() {
        val friNight = at("23:00", "2026-10-16") // 周五晚 → 周六早
        val s2 = settings.copy(weekdayNightMinutes = mapOf(java.time.DayOfWeek.SATURDAY to 8 * 60))
        val plan = AlarmMath.planFor(friNight, DetectionSource.DND, s2, zone)
        assertEquals(8 * 60, plan.targetMinutes)
        assertEquals(java.time.DayOfWeek.SATURDAY, AlarmMath.ringWeekday(plan, zone))
    }

    @Test
    fun `凌晨入睡按当天（起床日）覆盖时长`() {
        val satEarly = at("01:30", "2026-10-17") // 周六凌晨 → 周六早
        val s2 = settings.copy(
            weekdayNightMinutes = mapOf(
                java.time.DayOfWeek.SATURDAY to 9 * 60,
                java.time.DayOfWeek.SUNDAY to 5 * 60,
            ),
        )
        val plan = AlarmMath.planFor(satEarly, DetectionSource.DND, s2, zone)
        assertEquals(9 * 60, plan.targetMinutes)
        assertEquals(java.time.DayOfWeek.SATURDAY, AlarmMath.ringWeekday(plan, zone))
    }

    @Test
    fun `白天小睡不受按周夜间覆盖影响`() {
        val nap = at("13:00", "2026-10-17")
        val s2 = settings.copy(
            dayMinutes = 45,
            weekdayNightMinutes = mapOf(java.time.DayOfWeek.SATURDAY to 10 * 60),
        )
        val plan = AlarmMath.planFor(nap, DetectionSource.MANUAL, s2, zone)
        assertEquals(SleepKind.NAP, plan.kind)
        assertEquals(45, plan.targetMinutes)
    }

    @Test
    fun `nightMinutesFor 默认继承并防御性 clamp`() {
        assertEquals(7 * 60, settings.nightMinutesFor(java.time.DayOfWeek.MONDAY))
        val s2 = settings.copy(
            weekdayNightMinutes = mapOf(
                java.time.DayOfWeek.MONDAY to 60,
                java.time.DayOfWeek.SATURDAY to 30, // 非法过短 → clamp 到 60
                java.time.DayOfWeek.SUNDAY to 2000, // 非法过长 → clamp 到 720
            ),
        )
        assertEquals(60, s2.nightMinutesFor(java.time.DayOfWeek.MONDAY))
        assertEquals(60, s2.nightMinutesFor(java.time.DayOfWeek.SATURDAY))
        assertEquals(12 * 60, s2.nightMinutesFor(java.time.DayOfWeek.SUNDAY))
    }

    // ---------------------------------------------------------------- v0.2 星期计划（补充）

    @Test
    fun `手动夜睡也遵守星期计划（自动与手动一致）`() {
        // 2026-10-20 是周二：周二 23:00 手动入睡 → 周三 06:00 响铃。
        val tuesdayNight = at("23:00", "2026-10-20")
        val plan = AlarmMath.planFor(tuesdayNight, DetectionSource.MANUAL, settings, zone)
        assertEquals(java.time.DayOfWeek.WEDNESDAY, AlarmMath.ringWeekday(plan, zone))
        // 只允许周三 → 允许；只允许周二 → 拒绝（必须按响铃/起床日判断）
        assertTrue(
            AlarmMath.isRingingDayAllowed(
                plan,
                settings.copy(alarmWeekdays = setOf(java.time.DayOfWeek.WEDNESDAY)),
                zone,
            ),
        )
        assertFalse(
            AlarmMath.isRingingDayAllowed(
                plan,
                settings.copy(alarmWeekdays = setOf(java.time.DayOfWeek.TUESDAY)),
                zone,
            ),
        )
        // 关掉小睡例外不影响夜睡：夜睡永远按星期计划。
        assertFalse(
            AlarmMath.isRingingDayAllowed(
                plan,
                settings.copy(
                    alarmWeekdays = setOf(java.time.DayOfWeek.TUESDAY),
                    napAlarmsAlwaysOn = false,
                ),
                zone,
            ),
        )
    }

    // ---------------------------------------------------------------- 计划不变量

    @Test
    fun `任何来源的计划 ringAt 都在 onset 之后`() {
        val sources = listOf(
            DetectionSource.DND,
            DetectionSource.MANUAL,
            DetectionSource.MANUAL,
            DetectionSource.DEMO,
            DetectionSource.HEALTH_CONNECT,
        )
        val onsets = listOf(at("02:00"), at("09:30"), at("19:00"), at("23:59"))
        for (source in sources) {
            for (onset in onsets) {
                val plan: AlarmPlan = AlarmMath.planFor(onset, source, settings, zone)
                assertTrue("$source @ $onset 的 ringAt 应在 onset 之后", plan.ringAt.isAfter(plan.onsetAt))
                assertTrue(plan.targetMinutes > 0)
            }
        }
    }
}
