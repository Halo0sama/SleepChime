package com.halo.sleepchime.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import com.halo.sleepchime.BuildConfig
import com.halo.sleepchime.ai.AiChatFeature
import com.halo.sleepchime.core.AppGraph
import com.halo.sleepchime.core.model.Phase
import com.halo.sleepchime.ui.screens.HistoryScreen
import com.halo.sleepchime.ui.screens.HomeScreen
import com.halo.sleepchime.ui.screens.PlanScreen
import com.halo.sleepchime.ui.screens.RingScreen
import com.halo.sleepchime.ui.screens.SettingsScreen
import com.halo.sleepchime.ui.screens.SettingsSection
import com.halo.sleepchime.ui.screens.SetupScreen
import com.halo.sleepchime.ui.screens.ai.AiChatScreen
import com.halo.sleepchime.ui.theme.SleepChimeTheme
import com.halo.sleepchime.ui.theme.ThemeMode

private enum class Route { MAIN, SETUP, AI_CHAT }

private enum class HomeTab { TONIGHT, PLAN, HISTORY, SETTINGS }

/**
 * 应用根 Composable：主题 + 状态机导航（4 tab + SETUP + AI 聊天全屏）+ 全局 Snackbar + RINGING 强制全屏。
 * 状态唯一来源：AppGraph.repository.state。
 */
@Composable
fun AppRoot() {
    val repository = remember { AppGraph.repository }
    val state by repository.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    // 进程级 AI controller（ai-dev 单例）；聊天页与 debug 注入共享。
    val chatController = remember { AiChatFeature.controller(context) }

    var themeMode by rememberSaveable { mutableStateOf(ThemeMode.NIGHT) }
    var route by rememberSaveable {
        mutableStateOf(if (state.settings.onboarded) Route.MAIN else Route.SETUP)
    }
    var tab by rememberSaveable { mutableStateOf(HomeTab.TONIGHT) }
    var chatReturnTab by rememberSaveable { mutableStateOf(HomeTab.TONIGHT) }
    var settingsFocus by remember { mutableStateOf(SettingsSection.TOP) }

    LaunchedEffect(Unit) {
        repository.ensureMonitoring()
    }
    LaunchedEffect(state.settings.onboarded) {
        route = if (state.settings.onboarded) {
            if (route == Route.SETUP) Route.MAIN else route
        } else {
            Route.SETUP
        }
    }

    val message = state.message
    LaunchedEffect(message?.id) {
        if (message != null) {
            snackbarHostState.showSnackbar(message.text)
            repository.clearMessage()
        }
    }

    InstallDebugUiReceiver(
        enabled = BuildConfig.DEBUG,
        onPage = { page ->
            when (page) {
                "home", "tonight" -> {
                    route = Route.MAIN
                    tab = HomeTab.TONIGHT
                    settingsFocus = SettingsSection.TOP
                }

                "plan", "timetable" -> {
                    route = Route.MAIN
                    tab = HomeTab.PLAN
                    settingsFocus = SettingsSection.TOP
                }

                "history" -> {
                    route = Route.MAIN
                    tab = HomeTab.HISTORY
                    settingsFocus = SettingsSection.TOP
                }

                "settings" -> {
                    route = Route.MAIN
                    tab = HomeTab.SETTINGS
                    settingsFocus = SettingsSection.TOP
                }

                "setup", "onboarding", "permissions" -> route = Route.SETUP

                "assistant", "ai", "ai_chat" -> {
                    chatReturnTab = tab
                    route = Route.AI_CHAT
                }

                "settings-ai", "settings_ai" -> {
                    route = Route.MAIN
                    tab = HomeTab.SETTINGS
                    settingsFocus = SettingsSection.AI
                }
            }
        },
        onTheme = { theme ->
            when (theme) {
                "night", "dark" -> themeMode = ThemeMode.NIGHT
                "morning", "light" -> themeMode = ThemeMode.MORNING
                "system" -> themeMode = ThemeMode.SYSTEM
            }
        },
        onChatDemo = {
            runCatching { chatController.seedDemoConversation() }
        },
    )

    SleepChimeTheme(
        themeMode = themeMode,
        dynamicColor = state.settings.dynamicColor,
    ) {
        if (state.phase == Phase.RINGING) {
            Box(Modifier.fillMaxSize()) {
                RingScreen(
                    state = state,
                    onDismiss = { repository.dismissAlarm() },
                    onSnooze = { minutes -> repository.snoozeAlarm(minutes) },
                )
            }
            return@SleepChimeTheme
        }

        val chatVisible = route == Route.AI_CHAT

        Box(Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (!chatVisible) {
                        ShortNavigationBar {
                            ShortNavigationBarItem(
                                selected = tab == HomeTab.TONIGHT,
                                onClick = { tab = HomeTab.TONIGHT },
                                icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                                label = { Text("今晚") },
                            )
                            ShortNavigationBarItem(
                                selected = tab == HomeTab.PLAN,
                                onClick = { tab = HomeTab.PLAN },
                                icon = { Icon(Icons.Rounded.CalendarMonth, contentDescription = null) },
                                label = { Text("计划") },
                            )
                            ShortNavigationBarItem(
                                selected = tab == HomeTab.HISTORY,
                                onClick = { tab = HomeTab.HISTORY },
                                icon = { Icon(Icons.Rounded.History, contentDescription = null) },
                                label = { Text("历史") },
                            )
                            ShortNavigationBarItem(
                                selected = tab == HomeTab.SETTINGS,
                                onClick = { tab = HomeTab.SETTINGS },
                                icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                                label = { Text("设置") },
                            )
                        }
                    }
                },
            ) { innerPadding ->
                val mainRoute = if (route == Route.AI_CHAT) Route.MAIN else route
                when (mainRoute) {
                    Route.SETUP -> SetupScreen(
                        state = state,
                        repository = repository,
                        canClose = state.settings.onboarded,
                        onDone = {
                            route = Route.MAIN
                            tab = HomeTab.TONIGHT
                        },
                        onClose = { route = Route.MAIN },
                        contentPadding = innerPadding,
                    )

                    Route.AI_CHAT -> Unit

                    Route.MAIN -> AnimatedContent(
                        targetState = tab,
                        transitionSpec = {
                            fadeIn(animationSpec = tween(240)) togetherWith fadeOut(animationSpec = tween(120))
                        },
                        label = "tab",
                    ) { target ->
                        when (target) {
                            HomeTab.TONIGHT -> HomeScreen(
                                state = state,
                                repository = repository,
                                themeMode = themeMode,
                                onToggleTheme = {
                                    themeMode = if (themeMode == ThemeMode.NIGHT) ThemeMode.MORNING else ThemeMode.NIGHT
                                },
                                onOpenSetup = { route = Route.SETUP },
                                onOpenSettings = { tab = HomeTab.SETTINGS },
                                onOpenPlan = { tab = HomeTab.PLAN },
                                onOpenChat = {
                                    chatReturnTab = HomeTab.TONIGHT
                                    route = Route.AI_CHAT
                                },
                                contentPadding = innerPadding,
                            )

                            HomeTab.PLAN -> PlanScreen(
                                state = state,
                                repository = repository,
                                onOpenSettings = { tab = HomeTab.SETTINGS },
                                contentPadding = innerPadding,
                            )

                            HomeTab.HISTORY -> HistoryScreen(
                                state = state,
                                repository = repository,
                                onOpenHome = { tab = HomeTab.TONIGHT },
                                contentPadding = innerPadding,
                            )

                            HomeTab.SETTINGS -> SettingsScreen(
                                state = state,
                                repository = repository,
                                themeMode = themeMode,
                                onThemeModeChange = { themeMode = it },
                                onOpenSetup = { route = Route.SETUP },
                                onOpenPlan = { tab = HomeTab.PLAN },
                                focusSection = settingsFocus,
                                contentPadding = innerPadding,
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = chatVisible,
                enter = slideInVertically(animationSpec = tween(280)) { fullHeight -> fullHeight / 6 } +
                    fadeIn(animationSpec = tween(200)),
                exit = slideOutVertically(animationSpec = tween(220)) { fullHeight -> fullHeight / 6 } +
                    fadeOut(animationSpec = tween(160)),
            ) {
                AiChatScreen(
                    state = state,
                    controller = chatController,
                    onBack = {
                        route = Route.MAIN
                        tab = chatReturnTab
                    },
                    onOpenSettings = {
                        route = Route.MAIN
                        tab = HomeTab.SETTINGS
                    },
                )
            }
        }
    }
}

/**
 * QA 自动化入口（仅 debug）：运行时注册，无需改 manifest。
 *
 *   adb shell am broadcast -a com.halo.sleepchime.UI --es page plan --es theme morning
 *   page: home | plan | history | settings | setup | assistant | settings-ai
 *   theme: night | morning | system
 */
@Composable
private fun InstallDebugUiReceiver(
    enabled: Boolean,
    onPage: (String) -> Unit,
    onTheme: (String) -> Unit,
    onChatDemo: () -> Unit,
) {
    if (!enabled) return
    val context = LocalContext.current
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                intent?.getStringExtra("page")?.let(onPage)
                intent?.getStringExtra("theme")?.let(onTheme)
                val chatDemo = intent?.getStringExtra("chat_demo")
                if (chatDemo != null && chatDemo != "0" && chatDemo != "false") onChatDemo()
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(UI_DEBUG_ACTION),
            ContextCompat.RECEIVER_EXPORTED,
        )
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
}

private const val UI_DEBUG_ACTION = "com.halo.sleepchime.UI"
