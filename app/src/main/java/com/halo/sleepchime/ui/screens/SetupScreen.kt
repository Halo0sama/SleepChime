package com.halo.sleepchime.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.data.HealthConnectRepository
import com.halo.sleepchime.core.AppPermission
import com.halo.sleepchime.core.AppRepository
import com.halo.sleepchime.core.ProvisionReport
import com.halo.sleepchime.core.gateway.SleepDataGateway
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.core.model.HealthConnectStatus
import com.halo.sleepchime.ui.components.ChipTone
import com.halo.sleepchime.ui.components.LoadingOverlay
import com.halo.sleepchime.ui.components.MoonIllustration
import com.halo.sleepchime.ui.components.StarField
import com.halo.sleepchime.ui.components.PermissionTile
import com.halo.sleepchime.ui.components.SleepChimeCard
import com.halo.sleepchime.ui.components.StatusChip
import com.halo.sleepchime.ui.components.TileState
import com.halo.sleepchime.ui.components.WarningBanner
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.formatClock
import kotlinx.coroutines.launch

private const val SETUP_STEPS = 6

@Composable
fun SetupScreen(
    state: AppUiState,
    repository: AppRepository,
    canClose: Boolean,
    onDone: () -> Unit,
    onClose: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { SETUP_STEPS })
    var shizukuBusy by remember { mutableStateOf(false) }
    var shizukuReport by remember { mutableStateOf<ProvisionReport?>(null) }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { repository.refreshPermissionsAsync() }

    // READ_SLEEP + （Android 14+ 可选）后台读取权限：常驻服务每 5 分钟后台校准需要它。
    val healthConnectLauncher = rememberLauncherForActivityResult(
        HealthConnectRepository.requestPermissionContract(),
    ) { repository.refreshHealthConnectAsync() }

    LaunchedEffect(Unit) {
        repository.refreshPermissionsAsync()
        repository.refreshHealthConnectAsync()
    }

    fun openSettings(permission: AppPermission) {
        val intent = repository.permissionSettingsIntent(permission)
        if (intent != null) {
            runCatching { context.startActivity(intent) }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(360.dp)
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(scheme.primary.copy(alpha = 0.10f), androidx.compose.ui.graphics.Color.Transparent),
                    ),
                ),
        )
        StarField(Modifier.fillMaxSize(), starCount = 18, alpha = 0.24f)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
        ) {
            // 顶部：进度 + 关闭
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        // 跳过引导也标记已完成，避免每次冷启动都被引导页拦住（可随时从首页"去检查"回来）。
                        repository.markOnboarded()
                        onDone()
                    },
                ) { Text("跳过") }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${pagerState.currentPage + 1} / $SETUP_STEPS",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
                if (canClose) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭设置")
                    }
                } else {
                    Spacer(Modifier.size(48.dp))
                }
            }
            LinearWavyProgressIndicator(
                progress = { (pagerState.currentPage + 1).toFloat() / SETUP_STEPS },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                color = scheme.primary,
                trackColor = scheme.surfaceContainerHighest,
            )
            Spacer(Modifier.height(4.dp))

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.Top,
            ) { page ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(12.dp))
                    when (page) {
                        0 -> WelcomeStep()
                        1 -> NotificationStep(
                            granted = state.permissions.notifications,
                            onRequest = {
                                if (android.os.Build.VERSION.SDK_INT >= 33) {
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    openSettings(AppPermission.NOTIFICATIONS)
                                }
                            },
                            onOpenSettings = { openSettings(AppPermission.NOTIFICATIONS) },
                        )

                        2 -> AlarmStep(state, onOpenSettings = { openSettings(it) })
                        3 -> DndStep(state, onOpenSettings = { openSettings(it) })
                        4 -> HealthConnectStep(
                            state = state,
                            onAuthorize = {
                                runCatching { healthConnectLauncher.launch(healthConnectPermissionSet()) }
                            },
                            onRefresh = { repository.refreshHealthConnectAsync() },
                        )

                        else -> ShizukuStep(
                            state = state,
                            busy = shizukuBusy,
                            report = shizukuReport,
                            onProvision = {
                                scope.launch {
                                    shizukuBusy = true
                                    val granted = repository.requestShizukuPermission()
                                    if (granted) {
                                        shizukuReport = repository.provisionViaShizuku()
                                    } else {
                                        shizukuReport = null
                                    }
                                    shizukuBusy = false
                                }
                            },
                            onOpenSettings = { openSettings(AppPermission.SHIZUKU) },
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }

            // 步骤指示器（当前步为胶囊，其余为圆点）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(SETUP_STEPS) { index ->
                    val selected = index == pagerState.currentPage
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .height(6.dp)
                            .width(if (selected) 20.dp else 6.dp)
                            .clip(CircleShape)
                            .background(if (selected) scheme.primary else scheme.outlineVariant),
                    )
                }
            }

            // 底部导航
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) } },
                    enabled = pagerState.currentPage > 0,
                ) {
                    Icon(Icons.Rounded.ChevronLeft, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("上一步")
                }
                Spacer(Modifier.weight(1f))
                if (pagerState.currentPage == SETUP_STEPS - 1) {
                    Button(
                        onClick = {
                            repository.markOnboarded()
                            repository.ensureMonitoring()
                            onDone()
                        },
                    ) { Text("完成") }
                } else {
                    Button(
                        onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } },
                    ) {
                        Text("下一步")
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                    }
                }
            }

        }
        LoadingOverlay(visible = shizukuBusy, text = "正在通过 Shizuku 授权…")
    }
}

// ---------------------------------------------------------------------------
// 步骤内容
// ---------------------------------------------------------------------------

@Composable
private fun StepScaffold(
    title: String,
    subtitle: String,
    icon: ImageVector? = null,
    block: @Composable () -> Unit,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineLargeEmphasized,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onBackground,
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(24.dp))
    if (icon != null) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(Modifier.size(88.dp), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
            }
        }
        Spacer(Modifier.height(20.dp))
    }
    block()
}

@Composable
private fun WelcomeStep() {
    Spacer(Modifier.height(8.dp))
    MoonIllustration(modifier = Modifier.size(140.dp))
    Spacer(Modifier.height(16.dp))
    Text(
        text = "晚上好，我是眠钟",
        style = MaterialTheme.typography.headlineLargeEmphasized,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = "你睡着后，我会替你设好闹钟——夜 7 小时，白天小睡 1 小时。",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(24.dp))
    BulletRow("夜间的规则", "19:00–07:00 入睡，睡满 7 小时唤醒")
    BulletRow("白天的规则", "其余时间入睡，小睡 1 小时后唤醒")
    BulletRow("手环校准", "Mi Fitness 把睡眠写进 Health Connect，用来修正入睡时间")
}

@Composable
private fun BulletRow(title: String, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.sleepChimeColors.onset.copy(alpha = 0.18f)) {
            Box(Modifier.size(10.dp).padding(3.dp), contentAlignment = Alignment.Center) {
                Surface(shape = CircleShape, color = MaterialTheme.sleepChimeColors.onset, modifier = Modifier.fillMaxSize()) {}
            }
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NotificationStep(granted: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    StepScaffold(
        title = "让我能轻轻提醒你",
        subtitle = "仅用于睡眠事件与闹钟，不会发送广告或营销通知。",
        icon = Icons.Filled.Notifications,
    ) {
        PermissionTile(
            icon = Icons.Filled.Notifications,
            title = "通知权限",
            description = if (granted) "已允许，能收到入睡与响铃提醒" else "需要允许通知，才能提醒你入睡与响铃",
            state = if (granted) TileState.OK else TileState.MISSING,
            actionLabel = if (granted) null else "允许通知",
            onClick = { if (!granted) onRequest() },
        )
        if (!granted) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onRequest, modifier = Modifier.fillMaxWidth()) { Text("允许通知") }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                Text("打开系统通知设置")
            }
        }
    }
}

@Composable
private fun AlarmStep(state: AppUiState, onOpenSettings: (AppPermission) -> Unit) {
    StepScaffold(
        title = "闹钟必须准时把你叫醒",
        subtitle = "精确闹钟与全屏通知决定响铃的准确性，请在系统设置中允许。",
        icon = Icons.Rounded.Alarm,
    ) {
        PermissionTile(
            icon = Icons.Rounded.Alarm,
            title = "精确闹钟",
            description = if (state.permissions.exactAlarm) "已允许，能准时响铃" else "需要允许，否则闹钟可能延后",
            state = if (state.permissions.exactAlarm) TileState.OK else TileState.MISSING,
            actionLabel = if (state.permissions.exactAlarm) null else "去系统设置",
            onClick = { onOpenSettings(AppPermission.EXACT_ALARM) },
        )
        Spacer(Modifier.height(12.dp))
        PermissionTile(
            icon = Icons.Filled.Settings,
            title = "全屏通知",
            description = if (state.permissions.fullScreenIntent) "已允许，锁屏也能弹出响铃" else "允许后锁屏时也能全屏响铃",
            state = if (state.permissions.fullScreenIntent) TileState.OK else TileState.MISSING,
            actionLabel = if (state.permissions.fullScreenIntent) null else "去系统设置",
            onClick = { onOpenSettings(AppPermission.FULL_SCREEN_INTENT) },
        )
    }
}

@Composable
private fun DndStep(state: AppUiState, onOpenSettings: (AppPermission) -> Unit) {
    StepScaffold(
        title = "这是我知道你入睡的方式",
        subtitle = "手环会在你入睡后打开勿扰，我通过它感知「你睡了」。只读取开关状态，不读取通知内容。",
        icon = Icons.Rounded.DoNotDisturbOn,
    ) {
        PermissionTile(
            icon = Icons.Rounded.DoNotDisturbOn,
            title = "勿扰访问",
            description = if (state.permissions.dndAccess) "已允许，可以实时感知入睡" else "需要允许，才能实时感知你什么时候睡着",
            state = if (state.permissions.dndAccess) TileState.OK else TileState.MISSING,
            actionLabel = if (state.permissions.dndAccess) null else "允许勿扰访问",
            onClick = { onOpenSettings(AppPermission.DND_ACCESS) },
        )
        if (!state.permissions.dndAccess) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = { onOpenSettings(AppPermission.DND_ACCESS) }, modifier = Modifier.fillMaxWidth()) {
                Text("允许勿扰访问")
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (state.dndActive) "当前系统勿扰：已开启" else "当前系统勿扰：未开启",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HealthConnectStep(
    state: AppUiState,
    onAuthorize: () -> Unit,
    onRefresh: () -> Unit,
) {
    val hc = state.healthConnect
    StepScaffold(
        title = "用你的手环校准",
        subtitle = "Mi Fitness 会把睡眠写入 Health Connect，我据此修正入睡时间。",
        icon = Icons.Rounded.MonitorHeart,
    ) {
        SleepChimeCard(shape = MaterialTheme.shapes.large) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Health Connect", style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.weight(1f))
                StatusChip(
                    text = when (hc.status) {
                        HealthConnectStatus.READY -> "已连接"
                        HealthConnectStatus.NEEDS_PERMISSION -> "待授权"
                        HealthConnectStatus.NOT_INSTALLED -> "未安装"
                        HealthConnectStatus.ERROR -> "异常"
                    },
                    tone = when (hc.status) {
                        HealthConnectStatus.READY -> ChipTone.READY
                        else -> ChipTone.WARN
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = when (hc.status) {
                    HealthConnectStatus.READY ->
                        if (hc.lastSyncAt != null) "最近同步 ${formatClock(hc.lastSyncAt)}，共 ${hc.recent.size} 条睡眠记录" else "已连接，等待第一次同步"

                    HealthConnectStatus.NEEDS_PERMISSION -> "需要授权读取睡眠数据"
                    HealthConnectStatus.NOT_INSTALLED -> "未检测到 Health Connect。请在应用商店安装，或升级系统健康数据服务。"
                    HealthConnectStatus.ERROR -> hc.lastError ?: "读取失败，请稍后重试"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            when (hc.status) {
                HealthConnectStatus.NEEDS_PERMISSION -> Button(
                    onClick = onAuthorize,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("授权读取睡眠（含后台校准）") }

                HealthConnectStatus.READY -> TextButton(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) {
                    Text("立即同步")
                }

                else -> Button(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) { Text("重试") }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = "提示：Mi Fitness 通常在你醒来后才写入睡眠数据。夜间的触发仍以勿扰状态为准，手环数据用于事后校准。授权页里请打开「允许在后台读取健康数据」，这样夜间每 5 分钟也能校准；不打开也能正常使用。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ShizukuStep(
    state: AppUiState,
    busy: Boolean,
    report: ProvisionReport?,
    onProvision: () -> Unit,
    onOpenSettings: (AppPermission) -> Unit,
) {
    val semantic = MaterialTheme.sleepChimeColors
    StepScaffold(
        title = "让我整夜都醒着",
        subtitle = "电池白名单与 Shizuku 一键授权，避免被系统清理、并自动完成剩余权限。",
        icon = Icons.Rounded.BatteryChargingFull,
    ) {
        PermissionTile(
            icon = Icons.Rounded.BatteryChargingFull,
            title = "电池白名单",
            description = if (state.permissions.batteryUnrestricted) "已加入白名单" else "加入白名单，避免夜间被系统清理",
            state = if (state.permissions.batteryUnrestricted) TileState.OK else TileState.MISSING,
            actionLabel = if (state.permissions.batteryUnrestricted) null else "加入白名单",
            onClick = { onOpenSettings(AppPermission.BATTERY_OPTIMIZATION) },
        )
        Spacer(Modifier.height(12.dp))
        SleepChimeCard(shape = MaterialTheme.shapes.large) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.HealthAndSafety,
                    contentDescription = null,
                    tint = semantic.success,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Shizuku 一键授权", style = MaterialTheme.typography.titleSmallEmphasized)
                    Text(
                        text = when {
                            !state.shizuku.available -> "未检测到 Shizuku 服务"
                            state.shizuku.authorized -> "Shizuku 已授权"
                            else -> "Shizuku 可用，尚未授权给眠钟"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusChip(
                    text = if (state.shizuku.authorized) "已授权" else "未授权",
                    tone = if (state.shizuku.authorized) ChipTone.READY else ChipTone.NEUTRAL,
                )
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onProvision,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (busy) "正在授权…" else "一键授权")
            }
            if (state.shizuku.detail != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.shizuku.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (report != null) {
                Spacer(Modifier.height(10.dp))
                report.lines.forEach { line ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = if (line.ok) "✓" else "✕",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (line.ok) semantic.success else semantic.warning,
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(line.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                line.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = "没有 Shizuku 也可以手动授权：通知 / 精确闹钟 / 勿扰访问 / 电池白名单分别在上一步打开即可。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        WarningBanner(
            text = "剩余权限可在「设置 → 权限健康检查」随时补齐。",
            onClick = { onOpenSettings(AppPermission.SHIZUKU) },
        )
    }
}

/** HC 授权请求集合：READ_SLEEP 为主，附带后台读取（Android 14+ 才显示该开关）。 */
private fun healthConnectPermissionSet(): Set<String> = buildSet {
    add(SleepDataGateway.READ_SLEEP_PERMISSION)
    runCatching { add(HealthConnectRepository.backgroundReadPermission()) }
}
