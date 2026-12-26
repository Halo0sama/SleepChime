package com.halo.sleepchime.data

import com.halo.sleepchime.core.model.HealthConnectStatus
import com.halo.sleepchime.core.model.StageType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Health Connect → 应用模型的映射测试（纯逻辑，无 Android 依赖）。
 *
 * 这些常量若映射错，历史图表/深浅睡比例会整体失真，而且不会有人立刻发现，
 * 所以单独用测试锁住。
 */
class SleepMappingTest {

    // ---------------------------------------------------------------- 睡眠分期

    @Test
    fun `AWAKE 相关阶段都映射为 AWAKE`() {
        assertEquals(StageType.AWAKE, SleepMapping.stageType(1)) // STAGE_TYPE_AWAKE
        assertEquals(StageType.AWAKE, SleepMapping.stageType(3)) // STAGE_TYPE_OUT_OF_BED
        assertEquals(StageType.AWAKE, SleepMapping.stageType(7)) // STAGE_TYPE_AWAKE_IN_BED
    }

    @Test
    fun `深浅睡与 REM 映射正确`() {
        assertEquals(StageType.LIGHT, SleepMapping.stageType(4)) // STAGE_TYPE_LIGHT
        assertEquals(StageType.DEEP, SleepMapping.stageType(5)) // STAGE_TYPE_DEEP
        assertEquals(StageType.REM, SleepMapping.stageType(6)) // STAGE_TYPE_REM
    }

    @Test
    fun `UNKNOWN 与 SLEEPING 映射为 UNKNOWN`() {
        assertEquals(StageType.UNKNOWN, SleepMapping.stageType(0)) // STAGE_TYPE_UNKNOWN
        assertEquals(StageType.UNKNOWN, SleepMapping.stageType(2)) // STAGE_TYPE_SLEEPING（无深浅信息）
    }

    @Test
    fun `未来新增的未知阶段值 前向兼容为 UNKNOWN`() {
        assertEquals(StageType.UNKNOWN, SleepMapping.stageType(8))
        assertEquals(StageType.UNKNOWN, SleepMapping.stageType(99))
        assertEquals(StageType.UNKNOWN, SleepMapping.stageType(-1))
    }

    // ---------------------------------------------------------------- 三态

    @Test
    fun `SDK 可用 且已授权 为 READY`() {
        assertEquals(
            HealthConnectStatus.READY,
            SleepMapping.statusFor(SleepMapping.SDK_AVAILABLE, readSleepGranted = true),
        )
    }

    @Test
    fun `SDK 可用 但未授权 为 NEEDS_PERMISSION`() {
        assertEquals(
            HealthConnectStatus.NEEDS_PERMISSION,
            SleepMapping.statusFor(SleepMapping.SDK_AVAILABLE, readSleepGranted = false),
        )
    }

    @Test
    fun `未安装与需更新都归为 NOT_INSTALLED`() {
        assertEquals(
            HealthConnectStatus.NOT_INSTALLED,
            SleepMapping.statusFor(SleepMapping.SDK_UNAVAILABLE, readSleepGranted = false),
        )
        assertEquals(
            HealthConnectStatus.NOT_INSTALLED,
            SleepMapping.statusFor(SleepMapping.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED, readSleepGranted = false),
        )
    }

    @Test
    fun `未知 SDK 状态 为 ERROR`() {
        assertEquals(
            HealthConnectStatus.ERROR,
            SleepMapping.statusFor(42, readSleepGranted = true),
        )
    }

    @Test
    fun `常量值与 connect-client 1_1_0 一致`() {
        // 这些值来自 javap 核实；改动它们等于改动 connect-client 版本，必须同步改注释。
        assertEquals(1, SleepMapping.SDK_UNAVAILABLE)
        assertEquals(2, SleepMapping.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED)
        assertEquals(3, SleepMapping.SDK_AVAILABLE)
    }

    // ---------------------------------------------------------------- 权限判断

    @Test
    fun `授权集合包含 READ_SLEEP 才算已授权`() {
        assertTrue(SleepMapping.isReadSleepGranted(setOf("android.permission.health.READ_SLEEP")))
        assertTrue(
            SleepMapping.isReadSleepGranted(
                setOf(
                    "android.permission.health.READ_SLEEP",
                    "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND",
                ),
            ),
        )
        assertFalse(SleepMapping.isReadSleepGranted(emptySet()))
        assertFalse(SleepMapping.isReadSleepGranted(setOf("android.permission.health.WRITE_SLEEP")))
        assertFalse(SleepMapping.isReadSleepGranted(setOf("android.permission.health.READ_STEPS")))
    }

    @Test
    fun `READ_SLEEP 权限名与契约常量一致`() {
        assertEquals(
            "android.permission.health.READ_SLEEP",
            SleepMapping.READ_SLEEP_PERMISSION,
        )
        assertEquals(
            com.halo.sleepchime.core.gateway.SleepDataGateway.READ_SLEEP_PERMISSION,
            SleepMapping.READ_SLEEP_PERMISSION,
        )
    }

    // ---------------------------------------------------------------- 来源标签

    @Test
    fun `Mi Fitness 包名映射为 Mi Fitness`() {
        assertEquals("Mi Fitness", SleepMapping.sourceLabel("com.mi.health"))
    }

    @Test
    fun `常见来源与未知来源的展示名`() {
        assertEquals("Health Connect", SleepMapping.sourceLabel(null))
        assertEquals("Health Connect", SleepMapping.sourceLabel(""))
        assertEquals("Health Connect", SleepMapping.sourceLabel("com.android.healthconnect.controller"))
        assertEquals("小米运动健康", SleepMapping.sourceLabel("com.xiaomi.wearable"))
        assertEquals("小米运动健康", SleepMapping.sourceLabel("com.mi.wearable"))
        assertEquals("Fitbit", SleepMapping.sourceLabel("com.google.android.apps.fitness"))
        // 未知包名原样展示，便于排查是哪个 App 写入的数据
        assertEquals("com.example.unknown", SleepMapping.sourceLabel("com.example.unknown"))
    }
}
