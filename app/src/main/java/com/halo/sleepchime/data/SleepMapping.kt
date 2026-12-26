package com.halo.sleepchime.data

import com.halo.sleepchime.core.gateway.SleepDataGateway
import com.halo.sleepchime.core.model.HealthConnectStatus
import com.halo.sleepchime.core.model.StageType

/**
 * Health Connect → 应用模型的纯映射。
 *
 * 这个文件刻意不 import 任何 Android / connect-client 类型：映射表是「看似无脑但错一位
 * 就会让历史图表的深浅睡比例失真」的逻辑，放在这里可以被 JVM 单元测试直接覆盖
 * （见 app/src/test/java/com/halo/sleepchime/data/SleepMappingTest.kt）。
 *
 * 常量值来自 androidx.health.connect:connect-client:1.1.0（API 已冻结，见官方文档
 * SleepSessionRecord.STAGE_TYPE_* 与 HealthConnectClient.SDK_*）。
 */
internal object SleepMapping {

    // ------------------------------------------------------------------ 睡眠分期

    /**
     * Health Connect `SleepSessionRecord.getStage()` → 应用的 [StageType]。
     *
     * connect-client 1.1.0 的取值（javap 核实）：
     *   0 STAGE_TYPE_UNKNOWN / 1 AWAKE / 2 SLEEPING / 3 OUT_OF_BED /
     *   4 LIGHT / 5 DEEP / 6 REM / 7 AWAKE_IN_BED
     *
     * 说明：
     * - STAGE_TYPE_SLEEPING(2) 只表示「睡着」，没有深浅信息，映射为 UNKNOWN（UI 按“睡眠”展示）；
     * - OUT_OF_BED(3)、AWAKE_IN_BED(7) 都是「醒着」，归入 AWAKE；
     * - 未来新增的枚举值一律 UNKNOWN，保证前向兼容、不崩。
     */
    fun stageType(stage: Int): StageType = when (stage) {
        STAGE_TYPE_AWAKE,
        STAGE_TYPE_OUT_OF_BED,
        STAGE_TYPE_AWAKE_IN_BED,
        -> StageType.AWAKE

        STAGE_TYPE_LIGHT -> StageType.LIGHT
        STAGE_TYPE_DEEP -> StageType.DEEP
        STAGE_TYPE_REM -> StageType.REM

        // 0 = UNKNOWN；2 = SLEEPING（无深浅信息）；其他未知值
        else -> StageType.UNKNOWN
    }

    private const val STAGE_TYPE_UNKNOWN = 0
    private const val STAGE_TYPE_AWAKE = 1
    private const val STAGE_TYPE_SLEEPING = 2
    private const val STAGE_TYPE_OUT_OF_BED = 3
    private const val STAGE_TYPE_LIGHT = 4
    private const val STAGE_TYPE_DEEP = 5
    private const val STAGE_TYPE_REM = 6
    private const val STAGE_TYPE_AWAKE_IN_BED = 7

    // ------------------------------------------------------------------ 可用性

    /** connect-client 1.1.0 的 SDK 状态常量（javap 核实：1 / 2 / 3）。 */
    const val SDK_UNAVAILABLE = 1
    const val SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED = 2
    const val SDK_AVAILABLE = 3

    /**
     * SDK 状态 + READ_SLEEP 授权情况 → 应用三态。
     *
     * - 未安装 / Health Connect 提供方需要更新 → NOT_INSTALLED（引导用户去安装/更新）；
     *   需求明确把“需更新”归到这一类，UI 上会给出安装入口。
     * - 系统可用但要授权 → NEEDS_PERMISSION。
     * - 系统可用且已授权 → READY。
     * - 其他未知状态 → ERROR。
     */
    fun statusFor(sdkStatus: Int, readSleepGranted: Boolean): HealthConnectStatus = when (sdkStatus) {
        SDK_AVAILABLE -> if (readSleepGranted) HealthConnectStatus.READY else HealthConnectStatus.NEEDS_PERMISSION
        SDK_UNAVAILABLE, SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthConnectStatus.NOT_INSTALLED
        else -> HealthConnectStatus.ERROR
    }

    /** 已授权的权限集合里是否有读睡眠权限。 */
    fun isReadSleepGranted(granted: Set<String>): Boolean =
        SleepDataGateway.READ_SLEEP_PERMISSION in granted

    // ------------------------------------------------------------------ 来源标签

    /**
     * Health Connect 记录的数据来源包名 → 展示名。
     * Mi Fitness 是手环数据的实际写入方（com.mi.health）。
     */
    fun sourceLabel(packageName: String?): String = when (packageName) {
        null, "" -> "Health Connect"
        MI_FITNESS_PACKAGE -> "Mi Fitness"
        "com.xiaomi.wearable", "com.mi.wearable" -> "小米运动健康"
        "com.google.android.apps.fitness" -> "Fitbit"
        "com.android.healthconnect.controller" -> "Health Connect"
        else -> packageName
    }

    const val MI_FITNESS_PACKAGE = "com.mi.health"

    const val READ_SLEEP_PERMISSION = "android.permission.health.READ_SLEEP"
}
