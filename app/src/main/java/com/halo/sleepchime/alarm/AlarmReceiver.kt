package com.halo.sleepchime.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.halo.sleepchime.core.AppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 闹钟到点回调（由 [AlarmScheduler] 的 setAlarmClock PendingIntent 触发）。
 *
 * 链路：`AlarmManager` → [AlarmReceiver] → `AppRepository.onAlarmRinging()`（状态机进入
 * RINGING + 发高优先级全屏通知）→ [AlarmRingService]（前台服务，保证熄屏/后台持续响铃）
 * → 尝试直接拉起 [RingActivity]（后台启动可能被 Android 14+ 限制，失败由全屏通知兜底）。
 *
 * 冷进程注意：进程可能刚被 AlarmManager 拉起，持久化计划还没加载完，因此用
 * [AlarmRecovery.awaitRestoredPlan] 等待恢复后再响铃（见该文件注释）。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // 只处理自己的闹钟 action（PendingIntent 显式 Component + 固定 action）。
        val action = intent.action
        if (action != null && action != AlarmScheduler.ACTION_ALARM_FIRE) {
            Log.w(TAG, "忽略未知 action 的闹钟广播: $action")
            return
        }
        val repository = AppGraph.init(context)
        // 幂等：冷进程里确保设置/运行态开始加载。
        runCatching { repository.start() }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val plan = AlarmRecovery.awaitRestoredPlan(repository)
                if (plan == null) {
                    // 计划确实不存在（已被取消/状态丢失）：宁可不响，也不能半夜误响。
                    Log.w(TAG, "闹钟触发但恢复不到计划，忽略本次响铃")
                    return@launch
                }
                repository.onAlarmRinging()

                // 响铃前台服务：系统闹钟回调带临时前台服务豁免，通常允许启动。
                runCatching { AlarmRingService.start(context) }
                    .onFailure { Log.e(TAG, "启动 AlarmRingService 失败", it) }

                // 全屏响铃页：锁屏可直接显示。Android 14+ 对后台启动 Activity 有限制，
                // 失败没关系——全屏通知（NotificationCenter.ringNotification 的
                // fullScreenIntent）是主路径。
                runCatching {
                    context.startActivity(
                        Intent(context, RingActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                    )
                }.onFailure { Log.w(TAG, "后台启动 RingActivity 被系统限制，交给全屏通知", it) }
            } catch (t: Throwable) {
                Log.e(TAG, "处理闹钟广播失败: ${t.javaClass.simpleName}: ${t.message}", t)
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    private companion object {
        private const val TAG = "SleepChimeAlarm"
    }
}
