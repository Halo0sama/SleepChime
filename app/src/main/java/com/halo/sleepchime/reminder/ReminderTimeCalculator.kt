package com.halo.sleepchime.reminder

import com.halo.sleepchime.core.model.ReminderPlan
import java.time.Instant
import java.time.ZoneId

/**
 * 睡前提醒时间纯计算（不依赖 Android，JVM 可测）。
 *
 * 语义（与 Lead 约定）：
 * - 提醒时刻 = 推荐上床时间 - leadMinutes；
 * - 若该时刻已过（例如 App 在提醒时间之后才打开/重算），顺延到**次日**同一「上床-提前量」；
 *   最多顺延 7 天（防御异常输入），仍无未来时刻返回 null；
 * - 顺延时 `recommendedBedtime`/`targetWake` 同步后移相同天数，保证 ReminderPlan 自洽
 *   （用 ZonedDateTime.plusDays 保持本地墙上时间，天然处理跨月/跨年）。
 */
object ReminderTimeCalculator {

    const val MAX_DAYS_AHEAD = 7

    /** 计算出的下一次提醒（推荐上床/目标起床可能是次日版本）。 */
    data class NextReminder(
        val remindAt: Instant,
        val recommendedBedtime: Instant,
        val targetWake: Instant,
        /** 相对入参后移的天数；0 表示就是今晚这次。 */
        val daysAhead: Int,
    )

    /**
     * @param now 当前时刻
     * @param recommendedBedtime 推荐上床时间（含入睡潜伏期）
     * @param targetWake 推荐起床时间
     * @param leadMinutes 提醒提前量（分钟，会被限制在 0..1440）
     * @return 下一次提醒；理论上顺延 7 天后必有未来时刻，只有非法输入才 null
     */
    fun nextReminder(
        now: Instant,
        recommendedBedtime: Instant,
        targetWake: Instant,
        leadMinutes: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): NextReminder? {
        val lead = leadMinutes.coerceIn(0, 24 * 60)
        var days = 0
        var bedtime = recommendedBedtime.atZone(zone)
        var wake = targetWake.atZone(zone)
        while (days <= MAX_DAYS_AHEAD) {
            val remindAt = bedtime.toInstant().minusSeconds(lead * 60L)
            if (remindAt.isAfter(now)) {
                return NextReminder(
                    remindAt = remindAt,
                    recommendedBedtime = bedtime.toInstant(),
                    targetWake = wake.toInstant(),
                    daysAhead = days,
                )
            }
            days++
            bedtime = bedtime.plusDays(1)
            wake = wake.plusDays(1)
        }
        return null
    }

    /** 便捷入口：直接产出 canonical [ReminderPlan]（已过则取次日）。 */
    fun calculateNextReminder(
        now: Instant,
        recommendedBedtime: Instant,
        targetWake: Instant,
        leadMinutes: Int,
        zone: ZoneId = ZoneId.systemDefault(),
        title: String = "该准备睡觉了",
        body: String = "",
    ): ReminderPlan? {
        val next = nextReminder(now, recommendedBedtime, targetWake, leadMinutes, zone) ?: return null
        return ReminderPlan(
            remindAt = next.remindAt,
            recommendedBedtime = next.recommendedBedtime,
            targetWake = next.targetWake,
            leadMinutes = leadMinutes.coerceIn(0, 24 * 60),
            title = title,
            body = body,
        )
    }

    /** 「推迟 N 分钟」：从当前时刻起算（而不是从原提醒时刻），避免连点后仍在过去。 */
    fun snoozeFrom(now: Instant, minutes: Int = 30): Instant =
        now.plusSeconds(minutes.coerceIn(1, 24 * 60) * 60L)

    /** 判断两次提醒是否等价（重复提醒抑制用，容忍 1 分钟误差）。 */
    fun isSameReminder(a: Instant, b: Instant, toleranceSeconds: Long = 60L): Boolean =
        kotlin.math.abs(a.epochSecond - b.epochSecond) <= toleranceSeconds
}
