package com.halo.sleepchime.reminder

import android.content.Intent
import com.halo.sleepchime.core.model.ReminderPlan

/**
 * ReminderPlan ↔ Intent extras 编解码（internal）。
 *
 * AlarmManager 触发与通知按钮点击都通过显式 PendingIntent 指向 `ReminderReceiver`，
 * 需要把计划内容带过去（标题/正文/时间），避免 receiver 里再依赖 repository。
 */
internal object ReminderPlanCodec {

    private const val EXTRA_REMIND_AT = "remind_at"
    private const val EXTRA_BEDTIME = "recommended_bedtime"
    private const val EXTRA_WAKE = "target_wake"
    private const val EXTRA_LEAD = "lead_minutes"
    private const val EXTRA_TITLE = "title"
    private const val EXTRA_BODY = "body"

    fun write(intent: Intent, plan: ReminderPlan): Intent = intent.apply {
        putExtra(EXTRA_REMIND_AT, plan.remindAt.toEpochMilli())
        putExtra(EXTRA_BEDTIME, plan.recommendedBedtime.toEpochMilli())
        putExtra(EXTRA_WAKE, plan.targetWake.toEpochMilli())
        putExtra(EXTRA_LEAD, plan.leadMinutes)
        putExtra(EXTRA_TITLE, plan.title)
        putExtra(EXTRA_BODY, plan.body)
    }

    fun read(intent: Intent?): ReminderPlan? {
        if (intent == null) return null
        val remindAt = intent.getLongExtra(EXTRA_REMIND_AT, -1L)
        val bedtime = intent.getLongExtra(EXTRA_BEDTIME, -1L)
        val wake = intent.getLongExtra(EXTRA_WAKE, -1L)
        if (remindAt <= 0L || bedtime <= 0L || wake <= 0L) return null
        return ReminderPlan(
            remindAt = java.time.Instant.ofEpochMilli(remindAt),
            recommendedBedtime = java.time.Instant.ofEpochMilli(bedtime),
            targetWake = java.time.Instant.ofEpochMilli(wake),
            leadMinutes = intent.getIntExtra(EXTRA_LEAD, 60),
            title = intent.getStringExtra(EXTRA_TITLE) ?: "该准备睡觉了",
            body = intent.getStringExtra(EXTRA_BODY).orEmpty(),
        )
    }
}
