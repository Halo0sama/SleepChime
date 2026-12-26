package com.halo.sleepchime.core

import com.halo.sleepchime.core.model.CloudSleepSession
import java.time.Instant

/**
 * 勿扰「误触发/延续睡眠」守卫（纯逻辑，便于 JVM 单测）。
 *
 * 背景（真机事故）：用户 10/19 04:34 入睡，08:38 短暂醒来（云端先出现 uncomplete 记录），
 * 08:50 又回到床上/被手环重新判睡，勿扰再次打开。App 把这次勿扰当成「新的入睡」，
 * 从 08:50 重新计算 7 小时 → 15:50 闹钟（实际用户 09:53 已醒）。
 *
 * 有了云端睡眠数据后可以识别：如果某段睡眠 **覆盖** 了本次勿扰 onset
 * （session.start 明显早于 onset，且 session.end 晚于 onset），说明这不是新入睡，
 * 而是同一段睡眠中的勿扰状态抖动/延续——此时不应重置全量睡眠时长，
 * 应按最初入睡时间计算目标闹钟。
 */
object DndContinuationGuard {

    /** 判断「同一段睡眠」时允许的最小提前量（分钟）：避免把恰好压线的记录误判为延续。 */
    const val MIN_LEAD_MINUTES = 2L

    /** 睡眠段开始时间需要比 DND onset 至少早多少分钟，才视为「同一段睡眠」（避免把短睡前压线误判）。 */
    const val SAME_EPISODE_MIN_LEAD_MINUTES = 30L

    /** 睡眠段结束时间距 DND onset 最多多少分钟以内，才算「刚醒/仍在睡」（否则是上一晚的记录）。 */
    const val RECENT_WAKE_WINDOW_MINUTES = 45L

    /**
     * 找出与 [onset] 属于「同一段睡眠」的记录：开始时间至少比 onset 早 30 分钟，
     * 且结束时间在 onset 前 45 分钟内 ~ onset 之后（即刚醒或仍在睡）。
     *
     * 典型误触发：04:34 入睡 → 08:38 已醒（云端先有 uncomplete 记录）→ 08:50 勿扰再次打开。
     * 此时应识别为同一段睡眠，而不是全新一晚。
     */
    fun findSameSleepEpisodeSession(
        sessions: List<CloudSleepSession>,
        onset: Instant,
        minLeadMinutes: Long = SAME_EPISODE_MIN_LEAD_MINUTES,
        recentWakeMinutes: Long = RECENT_WAKE_WINDOW_MINUTES,
    ): CloudSleepSession? {
        val lead = minLeadMinutes.coerceAtLeast(0L) * 60L
        val wakeWindow = recentWakeMinutes.coerceAtLeast(0L) * 60L
        return sessions.asSequence()
            .filter { session ->
                session.start.isBefore(onset.minusSeconds(lead)) &&
                    session.end.isAfter(onset.minusSeconds(wakeWindow))
            }
            .maxByOrNull { it.end }
    }

    /**
     * 找出覆盖 [onset] 的睡眠段：`start < onset - MIN_LEAD` 且 `end > onset + MIN_LEAD`。
     * 多个候选时取结束时间最晚的一条（通常是最终完整记录）。
     */
    fun findOngoingSession(
        sessions: List<CloudSleepSession>,
        onset: Instant,
        minLeadMinutes: Long = MIN_LEAD_MINUTES,
    ): CloudSleepSession? {
        val lead = minLeadMinutes.coerceAtLeast(0L) * 60L
        return sessions.asSequence()
            .filter { session ->
                session.start.isBefore(onset.minusSeconds(lead)) &&
                    session.end.isAfter(onset.plusSeconds(lead))
            }
            .maxByOrNull { it.end }
    }
}
