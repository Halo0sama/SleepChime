package com.halo.sleepchime.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.halo.sleepchime.core.gateway.ReminderGateway
import com.halo.sleepchime.core.model.ReminderPlan
import java.time.Instant
import java.time.ZoneId

/**
 * 睡前提醒调度器：AlarmManager 精确提醒 + 通知 + 接收器（最小 Android 依赖）。
 *
 * 行为（契约见 [ReminderGateway]）：
 * - [scheduleNext]：先取消旧提醒，再按 [ReminderTimeCalculator.calculateNextReminder]
 *   计算下一次（已过则顺延次日），用 `setExactAndAllowWhileIdle` 精确调度；
 *   无精确闹钟权限/厂商异常时降级 `setAndAllowWhileIdle`；全流程 runCatching 不崩。
 * - [cancel]：取消闹钟 + 移除通知。
 * - [showNow]：立即展示一次提醒（调试/演示入口）。
 *
 * 通知按钮：
 * - 「知道了」→ [ReminderReceiver] 处理 ACTION_DISMISS（仅取消通知）；
 * - 「推迟 30 分钟」→ ACTION_SNOOZE：用独立 requestCode 的 snooze 闹钟，同时安排次日提醒。
 *
 * manifest 依赖：`<receiver android:name=".reminder.ReminderReceiver" android:exported="false" />`
 * （显式 PendingIntent，无 intent-filter；权限复用已有精确闹钟/通知权限）。
 */
class BedtimeReminderScheduler(
    context: Context,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ReminderGateway {

    private val appContext = context.applicationContext
    private val alarmManager: AlarmManager? = appContext.getSystemService(AlarmManager::class.java)

    // ---------------------------------------------------------------- ReminderGateway

    override fun scheduleNext(plan: ReminderPlan?): ReminderPlan? = runCatching {
        cancelAlarmsInternal()
        if (plan == null) {
            BedtimeReminderNotifications.cancel(appContext)
            return@runCatching null
        }
        val next = ReminderTimeCalculator.calculateNextReminder(
            now = Instant.now(),
            recommendedBedtime = plan.recommendedBedtime,
            targetWake = plan.targetWake,
            leadMinutes = plan.leadMinutes,
            zone = zone,
            title = plan.title,
            body = plan.body,
        ) ?: return@runCatching null
        scheduleAlarm(next.remindAt, daily = true, plan = next)
        Log.i(TAG, "下一次睡前提醒 ${next.remindAt}（提前 ${next.leadMinutes} 分钟）")
        next
    }.getOrNull()

    override fun cancel() {
        runCatching {
            cancelAlarmsInternal()
            BedtimeReminderNotifications.cancel(appContext)
        }
    }

    override fun showNow(plan: ReminderPlan) {
        runCatching { BedtimeReminderNotifications.show(appContext, plan) }
    }

    // ---------------------------------------------------------------- extras（供 receiver 用）

    /**
     * 按绝对时间调度（「推迟 30 分钟」用；不重算推荐时间）。
     * @return 实际生效的 plan；失败/时间已过返回 null。
     */
    fun scheduleSnooze(plan: ReminderPlan, minutes: Int = DEFAULT_SNOOZE_MINUTES): ReminderPlan? = runCatching {
        val remindAt = ReminderTimeCalculator.snoozeFrom(Instant.now(), minutes)
        val snoozed = plan.copy(remindAt = remindAt, title = plan.title, body = plan.body)
        scheduleAlarm(remindAt, daily = false, plan = snoozed)
        Log.i(TAG, "推迟 $minutes 分钟后提醒：$remindAt")
        snoozed
    }.getOrNull()

    /** 到点后的「自动排次日」：避免用户不开 App 时次日没有提醒。 */
    fun scheduleTomorrow(plan: ReminderPlan): ReminderPlan? = runCatching {
        val next = ReminderTimeCalculator.calculateNextReminder(
            now = Instant.now(),
            recommendedBedtime = plan.recommendedBedtime,
            targetWake = plan.targetWake,
            leadMinutes = plan.leadMinutes,
            zone = zone,
            title = plan.title,
            body = plan.body,
        ) ?: return@runCatching null
        // calculateNextReminder 对已过的提醒会顺延到次日，正好复用
        scheduleAlarm(next.remindAt, daily = true, plan = next)
        next
    }.getOrNull()

    // ---------------------------------------------------------------- internals

    private fun scheduleAlarm(triggerAt: Instant, daily: Boolean, plan: ReminderPlan) {
        val manager = alarmManager ?: run {
            Log.w(TAG, "AlarmManager 不可用，提醒未设置")
            return
        }
        val triggerMillis = triggerAt.toEpochMilli()
        if (triggerMillis <= System.currentTimeMillis()) {
            Log.w(TAG, "提醒时间已过去（$triggerAt），跳过")
            return
        }
        val operation = reminderPendingIntent(plan, daily)
        val exact = canScheduleExactAlarms(manager)
        val first = runCatching {
            if (exact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, operation)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, operation)
            }
        }
        first.onFailure { Log.w(TAG, "精确提醒设置失败，降级 setAndAllowWhileIdle", it) }
        if (first.isFailure) {
            runCatching {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, operation)
            }.onFailure { Log.e(TAG, "睡前提醒调度失败", it) }
        }
    }

    private fun cancelAlarmsInternal() {
        for (operation in listOf(
            reminderPendingIntent(null, daily = true),
            reminderPendingIntent(null, daily = false),
        )) {
            runCatching { alarmManager?.cancel(operation) }
            runCatching { operation.cancel() }
        }
    }

    /**
     * 每日提醒与 snooze 使用不同 requestCode，避免按钮点「推迟」时把次日提醒覆盖掉。
     */
    private fun reminderPendingIntent(plan: ReminderPlan?, daily: Boolean): PendingIntent {
        val intent = Intent(appContext, ReminderReceiver::class.java).setAction(ACTION_REMIND)
        if (plan != null) ReminderPlanCodec.write(intent, plan)
        return PendingIntent.getBroadcast(
            appContext,
            if (daily) RC_DAILY_REMIND else RC_SNOOZE_REMIND,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun canScheduleExactAlarms(manager: AlarmManager): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.canScheduleExactAlarms()
        } else {
            true
        }
    } catch (t: Throwable) {
        Log.w(TAG, "canScheduleExactAlarms failed", t)
        false
    }

    companion object {
        private const val TAG = "SleepChimeReminder"

        /** 闹钟到点 → ReminderReceiver 展示通知。 */
        const val ACTION_REMIND = "com.halo.sleepchime.action.BEDTIME_REMINDER"

        /** 通知「知道了」：只移除通知。 */
        const val ACTION_DISMISS = "com.halo.sleepchime.action.BEDTIME_REMINDER_DISMISS"

        /** 通知「推迟 30 分钟」。 */
        const val ACTION_SNOOZE = "com.halo.sleepchime.action.BEDTIME_REMINDER_SNOOZE"

        const val DEFAULT_SNOOZE_MINUTES = 30

        private const val RC_DAILY_REMIND = 5001
        private const val RC_SNOOZE_REMIND = 5002
    }
}
