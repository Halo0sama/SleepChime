package com.halo.sleepchime.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.halo.sleepchime.ui.util.formatWeekday
import com.halo.sleepchime.ui.util.formatWeekdayCompact
import java.time.DayOfWeek

/** 响铃日快捷预设。 */
enum class WeekdayPreset { WORKDAYS, EVERYDAY, OFF }

val WorkdaySet: Set<DayOfWeek> =
    setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)

val EverydaySet: Set<DayOfWeek> = DayOfWeek.entries.toSet()

/**
 * 响铃日多选：7 个等宽 M3 Expressive ToggleButton（一…日）+ 快捷 FilterChip。
 *
 * v0.2.1：从 ButtonGroup 换成 ToggleButton 行 —— 固定 52dp 高 + Box 居中 + 显式 lineHeight，
 * 修复中文单字（一/二/三…）在 chip 内垂直偏移/字形不居中的问题；每个 chip 带完整 contentDescription。
 */
@Composable
fun WeekdaySelector(
    selected: Set<DayOfWeek>,
    onToggle: (DayOfWeek) -> Unit,
    onPreset: (WeekdayPreset) -> Unit,
    modifier: Modifier = Modifier,
    lockedDays: Set<DayOfWeek> = emptySet(),
    presetsEnabled: Boolean = true,
) {
    val preset = when {
        selected.isEmpty() -> WeekdayPreset.OFF
        selected == EverydaySet -> WeekdayPreset.EVERYDAY
        selected == WorkdaySet -> WeekdayPreset.WORKDAYS
        else -> null
    }
    Column(
        modifier = modifier.semantics {
            contentDescription = "响铃日选择：" + selected.sortedBy { it.value }.joinToString("、") { formatWeekday(it) }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DayOfWeek.entries.forEach { day ->
                val checked = day in selected
                val locked = day in lockedDays
                val stateText = when {
                    locked -> "不可修改"
                    checked -> "响铃"
                    else -> "不响"
                }
                ToggleButton(
                    checked = checked,
                    onCheckedChange = { onToggle(day) },
                    enabled = !locked,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .semantics { contentDescription = "${formatWeekday(day)}$stateText" },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = formatWeekdayCompact(day),
                            style = MaterialTheme.typography.titleMediumEmphasized.copy(
                                lineHeight = 22.sp,
                                textAlign = TextAlign.Center,
                            ),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "快捷设置响铃日" },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PresetChip("工作日", preset == WeekdayPreset.WORKDAYS, presetsEnabled) { onPreset(WeekdayPreset.WORKDAYS) }
            PresetChip("每天", preset == WeekdayPreset.EVERYDAY, presetsEnabled) { onPreset(WeekdayPreset.EVERYDAY) }
            PresetChip("关闭", preset == WeekdayPreset.OFF, presetsEnabled) { onPreset(WeekdayPreset.OFF) }
        }
    }
}

@Composable
private fun PresetChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
    )
}
