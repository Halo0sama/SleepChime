package com.halo.sleepchime.data

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.activity.result.contract.ActivityResultContract
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.halo.sleepchime.core.gateway.SleepDataGateway
import com.halo.sleepchime.core.model.HealthConnectStatus
import com.halo.sleepchime.core.model.SleepSession
import com.halo.sleepchime.core.model.SleepStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

/**
 * Health Connect 睡眠数据源（小米手环 → Mi Fitness → Health Connect）。
 *
 * ## 关键限制：手环数据不是实时流
 * 对普通 App 来说，Health Connect 里读到的是**已经结束并同步的睡眠会话**。
 * Mi Fitness（com.mi.health）通常在用户**醒来后**、App 同步时才把整段睡眠写入
 * Health Connect（部分版本在同步时会话才可见，睡眠中一般没有记录）。因此：
 *
 * - **实时触发**必须依赖系统勿扰状态（[com.halo.sleepchime.detect.DndWatcher]）；
 * - 本类的价值是**校准**：拿到手环真实入睡时刻后，把「勿扰触发时刻」修正为
 *   「真实入睡时刻 + 7h/1h」（校准逻辑在 core/AlarmMath.kt，本类只负责提供数据）；
 * - 少数 ROM/版本若会写入「进行中的会话」（endTime 尚未确定），
 *   [latestSleepSession] 返回的 [SleepSession.isOngoing] 会为 true，
 *   AppRepository 会把它当作高置信度入睡信号。
 *
 * ## 权限
 * - **核心**：读睡眠一项。[HealthPermission.getReadPermission] 返回
 *   `android.permission.health.READ_SLEEP`（与 [SleepDataGateway.READ_SLEEP_PERMISSION] 一致）。
 * - **后台读取（可选，Android 14+）**：`android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND`
 *   （connect-client 1.1.0 常量 `HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND`，
 *   manifest 已声明）。常驻监测服务在后台每 5 分钟校准一次，未授予该权限时部分版本会拒绝
 *   后台读（表现为 SecurityException → 本类返回空列表，App 打开时再刷新即可恢复），
 *   不影响勿扰主路径。UI 可以在请求集合中一并带上（见 [requestPermissionSetWithBackground]）。
 * Health Connect 只允许通过它自己的权限 UI 授权，授权入口见
 * [requestPermissionContract] / [manageDataIntent]。
 *
 * ## 容错
 * 所有 Health Connect 调用都可能因「未安装、提供方升级中、权限被撤、进程被杀」抛异常
 * （SecurityException / IllegalStateException / RemoteException 被 connect-client 包装成
 * 运行时异常等）。本类保证：任何异常都不会向调用方抛出（CancellationException 除外），
 * 读不到数据时返回空列表 / 错误状态，让上层继续跑勿扰这条主路径。
 */
class HealthConnectRepository(context: Context) : SleepDataGateway {

    private val appContext = context.applicationContext

    /**
     * HealthConnectClient 创建成本较高（要绑定提供方进程），缓存起来复用。
     * 进程内单例即可；提供方崩溃/升级后 binder 失效时，调用会抛异常，届时清空缓存重试。
     */
    private val clientRef = AtomicReference<HealthConnectClient?>(null)

    // ---------------------------------------------------------------- gateway

    override suspend fun status(): HealthConnectStatus = withContext(Dispatchers.IO) {
        try {
            val sdkStatus = HealthConnectClient.getSdkStatus(appContext)
            if (sdkStatus != SleepMapping.SDK_AVAILABLE) {
                // 未安装 / 需更新：不创建 client，直接给三态结果。
                // 开机后 HC provider/module 冷启动 bind 需要 40~60s，这段时间 getSdkStatus
                // 会返回 UNAVAILABLE —— 调用方（AppRepository.start 的退避重试）会持续重试。
                // 打日志便于 QA 用 `logcat -s SleepChimeHealth` 观察冷启动时序。
                Log.i(
                    TAG,
                    "status: getSdkStatus=${sdkStatusLabel(sdkStatus)} → NOT_INSTALLED" +
                        "（若为开机初期，多为 HC 提供方尚未就绪，等待重试）",
                )
                return@withContext SleepMapping.statusFor(sdkStatus, readSleepGranted = false)
            }
            val granted = client().permissionController.getGrantedPermissions()
            val readGranted = SleepMapping.isReadSleepGranted(granted)
            if (readGranted && backgroundReadPermission() !in granted) {
                // 不是错误：只是常驻服务在后台的周期校准可能读不到数据，前台刷新/打开 App 时不受影响。
                Log.i(TAG, "未授予后台读取健康数据权限：后台周期校准可能被系统拒绝（可引导用户在 HC 里开启）")
            }
            val result = SleepMapping.statusFor(sdkStatus, readGranted)
            Log.i(TAG, "status: READ_SLEEP granted=$readGranted → $result")
            result
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "status() failed: ${t.javaClass.simpleName}: ${t.message}")
            clientRef.set(null)
            HealthConnectStatus.ERROR
        }
    }

    override suspend fun grantedPermissions(): Set<String> = withContext(Dispatchers.IO) {
        try {
            if (HealthConnectClient.getSdkStatus(appContext) != SleepMapping.SDK_AVAILABLE) {
                return@withContext emptySet()
            }
            client().permissionController.getGrantedPermissions()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "grantedPermissions() failed: ${t.javaClass.simpleName}: ${t.message}")
            emptySet()
        }
    }

    override suspend fun recentSessions(from: Instant, to: Instant): List<SleepSession> =
        withContext(Dispatchers.IO) {
            readSessions(from, to, pageSize = RECENT_PAGE_SIZE)
        }

    override suspend fun latestSleepSession(lookback: Duration): SleepSession? =
        withContext(Dispatchers.IO) {
            val now = Instant.now()
            val sessions = readSessions(now.minus(lookback), now, pageSize = LATEST_PAGE_SIZE)
            // ascendingOrder = false 时理论上第一条就是最新；再取一次 max 保证不依赖服务端排序。
            sessions.maxByOrNull { it.start }
        }

    // ---------------------------------------------------------------- helpers (非接口，供 UI 用)

    /**
     * READ_SLEEP 的完整权限名。
     *
     * 版本兼容说明：connect-client 1.1.0 的 `SleepSessionRecord` **没有**
     * `READ_PERMISSION` 常量（旧 alpha 版本里有），正确写法是
     * `HealthPermission.getReadPermission(SleepSessionRecord::class)`，
     * 它返回 `android.permission.health.READ_SLEEP`。这里统一封装，UI 不要自己拼字符串。
     */
    fun readSleepPermission(): String = readSleepPermissionInternal()

    /** Health Connect 是否可用（true = 系统 Health Connect 存在且版本足够）。 */
    fun isSdkAvailable(): Boolean =
        runCatching { HealthConnectClient.getSdkStatus(appContext) == SleepMapping.SDK_AVAILABLE }
            .getOrDefault(false)

    /**
     * 是否已授予「后台读取健康数据」权限（Android 14+ 的 HC 权限页里是一个单独开关）。
     *
     * 没授予也不影响 READY 三态与前台刷新，只是常驻服务里的 5 分钟后台校准可能读不到数据。
     * 常量来自 connect-client 1.1.0：`HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND`
     * （manifest 已声明对应权限，不是系统运行时权限弹窗，只能由 Health Connect 权限 UI 授予）。
     */
    suspend fun hasBackgroundReadPermission(): Boolean =
        runCatching { backgroundReadPermission() in grantedPermissions() }.getOrDefault(false)

    /**
     * UI 请求权限时用的集合：以 READ_SLEEP 为主（产品最小权限）。
     * 契约：`PermissionController.createRequestPermissionResultContract()` 的 input 就是这样一个 Set。
     */
    fun requestPermissionSet(): Set<String> = setOf(readSleepPermission())

    /**
     * 若希望在**后台**（常驻监测服务）也能周期读取/校准，把后台读权限一并请求。
     * Android 14+ 的 Health Connect 权限页会额外出现「允许在后台读取」开关；
     * 老系统上 HC 会忽略不支持的权限项。UI 二选一即可，默认建议 [requestPermissionSet]。
     */
    fun requestPermissionSetWithBackground(): Set<String> =
        requestPermissionSet() + backgroundReadPermission()

    /** 清空 client 缓存：权限变更、提供方升级后调用。 */
    fun invalidateClient() {
        clientRef.set(null)
    }

    // ---------------------------------------------------------------- internals

    private suspend fun readSessions(from: Instant, to: Instant, pageSize: Int): List<SleepSession> {
        return try {
            if (!isSdkAvailable()) return emptyList()
            val request = ReadRecordsRequest(
                recordType = SleepSessionRecord::class,
                timeRangeFilter = TimeRangeFilter.between(from, to),
                ascendingOrder = false,
                pageSize = pageSize,
            )
            client().readRecords(request).records.map { it.toAppSession() }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // 未授权会抛 SecurityException；提供方异常/进程重启会抛 RuntimeException。
            // 这里全部吞掉：上层会继续用勿扰做主路径，并在下一次刷新时重试。
            Log.w(TAG, "readSessions($from..$to) failed: ${t.javaClass.simpleName}: ${t.message}")
            clientRef.set(null)
            emptyList()
        }
    }

    private fun client(): HealthConnectClient {
        clientRef.get()?.let { return it }
        val created = HealthConnectClient.getOrCreate(appContext)
        clientRef.compareAndSet(null, created)
        return clientRef.get() ?: created
    }

    companion object {
        private const val TAG = "SleepChimeHealth"

        /** 最近 8 天最多几十条记录，100 页容量足够（Mi Fitness 睡觉频率下必然一页取完）。 */
        private const val RECENT_PAGE_SIZE = 100

        /** 最新一条只需要拿最近几条比较 startTime，10 条足矣。 */
        private const val LATEST_PAGE_SIZE = 10

        /**
         * READ_SLEEP 权限名。1.1.0 起权限常量统一由 [HealthPermission] 提供。
         * 注意不要用 `SleepSessionRecord.READ_PERMISSION`：1.1.0 已移除该常量。
         */
        @JvmStatic
        fun readSleepPermissionInternal(): String =
            HealthPermission.getReadPermission(SleepSessionRecord::class)

        /**
         * Health Connect 的权限请求契约。UI 用法（ui-dev / ui-artisan 参考）：
         *
         * ```kotlin
         * val launcher = rememberLauncherForActivityResult(
         *     HealthConnectRepository.requestPermissionContract()
         * ) { granted: Set<String> ->
         *     repository.refreshHealthConnectAsync()
         * }
         * launcher.launch(setOf(HealthConnectRepository.readSleepPermissionInternal()))
         * ```
         *
         * 注意：`PermissionController.createRequestPermissionResultContract()` 返回的是
         * `ActivityResultContract<Set<String>, Set<String>>`，需要 androidx.activity 的
         * ActivityResult APIs；本仓库已通过 activity-compose 依赖提供。
         */
        @JvmStatic
        fun requestPermissionContract(): ActivityResultContract<Set<String>, Set<String>> =
            PermissionController.createRequestPermissionResultContract()

        /** 未安装 / 需更新 / 需管理权限时的跳转（系统 Health Connect 管理页或 Play 安装页）。 */
        @JvmStatic
        fun manageDataIntent(context: Context): Intent =
            HealthConnectClient.getHealthConnectManageDataIntent(context.applicationContext)

        /**
         * 「后台读取健康数据」权限名（Android 14+ / connect-client 1.1.0 真实常量，勿手拼）。
         * 常驻监测服务每 5 分钟在后台读一次睡眠记录，用于醒来后的闹钟校准；没有它时
         * 后台读可能被拒（SecurityException → 返回空），前台刷新不受影响。
         */
        @JvmStatic
        fun backgroundReadPermission(): String =
            HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND

        /** 日志用的 SDK 状态标签（connect-client 1.1.0 常量值固定：1/2/3）。 */
        private fun sdkStatusLabel(sdkStatus: Int): String = when (sdkStatus) {
            SleepMapping.SDK_UNAVAILABLE -> "SDK_UNAVAILABLE(未安装)"
            SleepMapping.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> "SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED(需更新)"
            SleepMapping.SDK_AVAILABLE -> "SDK_AVAILABLE"
            else -> "SDK_STATUS_UNKNOWN($sdkStatus)"
        }
    }
}

// ---------------------------------------------------------------------- 映射

/**
 * connect-client 的 SleepSessionRecord → 应用内部 SleepSession。
 *
 * 注意：Health Connect 的会话记录 endTime 理论上非空；这里仍按契约允许 null，
 * 以便未来适配「进行中会话」的实现（见类注释）。
 */
private fun SleepSessionRecord.toAppSession(): SleepSession = SleepSession(
    start = startTime,
    end = endTime,
    stages = stages.map { stage ->
        SleepStage(
            type = SleepMapping.stageType(stage.stage),
            start = stage.startTime,
            end = stage.endTime,
        )
    },
    sourceLabel = SleepMapping.sourceLabel(metadata.dataOrigin.packageName),
)
