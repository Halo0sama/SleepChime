package com.halo.sleepchime.ui.components

import androidx.compose.runtime.collectAsState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.ai.AiChatFeature
import com.halo.sleepchime.ai.AiConnectionTestResult
import com.halo.sleepchime.core.AppRepository
import com.halo.sleepchime.core.model.AiUi
import com.halo.sleepchime.core.model.AppSettings
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.core.model.ReminderUi
import com.halo.sleepchime.core.model.XiaomiUi
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.formatPercent
import com.halo.sleepchime.ui.util.formatRelativeClock
import com.halo.sleepchime.ui.util.formatSyncTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalTime

/** Settings v0.2「作息与提醒」区。 */
@Composable
fun RoutineSettingsCard(
    state: AppUiState,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onOpenPlan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings = state.settings
    val scheme = MaterialTheme.colorScheme
    Column(modifier = modifier) {
        SectionHeader("作息与提醒")
        Spacer(Modifier.height(8.dp))
        SleepChimeCard {
            NumberSettingRow(
                title = "睡眠潜伏期",
                description = "上床后到真正入睡的平均时间",
                value = settings.sleepLatencyMinutes,
                min = 5,
                max = 60,
                step = 5,
                suffix = " 分钟",
                onChange = { minutes -> onUpdate { it.copy(sleepLatencyMinutes = minutes) } },
            )
            Spacer(Modifier.height(10.dp))
            NumberSettingRow(
                title = "起床缓冲",
                description = "早课前预留的洗漱与通勤时间",
                value = settings.wakePrepMinutes,
                min = 15,
                max = 120,
                step = 15,
                suffix = " 分钟",
                onChange = { minutes -> onUpdate { it.copy(wakePrepMinutes = minutes) } },
            )
            Spacer(Modifier.height(14.dp))
            Text("无课日起床时间", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(LocalTime.of(6, 30), LocalTime.of(7, 0), LocalTime.of(7, 30), LocalTime.of(8, 0), LocalTime.of(8, 30))
                    .forEach { time ->
                        FilterChip(
                            selected = settings.fallbackWakeTime == time,
                            onClick = { onUpdate { it.copy(fallbackWakeTime = time) } },
                            label = {
                                Text(
                                    text = "%02d:%02d".format(time.hour, time.minute),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                        )
                    }
            }
            Spacer(Modifier.height(12.dp))
            SwitchRow(
                title = "90 分钟周期对齐",
                checked = settings.cycleAlignment,
                onCheckedChange = { enabled -> onUpdate { it.copy(cycleAlignment = enabled) } },
            )
            SwitchRow(
                title = "白天小睡闹钟",
                checked = settings.napAlarmsAlwaysOn,
                onCheckedChange = { enabled -> onUpdate { it.copy(napAlarmsAlwaysOn = enabled) } },
            )
            Spacer(Modifier.height(8.dp))
            ReminderSettingsInline(
                reminder = state.reminder,
                enabled = settings.bedtimeReminderEnabled,
                leadMinutes = settings.bedtimeReminderLeadMinutes,
                onEnabledChange = { enabled -> onUpdate { it.copy(bedtimeReminderEnabled = enabled) } },
                onLeadChange = { minutes -> onUpdate { it.copy(bedtimeReminderLeadMinutes = minutes) } },
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "响铃日：${settings.alarmWeekdays.size} 天",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onOpenPlan) { Text("去计划页") }
            }
            Text(
                text = "作息建议会综合课程表、历史睡眠与以上参数。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ReminderSettingsInline(
    reminder: ReminderUi,
    enabled: Boolean,
    leadMinutes: Int,
    onEnabledChange: (Boolean) -> Unit,
    onLeadChange: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    SwitchRow(
        title = "睡前提醒",
        description = if (enabled) "下次提醒：${formatRelativeClock(reminder.nextReminderAt)}" else null,
        checked = enabled,
        onCheckedChange = onEnabledChange,
    )
    if (enabled) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 0.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("提前量", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            NumberStepper(
                value = leadMinutes,
                min = 15,
                max = 180,
                step = 15,
                suffix = " 分钟",
                onChange = onLeadChange,
                modifier = Modifier.semantics { contentDescription = "提前 $leadMinutes 分钟" },
            )
        }
    }
    reminder.nextReminderAt?.let {
        Text(
            text = "提醒时间：${formatRelativeClock(it)}",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

/** Settings v0.2「云雀」区。 */
@Composable
fun AiSettingsCard(
    ai: AiUi,
    apiKeyConfigured: Boolean,
    onMessage: (String, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var keyText by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<AiConnectionTestResult?>(null) }
    var cacheRate by remember { mutableStateOf<Float?>(AiChatFeature.cacheHitRate()) }
    var cacheRefreshing by remember { mutableStateOf(false) }

    Column(modifier = modifier) {
        SectionHeader("云雀")
        Spacer(Modifier.height(8.dp))
        SleepChimeCard {
            SwitchRow(
                title = "启用云雀",
                checked = ai.enabled,
                onCheckedChange = { enabled ->
                    AiChatFeature.setEnabled(enabled)
                },
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("模型", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(
                    text = ai.model.ifBlank { "deepseek-flash" },
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    modifier = Modifier.semantics { contentDescription = "AI 模型 ${ai.model}" },
                )
                Spacer(Modifier.width(8.dp))
                StatusChip(
                    text = if (apiKeyConfigured) "已配置 Key" else "未配置 Key",
                    tone = if (apiKeyConfigured) ChipTone.READY else ChipTone.WARN,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.Key,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.width(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("DeepSeek API Key", style = MaterialTheme.typography.bodyLarge)
            }
            Text(
                text = if (apiKeyConfigured) "已配置 · 输入新值可替换" else "请填写自己的 API Key",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = keyText,
                onValueChange = { keyText = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "API Key" },
                singleLine = true,
                placeholder = { Text("sk-…") },
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "隐藏" else "显示") }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = {
                        AiChatFeature.saveApiKey(keyText)
                        keyText = ""
                        onMessage("API Key 已保存", if (apiKeyConfigured) "已替换为用户 Key" else "已设置为用户 Key")
                    },
                ) { Text("保存") }
                Spacer(Modifier.width(4.dp))
                OutlinedButton(onClick = { context.startActivity(com.halo.skylark.sdk.HubClient.connectIntent(context)) }) { Text(if(com.halo.skylark.sdk.HubClient.aiMode.collectAsState().value) "AI 接口 · 跟随云雀" else "AI 接口 · 使用本应用配置") }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            testing = true
                            testResult = AiChatFeature.testConnection(
                                apiKeyOverride = keyText.trim().ifBlank { null },
                                context = context,
                            )
                            testing = false
                        }
                    },
                    enabled = !testing,
                    modifier = Modifier.semantics { contentDescription = "测试连接" },
                ) { Text(if (testing) "测试中…" else "测试连接") }
            }
            if (testing) {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp))
            }
            testResult?.let { result ->
                Spacer(Modifier.height(6.dp))
                if (result.ok) {
                    StatusChip("连接成功（${result.model} · ${result.durationMs}ms）", tone = ChipTone.READY)
                } else {
                    StatusChip(
                        text = "测试失败：${result.error?.message ?: "未知错误"}",
                        tone = ChipTone.WARN,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("缓存命中率", style = MaterialTheme.typography.bodyLarge)
                }
                Text(
                    text = cacheRate?.let { formatPercent(it) } ?: "--",
                    style = MaterialTheme.typography.titleLargeEmphasized.copy(
                        fontFeatureSettings = "tnum",
                        color = if (cacheRate != null) scheme.primary else scheme.onSurfaceVariant,
                    ),
                )
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = {
                        cacheRefreshing = true
                        cacheRate = AiChatFeature.cacheHitRate()
                        cacheRefreshing = false
                    },
                ) { Text("刷新") }
            }
            if (cacheRefreshing) {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp))
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = {
                        runCatching { AiChatFeature.controller(context).clear() }
                        cacheRate = null
                        onMessage("云雀会话已清空", null)
                    },
                ) {
                    Text("清空会话", modifier = Modifier.semantics { contentDescription = "清空会话" })
                }
            }
            Text(
                text = "API Key 只保存在本机；对话只有你主动发送时才会传给 DeepSeek。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

/** Settings v0.2.2「小米账号」区：账号状态 + 云端健康（最近同步 / 睡眠摘要 / 立即同步）。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun XiaomiSettingsCard(
    xiaomi: XiaomiUi,
    allowCloudForAi: Boolean,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    repository: AppRepository,
    onMessage: (String, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors
    val loginIntentAvailable = remember { runCatching { repository.xiaomiLoginIntent() != null }.getOrDefault(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        repository.refreshXiaomiStatus()
    }
    var confirmLogout by remember { mutableStateOf(false) }

    // 手动同步 loading：lastSyncAt / lastError 变化或 20s 超时后收起。
    var syncing by remember { mutableStateOf(false) }
    var syncBaseline by remember { mutableStateOf<Pair<Instant?, String?>>(xiaomi.lastSyncAt to xiaomi.lastError) }
    LaunchedEffect(xiaomi.lastSyncAt, xiaomi.lastError) {
        if (syncing && (xiaomi.lastSyncAt to xiaomi.lastError) != syncBaseline) {
            syncing = false
        }
    }
    LaunchedEffect(syncing) {
        if (syncing) {
            delay(20_000)
            syncing = false
        }
    }

    val hasCloudData = xiaomi.cloudSleepNights > 0 || !xiaomi.cloudLastSleepText.isNullOrBlank()
    val connected = xiaomi.loggedIn && (xiaomi.cloudHealthEnabled || hasCloudData)

    Column(modifier = modifier.semantics { contentDescription = "小米账号与云端健康" }) {
        SectionHeader("小米账号")
        Spacer(Modifier.height(8.dp))
        SleepChimeCard {
            if (xiaomi.loggedIn) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = xiaomi.nickname?.takeIf { it.isNotBlank() } ?: "小米账号已登录",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                        )
                        Text(
                            text = "登录状态正常",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.success,
                        )
                    }
                    TextButton(onClick = { confirmLogout = true }) { Text("退出登录") }
                }
                Spacer(Modifier.height(12.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusChip(
                        text = if (connected) "云端健康已连接" else "云端健康未连接",
                        tone = if (connected) ChipTone.READY else ChipTone.NEUTRAL,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "最近同步 ${formatSyncTime(xiaomi.lastSyncAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "近 7 天",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (xiaomi.cloudSleepNights > 0) "${xiaomi.cloudSleepNights} 晚睡眠" else "暂无睡眠数据",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "最近一晚",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        Text(
                            text = xiaomi.cloudLastSleepText?.takeIf { it.isNotBlank() } ?: "暂无云端睡眠数据",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = when {
                        xiaomi.lastError != null -> "同步失败：${xiaomi.lastError}。可稍后重试。"
                        hasCloudData -> "云端健康数据已接入本机缓存，仅用于云雀上下文。"
                        else -> "尚未同步云端健康数据，点「立即同步」获取最近 7 天睡眠。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (xiaomi.lastError != null) scheme.error else scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            syncBaseline = xiaomi.lastSyncAt to xiaomi.lastError
                            syncing = true
                            repository.syncXiaomiHealth(force = true)
                        },
                        enabled = !syncing,
                        modifier = Modifier.semantics { contentDescription = "立即同步云端健康" },
                    ) {
                        if (syncing) {
                            LoadingIndicator(modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("同步中…")
                        } else {
                            Text("立即同步")
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = if (allowCloudForAi) "云雀会参考这些数据" else "开启下方开关后云雀才会使用",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                SwitchRow(
                    title = "允许云雀使用云端健康数据",
                    checked = allowCloudForAi,
                    onCheckedChange = { enabled -> onUpdate { it.copy(xiaomiCloudEnabled = enabled) } },
                )
            } else {
                Text(
                    text = "登录小米账号",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
                Text(
                    text = "未登录：云雀只使用本机 Health Connect / 历史 / 课程表数据。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = loginIntentAvailable,
                        onClick = {
                            val intent = runCatching { repository.xiaomiLoginIntent() }.getOrNull()
                            if (intent != null) {
                                runCatching { launcher.launch(intent) }
                            } else {
                                onMessage("小米账号登录暂不可用", "当前版本尚未接入登录页")
                            }
                        },
                        modifier = Modifier.semantics { contentDescription = "小米账号登录" },
                    ) { Text("登录小米账号") }
                    Spacer(Modifier.width(8.dp))
                    StatusChip(
                        text = if (loginIntentAvailable) "可用" else "暂不可用",
                        tone = if (loginIntentAvailable) ChipTone.READY else ChipTone.NEUTRAL,
                    )
                }
                if (!loginIntentAvailable) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "当前版本暂未提供登录页，请稍后重试。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "登录凭证只保存在本机；云端健康数据只缓存在本机，用于云雀上下文，退出账号即清除。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }

    if (confirmLogout) {
        ConfirmDialog(
            title = "退出小米账号？",
            text = "将清除本机登录态与云端健康缓存，云雀之后只使用本机睡眠数据。",
            confirmText = "退出登录",
            danger = true,
            onConfirm = {
                confirmLogout = false
                runCatching { repository.xiaomiLogout() }
                repository.refreshXiaomiStatus()
                onMessage("已退出小米账号", null)
            },
            onDismiss = { confirmLogout = false },
        )
    }
}

// ---------------------------------------------------------------------------
// 共用小行
// ---------------------------------------------------------------------------

@Composable
private fun SwitchRow(
    title: String,
    description: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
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
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun NumberSettingRow(
    title: String,
    description: String,
    value: Int,
    min: Int,
    max: Int,
    step: Int,
    suffix: String,
    onChange: (Int) -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            NumberStepper(
                value = value,
                min = min,
                max = max,
                step = step,
                suffix = suffix,
                onChange = onChange,
                modifier = Modifier.semantics { contentDescription = "$title $value$suffix" },
            )
        }
    }
}
