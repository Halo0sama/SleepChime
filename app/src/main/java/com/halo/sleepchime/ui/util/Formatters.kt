package com.halo.sleepchime.ui.util

import com.halo.sleepchime.core.model.DetectionSource
import com.halo.sleepchime.core.model.HistoryOutcome
import com.halo.sleepchime.core.model.SleepKind
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
private val CLOCK_SECONDS = DateTimeFormatter.ofPattern("HH:mm:ss")

private val WEEKDAYS = mapOf(
    DayOfWeek.MONDAY to "周一",
    DayOfWeek.TUESDAY to "周二",
    DayOfWeek.WEDNESDAY to "周三",
    DayOfWeek.THURSDAY to "周四",
    DayOfWeek.FRIDAY to "周五",
    DayOfWeek.SATURDAY to "周六",
    DayOfWeek.SUNDAY to "周日",
)

fun formatClock(instant: Instant?, zone: ZoneId = ZoneId.systemDefault()): String =
    instant?.atZone(zone)?.toLocalTime()?.format(CLOCK) ?: "--:--"

fun formatClockSeconds(instant: Instant?, zone: ZoneId = ZoneId.systemDefault()): String =
    instant?.atZone(zone)?.toLocalTime()?.format(CLOCK_SECONDS) ?: "--:--:--"

fun formatDate(instant: Instant?, zone: ZoneId = ZoneId.systemDefault()): String {
    val local = instant?.atZone(zone)?.toLocalDate() ?: return "--"
    return "${local.monthValue} 月 ${local.dayOfMonth} 日"
}

fun formatWeekday(instant: Instant?, zone: ZoneId = ZoneId.systemDefault()): String {
    val local = instant?.atZone(zone)?.toLocalDate() ?: return "--"
    return WEEKDAYS[local.dayOfWeek] ?: "--"
}

fun formatDateShort(instant: Instant?, zone: ZoneId = ZoneId.systemDefault()): String {
    val local = instant?.atZone(zone)?.toLocalDate() ?: return "--"
    return "${local.monthValue}/${local.dayOfMonth}"
}

/** 秒数 → "06:42:10" / "42:10"（等宽数字显示，小时补零）。 */
fun formatCountdownPadded(totalSeconds: Long): String {
    val s = totalSeconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) {
        "%02d:%02d:%02d".format(h, m, sec)
    } else {
        "%02d:%02d".format(m, sec)
    }
}

/** 分钟数 → "7 小时" / "1 小时 30 分" / "45 分钟"。 */
fun formatMinutes(minutes: Long): String {
    val m = minutes.coerceAtLeast(0)
    return when {
        m == 0L -> "0 分钟"
        m < 60L -> "$m 分钟"
        m % 60L == 0L -> "${m / 60} 小时"
        else -> "${m / 60} 小时 ${m % 60} 分"
    }
}

/** 分钟数 → "1 小时 12 分"（不省略分钟）。 */
fun formatElapsed(minutes: Long): String {
    val m = minutes.coerceAtLeast(0)
    return if (m < 60L) "$m 分钟" else "${m / 60} 小时 ${m % 60} 分"
}

/** 校准误差：正数表示手环更早。 */
fun formatLagMinutes(minutes: Long?): String = when {
    minutes == null -> "--"
    minutes > 0 -> "+$minutes 分钟"
    minutes < 0 -> "−${-minutes} 分钟"
    else -> "0 分钟"
}

fun confidenceLabel(confidence: Float): String {
    val percent = (confidence.coerceIn(0f, 1f) * 100).toInt()
    return "准确度 $percent%"
}

fun kindLabel(kind: SleepKind?): String = when (kind) {
    SleepKind.NIGHT -> "夜间睡眠"
    SleepKind.NAP -> "白天小睡"
    null -> "睡眠"
}

fun sourceLabel(source: DetectionSource?): String = when (source) {
    DetectionSource.DND -> "勿扰触发"
    DetectionSource.HEALTH_CONNECT -> "手环校准"
    DetectionSource.MANUAL -> "手动"
    DetectionSource.DEMO -> "演示"
    else -> "未知来源"
}

/** 各来源的默认置信度（UI 展示与低置信度提示用）。 */
fun sourceConfidence(source: DetectionSource?): Float = when (source) {
    DetectionSource.HEALTH_CONNECT -> 0.98f
    DetectionSource.MANUAL -> 0.95f
    DetectionSource.DND -> 0.6f
    DetectionSource.DEMO -> 0.8f
    else -> 0f
}

fun outcomeLabel(outcome: HistoryOutcome?, snoozeCount: Int = 0): String = when (outcome) {
    HistoryOutcome.DISMISSED -> "已起床"
    HistoryOutcome.SNOOZED_THEN_DISMISSED -> if (snoozeCount > 0) "稍后 ${snoozeCount} 次后起床" else "稍后后起床"
    HistoryOutcome.CANCELLED_EARLY_WAKE -> "早醒取消"
    HistoryOutcome.AUTO_CANCELLED -> "自动取消"
    HistoryOutcome.MANUAL_CANCEL -> "手动取消"
    HistoryOutcome.MISSED -> "错过"
    null -> "进行中"
}

/** 当前时间字符串（用于 RINGING 大时钟）。 */
fun formatNowClock(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalTime().format(CLOCK)

// ---------------------------------------------------------------------------
// v0.2：星期 / 课程表 / 推荐 / 用量 格式化
// ---------------------------------------------------------------------------

private val WEEKDAY_FULL = mapOf(
    DayOfWeek.MONDAY to "周一",
    DayOfWeek.TUESDAY to "周二",
    DayOfWeek.WEDNESDAY to "周三",
    DayOfWeek.THURSDAY to "周四",
    DayOfWeek.FRIDAY to "周五",
    DayOfWeek.SATURDAY to "周六",
    DayOfWeek.SUNDAY to "周日",
)

private val WEEKDAY_COMPACT = mapOf(
    DayOfWeek.MONDAY to "一",
    DayOfWeek.TUESDAY to "二",
    DayOfWeek.WEDNESDAY to "三",
    DayOfWeek.THURSDAY to "四",
    DayOfWeek.FRIDAY to "五",
    DayOfWeek.SATURDAY to "六",
    DayOfWeek.SUNDAY to "日",
)

fun formatWeekday(day: DayOfWeek): String = WEEKDAY_FULL[day] ?: ""

/** 星期 chip 单字：一 二 三 四 五 六 日。 */
fun formatWeekdayCompact(day: DayOfWeek): String = WEEKDAY_COMPACT[day] ?: ""

fun formatTime(time: LocalTime): String = "%02d:%02d".format(time.hour, time.minute)

fun formatTime(instant: Instant?, zone: ZoneId = ZoneId.systemDefault()): String {
    val local = instant?.atZone(zone)?.toLocalTime() ?: return "--:--"
    return formatTime(local)
}

/** 「今天 / 明天 / 周四」+「10/21」。 */
fun formatRelativeDay(date: LocalDate, today: LocalDate = LocalDate.now()): String {
    val days = java.time.temporal.ChronoUnit.DAYS.between(today, date)
    val prefix = when (days) {
        0L -> "今天"
        1L -> "明天"
        2L -> "后天"
        else -> WEEKDAY_FULL[date.dayOfWeek] ?: ""
    }
    return "$prefix ${date.monthValue}/${date.dayOfMonth}"
}

fun formatDateLabel(date: LocalDate): String = "${date.monthValue}/${date.dayOfMonth} ${formatWeekday(date.dayOfWeek)}"

/** 导入时间：「8 月 25 日导入」。 */
fun formatImportTime(instant: Instant?, zone: ZoneId = ZoneId.systemDefault()): String {
    val local = instant?.atZone(zone)?.toLocalDate() ?: return "未知时间"
    return "${local.monthValue} 月 ${local.dayOfMonth} 日导入"
}

/** 推荐/提醒的相对时间：「今天 22:40」「明天 06:55」。 */
fun formatRelativeClock(instant: Instant?, zone: ZoneId = ZoneId.systemDefault()): String {
    if (instant == null) return "--:--"
    val target = instant.atZone(zone)
    val today = LocalDate.now(zone)
    val clock = "%02d:%02d".format(target.hour, target.minute)
    return when (java.time.temporal.ChronoUnit.DAYS.between(today, target.toLocalDate())) {
        0L -> "今天 $clock"
        1L -> "明天 $clock"
        else -> "${target.monthValue}/${target.dayOfMonth} $clock"
    }
}

/** 课程行：「08:00–09:40 · 高等数学 · 教三-201 · 第 1-2 节」。 */
fun formatCourseLine(occurrence: com.halo.sleepchime.core.model.CourseOccurrence): String = buildList {
    add("${formatTime(occurrence.start)}–${formatTime(occurrence.end)}")
    add(occurrence.summary)
    occurrence.location?.takeIf { it.isNotBlank() }?.let { add(it) }
    occurrence.periodLabel?.takeIf { it.isNotBlank() }?.let { add(it) }
}.joinToString(" · ")

/** 千分位 token 数。 */
fun formatTokens(count: Long): String = "%,d".format(count)

/** 百分比：0.783 → 78%。 */
fun formatPercent(fraction: Float): String = "${(fraction.coerceIn(0f, 1f) * 100).toInt()}%"

/** 时长（毫秒）→「1.4s」「820ms」。 */
fun formatLatency(millis: Long): String =
    if (millis >= 1000L) "%.1fs".format(millis / 1000f) else "${millis}ms"

/** 历史记录里的早课提示（推荐卡用）。 */
fun formatEarliestClass(occurrence: com.halo.sleepchime.core.model.CourseOccurrence?): String? =
    occurrence?.let { "${formatTime(it.start)} ${it.summary}" }

fun formatLeadMinutes(minutes: Int): String = "${minutes} 分钟"

fun formatExpectedSleep(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0 && m > 0) "$h 小时 $m 分" else if (h > 0) "$h 小时" else "$m 分钟"
}

/** 两个 Instant 的睡眠延迟（分钟），用于 UI 展示。 */
fun formatDurationBetween(start: Instant, end: Instant): String =
    formatElapsed(Duration.between(start, end).toMinutes().coerceAtLeast(0))

/** AI 聊天用量小字：`1,842 tokens · 缓存命中 78%（cached 1,436）· 1.4s`。 */
fun formatUsageLine(usage: com.halo.sleepchime.ai.AiUsage): String {
    val tokens = formatTokens(usage.totalTokens)
    val latency = formatLatency(usage.durationMs)
    return if (usage.cachedTokens > 0) {
        "$tokens tokens · 缓存命中 ${formatPercent(usage.cacheHitRate)}（cached ${formatTokens(usage.cachedTokens)}）· $latency"
    } else {
        "$tokens tokens · 缓存未命中 · $latency"
    }
}

/** 云端同步时间：「刚刚」/「N 分钟前」/「N 小时前」/「今天 09:41」/「10/17 09:41」。 */
fun formatSyncTime(instant: Instant?, zone: ZoneId = ZoneId.systemDefault()): String {
    if (instant == null) return "尚未同步"
    val seconds = Duration.between(instant, Instant.now()).seconds.coerceAtLeast(0)
    if (seconds < 60) return "刚刚"
    if (seconds < 3600) return "${seconds / 60} 分钟前"
    if (seconds < 24 * 3600) return "${seconds / 3600} 小时前"
    val target = instant.atZone(zone)
    val today = LocalDate.now(zone)
    val clock = "%02d:%02d".format(target.hour, target.minute)
    return when (java.time.temporal.ChronoUnit.DAYS.between(today, target.toLocalDate())) {
        0L -> "今天 $clock"
        -1L -> "昨天 $clock"
        else -> "${target.monthValue}/${target.dayOfMonth} $clock"
    }
}
