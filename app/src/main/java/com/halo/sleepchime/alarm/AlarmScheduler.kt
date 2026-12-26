package com.halo.sleepchime.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.halo.sleepchime.core.gateway.AlarmGateway
import com.halo.sleepchime.core.model.AlarmPlan
import java.time.Instant

/**
 * 系统闹钟调度：用 [AlarmManager.setAlarmClock] 把「入睡 + 7h/1h」落到系统闹钟。
 *
 * 为什么是 `setAlarmClock` 而不是 `setExactAndAllowWhileIdle`：
 * - 它是 Android 里**最高优先级**的精确闹钟，Doze/省电模式下也准时触发；
 * - 会出现在系统状态栏/锁屏的「下一个闹钟」里（用户信任感，也是验收证据）；
 * - 配合 `AlarmClockInfo.showIntent` 可以在锁屏上拉起全屏响铃页。
 *
 * 降级策略（保证「尽最大努力」而不是直接失败）：
 * - `canScheduleExactAlarms() == false`（用户关了精确闹钟权限，且 Android 13+ 未用
 *   `USE_EXACT_ALARM` 自动授予）→ 改用 `setAndAllowWhileIdle`（可能被 Doze 延迟，
 *   但不至于完全没有闹钟），并打印 warning 供 debug 排查。
 * - `setAlarmClock` 抛 `SecurityException`（厂商 ROM 的权限模型差异）→ 同样降级。
 *
 * PendingIntent 契约（与 [AlarmReceiver] 对齐，cancel 必须匹配）：
 * - 显式 Component：`.alarm.AlarmReceiver`；
 * - 固定 action [ACTION_ALARM_FIRE] 与固定 requestCode；
 * - 不携带数据（闹钟信息在 AppRepository 持久化的 plan 里）。
 */
class AlarmScheduler(context: Context) : AlarmGateway {

    private val appContext = context.applicationContext
    private val alarmManager: AlarmManager? = appContext.getSystemService(AlarmManager::class.java)

    /** 记录“我们”最后一次交给系统的触发时刻（秒级毫秒）。用于 [scheduledAt] 与调试。 */
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // 去重：repository.start() 恢复持久化计划与 BootReceiver.rescheduleAlarm() 可能在
    // 毫秒级内用同一 triggerAt 调用 schedule() 两次（QA P2④）。窗口期内同参数重复调用
    // 直接短路；校准/稍后提醒/重新触发都会改变 triggerAt 或精确性，不会被误跳过。
    @Volatile
    private var lastScheduledTriggerAt = Long.MIN_VALUE

    @Volatile
    private var lastScheduledElapsedMs = Long.MIN_VALUE

    @Volatile
    private var lastScheduledExact = false

    // ---------------------------------------------------------------- AlarmGateway

    override fun schedule(plan: AlarmPlan) {
        val am = alarmManager ?: run {
            Log.e(TAG, "AlarmManager 不可用，闹钟未设置")
            return
        }
        val triggerAtMillis = plan.ringAt.toEpochMilli()
        if (triggerAtMillis <= System.currentTimeMillis()) {
            // 过去的时间系统会立即触发；这是异常路径（重排/校准竞态），直接取消避免误响。
            Log.w(TAG, "schedule: ringAt 已过去（${plan.ringAt}），取消闹钟")
            cancel()
            return
        }
        val exact = canScheduleExactAlarms()
        val nowElapsed = SystemClock.elapsedRealtime()
        if (triggerAtMillis == lastScheduledTriggerAt &&
            lastScheduledElapsedMs != Long.MIN_VALUE &&
            nowElapsed - lastScheduledElapsedMs in 0L..DUPLICATE_WINDOW_MS &&
            exact == lastScheduledExact
        ) {
            Log.d(
                TAG,
                "schedule: 相同计划已在 ${nowElapsed - lastScheduledElapsedMs}ms 前设置过，跳过重复调用" +
                    "（ringAt=${plan.ringAt}）",
            )
            return
        }

        val operation = operationPendingIntent()
        val showIntent = showPendingIntent()
        val alarmClockInfo = AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent)

        if (exact) {
            try {
                am.setAlarmClock(alarmClockInfo, operation)
                storeScheduledAt(triggerAtMillis)
                rememberScheduled(triggerAtMillis, exact = true)
                Log.i(
                    TAG,
                    "setAlarmClock ringAt=${plan.ringAt} target=${plan.targetMinutes}min " +
                        "kind=${plan.kind} source=${plan.source} calibrated=${plan.calibrated}",
                )
                return
            } catch (t: Throwable) {
                // Android 12+ 无精确闹钟权限时这里是 SecurityException；部分 ROM 还可能
                // 因厂商策略抛其他异常。统一降级，不能让调用方 crash（状态机还要继续跑）。
                Log.w(TAG, "setAlarmClock failed（${t.javaClass.simpleName}: ${t.message}），降级 setAndAllowWhileIdle")
            }
        } else {
            Log.w(
                TAG,
                "canScheduleExactAlarms()=false：精确闹钟权限未授予，" +
                    "降级 setAndAllowWhileIdle（可能被 Doze 延迟；用 Shizuku 一键授权可修复）",
            )
        }

        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, operation)
            storeScheduledAt(triggerAtMillis)
            rememberScheduled(triggerAtMillis, exact = false)
            Log.i(TAG, "setAndAllowWhileIdle ringAt=${plan.ringAt}")
        } catch (t: Throwable) {
            Log.e(TAG, "schedule failed: ${t.javaClass.simpleName}: ${t.message}", t)
            clearStoredScheduledAt()
        }
    }

    override fun cancel() {
        val am = alarmManager
        if (am == null) {
            clearStoredScheduledAt()
            return
        }
        // 先用相同 requestCode/action/Component 取回同一个 PendingIntent 再取消。
        val operation = operationPendingIntent()
        runCatching { am.cancel(operation) }
            .onFailure { Log.w(TAG, "AlarmManager.cancel failed", it) }
        runCatching { operation.cancel() }
        clearStoredScheduledAt()
        forgetScheduled()
        Log.i(TAG, "alarm cancelled")
    }

    override fun scheduledAt(): Instant? {
        // 自己记录的值最可靠：AlarmManager.nextAlarmClock 是**全局**的下一个闹钟，
        // 可能是系统时钟/其他闹钟 App 的，不能直接当成我们的。
        val stored = prefs.getLong(KEY_TRIGGER_AT, -1L)
        if (stored > 0L) return Instant.ofEpochMilli(stored)
        return runCatching { alarmManager?.nextAlarmClock?.triggerTime }
            .getOrNull()
            ?.takeIf { it > 0L }
            ?.let { Instant.ofEpochMilli(it) }
    }

    // ---------------------------------------------------------------- extras

    /** 能否调度精确闹钟（API 31+ 受 appop 控制；低版本始终可以）。 */
    fun canScheduleExactAlarms(): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager?.canScheduleExactAlarms() == true
        } else {
            true
        }
    } catch (t: Throwable) {
        Log.w(TAG, "canScheduleExactAlarms failed", t)
        false
    }

    /** 查询系统里下一个闹钟（全局；仅调试/诊断用，业务请用 [scheduledAt]）。 */
    fun systemNextAlarmClock(): Instant? =
        runCatching { alarmManager?.nextAlarmClock?.triggerTime }
            .getOrNull()
            ?.takeIf { it > 0L }
            ?.let { Instant.ofEpochMilli(it) }

    // ---------------------------------------------------------------- internals

    /**
     * 闹钟到点广播的 PendingIntent。必须在 cancel 时构造出**完全一致**的实例，
     * 所以 requestCode/action/flags 全部集中在 companion 里。
     */
    private fun operationPendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        appContext,
        RC_OPERATION,
        Intent(appContext, AlarmReceiver::class.java).setAction(ACTION_ALARM_FIRE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** 锁屏/下拉「下一个闹钟」点击后展示的界面（全屏响铃页）。 */
    private fun showPendingIntent(): PendingIntent = PendingIntent.getActivity(
        appContext,
        RC_SHOW,
        Intent(appContext, RingActivity::class.java)
            .setAction(ACTION_SHOW_RING)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun rememberScheduled(triggerAtMillis: Long, exact: Boolean) {
        lastScheduledTriggerAt = triggerAtMillis
        lastScheduledElapsedMs = SystemClock.elapsedRealtime()
        lastScheduledExact = exact
    }

    private fun forgetScheduled() {
        lastScheduledTriggerAt = Long.MIN_VALUE
        lastScheduledElapsedMs = Long.MIN_VALUE
    }

    private fun storeScheduledAt(triggerAtMillis: Long) {
        prefs.edit().putLong(KEY_TRIGGER_AT, triggerAtMillis).apply()
    }

    private fun clearStoredScheduledAt() {
        prefs.edit().remove(KEY_TRIGGER_AT).apply()
    }

    companion object {
        private const val TAG = "SleepChimeAlarm"

        /** 闹钟到点广播的 action（AlarmReceiver 只认这个，防止误触其他广播）。 */
        const val ACTION_ALARM_FIRE = "com.halo.sleepchime.action.ALARM_FIRE"

        /** showIntent 的 action（仅用于 PendingIntent 身份稳定）。 */
        const val ACTION_SHOW_RING = "com.halo.sleepchime.action.SHOW_RING"

        private const val RC_OPERATION = 3001
        private const val RC_SHOW = 3002

        /** 同一计划重复 schedule() 的幂等窗口（毫秒）。 */
        private const val DUPLICATE_WINDOW_MS = 2_000L

        private const val PREFS_NAME = "alarm_scheduler"
        private const val KEY_TRIGGER_AT = "scheduled_trigger_at"
    }
}
