package com.halo.sleepchime.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.core.AppRepository
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.core.model.DetectionSource
import com.halo.sleepchime.core.model.HealthConnectStatus
import com.halo.sleepchime.core.model.Phase
import java.time.LocalDate
import java.time.ZoneId
import com.halo.sleepchime.ui.components.ChipTone
import com.halo.sleepchime.ui.components.ConfirmDialog
import com.halo.sleepchime.ui.components.ExpressiveCountdown
import com.halo.sleepchime.ui.components.PermissionMiniRow
import com.halo.sleepchime.ui.components.PulsingDot
import com.halo.sleepchime.ui.components.ButlerAvatar
import com.halo.sleepchime.ui.components.IdleTonightHero
import com.halo.sleepchime.ui.components.SectionHeader
import com.halo.sleepchime.ui.components.SleepChimeCard
import com.halo.sleepchime.ui.components.SleepOrb
import com.halo.sleepchime.ui.components.SourceBadge
import com.halo.sleepchime.ui.components.StarField
import com.halo.sleepchime.ui.components.StatTile
import com.halo.sleepchime.ui.components.StatusChip
import com.halo.sleepchime.ui.components.WarningBanner
import com.halo.sleepchime.ui.components.TomorrowPlanCard
import com.halo.sleepchime.ui.components.WavyProgressBar
import com.halo.sleepchime.ui.components.WeekdaySummaryCard
import com.halo.sleepchime.ui.theme.ThemeMode
import com.halo.sleepchime.ui.theme.isDark
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.formatClock
import com.halo.sleepchime.ui.util.formatElapsed
import com.halo.sleepchime.ui.util.formatLagMinutes
import com.halo.sleepchime.ui.util.formatMinutes
import com.halo.sleepchime.ui.util.kindLabel
import com.halo.sleepchime.ui.util.sourceConfidence
import com.halo.sleepchime.ui.util.sourceLabel
import kotlin.math.roundToInt

@Composable
fun HomeScreen(
    state: AppUiState,
    repository: AppRepository,
    themeMode: ThemeMode,
    onToggleTheme: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlan: () -> Unit = {},
    onOpenChat: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
) {
    val scheme = MaterialTheme.colorScheme
    val dark = themeMode.isDark(isSystemInDarkTheme())

    var showManualConfirm by remember { mutableStateOf(false) }
    var showWakeConfirm by remember { mutableStateOf(false) }
    var showCancelConfirm by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(320.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            scheme.primary.copy(alpha = 0.12f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )
        StarField(Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
        ) {
            Box(Modifier.weight(1f)) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
                ) {
                    HomeTopBar(
                        phase = state.phase,
                        dark = dark,
                        onToggleTheme = onToggleTheme,
                        onOpenChat = onOpenChat,
                        butlerWarning = state.settings.ai.enabled && !state.ai.hasApiKey,
                    )
                    when (state.phase) {
                        Phase.IDLE -> IdleContent(
                            state = state,
                            repository = repository,
                            onOpenSetup = onOpenSetup,
                            onOpenSettings = onOpenSettings,
                            onOpenPlan = onOpenPlan,
                        )

                        Phase.ARMED -> ArmedContent(
                            state = state,
                            repository = repository,
                            onOpenSetup = onOpenSetup,
                        )

                        Phase.RINGING -> RingingFallback()
                    }
                    // 底部安全区：除了 Scaffold innerPadding 外再留出导航栏/手势条高度
                    Spacer(Modifier.navigationBarsPadding())
                    Spacer(Modifier.height(24.dp))
                }
                // 底部渐隐：让滚动内容在 FloatingToolbar 上方自然淡出，避免"被工具栏压住"的观感
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(28.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, scheme.background),
                            ),
                        ),
                )
            }
            HomeBottomArea(
                state = state,
                repository = repository,
                onAskManual = { showManualConfirm = true },
                onAskWake = { showWakeConfirm = true },
                onAskCancel = { showCancelConfirm = true },
                onOpenSettings = onOpenSettings,
            )
        }
    }

    if (showManualConfirm) {
        ConfirmDialog(
            title = "标记为已入睡？",
            text = "将按当前规则为你设好闹钟：夜间 ${formatMinutes(state.settings.nightMinutesFor(LocalDate.now().dayOfWeek).toLong())}、白天小睡 ${formatMinutes(state.settings.dayMinutes.toLong())}。",
            confirmText = "开始计时",
            onConfirm = {
                showManualConfirm = false
                repository.manualSleep()
            },
            onDismiss = { showManualConfirm = false },
        )
    }
    if (showWakeConfirm) {
        ConfirmDialog(
            title = "确定已经醒了？",
            text = "将取消闹钟并记录本次早醒。",
            confirmText = "我醒了",
            onConfirm = {
                showWakeConfirm = false
                repository.manualWake()
            },
            onDismiss = { showWakeConfirm = false },
        )
    }
    if (showCancelConfirm) {
        ConfirmDialog(
            title = "取消今晚的闹钟？",
            text = "今晚将不再自动设置闹钟。",
            confirmText = "取消闹钟",
            danger = true,
            onConfirm = {
                showCancelConfirm = false
                repository.cancelAlarm()
            },
            onDismiss = { showCancelConfirm = false },
        )
    }
}

// ---------------------------------------------------------------------------
// 顶栏
// ---------------------------------------------------------------------------

@Composable
private fun HomeTopBar(
    phase: Phase,
    dark: Boolean,
    onToggleTheme: () -> Unit,
    onOpenChat: () -> Unit,
    butlerWarning: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 0.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                text = "眠钟",
                style = MaterialTheme.typography.titleLargeEmphasized,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(4.dp))
            when (phase) {
                Phase.IDLE -> StatusChip("待命", tone = ChipTone.NEUTRAL)
                Phase.ARMED -> Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsingDot(MaterialTheme.sleepChimeColors.alarm)
                    Spacer(Modifier.width(6.dp))
                    StatusChip("守护中", tone = ChipTone.ARMED)
                }

                Phase.RINGING -> StatusChip("响铃中", tone = ChipTone.WARN)
            }
        }
        Spacer(Modifier.weight(1f))
        ButlerAvatar(
            size = 40.dp,
            showWarningDot = butlerWarning,
            contentDescription = "打开云雀",
            onClick = onOpenChat,
        )
        Spacer(Modifier.width(4.dp))
        IconButton(onClick = onToggleTheme) {
            Icon(
                imageVector = if (dark) Icons.Rounded.WbSunny else Icons.Rounded.Bedtime,
                contentDescription = "切换主题",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// IDLE
// ---------------------------------------------------------------------------

@Composable
private fun IdleContent(
    state: AppUiState,
    repository: AppRepository,
    onOpenSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlan: () -> Unit = {},
) {
    val semantic = MaterialTheme.sleepChimeColors
    val settings = state.settings
    Spacer(Modifier.height(4.dp))
    val zone = ZoneId.systemDefault()
    val now = java.time.Instant.now()
    val wakeDefault = run {
        val todayWake = LocalDate.now().atTime(settings.fallbackWakeTime).atZone(zone).toInstant()
        if (todayWake.isAfter(now)) todayWake else todayWake.plusSeconds(24 * 60 * 60L)
    }
    val wakeInstant = state.recommendation?.targetWake ?: wakeDefault
    val wakeDay = wakeInstant.atZone(zone).dayOfWeek
    val nightMinutes = settings.nightMinutesFor(wakeDay)
    val bedtimeInstant = state.recommendation?.recommendedBedtime
        ?: wakeInstant.minusSeconds(((nightMinutes + settings.sleepLatencyMinutes) * 60L))
    IdleTonightHero(
        bedtimeText = formatClock(bedtimeInstant),
        wakeText = formatClock(wakeInstant),
        durationText = formatMinutes(nightMinutes.toLong()),
        footnote = "夜间 ${settings.nightStart}–${settings.nightEnd} · 白天小睡 ${formatMinutes(settings.dayMinutes.toLong())}",
    )

    Spacer(Modifier.height(16.dp))
    WeekdaySummaryCard(state = state, onOpenPlan = onOpenPlan)
    Spacer(Modifier.height(12.dp))
    TomorrowPlanCard(state = state, onOpenPlan = onOpenPlan)
    Spacer(Modifier.height(12.dp))
    ChannelCard(state, onOpenSettings)
    Spacer(Modifier.height(12.dp))
    DataSourceCard(state, onOpenSetup)
    Spacer(Modifier.height(12.dp))
    PermissionHealthCard(state, onOpenSetup)
    Spacer(Modifier.height(12.dp))
    RecentCard(state)
    if (!state.permissions.coreReady) {
        Spacer(Modifier.height(12.dp))
        WarningBanner(
            text = "还有关键权限未开启，眠钟可能无法准时唤醒你。点此完成设置。",
            onClick = onOpenSetup,
        )
    }
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
        Text("调整规则与触发方式")
    }
}

@Composable
private fun ChannelCard(state: AppUiState, onOpenSettings: () -> Unit) {
    val settings = state.settings
    SleepChimeCard(onClick = onOpenSettings) {
        SectionHeader("检测通道")
        Spacer(Modifier.height(6.dp))
        ChannelRow(
            label = "夜间",
            text = "手环 / 勿扰自动接管",
            ok = settings.useDndTrigger || settings.useHealthConnect,
        )
        Spacer(Modifier.height(8.dp))
        ChannelRow(
            label = "白天小睡",
            text = "手环检测入睡 → 手机自动勿扰 → 自动接管（约 1 小时）",
            ok = true,
        )
        Spacer(Modifier.height(8.dp))
        ChannelRow(
            label = "随时",
            text = "点「我现在睡了」手动接管",
            ok = true,
        )
    }
}

@Composable
private fun ChannelRow(label: String, text: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(60.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier
                .size(8.dp)
                .background(
                    color = if (ok) MaterialTheme.sleepChimeColors.success else MaterialTheme.colorScheme.outlineVariant,
                    shape = androidx.compose.foundation.shape.CircleShape,
                ),
        )
    }
}

@Composable
private fun DataSourceCard(state: AppUiState, onOpenSetup: () -> Unit) {
    val hc = state.healthConnect
    val hcTone = when (hc.status) {
        HealthConnectStatus.READY -> ChipTone.READY
        HealthConnectStatus.NEEDS_PERMISSION -> ChipTone.WARN
        HealthConnectStatus.NOT_INSTALLED -> ChipTone.WARN
        HealthConnectStatus.ERROR -> ChipTone.WARN
    }
    SleepChimeCard(onClick = onOpenSetup) {
        SectionHeader("数据来源")
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            SourceBadge(DetectionSource.DND)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("实时触发", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = if (state.dndActive) "当前勿扰已开启" else "等待你入睡后打开勿扰",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusChip(
                text = if (state.permissions.dndAccess) "已授权" else "未授权",
                tone = if (state.permissions.dndAccess) ChipTone.READY else ChipTone.WARN,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            SourceBadge(DetectionSource.HEALTH_CONNECT)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("精准校准", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = when {
                        hc.status == HealthConnectStatus.READY && hc.lastSyncAt != null ->
                            "最近同步 ${formatClock(hc.lastSyncAt)}"

                        hc.status == HealthConnectStatus.READY -> "已连接，等待同步"
                        hc.status == HealthConnectStatus.NEEDS_PERMISSION -> "需要授权读取睡眠"
                        hc.status == HealthConnectStatus.NOT_INSTALLED -> "未安装 Health Connect"
                        else -> hc.lastError ?: "读取失败"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusChip(
                text = when (hc.status) {
                    HealthConnectStatus.READY -> "已连接"
                    HealthConnectStatus.NEEDS_PERMISSION -> "待授权"
                    HealthConnectStatus.NOT_INSTALLED -> "未安装"
                    HealthConnectStatus.ERROR -> "异常"
                },
                tone = hcTone,
            )
        }
        if (hc.status == HealthConnectStatus.READY && hc.recent.isEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "手环记录：尚未接入（小米运动健康 中国大陆版暂未同步到 Health Connect）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PermissionHealthCard(state: AppUiState, onOpenSetup: () -> Unit) {
    val perms = state.permissions
    val items = listOf(
        "通知" to perms.notifications,
        "精确闹钟" to perms.exactAlarm,
        "勿扰访问" to perms.dndAccess,
        "Health Connect" to perms.healthConnectGranted,
        "Shizuku" to perms.shizukuAuthorized,
        "电池白名单" to perms.batteryUnrestricted,
    )
    val missing = items.count { !it.second }
    SleepChimeCard(shape = MaterialTheme.shapes.largeIncreased, onClick = onOpenSetup) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("权限健康检查", style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.weight(1f))
            StatusChip(
                text = if (missing == 0) "一切就绪" else "缺 $missing 项",
                tone = if (missing == 0) ChipTone.READY else ChipTone.WARN,
            )
        }
        Spacer(Modifier.height(6.dp))
        items.forEach { (title, ok) ->
            PermissionMiniRow(title = title, ok = ok, onClick = onOpenSetup)
        }
    }
}

@Composable
private fun RecentCard(state: AppUiState) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        StatTile(
            label = "最近一次入睡",
            value = if (state.lastOnset != null) formatClock(state.lastOnset.at) else "--:--",
            caption = state.lastOnset?.let { sourceLabel(it.source) } ?: "尚无记录",
            modifier = Modifier.weight(1f),
        )
        StatTile(
            label = "最近一次醒来",
            value = if (state.lastWakeAt != null) formatClock(state.lastWakeAt) else "--:--",
            caption = if (state.lastWakeAt != null) "已记录" else "尚无记录",
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ArmedContent(
    state: AppUiState,
    repository: AppRepository,
    onOpenSetup: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors
    val plan = state.plan
    Spacer(Modifier.height(4.dp))

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(300.dp),
        contentAlignment = Alignment.Center,
    ) {
        SleepOrb(phase = Phase.ARMED, size = 232.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (plan != null) {
                ExpressiveCountdown(
                    seconds = state.countdownSeconds,
                    color = semantic.alarm,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "预计 ${formatClock(plan.ringAt)} 响铃",
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = scheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${kindLabel(plan.kind)} · ${formatMinutes(plan.targetMinutes.toLong())}",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                Text("正在恢复闹钟计划…", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { repository.rescheduleAlarm() }) { Text("重新排定") }
            }
        }
    }

    if (plan != null) {
        val targetSeconds = (plan.targetMinutes * 60L).coerceAtLeast(1L)
        val elapsedSeconds = (targetSeconds - state.countdownSeconds).coerceAtLeast(0L)
        WavyProgressBar(
            progress = elapsedSeconds.toFloat() / targetSeconds.toFloat(),
            labelStart = "已睡 ${formatElapsed(elapsedSeconds / 60)}",
            labelEnd = "共 ${formatMinutes(plan.targetMinutes.toLong())}",
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    } else {
        WarningBanner(
            text = "闹钟计划丢失，可能被系统清理。点此重新排定。",
            onClick = { repository.rescheduleAlarm() },
        )
    }

    Spacer(Modifier.height(16.dp))
    SourceDetailCard(state, repository)
    Spacer(Modifier.height(12.dp))
    PlanDetailCard(state)
    if (!state.permissions.coreReady) {
        Spacer(Modifier.height(12.dp))
        WarningBanner(
            text = "有权限缺失，响铃可能不准时。点此检查。",
            onClick = onOpenSetup,
        )
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun SourceDetailCard(state: AppUiState, repository: AppRepository) {
    val plan = state.plan ?: return
    val semantic = MaterialTheme.sleepChimeColors
    val lag = state.calibrationLagMinutes
    SleepChimeCard(shape = MaterialTheme.shapes.largeIncreased) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SourceBadge(plan.source)
            Spacer(Modifier.width(8.dp))
            if (plan.calibrated) {
                StatusChip("已校准", tone = ChipTone.CALIBRATED)
            } else if (plan.source == DetectionSource.DND) {
                StatusChip("粗略", tone = ChipTone.WARN)
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { repository.refreshHealthConnectAsync() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "立即同步手环数据", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "检测于 ${formatClock(state.lastOnset?.at ?: plan.onsetAt)}",
            style = MaterialTheme.typography.titleMediumEmphasized,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = when {
                plan.calibrated && lag != null -> "手环真实入睡比勿扰触发早 ${formatLagMinutes(lag)}"
                plan.calibrated -> "已用手环数据校准入睡时间"
                plan.source == DetectionSource.HEALTH_CONNECT -> "由手环睡眠记录直接设定"
                plan.source == DetectionSource.MANUAL -> "由你手动标记入睡"
                plan.source == DetectionSource.DEMO -> "演示模式：手势触发"
                else -> "尚未获得手环数据，按勿扰触发时间计算；醒来后手环同步会自动校准"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (plan.calibrated) semantic.calibrated else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val confidence = state.lastOnset?.confidence ?: sourceConfidence(plan.source)
        if (confidence > 0f) {
            Spacer(Modifier.height(8.dp))
            StatusChip(
                text = "置信度 ${(confidence * 100).roundToInt()}% · 可手动调整",
                tone = if (confidence < 0.75f) ChipTone.WARN else ChipTone.NEUTRAL,
            )
        }
    }
}

@Composable
private fun PlanDetailCard(state: AppUiState) {
    val plan = state.plan ?: return
    val settings = state.settings
    SleepChimeCard {
        SectionHeader("计划")
        Spacer(Modifier.height(10.dp))
        Text(
            text = "${formatClock(plan.ringAt)} 响铃",
            style = MaterialTheme.typography.titleLargeEmphasized,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "${kindLabel(plan.kind)} · 目标 ${formatMinutes(plan.targetMinutes.toLong())}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (plan.snoozeCount > 0) {
            Spacer(Modifier.height(8.dp))
            StatusChip("已稍后 ${plan.snoozeCount} 次 · 本次 ${formatClock(plan.ringAt)}", tone = ChipTone.ONSET)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = if (settings.autoCancelOnWake) {
                "早醒自动取消 · 勿扰持续关闭 ${settings.wakeGraceMinutes} 分钟后取消"
            } else {
                "早醒不自动取消 · 宁多响一次，醒来可点通知取消"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.recommendation?.earliestClass?.let { earliest ->
            Spacer(Modifier.height(6.dp))
            Text(
                text = "明天 ${formatClock(earliest.startInstant())} 有早课（${earliest.summary}），建议 ${formatClock(state.recommendation.targetWake)} 起床",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.sleepChimeColors.onset,
            )
        }
    }
}

@Composable
private fun RingingFallback() {
    SleepChimeCard {
        Text("正在响铃", style = MaterialTheme.typography.titleLargeEmphasized)
        Spacer(Modifier.height(6.dp))
        Text(
            "响铃界面即将出现…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// 底部操作区
// ---------------------------------------------------------------------------

@Composable
private fun HomeBottomArea(
    state: AppUiState,
    repository: AppRepository,
    onAskManual: () -> Unit,
    onAskWake: () -> Unit,
    onAskCancel: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        when (state.phase) {
            Phase.IDLE -> HorizontalFloatingToolbar(
                expanded = true,
                floatingActionButton = {
                    FloatingActionButton(
                        onClick = onAskManual,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Icon(Icons.Rounded.Bedtime, contentDescription = "我现在睡了")
                    }
                },
            ) {
                IconButton(onClick = { repository.refreshHealthConnectAsync() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "立即同步手环数据")
                }
                Text(
                    text = "夜 7 小时 · 白天 1 小时 · 也可手动",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Phase.ARMED -> ArmedActions(
                onAskWake = onAskWake,
                onAskCancel = onAskCancel,
                onOpenSettings = onOpenSettings,
            )

            Phase.RINGING -> ArmedActions(
                onAskWake = onAskWake,
                onAskCancel = onAskCancel,
                onOpenSettings = onOpenSettings,
            )
        }
    }
}

@Composable
private fun ArmedActions(
    onAskWake: () -> Unit,
    onAskCancel: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    androidx.compose.material3.ButtonGroup(
        overflowIndicator = { menuState ->
            Box {
                IconButton(onClick = { menuState.show() }) {
                    Icon(Icons.Rounded.MoreHoriz, contentDescription = "更多操作", tint = primary)
                }
                DropdownMenu(
                    expanded = menuState.isShowing,
                    onDismissRequest = { menuState.dismiss() },
                ) {
                    DropdownMenuItem(
                        text = { Text("打开设置") },
                        onClick = {
                            menuState.dismiss()
                            onOpenSettings()
                        },
                    )
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        clickableItem(
            onClick = onAskWake,
            label = "我醒了",
            icon = { Icon(Icons.Rounded.WbSunny, contentDescription = null) },
            weight = 1.25f,
        )
        clickableItem(
            onClick = onOpenSettings,
            label = "调整",
            icon = { Icon(Icons.Rounded.Schedule, contentDescription = null) },
        )
        clickableItem(
            onClick = onAskCancel,
            label = "取消",
            icon = { Icon(Icons.Filled.Close, contentDescription = null) },
        )
    }
}
