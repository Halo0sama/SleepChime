package com.halo.sleepchime.reminder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.halo.sleepchime.MainActivity
import com.halo.sleepchime.core.model.ReminderPlan
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 睡前提醒通知：自建 channel + 「知道了 / 推迟30分钟」动作。
 *
 * - channel `bedtime_reminder`（IMPORTANCE_DEFAULT，带默认提示音，不用 HIGH 以免打扰）；
 * - 内容点击 → MainActivity（打开 App 看今晚推荐）；
 * - 重复提醒抑制：同一 remindAt 只展示一次（防止 AlarmManager/接收器重复投递时连响）。
 */
internal object BedtimeReminderNotifications {

    const val CHANNEL_ID = "bedtime_reminder"
    const val NOTIFICATION_ID = 1006

    private const val PREFS = "bedtime_reminder_state"
    private const val KEY_LAST_SHOWN_REMIND_AT = "last_shown_remind_at"

    private const val RC_CONTENT = 5201
    private const val RC_DISMISS = 5202
    private const val RC_SNOOZE = 5203

    private val CLOCK_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "睡前提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "在推荐上床时间前提醒你准备睡觉"
            enableVibration(true)
            setShowBadge(true)
        }
        runCatching { manager.createNotificationChannel(channel) }
    }

    fun build(context: Context, plan: ReminderPlan): Notification {
        ensureChannel(context)
        val zone = ZoneId.systemDefault()
        val bedtimeText = plan.recommendedBedtime.atZone(zone).format(CLOCK_FORMAT)
        val wakeText = plan.targetWake.atZone(zone).format(CLOCK_FORMAT)
        val title = plan.title.ifBlank { "该准备睡觉了" }
        val body = plan.body.ifBlank { "建议 $bedtimeText 前上床，明早 $wakeText 起床" }

        val contentIntent = PendingIntent.getActivity(
            context,
            RC_CONTENT,
            Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissIntent = PendingIntent.getBroadcast(
            context,
            RC_DISMISS,
            Intent(context, ReminderReceiver::class.java)
                .setAction(BedtimeReminderScheduler.ACTION_DISMISS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val snoozeIntent = PendingIntent.getBroadcast(
            context,
            RC_SNOOZE,
            ReminderPlanCodec.write(
                Intent(context, ReminderReceiver::class.java)
                    .setAction(BedtimeReminderScheduler.ACTION_SNOOZE),
                plan,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addAction(0, "知道了", dismissIntent)
            .addAction(0, "推迟 30 分钟", snoozeIntent)
            .build()
    }

    fun show(context: Context, plan: ReminderPlan) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastShown = prefs.getLong(KEY_LAST_SHOWN_REMIND_AT, -1L)
        if (lastShown == plan.remindAt.toEpochMilli()) return
        runCatching {
            manager.notify(NOTIFICATION_ID, build(context, plan))
            prefs.edit().putLong(KEY_LAST_SHOWN_REMIND_AT, plan.remindAt.toEpochMilli()).apply()
        }
    }

    fun cancel(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }
}
