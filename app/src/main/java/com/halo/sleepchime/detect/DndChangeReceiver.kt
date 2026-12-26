package com.halo.sleepchime.detect

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import com.halo.sleepchime.core.AppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * 勿扰变化的**兜底接收器**（manifest 静态注册）。
 *
 * 背景：常驻前台服务里的 [DndWatcher] 是主通道，但系统/厂商仍可能杀掉 FGS，
 * 那样入睡时就会错过勿扰信号（v0.1.0 时代的真实风险）。AOSP 在 zen_mode 变化时，
 * 除了发 registered-only 广播，还会对**持有 DND access 的包**逐个显式 setPackage
 * 发送 ACTION_INTERRUPTION_FILTER_CHANGED —— 因此 manifest receiver 可在应用未运行时
 * 被系统直接拉起，完成最关键的「生成计划 + 设置精确闹钟」动作。
 *
 * 这里不依赖前台服务存活：只需 AppGraph 初始化 + 状态恢复后把当前 zen_mode 投给状态机。
 * 若系统没有发送该广播（未授予 DND access/ROM 行为差异），主通道 DndWatcher 仍然有效。
 */
class DndChangeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val repository = AppGraph.init(context)
        val active = runCatching {
            Settings.Global.getInt(context.contentResolver, "zen_mode", 0) != 0
        }.getOrDefault(false)
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                // 冷进程：DataStore 恢复是异步的，等状态机加载完再投递信号（最多 3s）。
                var waited = 0L
                while (!repository.isStateLoaded() && waited < 3_000L) {
                    delay(100)
                    waited += 100
                }
                repository.onDndChanged(active, Instant.now())
                // 顺手把常驻服务叫起来；启动失败不致命（闹钟已经设好）。
                runCatching { SleepMonitorService.start(context) }
            } catch (t: Throwable) {
                Log.w(TAG, "处理勿扰兜底广播失败: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "SleepChimeDndRx"
        const val ACTION_INTERRUPTION_FILTER_CHANGED = "android.app.action.INTERRUPTION_FILTER_CHANGED"
    }
}
