package com.halo.sleepchime.recommend

import com.halo.sleepchime.core.model.HistoryEntry
import com.halo.sleepchime.core.model.SleepKind
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 作息推荐用到的「睡眠科学」纯计算：不依赖 Android，可被 JVM 单测完整覆盖。
 *
 * 参数取舍（理由写在这里，便于产品/QA 对照）：
 * - **入睡潜伏期**：默认 15 分钟（AppSettings.sleepLatencyMinutes）。推荐「上床时间」
 *   比「达到目标睡眠时长的入睡时刻」提前这么多，因为躺下到睡着平均需要一段时间。
 * - **90 分钟睡眠周期**：正常成人一个睡眠周期约 90 分钟；把计划睡眠时长对齐到整数个周期、
 *   并在目标时长 ±30 分钟内调整，可减少在深睡阶段被叫醒的概率（起床更清醒）。
 * - **规律性**：取最近 14 天夜间入睡时刻（以「18:00 之后多少分钟」表示以处理跨午夜），
 *   算中位数与标准差；样本 <3 视为数据不足，置信度降低。
 * - **早课约束**：次日最早课开始时间 - wakePrepMinutes 作为目标起床；若比默认起床时间
 *   更早则采用，否则仍按默认起床时间（避免下午的课把起床时间推到中午）。
 */
object SleepScience {

    /** 一个完整睡眠周期（分钟）。 */
    const val CYCLE_MINUTES = 90

    /** 周期对齐允许的目标时长偏差（分钟）。 */
    const val CYCLE_ALIGN_TOLERANCE_MINUTES = 30

    /** 「最近作息」统计窗口默认天数。 */
    const val DEFAULT_HISTORY_DAYS = 14

    /** 最近入睡样本少于该值视为数据不足。 */
    const val MIN_HISTORY_SAMPLES = 3

    /** 晚间基准点：把 18:00 之后的时间换算成连续分钟，跨午夜统计不失真。 */
    private const val EVENING_ANCHOR_HOUR = 18
    private const val MINUTES_PER_DAY = 24 * 60

    // ---------------------------------------------------------------- 90min 周期

    data class CycleAlignment(
        /** 对齐后的计划睡眠时长（90 的整数倍）。 */
        val expectedSleepMinutes: Int,
        /** 相对目标时长的偏移：正数表示多睡，负数表示少睡。 */
        val bedtimeShiftMinutes: Int,
        val cycles: Int,
    )

    /**
     * 在 [targetSleepMinutes] ± [toleranceMinutes] 内寻找最接近的 90 分钟整数周期。
     * 找不到（例如目标 400 分钟，±30 内没有 90 的倍数）返回 null，表示不做周期对齐。
     * 距离相同时优先较长的睡眠（同样接近时多睡一点更安全）。
     */
    fun alignToCycle(
        targetSleepMinutes: Int,
        toleranceMinutes: Int = CYCLE_ALIGN_TOLERANCE_MINUTES,
    ): CycleAlignment? {
        if (targetSleepMinutes <= 0 || toleranceMinutes < 0) return null
        val lower = (targetSleepMinutes - toleranceMinutes).coerceAtLeast(1)
        val upper = targetSleepMinutes + toleranceMinutes
        var best: Int? = null
        var cycles = 0
        var multiple = CYCLE_MINUTES
        while (multiple <= upper) {
            if (multiple >= lower) {
                val current = best
                if (current == null) {
                    best = multiple
                    cycles = multiple / CYCLE_MINUTES
                } else {
                    val currentDistance = abs(current - targetSleepMinutes)
                    val newDistance = abs(multiple - targetSleepMinutes)
                    // 更接近，或同样接近时长睡眠（multiple > current）
                    if (newDistance < currentDistance ||
                        (newDistance == currentDistance && multiple > current)
                    ) {
                        best = multiple
                        cycles = multiple / CYCLE_MINUTES
                    }
                }
            }
            multiple += CYCLE_MINUTES
        }
        val chosen = best ?: return null
        return CycleAlignment(
            expectedSleepMinutes = chosen,
            bedtimeShiftMinutes = chosen - targetSleepMinutes,
            cycles = cycles,
        )
    }

    // ---------------------------------------------------------------- 规律性

    data class Regularity(
        val sampleCount: Int,
        /** 最近 N 天夜间入睡时刻的中位数，以「18:00 之后分钟数」表示。 */
        val medianMinutesAfterEvening: Int,
        /** 入睡时刻标准差（分钟），衡量作息稳定性。 */
        val stdDevMinutes: Float,
    ) {
        val medianLocalTime: LocalTime get() = localTimeFromEveningMinutes(medianMinutesAfterEvening)
    }

    /**
     * 统计最近 [days] 天夜间入睡规律性。
     * @return 样本不足 [MIN_HISTORY_SAMPLES] 时返回 null（调用方据此降低置信度）。
     */
    fun regularity(
        history: List<HistoryEntry>,
        now: Instant,
        zone: ZoneId,
        days: Int = DEFAULT_HISTORY_DAYS,
        maxSamples: Int = 30,
    ): Regularity? {
        val cutoff = now.minus(Duration.ofDays(days.coerceAtLeast(1).toLong()))
        val samples = history
            .asSequence()
            .filter { it.kind == SleepKind.NIGHT }
            .filter { it.onsetAt.isAfter(cutoff) && !it.onsetAt.isAfter(now) }
            .sortedByDescending { it.onsetAt }
            .take(maxSamples)
            .map { eveningMinutes(it.onsetAt.atZone(zone).toLocalTime()) }
            .toList()
        if (samples.size < MIN_HISTORY_SAMPLES) return null
        val sorted = samples.sorted()
        val median = if (sorted.size % 2 == 1) {
            sorted[sorted.size / 2]
        } else {
            (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
        }
        val mean = samples.average()
        val variance = samples.sumOf { (it - mean) * (it - mean) } / samples.size
        return Regularity(
            sampleCount = samples.size,
            medianMinutesAfterEvening = median,
            stdDevMinutes = sqrt(variance).toFloat(),
        )
    }

    /** 本地时刻 → 「18:00 之后分钟数」（跨午夜后继续递增：23:30=330，01:30=450）。 */
    fun eveningMinutes(time: LocalTime): Int {
        val minutesOfDay = time.hour * 60 + time.minute
        val anchor = EVENING_ANCHOR_HOUR * 60
        return if (minutesOfDay >= anchor) {
            minutesOfDay - anchor
        } else {
            minutesOfDay + MINUTES_PER_DAY - anchor
        }
    }

    fun localTimeFromEveningMinutes(minutesAfterEvening: Int): LocalTime {
        val minutesOfDay = (EVENING_ANCHOR_HOUR * 60 + minutesAfterEvening) % MINUTES_PER_DAY
        return LocalTime.of((minutesOfDay / 60 + 24) % 24, minutesOfDay % 60)
    }

    // ---------------------------------------------------------------- 置信度

    /**
     * 推荐置信度（0..1）：课程约束 + 历史样本量/稳定性提高，作息漂移降低。
     */
    fun confidence(
        hasClassConstraint: Boolean,
        regularity: Regularity?,
        driftMinutes: Long?,
    ): Float {
        var score = 0.55f
        if (hasClassConstraint) score += 0.10f
        if (regularity != null) {
            score += 0.10f
            if (regularity.sampleCount >= 5) score += 0.05f
            if (regularity.stdDevMinutes <= 30f) score += 0.10f
        } else {
            score -= 0.15f
        }
        if (driftMinutes != null) {
            score -= when {
                driftMinutes >= 180 -> 0.30f
                driftMinutes >= 90 -> 0.20f
                driftMinutes >= 60 -> 0.10f
                else -> 0f
            }
        }
        return score.coerceIn(0.25f, 0.95f)
    }
}
