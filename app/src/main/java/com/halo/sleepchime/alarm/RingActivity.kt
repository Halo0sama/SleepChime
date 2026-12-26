package com.halo.sleepchime.alarm

import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.halo.sleepchime.core.AppGraph
import com.halo.sleepchime.ui.screens.RingScreen

/**
 * 全屏响铃界面：由全屏通知（[com.halo.sleepchime.core.NotificationCenter.ringNotification] 的
 * fullScreenIntent）/ AlarmReceiver / 系统闹钟图标的 showIntent 拉起，锁屏可直接显示。
 *
 * 界面本身只负责渲染与回调，动作用 AppRepository（与通知按钮走同一状态机）：
 * - 起床 → dismissAlarm() → phase IDLE，取消闹钟与通知，停响铃服务；
 * - 稍后提醒 → snoozeAlarm(minutes) → 重新 schedule 并回到 ARMED。
 *
 * 注意：这里不包 App 主题，由 ui/ 的 RingScreen 自行使用 MaterialTheme（保持与
 * AppRoot 独立，响铃页不依赖首页导航）。RingScreen 契约：
 * `RingScreen(state, onDismiss, onSnooze: (Int) -> Unit)`。
 */
class RingActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 锁屏上展示并点亮屏幕；常亮避免用户看条时间时黑屏。
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
            }
        }

        val repository = AppGraph.init(this)
        runCatching { repository.start() }
        // 幂等：确保状态机进入 RINGING（通知全屏拉起时 AlarmReceiver/服务可能已调用过）。
        runCatching { repository.onAlarmRinging() }
        runCatching { AlarmRingService.start(this) }

        setContent {
            // 响铃时禁止返回键误关界面（要用「起床/稍后提醒」明确操作）。
            BackHandler(enabled = true) { }

            val state by repository.state.collectAsStateWithLifecycle()
            RingScreen(
                state = state,
                onDismiss = {
                    runCatching { repository.dismissAlarm() }
                    runCatching { AlarmRingService.stop(this) }
                    finish()
                },
                onSnooze = { minutes ->
                    runCatching { repository.snoozeAlarm(minutes) }
                    runCatching { AlarmRingService.stop(this) }
                    finish()
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleInstance + 全屏通知重复拉起：保持当前界面即可。
    }

    override fun onResume() {
        super.onResume()
        // 用户可能从下拉通知再次点进响铃页；保持状态机/服务同步。
        runCatching {
            val repository = AppGraph.repository
            if (repository.state.value.phase == com.halo.sleepchime.core.model.Phase.RINGING) {
                AlarmRingService.start(this)
            }
        }
    }
}
