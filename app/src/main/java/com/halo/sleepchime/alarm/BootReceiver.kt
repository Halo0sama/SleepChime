package com.halo.sleepchime.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.halo.sleepchime.core.AppGraph
import com.halo.sleepchime.core.model.Phase
import com.halo.sleepchime.detect.SleepMonitorService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 开机 / 应用更新 / 时间变化后恢复：
 * 1. 把持久化的闹钟计划重新交给 AlarmManager（setAlarmClock 在重启后不会自动恢复）；
 * 2. 重新拉起常驻监测前台服务（勿扰监听 + 周期校准）。
 *
 * 冷进程注意：本 Receiver 常在进程刚创建时执行，AppRepository.start() 从 DataStore
 * 恢复是异步的，所以用 `goAsync()` + [AlarmRecovery.awaitRestoredState] 等待状态恢复，
 * 再做重排；`start()` 内部也会在加载完成后自行重新注册闹钟，这里调用 rescheduleAlarm
 * 是双保险（幂等）。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            -> Unit

            else -> {
                Log.d(TAG, "忽略 action=${intent.action}")
                return
            }
        }
        Log.i(TAG, "收到 ${intent.action}，开始恢复闹钟与监测")

        val repository = AppGraph.init(context)
        runCatching { repository.start() }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val state = AlarmRecovery.awaitRestoredState(repository)
                runCatching { repository.rescheduleAlarm() }
                    .onFailure { Log.w(TAG, "rescheduleAlarm failed", it) }

                val shouldMonitor = state.settings.onboarded || state.phase != Phase.IDLE
                if (shouldMonitor) {
                    SleepMonitorService.start(context)
                    Log.i(TAG, "已恢复常驻监测（phase=${state.phase} onboarded=${state.settings.onboarded}）")
                } else {
                    Log.i(TAG, "用户尚未完成引导，不启动常驻监测")
                }
            } catch (t: Throwable) {
                Log.e(TAG, "恢复失败: ${t.javaClass.simpleName}: ${t.message}", t)
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    private companion object {
        private const val TAG = "SleepChimeBoot"
    }
}
