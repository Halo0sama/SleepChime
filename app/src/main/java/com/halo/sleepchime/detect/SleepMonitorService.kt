package com.halo.sleepchime.detect

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.halo.sleepchime.core.AppGraph
import com.halo.sleepchime.core.AppRepository
import com.halo.sleepchime.core.NotificationCenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 常驻监测前台服务：把实时信号送进状态机，并周期用 Health Connect 校准。
 *
 * 职责：
 * 1. 前台服务（specialUse，见 AndroidManifest 的 PROPERTY_SPECIAL_USE_FGS_SUBTYPE 说明），
 *    低打扰常驻通知保证进程在后台存活，信号一出现就能收到回调；
 * 2. [DndWatcher]：系统勿扰翻转 → `AppRepository.onDndChanged(active, at)`（**主通道**，
 *    用户已开启「检测到入睡自动开勿扰」）；
 * 4. 启动时用当前勿扰状态 report 一次，避免服务在勿扰已开启后才被拉起而错过信号；
 * 5. 每 5 分钟 `repository.refreshHealthConnect()`：Mi Fitness 醒来后写入的手环记录
 *    到这时被读到 → 触发闹钟校准（详见 [com.halo.sleepchime.data.HealthConnectRepository]）；
 * 6. 同步刷新常驻通知文案（待命 / 已入睡 · 预计 X 响铃）。
 *
 * 进程/异常兜底：本服务可能被 BootReceiver 在冷进程拉起，此时 AppRepository 的
 * DataStore 恢复是异步的，因此会防御性调用幂等的 `repository.start()`；
 * startForeground 在 5 秒硬限制内最先执行，任何异常都不会让进程崩溃（失败则 stopSelf，
 * 由用户再次打开 App / 下次开机重试）。
 */
class SleepMonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var dndWatcher: DndWatcher? = null

    @Volatile
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        val repository = AppGraph.init(this)

        // ① 5 秒内必须 startForeground —— 最先做，且任何异常都不能崩。
        startForegroundSafely(repository)

        // ② 本服务可能在冷进程被拉起：start() 幂等，确保设置/运行态/权限都已加载。
        runCatching { repository.start() }
            .onFailure { Log.w(TAG, "repository.start() failed", it) }
        repository.setMonitorRunning(true)

        // ③ 勿扰监听（实时主通道）。
        val dnd = DndWatcher(this) { active, at ->
            runCatching { AppGraph.repository.onDndChanged(active, at) }
                .onFailure { Log.w(TAG, "onDndChanged failed", it) }
        }
        dndWatcher = dnd
        runCatching { dnd.start() }
            .onFailure { Log.w(TAG, "DndWatcher.start failed", it) }
        runCatching { repository.reportCurrentDnd(dnd.isDndOn()) }
            .onFailure { Log.w(TAG, "reportCurrentDnd failed", it) }

        // ⑤ 周期校准 + 通知刷新
        scope.launch { calibrationLoop(repository) }
        scope.launch { notificationLoop(repository) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repository = AppGraph.repository
        runCatching { repository.setMonitorRunning(true) }
        // 重新同步一次当前勿扰状态：服务被 startForegroundService 重复拉起时，
        // 可能正好发生在勿扰状态切换之后。
        dndWatcher?.let { observer ->
            runCatching { repository.reportCurrentDnd(observer.isDndOn()) }
                .onFailure { Log.w(TAG, "reportCurrentDnd failed", it) }
        }
        refreshMonitorNotification(repository)
        return START_STICKY
    }

    override fun onDestroy() {
        dndWatcher?.let { runCatching { it.stop() } }
        dndWatcher = null
        scope.cancel()
        runCatching { AppGraph.repository.setMonitorRunning(false) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- signals

    // ---------------------------------------------------------------- internals

    private fun startForegroundSafely(repository: AppRepository) {
        val notification = runCatching {
            AppGraph.notificationCenter.monitorNotification(repository.state.value)
        }.getOrElse { t ->
            Log.e(TAG, "build monitor notification failed", t)
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NotificationCenter.ID_MONITOR,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NotificationCenter.ID_MONITOR, notification)
            }
            foregroundStarted = true
        } catch (t: Throwable) {
            // 典型原因：Android 12+ 后台启动限制（ForegroundServiceStartNotAllowedException）、
            // Android 14+ manifest 缺失 FGS type/权限、厂商限制。无法前台化就退出，
            // 避免 5 秒后 ANR/崩溃；勿扰信号会在下次 App 打开/开机时恢复。
            Log.e(TAG, "startForeground failed: ${t.javaClass.simpleName}: ${t.message}", t)
            runCatching { stopSelf() }
        }
    }

    private suspend fun calibrationLoop(repository: AppRepository) {
        while (true) {
            delay(HEALTH_REFRESH_INTERVAL_MS)
            if (!foregroundStarted) return
            try {
                repository.refreshHealthConnect()
            } catch (t: Throwable) {
                // refreshHealthConnect 内部已兜底；这里再保护一层，绝不让循环退出/服务崩。
                Log.w(TAG, "periodic refreshHealthConnect failed", t)
            }
            refreshMonitorNotification(repository)
        }
    }

    private suspend fun notificationLoop(repository: AppRepository) {
        repository.state
            .distinctUntilChanged { old, new ->
                old.phase == new.phase &&
                    old.plan?.ringAt == new.plan?.ringAt &&
                    old.plan?.calibrated == new.plan?.calibrated &&
                    old.dndActive == new.dndActive &&
                    old.permissions.dndAccess == new.permissions.dndAccess
            }
            .collect {
                refreshMonitorNotification(repository)
            }
    }

    private fun refreshMonitorNotification(repository: AppRepository) {
        if (!foregroundStarted) return
        val notification = runCatching {
            AppGraph.notificationCenter.monitorNotification(repository.state.value)
        }.getOrNull() ?: return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NotificationCenter.ID_MONITOR, notification) }
            .onFailure { Log.w(TAG, "update monitor notification failed", it) }
    }

    companion object {
        private const val TAG = "SleepChimeMonitor"

        /** 手环记录通常醒来后才出现，5 分钟一次的校准轮询足够实时。 */
        private const val HEALTH_REFRESH_INTERVAL_MS = 5 * 60 * 1000L

        /** 启动常驻监测。任何启动失败都不抛给调用方（例如 Android 12+ 后台限制）。 */
        @JvmStatic
        fun start(context: Context) {
            val intent = Intent(context.applicationContext, SleepMonitorService::class.java)
            runCatching { context.applicationContext.startForegroundService(intent) }
                .onFailure { Log.w(TAG, "startForegroundService failed", it) }
        }

        /** 停止常驻监测（用户关闭「全天监测」/ 退出时调用）。 */
        @JvmStatic
        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, SleepMonitorService::class.java)
            runCatching { context.applicationContext.stopService(intent) }
                .onFailure { Log.w(TAG, "stopService failed", it) }
        }
    }
}
