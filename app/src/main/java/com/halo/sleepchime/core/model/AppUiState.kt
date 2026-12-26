package com.halo.sleepchime.core.model

import java.time.Instant

/**
 * 单一 UI 状态源。所有界面都从 [AppUiState] 渲染，动作通过
 * [com.halo.sleepchime.core.AppRepository] 回传。
 */
data class AppUiState(
    val phase: Phase = Phase.IDLE,
    val now: Instant = Instant.now(),
    val plan: AlarmPlan? = null,
    val settings: AppSettings = AppSettings(),
    val permissions: PermissionSnapshot = PermissionSnapshot(),
    val healthConnect: HealthConnectUi = HealthConnectUi(),
    val shizuku: ShizukuUi = ShizukuUi(),
    /** 常驻监测前台服务是否在跑。 */
    val monitorRunning: Boolean = false,
    /** 当前系统勿扰是否开启。 */
    val dndActive: Boolean = false,
    val dndDetectedAt: Instant? = null,
    val lastOnset: SleepOnset? = null,
    val lastSession: SleepSession? = null,
    val history: List<HistoryEntry> = emptyList(),
    /** 最近一次「勿扰触发→手环真实入睡」延迟（分钟），正数表示手环更早。 */
    val calibrationLagMinutes: Long? = null,
    val lastWakeAt: Instant? = null,
    val alarmFiredAt: Instant? = null,
    val demoRunning: Boolean = false,
    val message: UiMessage? = null,

    // ------------------------------------------------------------ v0.2
    /** 课程表导入状态与未来课程。 */
    val timetable: TimetableUi = TimetableUi(),
    /** 今日/未来几天的课程（来自课程表展开）。 */
    val upcomingClasses: List<CourseOccurrence> = emptyList(),
    /** 最新作息推荐（含明日早课约束）。 */
    val recommendation: SleepRecommendation? = null,
    /** 睡前提醒状态。 */
    val reminder: ReminderUi = ReminderUi(),
    /** AI 睡眠管家状态（key 是否存在、模型、错误）。 */
    val ai: AiUi = AiUi(),
    /** 小米账号/云端健康状态。 */
    val xiaomi: XiaomiUi = XiaomiUi(),
) {
    val monitoringArmed: Boolean get() = monitorRunning
    val countdownSeconds: Long
        get() = plan?.let { (it.ringAt.epochSecond - now.epochSecond).coerceAtLeast(0) } ?: 0
}
