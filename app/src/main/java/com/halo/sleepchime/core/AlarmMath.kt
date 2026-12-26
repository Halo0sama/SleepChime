package com.halo.sleepchime.core

import com.halo.sleepchime.core.model.AlarmPlan
import com.halo.sleepchime.core.model.AppSettings
import com.halo.sleepchime.core.model.DetectionSource
import com.halo.sleepchime.core.model.SleepKind
import com.halo.sleepchime.core.model.SleepOnset
import com.halo.sleepchime.core.model.shortLabel
import com.halo.sleepchime.core.model.classifySleepKind
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * 与 Android API 无关的纯计算：目标时长、闹钟计划、手环校准、早醒宽限。
 * 单独抽出来是为了能被 JVM 单元测试覆盖。
 */
object AlarmMath {

    fun targetMinutes(kind: SleepKind, settings: AppSettings): Int =
        if (kind == SleepKind.NIGHT) settings.nightMinutes else settings.dayMinutes

    /**
     * 入睡本次睡眠的「起床/响铃日」：夜睡跨午夜取次日，凌晨（<12 点）入睡取当天；小睡取当天。
     * 用于按星期覆盖睡眠时长（`AppSettings.weekdayNightMinutes`）。
     */
    fun wakeDayFor(onset: Instant, kind: SleepKind, zone: ZoneId = ZoneId.systemDefault()): java.time.DayOfWeek {
        val local = onset.atZone(zone)
        val wakeDate = if (kind == SleepKind.NIGHT && local.hour >= 12) {
            local.toLocalDate().plusDays(1)
        } else {
            local.toLocalDate()
        }
        return wakeDate.dayOfWeek
    }

    /** 本次睡眠目标时长（分钟）：夜睡按起床日星期取覆盖值，小睡用 dayMinutes。 */
    fun targetMinutesFor(
        onset: Instant,
        kind: SleepKind,
        settings: AppSettings,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Int = when (kind) {
        SleepKind.NIGHT -> settings.nightMinutesFor(wakeDayFor(onset, kind, zone))
        SleepKind.NAP -> settings.dayMinutes
    }

    fun kindFor(onset: Instant, settings: AppSettings, zone: ZoneId = ZoneId.systemDefault()): SleepKind =
        onset.classifySleepKind(settings.nightStart, settings.nightEnd)

    /** 根据入睡时刻生成闹钟计划；演示模式使用更短的等待时间。 */
    fun planFor(
        onset: Instant,
        source: DetectionSource,
        settings: AppSettings,
        zone: ZoneId = ZoneId.systemDefault(),
    ): AlarmPlan {
        val kind = kindFor(onset, settings, zone)
        // 夜睡按「起床日」的星期取目标时长（支持周末睡更久），小睡按白天时长。
        val target = targetMinutesFor(onset, kind, settings, zone)
        val ringAt = if (settings.demo.enabled) {
            onset.plusSeconds(settings.demo.alarmAfterSeconds.coerceIn(5, 3600).toLong())
        } else {
            onset.plusSeconds(target * 60L)
        }
        return AlarmPlan(
            onsetAt = onset,
            ringAt = ringAt,
            targetMinutes = target,
            kind = kind,
            source = source,
        )
    }

    /** 手动「我睡了」：时长同样遵循夜间/白天规则。 */
    fun manualPlan(now: Instant, settings: AppSettings): AlarmPlan =
        planFor(now, DetectionSource.MANUAL, settings)

    /**
     * 显式定时（用户/云雀明确要求「午睡 2 小时再叫我」）：
     * 使用用户给出的类型与分钟数，不按夜间窗口/默认时长重算；5..720 分钟防御性 clamp。
     */
    fun customPlan(
        onset: Instant,
        kind: SleepKind,
        targetMinutes: Int,
        source: DetectionSource = DetectionSource.MANUAL,
    ): AlarmPlan {
        val minutes = targetMinutes.coerceIn(5, 12 * 60)
        return AlarmPlan(
            onsetAt = onset,
            ringAt = onset.plusSeconds(minutes * 60L),
            targetMinutes = minutes,
            kind = kind,
            source = source,
        )
    }

    /**
     * 手环记录补到后重算闹钟：只有「手环入睡比勿扰触发更早、且新的响铃时间还在未来」
     * 才值得改计划；否则返回 null 表示不改。
     */
    fun calibrate(
        plan: AlarmPlan,
        bandOnset: Instant,
        now: Instant,
        minLeadSeconds: Long = 60,
    ): AlarmPlan? {
        if (plan.source == DetectionSource.HEALTH_CONNECT) return null
        val lagMinutes = Duration.between(bandOnset, plan.onsetAt).toMinutes()
        if (lagMinutes !in 0..180) return null
        // 保持计划自身的有效时长（演示模式可能是几十秒），只把起点前移到真实入睡时刻。
        val effectiveDuration = Duration.between(plan.onsetAt, plan.ringAt)
        val newRingAt = bandOnset.plus(effectiveDuration)
        if (!newRingAt.isAfter(now.plusSeconds(minLeadSeconds))) return null
        return plan.copy(
            onsetAt = bandOnset,
            ringAt = newRingAt,
            source = DetectionSource.HEALTH_CONNECT,
            calibrated = true,
        )
    }

    /**
     * 早醒判断：勿扰关闭时如果距离响铃还有充足时间（大于宽限），就值得安排一次
     * 「宽限后仍未重新入睡则取消」的检查。
     */
    fun shouldCheckEarlyWake(plan: AlarmPlan, now: Instant, settings: AppSettings): Boolean {
        if (!settings.autoCancelOnWake) return false
        val grace = Duration.ofMinutes(settings.wakeGraceMinutes.toLong())
        return now.plus(grace).isBefore(plan.ringAt)
    }

    /** 距离响铃不足 20 分钟时，早醒也不再取消（避免刚好醒来反而被取消）。 */
    fun isCloseToAlarm(plan: AlarmPlan, now: Instant, windowMinutes: Long = 20): Boolean =
        Duration.between(now, plan.ringAt).toMinutes() <= windowMinutes

    fun defaultNightOnset(settings: AppSettings, day: java.time.LocalDate, zone: ZoneId = ZoneId.systemDefault()): Instant {
        val t: LocalTime = settings.nightStart
        return day.atTime(t).atZone(zone).toInstant()
    }

    /** 秒数 → "6:42:10"；负值显示 0:00:00。 */
    fun formatCountdown(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
    }

    /** 分钟数 → "7 小时" / "1 小时" / "45 分钟"。 */
    fun formatMinutes(minutes: Int): String = when {
        minutes % 60 == 0 -> "${minutes / 60} 小时"
        minutes > 60 -> "${minutes / 60} 小时 ${minutes % 60} 分"
        else -> "$minutes 分钟"
    }

    // ------------------------------------------------------------ 星期计划（v0.2）

    fun formatWeekdays(days: Set<java.time.DayOfWeek>): String = days.shortLabel()

    /** 闹钟实际响铃发生在哪一天（起床日）。 */
    fun ringWeekday(plan: AlarmPlan, zone: ZoneId = ZoneId.systemDefault()): java.time.DayOfWeek =
        plan.ringAt.atZone(zone).dayOfWeek

    /** 入睡时刻属于哪一个「响铃日」——夜睡跨午夜时是次日。 */
    fun wakeDayFor(onset: Instant, settings: AppSettings, zone: ZoneId = ZoneId.systemDefault()): java.time.DayOfWeek {
        val kind = kindFor(onset, settings, zone)
        return if (kind == SleepKind.NIGHT) onset.atZone(zone).toLocalDate().plusDays(1).dayOfWeek
        else onset.atZone(zone).toLocalDate().dayOfWeek
    }

    /**
     * 星期计划是否允许这次响铃：按「响铃当天（起床日）」的星期判断，与系统闹钟 App 一致。
     * 小睡默认不受星期限制（[AppSettings.napAlarmsAlwaysOn]）。
     */
    fun isRingingDayAllowed(
        plan: AlarmPlan,
        settings: AppSettings,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (plan.kind == SleepKind.NAP && settings.napAlarmsAlwaysOn) return true
        return settings.alarmWeekdays.contains(ringWeekday(plan, zone))
    }

    /** 计划被星期规则跳过时给用户的说明。 */
    fun describeSkippedDay(plan: AlarmPlan, zone: ZoneId = ZoneId.systemDefault()): String {
        val day = ringWeekday(plan, zone)
        val names = mapOf(
            java.time.DayOfWeek.MONDAY to "周一", java.time.DayOfWeek.TUESDAY to "周二",
            java.time.DayOfWeek.WEDNESDAY to "周三", java.time.DayOfWeek.THURSDAY to "周四",
            java.time.DayOfWeek.FRIDAY to "周五", java.time.DayOfWeek.SATURDAY to "周六",
            java.time.DayOfWeek.SUNDAY to "周日",
        )
        return "${names[day] ?: day.name}不在响铃计划内，本次不设闹钟"
    }
}
