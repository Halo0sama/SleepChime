package com.halo.sleepchime.recommend

import com.halo.sleepchime.core.AlarmMath
import com.halo.sleepchime.core.gateway.RecommendationGateway
import com.halo.sleepchime.core.model.CourseOccurrence
import com.halo.sleepchime.core.model.RecommendationInput
import com.halo.sleepchime.core.model.SleepRecommendation
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 作息推荐引擎（推荐「今晚几点睡 / 明早几点起」）。
 *
 * 输入 [RecommendationInput]：now + 设置 + 已展开的课程 + 近况历史 + 时区；
 * 输出 canonical [SleepRecommendation]。纯 JVM 实现（无 Android 依赖），
 * 由 `SleepChimeIntegrationImpl.recommendation()` 注册，AppRepository 在启动/设置变更/
 * 课程表导入后调用 `recommend()` 并驱动 UI 与睡前提醒。
 *
 * 决策顺序：
 * 1. 确定目标起床：默认 [AppSettings.fallbackWakeTime]；若「次日（或凌晨打开时的当天）」
 *    最早课开始时间 - [AppSettings.wakePrepMinutes] 比默认起床更早，则用课程倒推时间
 *    （下午的课不会把起床时间推迟到中午）。
 * 2. 目标睡眠时长：按**起床日**的 [AppSettings.nightMinutesFor] 取值（v0.2.1 按周设置；
 *    周五夜入睡→周六起床取周六；空 map 回退 [AppSettings.nightMinutes]）；开启周期对齐时在 ±30 分钟内
 *    选最接近的 90 分钟整数周期（见 [SleepScience.alignToCycle]）。
 * 3. 推荐上床 = 目标起床 - (计划睡眠 + 入睡潜伏期)。
 * 4. 历史规律性：[SleepScience.regularity] 给中位数/标准差，计算置信度与「作息漂移」提示。
 * 5. 推荐上床已过（例如凌晨打开 App）→ 返回 null，交给上层决定（AppRepository 有兜底）。
 */
class RecommendationEngineImpl(
    private val fallbackZone: ZoneId = ZoneId.systemDefault(),
) : RecommendationGateway {

    override fun recommend(input: RecommendationInput): SleepRecommendation? =
        runCatching { compute(input) }.getOrNull()

    /** 纯计算主体（单测直接调用；异常由 [recommend] 兜底吞掉）。 */
    fun compute(input: RecommendationInput): SleepRecommendation? {
        val zone = runCatching { ZoneId.of(input.timeZoneId) }.getOrElse { fallbackZone }
        val now = input.now
        val settings = input.settings
        val nowZoned = now.atZone(zone)
        val today = nowZoned.toLocalDate()

        // 凌晨打开 App（默认起床时间之前）：本次「起床目标」是今天；倒推上床若已过则返回 null。
        val earlyMorning = nowZoned.hour < 12 && nowZoned.toLocalTime().isBefore(settings.fallbackWakeTime)
        val wakeDate: LocalDate = if (earlyMorning) today else today.plusDays(1)
        val dayLabel = if (wakeDate == today) "今天" else "明天"

        // 目标起床：默认时间；有更早的课时用「课程开始 - 起床缓冲」倒推。
        val defaultWake = wakeDate.atTime(settings.fallbackWakeTime).atZone(zone).toInstant()
        val earliestClass: CourseOccurrence? = input.upcomingClasses
            .asSequence()
            .filter { it.date == wakeDate }
            .minByOrNull { it.start }
        val prepMinutes = settings.wakePrepMinutes.coerceIn(0, 240)
        val classWake = earliestClass?.let { occurrence ->
            occurrence.startInstant(zone).minusSeconds(prepMinutes * 60L)
        }
        val classConstrainsWake = classWake != null && !classWake.isAfter(defaultWake)
        val targetWake = if (classConstrainsWake) classWake!! else defaultWake
        if (!targetWake.isAfter(now)) return null

        // 目标睡眠时长：按「起床日」的星期取值（与 AlarmMath.planFor 的响铃日语义一致；
        // 例如周五 23:30 上床 → 周六 07:30 起床，取周六的设置）。
        // 直接信任 core 的 `nightMinutesFor`（空 map 回退 nightMinutes，且已 coerceIn(60..720)），
        // 推荐侧不再做额外 clamp，避免两处范围不一致。
        val targetNightMinutes = settings.nightMinutesFor(wakeDate.dayOfWeek)

        // 计划睡眠：可选 90 分钟周期对齐（只在目标时长 ±30 分钟内调整）。
        val alignment = if (settings.cycleAlignment) {
            SleepScience.alignToCycle(targetNightMinutes)
        } else {
            null
        }
        val expectedSleepMinutes = alignment?.expectedSleepMinutes ?: targetNightMinutes
        val latency = settings.sleepLatencyMinutes.coerceIn(0, 120)
        val recommendedBedtime = targetWake.minusSeconds((expectedSleepMinutes + latency) * 60L)
        if (!recommendedBedtime.isAfter(now)) return null

        // 历史规律性 + 作息漂移
        val regularity = SleepScience.regularity(input.history, now, zone)
        val recommendedEveningMinutes =
            SleepScience.eveningMinutes(recommendedBedtime.atZone(zone).toLocalTime())
        val driftMinutes: Long? = regularity?.let {
            abs(it.medianMinutesAfterEvening - recommendedEveningMinutes).toLong()
        }
        val driftLater = regularity != null &&
            regularity.medianMinutesAfterEvening > recommendedEveningMinutes
        val confidence = SleepScience.confidence(classConstrainsWake, regularity, driftMinutes)

        // 可展示的理由（至少 3 条中文）
        val reasons = mutableListOf<String>()
        when {
            earliestClass == null -> {
                reasons += "${dayLabel}没有课，按默认起床时间 ${formatClock(defaultWake, zone)} 安排"
            }

            classConstrainsWake -> {
                reasons += buildString {
                    append("${dayLabel}最早课 ${earliestClass.summary} ")
                    append(formatClock(earliestClass.startInstant(zone), zone))
                    append("，提前 $prepMinutes 分钟起床（${formatClock(targetWake, zone)}）")
                }
            }

            else -> {
                reasons += buildString {
                    append("${dayLabel}最早课 ${earliestClass.summary} ")
                    append(formatClock(earliestClass.startInstant(zone), zone))
                    append(" 较晚，按默认起床时间 ${formatClock(defaultWake, zone)} 安排")
                }
            }
        }
        if (alignment != null) {
            val shift = alignment.bedtimeShiftMinutes
            reasons += "睡眠对齐 ${alignment.cycles} 个 90 分钟周期（${AlarmMath.formatMinutes(expectedSleepMinutes)}，" +
                "比目标${if (shift >= 0) "多" else "少"} ${abs(shift)} 分钟）"
        } else {
            reasons += "计划睡眠 ${AlarmMath.formatMinutes(expectedSleepMinutes)}，" +
                "另预留 $latency 分钟入睡，目标 ${formatClock(targetWake, zone)} 起床"
        }
        if (settings.weekdayNightMinutes.containsKey(wakeDate.dayOfWeek)) {
            val dayMinutes = AlarmMath.formatMinutes(targetNightMinutes)
            reasons += "按周设置：${weekdayLabel(wakeDate.dayOfWeek)}目标睡眠 $dayMinutes"
        }
        if (regularity != null) {
            val medianClock = formatLocalTime(
                SleepScience.localTimeFromEveningMinutes(regularity.medianMinutesAfterEvening),
            )
            reasons += "近 ${regularity.sampleCount} 天平均入睡 $medianClock" +
                "（波动 ±${regularity.stdDevMinutes.roundToInt()} 分钟）"
            if (driftMinutes != null && driftMinutes >= 90) {
                reasons += "近期作息比推荐上床时间${if (driftLater) "晚" else "早"}约 $driftMinutes 分钟，" +
                    "注意作息漂移"
            }
        } else {
            reasons += "历史睡眠数据不足 ${SleepScience.MIN_HISTORY_SAMPLES} 天，推荐为初步建议（置信度较低）"
        }

        // 午后小睡建议（不影响今晚安排）
        val napSuggestionMinutes = if (nowZoned.hour in 12..15) 20 else null
        if (napSuggestionMinutes != null) {
            reasons += "午后可小睡 $napSuggestionMinutes 分钟提神，不影响今晚安排"
        }

        return SleepRecommendation(
            recommendedBedtime = recommendedBedtime,
            targetWake = targetWake,
            earliestClass = earliestClass,
            expectedSleepMinutes = expectedSleepMinutes,
            targetSleepMinutes = targetNightMinutes,
            confidence = confidence,
            cycleAligned = alignment != null,
            reasons = reasons,
            napSuggestionMinutes = napSuggestionMinutes,
            generatedAt = now,
        )
    }

    // ---------------------------------------------------------------- 格式化

    private fun formatClock(instant: Instant, zone: ZoneId): String {
        val local = instant.atZone(zone)
        return String.format("%02d:%02d", local.hour, local.minute)
    }

    private fun formatLocalTime(time: java.time.LocalTime): String =
        String.format("%02d:%02d", time.hour, time.minute)

    /** 「按周设置」reason 用的中文星期。 */
    private fun weekdayLabel(day: java.time.DayOfWeek): String = when (day) {
        java.time.DayOfWeek.MONDAY -> "周一"
        java.time.DayOfWeek.TUESDAY -> "周二"
        java.time.DayOfWeek.WEDNESDAY -> "周三"
        java.time.DayOfWeek.THURSDAY -> "周四"
        java.time.DayOfWeek.FRIDAY -> "周五"
        java.time.DayOfWeek.SATURDAY -> "周六"
        java.time.DayOfWeek.SUNDAY -> "周日"
    }
}
