package com.halo.sleepchime.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.halo.sleepchime.MainActivity
import com.halo.sleepchime.alarm.RingActivity
import com.halo.sleepchime.core.model.AlarmPlan
import com.halo.sleepchime.core.model.SleepKind

/**
 * 所有通知的唯一出口：常驻监测、入睡确认、闹钟全屏通知、事件提示。
 * 频道在 Application 启动时创建。
 */
class NotificationCenter(private val context: Context) {

    private val nm = context.getSystemService(NotificationManager::class.java)

    fun createChannels() {
        val monitor = NotificationChannel(
            CHANNEL_MONITOR,
            "睡眠监测",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "常驻的轻量监测服务提示，无声音不打扰"
            setShowBadge(false)
        }
        val events = NotificationChannel(
            CHANNEL_EVENTS,
            "睡眠事件",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "检测到入睡、校准、早醒取消等提示"
        }
        val alarm = NotificationChannel(
            CHANNEL_ALARM,
            "睡眠闹钟",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "睡够时长后的响铃"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannels(listOf(monitor, events, alarm))
        ensureBypassAlarmChannel()
    }

    /**
     * 勿扰中也要能全屏叫醒：只有拿到勿扰访问权（DND access）的应用才能给
     * 通知频道 setBypassDnd(true)。频道一旦创建不可再改 bypass 属性，所以
     * 单独建一个"穿透"频道，只在拿到权限后创建。
     */
    fun ensureBypassAlarmChannel() {
        if (!nm.isNotificationPolicyAccessGranted) return
        if (nm.getNotificationChannel(CHANNEL_ALARM_BYPASS) != null) return
        val bypass = NotificationChannel(
            CHANNEL_ALARM_BYPASS,
            "睡眠闹钟（穿透勿扰）",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "勿扰模式下也能全屏叫醒的闹钟通知"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
        }
        runCatching { nm.createNotificationChannel(bypass) }
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        RC_CONTENT,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun actionIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(context, NotificationActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** 前台监测服务的常驻通知。 */
    fun monitorNotification(state: com.halo.sleepchime.core.model.AppUiState): Notification {
        val plan = state.plan
        val text = when {
            plan != null -> "已入睡 · 预计 ${formatClock(plan.ringAt)} 响铃"
            state.permissions.dndAccess -> "待命中，检测到入睡会自动设闹钟"
            else -> "待命中 · 还缺少勿扰访问权限"
        }
        return NotificationCompat.Builder(context, CHANNEL_MONITOR)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("眠钟守护中")
            .setContentText(text)
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /** 检测到入睡后的一次性确认通知，带「取消闹钟 / 我醒了」。 */
    fun postSleepDetected(plan: AlarmPlan) {
        val title = if (plan.kind == SleepKind.NIGHT) "检测到入睡 · 夜间模式" else "检测到小睡 · 白天模式"
        val text = "将在 ${formatClock(plan.ringAt)} 叫醒你（${formatDuration(plan.targetMinutes)}）" +
            if (plan.calibrated) " · 已按手环校准" else ""
        val notification = NotificationCompat.Builder(context, CHANNEL_EVENTS)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent())
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .addAction(0, "取消闹钟", actionIntent(Actions.CANCEL_ALARM, RC_ACTION_CANCEL))
            .addAction(0, "我醒了", actionIntent(Actions.MANUAL_WAKE, RC_ACTION_WAKE))
            .build()
        nm.notify(ID_SLEEP_DETECTED, notification)
    }

    fun cancelSleepDetected() = nm.cancel(ID_SLEEP_DETECTED)

    /**
     * 早醒提醒（默认不自动取消闹钟时的安全策略）：如果用户其实已经醒来，
     * 给一条可一键取消的通知，避免"已经起床却还被响铃"。
     */
    fun postEarlyWakeNotice(plan: AlarmPlan) {
        val text = "如果你已经醒来，点此取消；否则闹钟仍将在 ${formatClock(plan.ringAt)} 响铃"
        val notification = NotificationCompat.Builder(context, CHANNEL_EVENTS)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("检测到你已醒来？")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent())
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .addAction(0, "取消闹钟", actionIntent(Actions.CANCEL_ALARM, RC_ACTION_CANCEL))
            .build()
        nm.notify(ID_EARLY_WAKE, notification)
    }

    fun cancelEarlyWakeNotice() = nm.cancel(ID_EARLY_WAKE)

    /**
     * 计划变更（手环校准把响铃提前等）后刷新**已经存在**的早醒提醒文案；
     * 若当前没有早醒提醒则什么都不做，避免在用户熟睡时凭空冒出一条“已醒来？”。
     */
    fun refreshEarlyWakeNotice(plan: AlarmPlan) {
        val active = runCatching { nm.activeNotifications.any { it.id == ID_EARLY_WAKE } }
            .getOrDefault(false)
        if (active) postEarlyWakeNotice(plan)
    }

    /** 响铃通知：带全屏 Intent，锁屏也能直接弹出响铃界面；有勿扰访问权时走穿透频道。 */
    fun ringNotification(plan: AlarmPlan): Notification {
        ensureBypassAlarmChannel()
        val bypassExists = nm.getNotificationChannel(CHANNEL_ALARM_BYPASS)?.canBypassDnd() == true
        val channelId = if (bypassExists) CHANNEL_ALARM_BYPASS else CHANNEL_ALARM
        val fullScreen = PendingIntent.getActivity(
            context,
            RC_RING,
            Intent(context, RingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = if (plan.kind == SleepKind.NIGHT) "该起床啦" else "小睡结束"
        // 演示模式下计划只有几十秒，用 targetMinutes（7 小时）当“已睡”时长会与响铃页
        // 矛盾；真实计划 duration == targetMinutes，稍后提醒会 > target。
        // 不足 1 分钟的演示（如 30s）durationMinutes 会截断成 0，这里向上取整为 1 分钟，
        // 避免回退到 targetMinutes 又显示“7 小时”。
        val shownMinutes = plan.durationMinutes.toInt().coerceAtLeast(1)
            .takeIf { it < plan.targetMinutes } ?: plan.targetMinutes
        val text = "已睡 ${formatDuration(shownMinutes)} · ${formatClock(plan.ringAt)}"
        return NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(fullScreen)
            .setFullScreenIntent(fullScreen, true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .addAction(0, "稍后 ${plan.snoozeMinutes.coerceAtLeast(10)} 分钟", actionIntent(Actions.SNOOZE, RC_ACTION_SNOOZE))
            .addAction(0, "起床", actionIntent(Actions.DISMISS, RC_ACTION_DISMISS))
            .build()
    }

    fun postRing(plan: AlarmPlan) = nm.notify(ID_ALARM, ringNotification(plan))

    fun cancelRing() = nm.cancel(ID_ALARM)

    fun cancelAllDiscardable() {
        nm.cancel(ID_SLEEP_DETECTED)
        nm.cancel(ID_EARLY_WAKE)
        nm.cancel(ID_EVENT)
    }

    /** 轻量事件提示（取消、校准、权限修复等）。 */
    fun postEvent(title: String, text: String? = null) {
        val builder = NotificationCompat.Builder(context, CHANNEL_EVENTS)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentIntent(contentIntent())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        if (!text.isNullOrBlank()) {
            builder.setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
        }
        nm.notify(ID_EVENT, builder.build())
    }

    fun cancelAll() {
        nm.cancel(ID_SLEEP_DETECTED)
        nm.cancel(ID_ALARM)
        nm.cancel(ID_EVENT)
    }

    private fun formatClock(instant: java.time.Instant): String {
        val local = instant.atZone(java.time.ZoneId.systemDefault())
        return String.format("%02d:%02d", local.hour, local.minute)
    }

    private fun formatDuration(minutes: Int): String = AlarmMath.formatMinutes(minutes)

    companion object {
        const val CHANNEL_MONITOR = "monitor"
        const val CHANNEL_EVENTS = "events"
        const val CHANNEL_ALARM = "alarm"
        const val CHANNEL_ALARM_BYPASS = "alarm_bypass"

        const val ID_MONITOR = 1001
        const val ID_SLEEP_DETECTED = 1002
        const val ID_ALARM = 1003
        const val ID_EVENT = 1004
        const val ID_EARLY_WAKE = 1005

        private const val RC_CONTENT = 2001
        private const val RC_RING = 2002
        private const val RC_ACTION_CANCEL = 2011
        private const val RC_ACTION_WAKE = 2012
        private const val RC_ACTION_SNOOZE = 2013
        private const val RC_ACTION_DISMISS = 2014
    }
}

/** 通知 / 快捷操作的统一动作常量。 */
object Actions {
    const val MANUAL_SLEEP = "com.halo.sleepchime.action.MANUAL_SLEEP"
    const val MANUAL_WAKE = "com.halo.sleepchime.action.MANUAL_WAKE"
    const val CANCEL_ALARM = "com.halo.sleepchime.action.CANCEL_ALARM"
    const val SNOOZE = "com.halo.sleepchime.action.SNOOZE"
    const val DISMISS = "com.halo.sleepchime.action.DISMISS"
    const val DEBUG = "com.halo.sleepchime.DEBUG"
}
