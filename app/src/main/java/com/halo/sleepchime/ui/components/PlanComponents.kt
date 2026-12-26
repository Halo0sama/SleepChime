package com.halo.sleepchime.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.core.model.ReminderUi
import com.halo.sleepchime.core.model.SleepRecommendation
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.formatClock
import com.halo.sleepchime.ui.util.formatExpectedSleep
import com.halo.sleepchime.ui.util.formatMinutes
import com.halo.sleepchime.ui.util.formatRelativeClock
import kotlin.math.roundToInt

/** 置信度 chip：高 / 中 / 粗略。 */
@Composable
fun ConfidenceChip(confidence: Float, modifier: Modifier = Modifier) {
    val percent = (confidence.coerceIn(0f, 1f) * 100).roundToInt()
    val (label, tone) = when {
        confidence >= 0.75f -> "置信度 高" to ChipTone.READY
        confidence >= 0.5f -> "置信度 中" to ChipTone.NEUTRAL
        else -> "置信度 粗略" to ChipTone.WARN
    }
    StatusChip(
        text = label,
        tone = tone,
        modifier = modifier.semantics { contentDescription = "$label，$percent%" },
    )
}

/** 推荐理由行：小形状圆点 + 文本。 */
@Composable
fun ReasonRow(text: String, tone: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary) {
    Row(modifier = Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = 7.dp)
                .size(6.dp)
                .background(tone, CircleShape),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 计划页「作息建议」卡。
 * 状态：loading（无数据时 skeleton）/ error / empty / normal。
 */
@Composable
fun RecommendationCard(
    recommendation: SleepRecommendation?,
    loading: Boolean,
    error: String?,
    todayRinging: Boolean,
    ringingDayLabel: String,
    onRetry: () -> Unit,
    onApply: () -> Unit,
    onOpenSettings: () -> Unit,
    onImportTimetable: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors
    SleepChimeCard(modifier = modifier, shape = MaterialTheme.shapes.largeIncreased) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.semantics { contentDescription = "推荐作息" },
        ) {
            SectionHeader("作息建议", modifier = Modifier.weight(1f))
            recommendation?.let { ConfidenceChip(it.confidence) }
        }

        when {
            loading && recommendation == null -> {
                Spacer(Modifier.height(10.dp))
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp))
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "正在结合课程表与历史计算…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                SkeletonLine(widthFraction = 0.55f)
                Spacer(Modifier.height(8.dp))
                SkeletonLine(widthFraction = 0.8f)
            }

            error != null -> {
                Spacer(Modifier.height(10.dp))
                WarningBanner(text = error, onClick = onRetry)
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onRetry) { Text("重新计算") }
            }

            recommendation == null -> {
                Spacer(Modifier.height(10.dp))
                Text("还缺少数据", style = MaterialTheme.typography.titleMediumEmphasized)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "导入课程表或先睡一晚，建议会更准。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(onClick = onImportTimetable) { Text("导入课程表") }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = onOpenSettings) { Text("调整参数") }
                }
            }

            else -> {
                val rec = recommendation
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "推荐上床",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        Text(
                            formatClock(rec.recommendedBedtime),
                            style = MaterialTheme.typography.displaySmallEmphasized.copy(fontFeatureSettings = "tnum"),
                            color = scheme.onSurface,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "建议起床",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        Text(
                            formatClock(rec.targetWake),
                            style = MaterialTheme.typography.displaySmallEmphasized.copy(fontFeatureSettings = "tnum"),
                            color = scheme.primary,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "预计睡眠 ${formatExpectedSleep(rec.expectedSleepMinutes)} · 目标 ${formatMinutes(rec.targetSleepMinutes.toLong())}",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                rec.earliestClass?.let { earliest ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "明日最早课 ${earliest.summary} ${formatClock(earliest.startInstant())}",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (rec.cycleAligned) {
                    Spacer(Modifier.height(8.dp))
                    StatusChip("90 分钟周期对齐", tone = ChipTone.CALIBRATED)
                }
                if (rec.reasons.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    rec.reasons.take(4).forEach { reason ->
                        ReasonRow(text = reason, tone = semantic.onset)
                    }
                }
                if (rec.recommendedBedtime.isBefore(java.time.Instant.now())) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "建议的上床时间已过，明天会重新计算。",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.calibrated,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onApply, enabled = todayRinging) {
                        Text(if (todayRinging) "设为今晚闹钟" else "今晚不响铃")
                    }
                    Spacer(Modifier.width(4.dp))
                    TextButton(onClick = onOpenSettings) { Text("调整参数") }
                }
                if (!todayRinging) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "今天（$ringingDayLabel）不在响铃日，可在响铃日卡里调整。",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.warning,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "更新于 ${formatClock(rec.generatedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 计划页「睡前提醒」卡。 */
@Composable
fun BedtimeReminderCard(
    reminder: ReminderUi,
    notifPermission: Boolean,
    onChangeEnabled: (Boolean) -> Unit,
    onLeadChange: (Int) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors
    SleepChimeCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeader("睡前提醒", modifier = Modifier.weight(1f))
            Switch(
                checked = reminder.enabled,
                onCheckedChange = onChangeEnabled,
                modifier = Modifier.semantics { contentDescription = "睡前提醒开关" },
            )
        }
        if (reminder.enabled) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("提前量", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = "在推荐上床时间前提醒一次",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                NumberStepper(
                    value = reminder.leadMinutes,
                    min = 15,
                    max = 180,
                    step = 15,
                    suffix = " 分钟",
                    onChange = onLeadChange,
                    modifier = Modifier.semantics { contentDescription = "提前 ${reminder.leadMinutes} 分钟" },
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (reminder.nextReminderAt != null) {
                        "下次提醒：${formatRelativeClock(reminder.nextReminderAt)}"
                    } else {
                        "等待排定（推荐时间确定后自动排定）"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (reminder.nextReminderAt != null) {
                    StatusChip("已排定", tone = ChipTone.READY)
                } else {
                    StatusChip("未排定", tone = ChipTone.NEUTRAL)
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "到点会收到一条通知，可稍后 30 分钟。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            if (!notifPermission) {
                Spacer(Modifier.height(8.dp))
                WarningBanner(text = "通知权限未开启，睡前提醒可能收不到。", onClick = onRetry)
            }
        } else {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "开启后会在推荐上床时间前提醒一次。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        reminder.nextRecommendedBedtime?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "推荐上床：${formatRelativeClock(it)}",
                style = MaterialTheme.typography.bodySmall,
                color = semantic.calibrated,
            )
        }
    }
}

@Composable
private fun SkeletonLine(widthFraction: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth(widthFraction)
            .height(14.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.small),
    )
}
