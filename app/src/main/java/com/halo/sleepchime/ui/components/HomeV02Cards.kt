package com.halo.sleepchime.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.core.model.shortLabel
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.formatClock
import com.halo.sleepchime.ui.util.formatExpectedSleep
import com.halo.sleepchime.ui.util.formatRelativeClock
import com.halo.sleepchime.ui.util.formatTime
import com.halo.sleepchime.ui.util.formatWeekday
import com.halo.sleepchime.ui.util.formatWeekdayCompact
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Home v0.2「响铃计划」摘要卡：7 天小圆点 + 今夜是否响铃 + 课程表/提醒提示。
 */
@Composable
fun WeekdaySummaryCard(
    state: AppUiState,
    onOpenPlan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val today = LocalDate.now()
    val weekdays = state.settings.alarmWeekdays
    val tonightRinging = weekdays.contains(today.dayOfWeek)
    val nextRing = (0..6).map { today.plusDays(it.toLong()) }.firstOrNull { weekdays.contains(it.dayOfWeek) }
    val ringClock = state.recommendation?.targetWake?.let { formatClock(it) } ?: formatTime(state.settings.fallbackWakeTime)
    val summaryTitle = when {
        weekdays.isEmpty() -> "响铃计划已关闭"
        tonightRinging -> "今夜将响铃 · 明早 $ringClock"
        nextRing != null -> "今夜不响铃 · 下次响铃 ${formatWeekday(nextRing.dayOfWeek)} $ringClock"
        else -> "响铃计划已关闭"
    }
    val tone = when {
        weekdays.isEmpty() -> ChipTone.WARN
        weekdays.size == 7 -> ChipTone.READY
        else -> ChipTone.NEUTRAL
    }
    SleepChimeCard(
        modifier = modifier.semantics { contentDescription = "响铃计划" },
        onClick = onOpenPlan,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeader("响铃计划", modifier = Modifier.weight(1f))
            StatusChip(text = weekdays.shortLabel(), tone = tone)
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DayOfWeek.entries.forEach { day ->
                val selected = day in weekdays
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(22.dp)
                        .semantics {
                            contentDescription = if (selected) "${formatWeekday(day)}响铃" else "${formatWeekday(day)}不响铃"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(if (day == today.dayOfWeek) 12.dp else 10.dp)
                            .then(
                                if (selected) {
                                    Modifier.background(if (day == today.dayOfWeek) scheme.primary else scheme.onSurfaceVariant, CircleShape)
                                } else {
                                    Modifier.border(1.dp, scheme.outlineVariant, CircleShape)
                                },
                            ),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = summaryTitle,
            style = MaterialTheme.typography.titleMediumEmphasized,
        )
        Spacer(Modifier.height(4.dp))
        if (state.timetable.imported) {
            Text(
                text = "课程表已导入 ${state.timetable.courseCount} 门 · 睡前提醒 ${formatRelativeClock(state.reminder.nextReminderAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "导入课程表可避开早课",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onOpenPlan) { Text("导入") }
            }
        }
    }
}

/**
 * Home v0.2「明日作息」推荐卡。
 */
@Composable
fun TomorrowPlanCard(
    state: AppUiState,
    onOpenPlan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors
    val rec = state.recommendation
    SleepChimeCard(modifier = modifier, shape = MaterialTheme.shapes.largeIncreased) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeader("明日作息", modifier = Modifier.weight(1f))
            rec?.let { ConfidenceChip(it.confidence) }
        }
        if (rec == null) {
            Spacer(Modifier.height(8.dp))
            Text("还缺少数据", style = MaterialTheme.typography.titleMediumEmphasized)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "导入课程表或先睡一晚，建议会更准。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = onOpenPlan) { Text("去计划") }
        } else {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("推荐上床", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                    Text(
                        text = formatClock(rec.recommendedBedtime),
                        style = MaterialTheme.typography.titleLargeEmphasized.copy(
                            fontFeatureSettings = "tnum",
                            color = scheme.onSurface,
                        ),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text("建议起床", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                    Text(
                        text = formatClock(rec.targetWake),
                        style = MaterialTheme.typography.titleLargeEmphasized.copy(
                            fontFeatureSettings = "tnum",
                            color = scheme.primary,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = buildString {
                    append("预计睡眠 ${formatExpectedSleep(rec.expectedSleepMinutes)}")
                    rec.earliestClass?.let {
                        append(" · 明日最早课 ${it.summary} ${formatTime(it.start)}")
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            if (rec.cycleAligned) {
                Spacer(Modifier.height(6.dp))
                StatusChip("90 分钟周期对齐", tone = ChipTone.CALIBRATED)
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (rec.reasons.isNotEmpty()) rec.reasons.first() else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.onset,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Start,
                )
                TextButton(onClick = onOpenPlan) { Text("查看计划") }
            }
        }
    }
}

/**
 * v0.2.1 Home IDLE 主视觉：弱化大圆球，突出可行动信息「上床 / 睡眠时长 / 起床」。
 * 与计划页作息建议卡的差异：这里是「今晚已定/建议的作息时间线」，不含理由与置信度。
 */
@Composable
fun IdleTonightHero(
    bedtimeText: String,
    wakeText: String,
    durationText: String,
    footnote: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SleepOrb(
            phase = com.halo.sleepchime.core.model.Phase.IDLE,
            size = 128.dp,
        ) {
            TinyMoonIcon(
                color = scheme.onSurfaceVariant.copy(alpha = 0.9f),
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        SleepChimeCard(shape = MaterialTheme.shapes.largeIncreased) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TimeColumn(label = "上床", value = bedtimeText, modifier = Modifier.weight(1f))
                Box(
                    Modifier
                        .width(1.dp)
                        .height(44.dp)
                        .background(scheme.outlineVariant.copy(alpha = 0.6f)),
                )
                TimeColumn(
                    label = "睡眠",
                    value = durationText,
                    modifier = Modifier.weight(1f),
                    align = Alignment.CenterHorizontally,
                    highlight = true,
                )
                Box(
                    Modifier
                        .width(1.dp)
                        .height(44.dp)
                        .background(scheme.outlineVariant.copy(alpha = 0.6f)),
                )
                TimeColumn(
                    label = "起床",
                    value = wakeText,
                    modifier = Modifier.weight(1f),
                    align = Alignment.End,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = footnote,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TimeColumn(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    align: Alignment.Horizontal = Alignment.Start,
    highlight: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier.padding(horizontal = 10.dp),
        horizontalAlignment = align,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmallEmphasized.copy(
                fontFeatureSettings = "tnum",
                color = if (highlight) scheme.primary else scheme.onSurface,
            ),
            maxLines = 1,
        )
    }
}
