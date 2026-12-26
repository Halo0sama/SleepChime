package com.halo.sleepchime.ui.screens.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.ai.AiChatController
import com.halo.sleepchime.ai.AiTurnPhase
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.ui.components.ButlerAvatar
import com.halo.sleepchime.ui.components.ChatComposer
import com.halo.sleepchime.ui.components.ChatErrorCard
import com.halo.sleepchime.ui.components.ChatMessageBubble
import com.halo.sleepchime.ui.components.ChatNotice
import com.halo.sleepchime.ui.components.ConfirmDialog
import com.halo.sleepchime.ui.components.EmptyChatState
import com.halo.sleepchime.ui.components.QuickPromptChips
import com.halo.sleepchime.ui.components.StreamingBubble
import com.halo.sleepchime.ui.components.ToolCallCard
import com.halo.sleepchime.ui.util.formatTokens
import com.halo.sleepchime.ui.util.formatUsageLine
import java.time.LocalTime
import kotlinx.coroutines.launch

/**
 * v0.2「云雀」全屏聊天页。状态/动作由 ai-dev 的 [AiChatController] 提供（进程级单例），
 * AppRoot 负责注入 controller。
 */
@Composable
fun AiChatScreen(
    state: AppUiState,
    controller: AiChatController,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val chat by controller.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var showMenu by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showUsage by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val enabled = state.ai.enabled && state.ai.hasApiKey

    LaunchedEffect(Unit) { runCatching { controller.ensureLoaded() } }
    LaunchedEffect(
        chat.messages.size,
        chat.streamingText,
        chat.activeToolCalls.size,
        chat.error,
        chat.phase,
    ) {
        runCatching { scrollState.animateScrollTo(scrollState.maxValue) }
    }

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        input = ""
        controller.send(trimmed)
    }

    val phaseLabel = when (chat.phase) {
        AiTurnPhase.WAITING -> "正在等管家回复…"
        AiTurnPhase.STREAMING -> "正在输入…"
        AiTurnPhase.TOOL_CALL -> "正在执行动作…"
        AiTurnPhase.COMPRESSING -> "正在整理上下文…"
        AiTurnPhase.IDLE -> ""
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Surface(color = MaterialTheme.colorScheme.background) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "返回",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ButlerAvatar(size = 32.dp, contentDescription = "云雀")
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("云雀", style = MaterialTheme.typography.titleMediumEmphasized)
                        Text(
                            text = buildString {
                                append("睡眠管家")
                                append(" · ")
                                append(state.ai.model.ifBlank { "deepseek-flash" })
                                append(" · ")
                                append(
                                    when {
                                        !chat.loaded -> "加载中…"
                                        chat.messages.isEmpty() -> "新会话"
                                        chat.hasUsage -> "上下文已缓存"
                                        else -> "新会话"
                                    },
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "更多")
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("清空会话") },
                            onClick = {
                                showMenu = false
                                showClearConfirm = true
                            },
                            modifier = Modifier.semantics { contentDescription = "清空会话" },
                        )
                        DropdownMenuItem(
                            text = { Text("用量统计") },
                            onClick = {
                                showMenu = false
                                showUsage = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("去设置") },
                            onClick = {
                                showMenu = false
                                onOpenSettings()
                            },
                        )
                    }
                }
            }
        },
        bottomBar = {
            Column {
                if (chat.messages.isEmpty() || chat.messages.size <= 2) {
                    QuickPromptChips(
                        prompts = listOf("今晚几点睡？", "明天有早课吗？", "帮我把今晚闹钟取消", "这周作息怎么样？"),
                        onPrompt = { prompt -> if (enabled) send(prompt) },
                    )
                    Spacer(Modifier.height(6.dp))
                }
                ChatComposer(
                    value = input,
                    enabled = enabled,
                    streaming = chat.streaming,
                    onValueChange = { input = it },
                    onSend = { send(input) },
                    onStop = { controller.stop() },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp),
        ) {
            when {
                !chat.loaded -> {
                    Spacer(Modifier.height(80.dp))
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(modifier = Modifier.width(28.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("正在恢复会话…", style = MaterialTheme.typography.bodySmall)
                    }
                }

                chat.messages.isEmpty() && !chat.streaming -> {
                    EmptyChatState(
                        enabled = enabled,
                        greeting = greeting(),
                        onOpenSettings = onOpenSettings,
                    )
                }

                else -> {
                    Spacer(Modifier.height(8.dp))
                    chat.messages.forEach { message ->
                        ChatMessageBubble(message = message)
                        Spacer(Modifier.height(10.dp))
                    }
                    if (chat.phase == AiTurnPhase.TOOL_CALL && chat.activeToolCalls.isNotEmpty()) {
                        chat.activeToolCalls.forEach { call ->
                            ToolCallCard(call = call)
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                    if (chat.streaming && (chat.streamingText.isNotBlank() || chat.phase == AiTurnPhase.WAITING ||
                            chat.phase == AiTurnPhase.STREAMING || chat.phase == AiTurnPhase.TOOL_CALL)
                    ) {
                        StreamingBubble(
                            text = chat.streamingText,
                            phaseLabel = phaseLabel.ifBlank { "正在输入…" },
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    chat.error?.let { error ->
                        ChatErrorCard(
                            error = error,
                            onRetry = { controller.retry() },
                            onDismiss = { controller.dismissError() },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    chat.contextNotice?.let { notice ->
                        ChatNotice(notice)
                        TextButton(onClick = { controller.dismissContextNotice() }) { Text("知道了") }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (showClearConfirm) {
        ConfirmDialog(
            title = "清空会话？",
            text = "将删除本机保存的全部对话与上下文缓存记录，无法撤销。",
            confirmText = "清空",
            danger = true,
            onConfirm = {
                showClearConfirm = false
                controller.clear()
                input = ""
            },
            onDismiss = { showClearConfirm = false },
        )
    }
    if (showUsage) {
        val usage = chat.sessionUsage
        AlertDialog(
            onDismissRequest = { showUsage = false },
            title = { Text("用量明细", style = MaterialTheme.typography.titleMediumEmphasized) },
            text = {
                Column {
                    Text(formatUsageLine(usage), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "输入 ${formatTokens(usage.inputTokens)} tokens · 缓存 ${formatTokens(usage.cachedTokens)} · 输出 ${formatTokens(usage.outputTokens)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "请求 ${usage.requests} 次 · 缓存命中率 ${(usage.cacheHitRate * 100).toInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showUsage = false }) { Text("关闭") }
            },
        )
    }
}

private fun greeting(): String {
    val hour = LocalTime.now().hour
    return when {
        hour in 5..10 -> "早上好，我是云雀"
        hour in 11..17 -> "下午好，我是云雀"
        else -> "晚上好，我是云雀"
    }
}
