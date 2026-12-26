package com.halo.sleepchime.core.model

import java.time.DayOfWeek
import java.time.LocalTime

/**
 * 用户可调设置。默认值即产品默认行为：夜间 7 小时、白天 1 小时，
 * 19:00–07:00 之间入睡算夜间。
 */
data class AppSettings(
    val nightMinutes: Int = 7 * 60,
    val dayMinutes: Int = 60,
    val nightStart: LocalTime = LocalTime.of(19, 0),
    val nightEnd: LocalTime = LocalTime.of(7, 0),
    val useDndTrigger: Boolean = true,
    val useHealthConnect: Boolean = true,
    /**
     * 早醒后是否自动取消闹钟。默认关闭（更安全：宁可多响一次，也不要因为
     * 手环误判清醒而错过起床闹钟）；关闭时只发一条可一键取消的提醒。
     */
    val autoCancelOnWake: Boolean = false,
    /** 早醒后勿扰持续关闭多少分钟才真正取消闹钟（防止勿扰抖动误取消）。 */
    val wakeGraceMinutes: Int = 15,
    /** 全天监测 vs 仅夜间窗口监测（前台服务）。 */
    val continuousMonitoring: Boolean = true,
    val snoozeMinutes: Int = 10,
    val dynamicColor: Boolean = true,
    val onboarded: Boolean = false,
    val demo: DemoConfig = DemoConfig(),

    // ------------------------------------------------------------ v0.2 作息计划

    /**
     * 哪几天「闹钟会响」（按响铃当天/起床日的星期判断，和系统闹钟 App 一致）。
     * 默认每天；用户在「计划」页可勾选。
     */
    val alarmWeekdays: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    /** 白天小睡是否不受星期计划限制（默认 true：小睡临时起意，仍应叫醒）。 */
    val napAlarmsAlwaysOn: Boolean = true,
    /**
     * 按「起床/响铃日」星期覆盖夜间睡眠时长（分钟）；空 map = 全部沿用 [nightMinutes]。
     * 例：`mapOf(SATURDAY to 480, SUNDAY to 480)` 表示周五/周六夜睡按 8 小时，
     * 周六/周日早上响铃；白天小睡不受影响。
     */
    val weekdayNightMinutes: Map<DayOfWeek, Int> = emptyMap(),

    // ------------------------------------------------------------ v0.2 推荐/提醒

    /** 上床后到真正入睡的潜伏期估计（分钟）。 */
    val sleepLatencyMinutes: Int = 15,
    /** 起床后到出门/上课需要的缓冲（分钟）。 */
    val wakePrepMinutes: Int = 45,
    /** 没有早课的日子默认起床时间。 */
    val fallbackWakeTime: LocalTime = LocalTime.of(7, 30),
    /** 是否把推荐入睡时间对齐到 90 分钟睡眠周期边界。 */
    val cycleAlignment: Boolean = true,
    /** 睡前提醒总开关。 */
    val bedtimeReminderEnabled: Boolean = true,
    /** 睡前提醒提前量（分钟，相对推荐上床时间）。 */
    val bedtimeReminderLeadMinutes: Int = 60,

    // ------------------------------------------------------------ v0.2 AI / 小米云

    val ai: AiSettings = AiSettings(),
    /** 用户是否允许把（已登录的）小米云端健康摘要作为 AI 上下文。 */
    val xiaomiCloudEnabled: Boolean = false,
) {

    /**
     * 该星期（起床日）的夜间目标时长（分钟）。空覆盖 → 全局 [nightMinutes]。
     * 防御性 clamp 到 60..720，避免坏数据把闹钟排到离谱时间。
     */
    fun nightMinutesFor(day: DayOfWeek): Int =
        (weekdayNightMinutes[day] ?: nightMinutes).coerceIn(60, 12 * 60)
}
