package com.halo.sleepchime.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.core.AppRepository
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.core.model.HistoryEntry
import com.halo.sleepchime.core.model.HistoryOutcome
import com.halo.sleepchime.core.model.SleepKind
import com.halo.sleepchime.ui.components.ChipTone
import com.halo.sleepchime.ui.components.ConfirmDialog
import com.halo.sleepchime.ui.components.EmptyState
import com.halo.sleepchime.ui.components.SectionHeader
import com.halo.sleepchime.ui.components.SleepChimeCard
import com.halo.sleepchime.ui.components.SourceBadge
import com.halo.sleepchime.ui.components.StatTile
import com.halo.sleepchime.ui.components.StatusChip
import com.halo.sleepchime.ui.components.WarningBanner
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.formatClock
import com.halo.sleepchime.ui.util.formatDateShort
import com.halo.sleepchime.ui.util.formatElapsed
import com.halo.sleepchime.ui.util.formatLagMinutes
import com.halo.sleepchime.ui.util.formatMinutes
import com.halo.sleepchime.ui.util.formatWeekday
import com.halo.sleepchime.ui.util.kindLabel
import com.halo.sleepchime.ui.util.outcomeLabel
import java.time.ZoneId
import kotlin.math.roundToLong

private const val CHART_START_MINUTES = 20 * 60 // 20:00
private const val CHART_SPAN_MINUTES = 14 * 60 // 到次日 10:00

@Composable
fun HistoryScreen(
    state: AppUiState,
    repository: AppRepository,
    onOpenHome: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    var range by remember { mutableIntStateOf(7) }
    val all = state.history
    val entries = remember(all, range) {
        all.take(range).sortedBy { it.onsetAt }
    }
    val zone = ZoneId.systemDefault()
    var pendingDelete by remember { mutableStateOf<HistoryEntry?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Spacer(Modifier.height(12.dp))
                Text("历史", style = MaterialTheme.typography.headlineMediumEmphasized)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (range == 7) "最近 7 晚" else "最近 30 晚",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { repository.refreshHealthConnectAsync() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "刷新历史")
            }
            if (all.isNotEmpty()) {
                TextButton(onClick = { confirmClear = true }) {
                    Text(
                        text = "清空",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = range == 7,
                onClick = { range = 7 },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                label = { Text("7 晚") },
            )
            SegmentedButton(
                selected = range == 30,
                onClick = { range = 30 },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                label = { Text("30 晚") },
            )
        }
        Spacer(Modifier.height(16.dp))

        if (entries.isEmpty()) {
            EmptyState(
                title = "还没有记录",
                text = "今晚检测到入睡后，这里会出现第一条。",
                ctaText = "回今晚开启守护",
                onCta = onOpenHome,
            )
        } else {
            val summary = remember(entries) { summarize(entries, zone) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(
                    label = "平均入睡",
                    value = summary.avgOnsetText,
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    label = "平均睡眠",
                    value = formatElapsed(summary.avgDurationMinutes),
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    label = "校准误差",
                    value = formatLagMinutes(summary.avgLagMinutes),
                    caption = if (summary.calibratedCount == 0) "未校准" else "${summary.calibratedCount} 晚有手环数据",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(16.dp))
            SleepChartCard(entries)
            Spacer(Modifier.height(16.dp))
            SectionHeader("每晚详情")
            Spacer(Modifier.height(8.dp))
            entries.reversed().forEach { entry ->
                HistoryEntryCard(entry = entry, onDelete = { pendingDelete = entry })
                Spacer(Modifier.height(10.dp))
            }
            Text(
                text = "校准误差 = 手环判定入睡 − 勿扰触发时刻。正值表示手环更早。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        val hcError = state.healthConnect.lastError
        if (hcError != null) {
            Spacer(Modifier.height(16.dp))
            WarningBanner(
                text = "读取历史失败：$hcError",
                onClick = { repository.refreshHealthConnectAsync() },
            )
        }
        if (all.size < range && all.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "仅记录最近 ${all.size} 晚",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.navigationBarsPadding())
        Spacer(Modifier.height(24.dp))
    }

    pendingDelete?.let { entry ->
        ConfirmDialog(
            title = "删除这条记录？",
            text = "只删除本机眠钟的历史记录，不影响手环 / Health Connect 中的原始数据。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                pendingDelete = null
                val ok = runCatching { repository.deleteHistoryEntry(entry.id) }.getOrDefault(false)
                if (!ok) repository.postMessage("删除失败", "记录可能已不存在")
            },
            onDismiss = { pendingDelete = null },
        )
    }
    if (confirmClear) {
        ConfirmDialog(
            title = "清空全部历史？",
            text = "将删除本机眠钟中全部 ${all.size} 条睡眠历史，不影响手环 / Health Connect 中的原始数据。",
            confirmText = "清空",
            danger = true,
            onConfirm = {
                confirmClear = false
                runCatching { repository.clearHistory() }
                repository.postMessage("已清空历史", null)
            },
            onDismiss = { confirmClear = false },
        )
    }
}

private data class HistorySummary(
    val avgOnsetText: String,
    val avgDurationMinutes: Long,
    val avgLagMinutes: Long?,
    val calibratedCount: Int,
)

private fun summarize(entries: List<HistoryEntry>, zone: ZoneId): HistorySummary {
    fun fromTwenty(instant: java.time.Instant): Float {
        val zoned = instant.atZone(zone)
        val minutes = zoned.hour * 60 + zoned.minute
        return if (minutes >= CHART_START_MINUTES) (minutes - CHART_START_MINUTES).toFloat() else (minutes + 240).toFloat()
    }
    val onsets = entries.map { fromTwenty(it.onsetAt) }
    val avg = if (onsets.isEmpty()) 0f else onsets.average().toFloat()
    val totalMinutes = (CHART_START_MINUTES + avg).roundToLong()
    val normalized = if (totalMinutes >= 24 * 60) totalMinutes - 24 * 60 else totalMinutes
    val onsetText = "%02d:%02d".format(normalized / 60, normalized % 60)
    val durations = entries.mapNotNull { entry ->
        entry.ringAt?.let { java.time.Duration.between(entry.onsetAt, it).toMinutes() }
            ?: entry.bandEnd?.let { java.time.Duration.between(entry.onsetAt, it).toMinutes() }
    }
    val lags = entries.mapNotNull { it.detectionLagMinutes }
    return HistorySummary(
        avgOnsetText = onsetText,
        avgDurationMinutes = if (durations.isEmpty()) 0 else durations.average().roundToLong(),
        avgLagMinutes = if (lags.isEmpty()) null else lags.average().roundToLong(),
        calibratedCount = entries.count { it.calibrated || it.detectionLagMinutes != null },
    )
}

@Composable
private fun SleepChartCard(entries: List<HistoryEntry>) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors
    val onsetColor = semantic.onset
    val calibratedColor = semantic.calibrated
    val yLabels = listOf("20:00", "00:00", "04:00", "08:00", "10:00")
    SleepChimeCard(shape = MaterialTheme.shapes.largeIncreased) {
        SectionHeader("最近睡眠时间轴")
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().height(190.dp)) {
            Column(
                modifier = Modifier
                    .width(44.dp)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                yLabels.forEach {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(vertical = 4.dp),
            ) {
                val count = entries.size.coerceAtLeast(1)
                val slotWidth = size.width / count
                val barWidth = (slotWidth * 0.44f).coerceAtLeast(4.dp.toPx())
                val corner = CornerRadius(barWidth / 2f, barWidth / 2f)

                // 网格线
                val gridColor = scheme.outlineVariant.copy(alpha = 0.5f)
                listOf(0f, 0.25f, 0.5f, 0.75f, 1f).forEach { fraction ->
                    val y = size.height * fraction
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1f,
                    )
                }

                entries.forEachIndexed { index, entry ->
                    val centerX = slotWidth * (index + 0.5f)
                    val startFraction = fromTwentyRatio(entry.onsetAt)
                    val endInstant = entry.ringAt ?: entry.bandEnd ?: entry.dismissedAt
                    val endFraction = if (endInstant != null) fromTwentyRatio(endInstant) else startFraction
                    val topFraction = minOf(startFraction, endFraction).coerceIn(0f, 1f)
                    val bottomFraction = maxOf(startFraction, endFraction).coerceIn(0f, 1f)
                    val top = topFraction * size.height
                    val bottom = bottomFraction * size.height
                    val height = (bottom - top).coerceAtLeast(6.dp.toPx())
                    drawRoundRect(
                        color = onsetColor.copy(alpha = if (entry.kind == SleepKind.NAP) 0.55f else 0.85f),
                        topLeft = Offset(centerX - barWidth / 2f, top),
                        size = Size(barWidth, height),
                        cornerRadius = corner,
                    )
                    val bandStart = entry.bandStart
                    if (bandStart != null) {
                        val bandFraction = fromTwentyRatio(bandStart).coerceIn(0f, 1f)
                        drawCircle(
                            color = calibratedColor,
                            radius = barWidth * 0.30f,
                            center = Offset(centerX, bandFraction * size.height),
                        )
                    }
                    if (index == entries.lastIndex) {
                        drawRoundRect(
                            color = onsetColor,
                            topLeft = Offset(centerX - barWidth / 2f, top),
                            size = Size(barWidth, height),
                            cornerRadius = corner,
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().padding(start = 44.dp)) {
            entries.forEach { entry ->
                Text(
                    text = formatWeekday(entry.onsetAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChartLegendDot(onsetColor, "睡眠区间")
            Spacer(Modifier.width(14.dp))
            ChartLegendDot(calibratedColor, "手环真实入睡")
        }
    }
}

@Composable
private fun ChartLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .width(10.dp)
                .height(10.dp)
                .padding(0.dp)
                .then(Modifier),
        ) {
            Canvas(Modifier.fillMaxSize()) { drawCircle(color = color) }
        }
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun fromTwentyRatio(instant: java.time.Instant): Float {
    val zoned = instant.atZone(ZoneId.systemDefault())
    val minutes = zoned.hour * 60 + zoned.minute
    val fromStart = if (minutes >= CHART_START_MINUTES) {
        minutes - CHART_START_MINUTES
    } else {
        minutes + (24 * 60 - CHART_START_MINUTES)
    }
    return (fromStart.toFloat() / CHART_SPAN_MINUTES.toFloat()).coerceIn(0f, 1f)
}

@Composable
private fun HistoryEntryCard(entry: HistoryEntry, onDelete: () -> Unit) {
    val semantic = MaterialTheme.sleepChimeColors
    SleepChimeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = formatDateShort(entry.onsetAt),
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = formatWeekday(entry.onsetAt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            StatusChip(
                text = kindLabel(entry.kind),
                tone = if (entry.kind == SleepKind.NIGHT) ChipTone.ARMED else ChipTone.ONSET,
            )
            Spacer(Modifier.weight(1f))
            val outcome = entry.outcome
            StatusChip(
                text = outcomeLabel(outcome),
                tone = when (outcome) {
                    HistoryOutcome.DISMISSED -> ChipTone.READY
                    HistoryOutcome.SNOOZED_THEN_DISMISSED -> ChipTone.ONSET
                    HistoryOutcome.MISSED -> ChipTone.WARN
                    HistoryOutcome.CANCELLED_EARLY_WAKE -> ChipTone.CALIBRATED
                    else -> ChipTone.NEUTRAL
                },
            )
            IconButton(
                onClick = onDelete,
                modifier = Modifier.semantics { contentDescription = "删除这条记录" },
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${formatClock(entry.onsetAt)} → ${entry.ringAt?.let { formatClock(it) } ?: "--:--"}",
                style = MaterialTheme.typography.titleMediumEmphasized.copy(fontFeatureSettings = "tnum"),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = formatMinutes(entry.targetMinutes.toLong()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            SourceBadge(entry.source)
            if (entry.calibrated || entry.detectionLagMinutes != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "校准 ${formatLagMinutes(entry.detectionLagMinutes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.calibrated,
                )
            }
            Spacer(Modifier.weight(1f))
            if (entry.bandStart != null) {
                Text(
                    text = "手环 ${formatClock(entry.bandStart)} 入睡",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
