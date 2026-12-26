package com.halo.sleepchime.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.BuildConfig
import com.halo.sleepchime.core.AppRepository
import com.halo.sleepchime.core.model.AppSettings
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.ui.components.AiSettingsCard
import com.halo.sleepchime.ui.components.RoutineSettingsCard
import com.halo.sleepchime.ui.components.SectionHeader
import com.halo.sleepchime.ui.components.XiaomiSettingsCard
import com.halo.sleepchime.ui.components.SleepChimeCard
import com.halo.sleepchime.ui.theme.ThemeMode
import com.halo.sleepchime.ui.util.formatMinutes
import com.halo.sleepchime.ui.util.formatWeekday
import java.time.DayOfWeek
import java.time.LocalTime

/** debug 导航 `settings-ai` 可直接滚到指定区块。 */
enum class SettingsSection { TOP, AI, XIAOMI }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(
    state: AppUiState,
    repository: AppRepository,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    onOpenSetup: () -> Unit,
    onOpenPlan: () -> Unit = {},
    focusSection: SettingsSection = SettingsSection.TOP,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val settings = state.settings
    val scrollState = rememberScrollState()
    var aiSectionY by remember { mutableIntStateOf(0) }
    var xiaomiSectionY by remember { mutableIntStateOf(0) }
    LaunchedEffect(focusSection, aiSectionY, xiaomiSectionY) {
        val target = when (focusSection) {
            SettingsSection.AI -> aiSectionY
            SettingsSection.XIAOMI -> xiaomiSectionY
            SettingsSection.TOP -> 0
        }
        // debug 导航要求「直达区块」：瞬时滚动，保证 QA 截图稳定（用户操作仍可自然滚动）。
        if (target > 0) scrollState.scrollTo(target)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Text("设置", style = MaterialTheme.typography.headlineMediumEmphasized)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "按你的作息调整",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))

        // 主题
        SettingsCard("主题") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { mode ->
                    ToggleButton(
                        checked = themeMode == mode,
                        onCheckedChange = { if (it) onThemeModeChange(mode) },
                        modifier = Modifier.weight(1f),
                        content = {
                            Text(
                                text = when (mode) {
                                    ThemeMode.NIGHT -> "夜息"
                                    ThemeMode.MORNING -> "晨光"
                                    ThemeMode.SYSTEM -> "跟随系统"
                                },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            SettingSwitchRow(
                title = "动态取色",
                description = if (android.os.Build.VERSION.SDK_INT >= 31) {
                    "使用壁纸颜色生成主题（Android 12+）"
                } else {
                    "需要 Android 12+，当前设备不可用"
                },
                checked = settings.dynamicColor,
                enabled = android.os.Build.VERSION.SDK_INT >= 31,
                onCheckedChange = { enabled -> repository.updateSettings { it.copy(dynamicColor = enabled) } },
            )
        }
        Spacer(Modifier.height(20.dp))

        // 睡眠规则
        SettingsCard("睡眠规则") {
            SettingLabel("夜间睡眠时长", formatMinutes(settings.nightMinutes.toLong()))
            Spacer(Modifier.height(8.dp))
            DurationButtonGroup(
                values = listOf(360, 390, 420, 450, 480),
                label = { minutes ->
                    when (minutes) {
                        360 -> "6h"
                        390 -> "6.5h"
                        420 -> "7h"
                        450 -> "7.5h"
                        480 -> "8h"
                        else -> "${minutes / 60}h"
                    }
                },
                current = settings.nightMinutes,
                onSelected = { minutes ->
                    repository.updateSettings { s ->
                        s.copy(
                            nightMinutes = minutes,
                            weekdayNightMinutes = if (s.weekdayNightMinutes.isEmpty()) {
                                emptyMap()
                            } else {
                                DayOfWeek.entries.associateWith { minutes }
                            },
                        )
                    }
                },
            )
            Spacer(Modifier.height(16.dp))
            SettingLabel("白天小睡时长", formatMinutes(settings.dayMinutes.toLong()))
            Spacer(Modifier.height(8.dp))
            DurationButtonGroup(
                values = listOf(30, 45, 60, 90),
                label = { minutes ->
                    when (minutes) {
                        30 -> "30m"
                        45 -> "45m"
                        60 -> "1h"
                        90 -> "1.5h"
                        else -> "${minutes}m"
                    }
                },
                current = settings.dayMinutes,
                onSelected = { minutes -> repository.updateSettings { it.copy(dayMinutes = minutes) } },
            )
            Spacer(Modifier.height(16.dp))
            SettingLabel("夜间时段", "${settings.nightStart} – ${settings.nightEnd}")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NightWindowPreset(LocalTime.of(19, 0), LocalTime.of(7, 0), settings) { start, end ->
                    repository.updateSettings { it.copy(nightStart = start, nightEnd = end) }
                }
                NightWindowPreset(LocalTime.of(20, 0), LocalTime.of(8, 0), settings) { start, end ->
                    repository.updateSettings { it.copy(nightStart = start, nightEnd = end) }
                }
                NightWindowPreset(LocalTime.of(21, 0), LocalTime.of(9, 0), settings) { start, end ->
                    repository.updateSettings { it.copy(nightStart = start, nightEnd = end) }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "按星期设置夜间时长",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = settings.weekdayNightMinutes.isNotEmpty(),
                    onCheckedChange = { enabled ->
                        repository.updateSettings { s ->
                            s.copy(
                                weekdayNightMinutes = if (enabled) {
                                    DayOfWeek.entries.associateWith { s.nightMinutes }
                                } else {
                                    emptyMap()
                                },
                            )
                        }
                    },
                    modifier = Modifier.semantics { contentDescription = "按星期设置夜间时长" },
                )
            }
            if (settings.weekdayNightMinutes.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                DayOfWeek.entries.forEach { day ->
                    WeekdayNightDurationRow(
                        day = day,
                        minutes = settings.nightMinutesFor(day),
                        onChange = { minutes ->
                            repository.updateSettings { s ->
                                s.copy(weekdayNightMinutes = s.weekdayNightMinutes + (day to minutes))
                            }
                        },
                    )
                }
                TextButton(
                    onClick = { repository.updateSettings { it.copy(weekdayNightMinutes = emptyMap()) } },
                ) { Text("恢复统一时长") }
            }
        }
        Spacer(Modifier.height(20.dp))

        // 作息与提醒（v0.2）
        RoutineSettingsCard(
            state = state,
            onUpdate = { transform -> repository.updateSettings(transform) },
            onOpenPlan = onOpenPlan,
        )
        Spacer(Modifier.height(20.dp))

        // 触发与行为
        SettingsCard("触发与行为") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToggleButton(
                    checked = settings.useDndTrigger,
                    onCheckedChange = { enabled -> repository.updateSettings { it.copy(useDndTrigger = enabled) } },
                    modifier = Modifier.weight(1f),
                    content = { Text("勿扰触发", style = MaterialTheme.typography.labelMedium) },
                )
                ToggleButton(
                    checked = settings.useHealthConnect,
                    onCheckedChange = { enabled -> repository.updateSettings { it.copy(useHealthConnect = enabled) } },
                    modifier = Modifier.weight(1f),
                    content = { Text("手环校准", style = MaterialTheme.typography.labelMedium) },
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "读取 Health Connect 睡眠记录校准真实入睡时刻；小米运动健康未同步到 Health Connect 时会自动跳过。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            SettingSwitchRow(
                title = "早醒自动取消闹钟",
                checked = settings.autoCancelOnWake,
                onCheckedChange = { enabled -> repository.updateSettings { it.copy(autoCancelOnWake = enabled) } },
            )
            SettingSwitchRow(
                title = "持续监测",
                checked = settings.continuousMonitoring,
                onCheckedChange = { enabled -> repository.updateSettings { it.copy(continuousMonitoring = enabled) } },
            )
            Spacer(Modifier.height(12.dp))
            SettingLabel("稍后提醒间隔", formatMinutes(settings.snoozeMinutes.toLong()))
            Spacer(Modifier.height(8.dp))
            DurationButtonGroup(
                values = listOf(5, 10, 15, 20),
                label = { minutes -> "$minutes 分" },
                current = settings.snoozeMinutes,
                onSelected = { minutes -> repository.updateSettings { it.copy(snoozeMinutes = minutes) } },
            )
        }
        Spacer(Modifier.height(20.dp))

        // 云雀（v0.2）
        AiSettingsCard(
            modifier = Modifier.onGloballyPositioned { aiSectionY = it.positionInParent().y.toInt() },
            ai = state.ai,
            apiKeyConfigured = state.ai.hasApiKey,
            onMessage = { text, detail -> repository.postMessage(text, detail) },
        )
        Spacer(Modifier.height(20.dp))

        // 小米账号（v0.2）
        XiaomiSettingsCard(
            modifier = Modifier.onGloballyPositioned { xiaomiSectionY = it.positionInParent().y.toInt() },
            xiaomi = state.xiaomi,
            allowCloudForAi = settings.xiaomiCloudEnabled,
            onUpdate = { transform -> repository.updateSettings(transform) },
            repository = repository,
            onMessage = { text, detail -> repository.postMessage(text, detail) },
        )
        Spacer(Modifier.height(20.dp))

        // 演示与调试
        SettingsCard("演示与调试") {
            SettingSwitchRow(
                title = "演示模式",
                description = "用几十秒走完从入睡到响铃的完整流程",
                checked = settings.demo.enabled || state.demoRunning,
                onCheckedChange = { enabled -> repository.setDemoMode(enabled, settings.demo.alarmAfterSeconds) },
            )
            Spacer(Modifier.height(8.dp))
            DurationButtonGroup(
                values = listOf(60, 300),
                label = { if (it < 60) "${it}s" else "${it / 60}min" },
                current = settings.demo.alarmAfterSeconds,
                onSelected = { seconds -> repository.setDemoMode(settings.demo.enabled, seconds) },
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        repository.setDemoMode(true, settings.demo.alarmAfterSeconds)
                        repository.simulateSleep(0)
                    },
                    enabled = !state.demoRunning,
                ) { Text("开始演示") }
                if (state.demoRunning) {
                    OutlinedButton(
                        onClick = {
                            repository.setDemoMode(false)
                            repository.simulateWake()
                        },
                    ) { Text("结束演示") }
                }
            }
            if (BuildConfig.DEBUG) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "调试操作（仅 debug 构建）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Row {
                    TextButton(onClick = { repository.simulateSleep(0) }) { Text("模拟入睡") }
                    TextButton(onClick = { repository.simulateWake() }) { Text("模拟醒来") }
                    TextButton(onClick = { repository.simulateBandRecord(25) }) { Text("注入手环") }
                }
                Row {
                    TextButton(onClick = { repository.refreshPermissionsAsync() }) { Text("刷新权限") }
                    TextButton(onClick = { repository.refreshHealthConnectAsync() }) { Text("同步手环") }
                }
            }
        }
        Spacer(Modifier.height(20.dp))

        // 权限
        SettingsCard("权限") {
            Text(
                text = "通知 / 精确闹钟 / 勿扰访问 / Health Connect / Shizuku / 电池白名单",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = onOpenSetup, modifier = Modifier.fillMaxWidth()) {
                Text("打开权限健康检查")
            }
        }
        Spacer(Modifier.height(20.dp))

        // 关于
        SettingsCard("关于") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("眠钟 SleepChime", style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.weight(1f))
                Text(
                    text = "版本 ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "睡眠检测来自系统勿扰状态；手环校准来自 Mi Fitness 写入 Health Connect 的睡眠记录。所有数据只保存在本机，眠钟不联网、不上传任何睡眠或权限数据。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.navigationBarsPadding())
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        SectionHeader(title)
        Spacer(Modifier.height(8.dp))
        SleepChimeCard { content() }
    }
}

@Composable
private fun SettingLabel(title: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    description: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!description.isNullOrBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/** M3 Expressive 的 ButtonGroup：单选用法（toggleableItem + 互斥）。 */
@Composable
private fun DurationButtonGroup(
    values: List<Int>,
    current: Int,
    label: (Int) -> String,
    onSelected: (Int) -> Unit,
) {
    ButtonGroup(
        overflowIndicator = {},
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        values.forEach { value ->
            toggleableItem(
                checked = value == current,
                label = label(value),
                onCheckedChange = { if (it) onSelected(value) },
                weight = 1f,
            )
        }
    }
}

@Composable
private fun NightWindowPreset(
    start: LocalTime,
    end: LocalTime,
    settings: AppSettings,
    onSelected: (LocalTime, LocalTime) -> Unit,
) {
    val selected = settings.nightStart == start && settings.nightEnd == end
    FilterChip(
        selected = selected,
        onClick = { onSelected(start, end) },
        label = { Text("${start}–${end}", style = MaterialTheme.typography.labelSmall) },
    )
}

/** 按星期夜间时长：一行 = 星期 + 时长 + −/＋（15 分钟步进，4–10 小时）。 */
@Composable
private fun WeekdayNightDurationRow(
    day: DayOfWeek,
    minutes: Int,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .semantics { contentDescription = "${formatWeekday(day)}夜间时长 ${formatMinutes(minutes.toLong())}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = formatWeekday(day),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = formatMinutes(minutes.toLong()),
            style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.primary,
        )
        TextButton(
            onClick = { onChange((minutes - 15).coerceAtLeast(240)) },
            enabled = minutes > 240,
        ) { Text("−", style = MaterialTheme.typography.titleMediumEmphasized) }
        TextButton(
            onClick = { onChange((minutes + 15).coerceAtMost(600)) },
            enabled = minutes < 600,
        ) { Text("＋", style = MaterialTheme.typography.titleMediumEmphasized) }
    }
}
