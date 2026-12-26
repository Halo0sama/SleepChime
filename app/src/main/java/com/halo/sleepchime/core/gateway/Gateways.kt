package com.halo.sleepchime.core.gateway

import com.halo.sleepchime.core.model.HealthConnectStatus
import com.halo.sleepchime.core.model.SleepSession
import java.time.Duration
import java.time.Instant

/**
 * 手环 / Health Connect 睡眠数据入口。真实实现由 core-dev 写在 data/ 中。
 * 目前没有任何实现时使用 [NoSleepDataGateway]，保证骨架可编译、可运行。
 */
interface SleepDataGateway {
    suspend fun status(): HealthConnectStatus

    suspend fun grantedPermissions(): Set<String>

    suspend fun recentSessions(from: Instant, to: Instant): List<SleepSession>

    suspend fun latestSleepSession(lookback: Duration): SleepSession?

    companion object {
        val READ_SLEEP_PERMISSION: String = "android.permission.health.READ_SLEEP"
    }
}

object NoSleepDataGateway : SleepDataGateway {
    override suspend fun status(): HealthConnectStatus = HealthConnectStatus.NOT_INSTALLED
    override suspend fun grantedPermissions(): Set<String> = emptySet()
    override suspend fun recentSessions(from: Instant, to: Instant): List<SleepSession> = emptyList()
    override suspend fun latestSleepSession(lookback: Duration): SleepSession? = null
}

/** 闹钟系统入口。真实实现由 core-dev 写在 alarm/ 中（AlarmManager.setAlarmClock）。 */
interface AlarmGateway {
    fun schedule(plan: com.halo.sleepchime.core.model.AlarmPlan)

    fun cancel()

    fun scheduledAt(): Instant?
}

object NoAlarmGateway : AlarmGateway {
    override fun schedule(plan: com.halo.sleepchime.core.model.AlarmPlan) = Unit
    override fun cancel() = Unit
    override fun scheduledAt(): Instant? = null
}

/** 可以在 shell(shell UID) 下执行命令的能力（Shizuku 实现）。 */
interface ShellExecutor {
    fun isAvailable(): Boolean
    fun isAuthorized(): Boolean

    /** 请求 Shizuku 授权（会弹出系统级授权对话框）。 */
    suspend fun requestPermission(): Boolean

    suspend fun execute(command: String): ShellResult
}

data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = exitCode == 0
    val combined: String get() = (stdout + "\n" + stderr).trim()
}

object NoShellExecutor : ShellExecutor {
    override fun isAvailable(): Boolean = false
    override fun isAuthorized(): Boolean = false
    override suspend fun requestPermission(): Boolean = false
    override suspend fun execute(command: String): ShellResult =
        ShellResult(127, "", "shizuku unavailable")
}
