package com.halo.sleepchime.core.model

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** 夜间长睡 vs 白天小睡。 */
enum class SleepKind { NIGHT, NAP }

/** 入睡信号是谁给出的。 */
enum class DetectionSource {
    /** 手机勿扰状态变化（实时，用户已开启"检测到入睡自动开勿扰"）。 */
    DND,

    /** 手环睡眠记录（Health Connect，精准但通常醒来后才可见）。 */
    HEALTH_CONNECT,

    MANUAL,
    DEMO,
}

/** 首页三态。 */
enum class Phase { IDLE, ARMED, RINGING }

enum class StageType { AWAKE, LIGHT, DEEP, REM, UNKNOWN }

/** Health Connect 可用性。 */
enum class HealthConnectStatus { NOT_INSTALLED, NEEDS_PERMISSION, READY, ERROR }

enum class HistoryOutcome {
    DISMISSED,
    SNOOZED_THEN_DISMISSED,
    CANCELLED_EARLY_WAKE,
    AUTO_CANCELLED,
    MANUAL_CANCEL,
    MISSED,
}

data class SleepStage(val type: StageType, val start: Instant, val end: Instant)

/** 手环睡眠记录（已转换成应用内部模型，避免 UI/逻辑依赖 Health Connect 类型）。 */
data class SleepSession(
    val start: Instant,
    val end: Instant?,
    val stages: List<SleepStage> = emptyList(),
    val sourceLabel: String = "Mi Fitness",
) {
    val duration: Duration? get() = end?.let { Duration.between(start, it) }
    val isOngoing: Boolean get() = end == null
}

/** 一次「检测到入睡」事件。 */
data class SleepOnset(
    val at: Instant,
    val kind: SleepKind,
    val source: DetectionSource,
    /** 0..1，越低越应该在 UI 上提示"粗略"。 */
    val confidence: Float,
    /** 勿扰被打开的时刻（实时触发时刻）。 */
    val dndAt: Instant? = null,
    /** 手环判定的真实入睡时刻（校准后）。 */
    val bandOnsetAt: Instant? = null,
)

/** 已经设置好的闹钟计划。 */
data class AlarmPlan(
    val onsetAt: Instant,
    val ringAt: Instant,
    val targetMinutes: Int,
    val kind: SleepKind,
    val source: DetectionSource,
    val snoozeCount: Int = 0,
    val snoozeMinutes: Int = 0,
    /** 是否已用手环记录做时间校准。 */
    val calibrated: Boolean = false,
) {
    val duration: Duration get() = Duration.between(onsetAt, ringAt)
    val durationMinutes: Long get() = duration.toMinutes()
}

data class HistoryEntry(
    val id: Long,
    val onsetAt: Instant,
    val kind: SleepKind,
    val source: DetectionSource,
    val targetMinutes: Int,
    val ringAt: Instant? = null,
    val bandStart: Instant? = null,
    val bandEnd: Instant? = null,
    /** 手环真实入睡 - 勿扰触发（分钟），用来展示校准精度。 */
    val detectionLagMinutes: Long? = null,
    val dismissedAt: Instant? = null,
    val outcome: HistoryOutcome? = null,
    val calibrated: Boolean = false,
)

/** 权限总览（UI 用来渲染"健康检查"）。 */
data class PermissionSnapshot(
    val notifications: Boolean = false,
    val exactAlarm: Boolean = false,
    val fullScreenIntent: Boolean = false,
    val dndAccess: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val healthConnectInstalled: Boolean = false,
    val healthConnectGranted: Boolean = false,
    val shizukuAvailable: Boolean = false,
    val shizukuAuthorized: Boolean = false,
) {
    val coreReady: Boolean
        get() = notifications && exactAlarm && dndAccess && healthConnectGranted
}

data class HealthConnectUi(
    val status: HealthConnectStatus = HealthConnectStatus.NOT_INSTALLED,
    val lastSyncAt: Instant? = null,
    val recent: List<SleepSession> = emptyList(),
    val lastError: String? = null,
)

data class ShizukuUi(
    val available: Boolean = false,
    val authorized: Boolean = false,
    val detail: String? = null,
)

data class UiMessage(
    val id: Long,
    val text: String,
    val detail: String? = null,
    val at: Instant = Instant.now(),
)

/** 演示 / 调试配置（模拟器验收与演示视频用）。 */
data class DemoConfig(
    val enabled: Boolean = false,
    /** 触发入睡后多少秒响铃（演示模式）。 */
    val alarmAfterSeconds: Int = 60,
    /** 伪造手环记录时，真实入睡时刻比勿扰触发早多少分钟。 */
    val fakeBandLagMinutes: Int = 25,
)

fun Instant.toLocalTime(zone: ZoneId = ZoneId.systemDefault()): LocalTime = atZone(zone).toLocalTime()

fun LocalTime.isInsideWindow(start: LocalTime, end: LocalTime): Boolean =
    if (start <= end) this >= start && this < end else this >= start || this < end

fun Instant.classifySleepKind(nightStart: LocalTime, nightEnd: LocalTime): SleepKind =
    if (toLocalTime().isInsideWindow(nightStart, nightEnd)) SleepKind.NIGHT else SleepKind.NAP
