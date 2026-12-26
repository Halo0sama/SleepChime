package com.halo.sleepchime.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.ai.AiChatErrorInfo
import com.halo.sleepchime.ai.AiChatMessage
import com.halo.sleepchime.ai.AiRole
import com.halo.sleepchime.ai.AiToolCallStatus
import com.halo.sleepchime.ai.AiToolCallUi
import com.halo.sleepchime.ai.AiUsage
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.formatUsageLine
import org.json.JSONObject

/** 云雀工具英文名 → 中文显示名。 */
fun toolDisplayName(name: String): String = when (name) {
    "get_sleep_state" -> "查询睡眠状态"
    "get_settings" -> "读取设置"
    "update_settings" -> "修改设置"
    "set_manual_sleep" -> "标记入睡"
    "cancel_alarm" -> "取消闹钟"
    "snooze_alarm" -> "稍后提醒"
    "get_history" -> "查询睡眠历史"
    "get_recommendation" -> "获取作息建议"
    "get_timetable" -> "查询课程表"
    "set_weekday_schedule" -> "调整响铃日"
    "set_bedtime_reminder" -> "设置睡前提醒"
    "get_health_summary" -> "读取健康摘要"
    else -> name
}

/** 工具参数摘要（中文、最多 3 项）。 */
fun toolParamSummary(call: AiToolCallUi): String {
    val json = runCatching { JSONObject(call.argumentsJson) }.getOrNull() ?: return ""
    val parts = mutableListOf<String>()
    json.keys().forEach { key ->
        val value = json.opt(key)
        val text = when (key) {
            "days", "daysAhead" -> "$value 天"
            "minutes" -> "$value 分钟"
            "leadMinutes" -> "提前 $value 分钟"
            "offsetMinutes" -> "补录 $value 分钟"
            "enabled" -> if (value == true) "开启" else "关闭"
            "weekdays" -> "$value"
            else -> "$value"
        }
        if (parts.size < 3) parts += text
    }
    return parts.joinToString(" · ")
}

/** 用户/管家消息气泡。 */
@Composable
fun ChatMessageBubble(message: AiChatMessage, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val isUser = message.role == AiRole.USER
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val maxBubble = maxWidth * 0.84f
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Top,
        ) {
            if (!isUser) {
                ButlerAvatar(size = 28.dp)
                Spacer(Modifier.width(8.dp))
            }
            Column(horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
                message.toolCalls.forEach { call ->
                    ToolCallCard(call = call)
                    Spacer(Modifier.height(6.dp))
                }
                Surface(
                    modifier = Modifier.widthIn(max = maxBubble),
                    shape = if (isUser) {
                        RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)
                    } else {
                        RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)
                    },
                    color = if (isUser) scheme.primaryContainer else scheme.surfaceContainer,
                    contentColor = if (isUser) scheme.onPrimaryContainer else scheme.onSurface,
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(
                            text = if (message.interrupted) message.text + "\n（已停止生成）" else message.text,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        message.usage?.let { usage ->
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = formatUsageLine(usage),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                textAlign = TextAlign.End,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            if (isUser) {
                Spacer(Modifier.width(8.dp))
            }
        }
    }
}

/** 工具调用卡：名称/参数摘要/状态/展开结果。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ToolCallCard(call: AiToolCallUi, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors
    var expanded by remember(call.id) { mutableStateOf(false) }
    val statusColor = when (call.status) {
        AiToolCallStatus.RUNNING -> scheme.primary
        AiToolCallStatus.SUCCESS -> semantic.success
        AiToolCallStatus.ERROR -> semantic.warning
        AiToolCallStatus.CANCELLED -> scheme.onSurfaceVariant
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "工具调用：${toolDisplayName(call.name)}" },
        shape = MaterialTheme.shapes.medium,
        color = scheme.surfaceContainerHigh,
        tonalElevation = 1.dp,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(shape = CircleShape, color = statusColor.copy(alpha = 0.16f), contentColor = statusColor) {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier.size(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (call.status) {
                            AiToolCallStatus.RUNNING -> LoadingIndicator(modifier = Modifier.size(16.dp))
                            AiToolCallStatus.SUCCESS -> Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            AiToolCallStatus.ERROR -> Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
                            AiToolCallStatus.CANCELLED -> Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = toolDisplayName(call.name),
                        style = MaterialTheme.typography.titleSmallEmphasized,
                    )
                    val summary = toolParamSummary(call)
                    if (summary.isNotBlank()) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
                androidx.compose.material3.IconButton(onClick = { expanded = !expanded }) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "收起结果" else "展开结果",
                    )
                }
            }
            if (expanded) {
                androidx.compose.material3.HorizontalDivider(color = scheme.outlineVariant)
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    val body = when (call.status) {
                        AiToolCallStatus.ERROR -> call.error ?: "执行失败"
                        AiToolCallStatus.SUCCESS -> call.output ?: "已完成"
                        AiToolCallStatus.CANCELLED -> "已取消"
                        AiToolCallStatus.RUNNING -> "正在执行…"
                    }
                    Text(
                        text = body.take(1200),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                        color = if (call.status == AiToolCallStatus.ERROR) semantic.warning else scheme.onSurfaceVariant,
                    )
                    if (call.durationMs > 0) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "耗时 ${call.durationMs}ms",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** 流式输出占位气泡。 */
@Composable
fun StreamingBubble(
    text: String,
    phaseLabel: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        ButlerAvatar(size = 28.dp)
        Spacer(Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
            color = scheme.surfaceContainer,
            contentColor = scheme.onSurface,
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                if (text.isBlank()) {
                    TypingIndicator(label = phaseLabel)
                } else {
                    Text(text + "▍", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = phaseLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun TypingIndicator(label: String = "正在输入…") {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("● ● ●", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 快捷提问 chips（横向滚动）。 */
@Composable
fun QuickPromptChips(prompts: List<String>, onPrompt: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        prompts.forEach { prompt ->
            AssistChip(
                onClick = { onPrompt(prompt) },
                label = { Text(prompt, style = MaterialTheme.typography.labelMedium) },
            )
        }
    }
}

/** 聊天输入区。 */
@Composable
fun ChatComposer(
    value: String,
    enabled: Boolean,
    streaming: Boolean,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        TextField(
            value = value,
            onValueChange = { if (it.length <= 500) onValueChange(it) },
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = "向云雀提问" },
            enabled = enabled,
            placeholder = {
                Text(
                    text = if (enabled) "问问云雀：今晚几点睡？" else "先在设置中启用云雀",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            shape = MaterialTheme.shapes.extraLarge,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = scheme.surfaceContainerHigh,
                unfocusedContainerColor = scheme.surfaceContainerHigh,
                disabledContainerColor = scheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (enabled && value.isNotBlank() && !streaming) onSend() }),
        )
        Spacer(Modifier.width(8.dp))
        if (streaming) {
            FilledTonalIconButton(
                onClick = onStop,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = "停止生成" },
            ) {
                Icon(Icons.Rounded.Stop, contentDescription = null)
            }
        } else {
            FilledIconButton(
                onClick = onSend,
                enabled = enabled && value.isNotBlank(),
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = "发送" },
            ) {
                Icon(Icons.Rounded.ArrowUpward, contentDescription = null)
            }
        }
    }
}

/** 错误卡。 */
@Composable
fun ChatErrorCard(error: AiChatErrorInfo, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val semantic = MaterialTheme.sleepChimeColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = semantic.warningContainer,
        contentColor = semantic.onWarningContainer,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = error.message.ifBlank { "请求失败，请稍后重试。" },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onDismiss) { Text("关闭") }
                if (error.retryable) {
                    TextButton(onClick = onRetry, modifier = Modifier.semantics { contentDescription = "重试" }) {
                        Text("重试")
                    }
                }
            }
        }
    }
}

/** 会话提示（上下文压缩）。 */
@Composable
fun ChatNotice(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

/** 空态欢迎。 */
@Composable
fun EmptyChatState(
    enabled: Boolean,
    greeting: String,
    onOpenSettings: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ButlerAvatar(size = 96.dp, contentDescription = "云雀")
        Spacer(Modifier.height(16.dp))
        Text(greeting, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text = "我是云雀，你的睡眠管家。可以帮你看今晚几点睡、明天有没有早课，也能改响铃日、闹钟和睡前提醒。",
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        listOf(
            "今晚几点睡" to "结合课程/历史/睡眠周期",
            "明天的早课与起床时间" to "从课程表推算",
            "调整响铃日、闹钟、睡前提醒" to "改完会说明生效时间",
            "这周作息与手环校准" to "看真实睡眠与偏差",
        ).forEach { (title, desc) ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.foundation.layout.Box(
                    Modifier.size(6.dp).background(scheme.primary, CircleShape),
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                    Text(desc, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
        if (!enabled) {
            Spacer(Modifier.height(16.dp))
            WarningBanner(text = "云雀还没开启：请先在设置中启用并配置 API Key。", onClick = onOpenSettings)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onOpenSettings) { Text("去设置") }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "对话只保存在本机；只有你主动提问时，才会把必要的睡眠摘要发送给模型。",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** 空态「试试这样问」引导（Screen 内与输入栏上方使用）。 */
@Composable
fun ChatEmptyPrompts(onPrompt: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(
            text = "试试这样问",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        QuickPromptChips(
            prompts = listOf("今晚几点睡？", "明天有早课吗？", "帮我把今晚闹钟取消", "这周作息怎么样？"),
            onPrompt = onPrompt,
        )
    }
}
