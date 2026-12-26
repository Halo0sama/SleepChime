package com.halo.sleepchime.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.Instant

/**
 * 睡前提醒广播接收器（manifest 注册，exported=false，仅接收本 App 显式 PendingIntent）。
 *
 * 处理三类 action（常量在 [BedtimeReminderScheduler] companion）：
 * - [BedtimeReminderScheduler.ACTION_REMIND]：闹钟到点 → 展示提醒通知，并自动排次日提醒
 *   （用户不打开 App 也能每天收到提醒）；
 * - [BedtimeReminderScheduler.ACTION_DISMISS]：通知「知道了」→ 移除通知；
 * - [BedtimeReminderScheduler.ACTION_SNOOZE]：通知「推迟 30 分钟」→ 取消通知、排一个
 *   独立的 snooze 闹钟，同时保留/补排次日提醒。
 *
 * 全部逻辑 runCatching 包裹，任何异常只记日志、不崩溃（闹钟/通知失败不影响主流程）。
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        runCatching {
            when (action) {
                BedtimeReminderScheduler.ACTION_REMIND -> handleRemind(context, intent)
                BedtimeReminderScheduler.ACTION_DISMISS -> {
                    BedtimeReminderNotifications.cancel(context)
                    Log.d(TAG, "睡前提醒：用户知道了")
                }

                BedtimeReminderScheduler.ACTION_SNOOZE -> handleSnooze(context, intent)
                else -> Log.w(TAG, "未知 action=$action")
            }
        }.onFailure { Log.w(TAG, "处理睡前提醒广播失败 action=$action", it) }
    }

    private fun handleRemind(context: Context, intent: Intent) {
        val plan = ReminderPlanCodec.read(intent) ?: run {
            Log.w(TAG, "提醒触发但计划数据缺失，忽略")
            return
        }
        val scheduler = BedtimeReminderScheduler(context)
        BedtimeReminderNotifications.show(context, plan)
        // 自动排次日（幂等；App 打开后 AppRepository 会以最新推荐重算覆盖）
        scheduler.scheduleTomorrow(plan)
    }

    private fun handleSnooze(context: Context, intent: Intent) {
        BedtimeReminderNotifications.cancel(context)
        val plan = ReminderPlanCodec.read(intent) ?: run {
            Log.w(TAG, "推迟请求缺少计划数据，忽略")
            return
        }
        val scheduler = BedtimeReminderScheduler(context)
        scheduler.scheduleSnooze(plan, BedtimeReminderScheduler.DEFAULT_SNOOZE_MINUTES)
        // 推迟后仍保证次日有提醒
        scheduler.scheduleTomorrow(plan.copy(remindAt = Instant.now()))
    }

    private companion object {
        private const val TAG = "SleepChimeReminder"
    }
}
