package com.halo.sleepchime.detect

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import java.time.Instant

/**
 * 系统勿扰（DND）监听：本应用唯一的**实时**入睡信号来源。
 *
 * 原理（已在真机 HyperOS 4 / Android 17 上核实）：
 * - 用户在系统里开启了「检测到入睡时自动打开勿扰」，睡眠检测触发时系统会改写
 *   `Settings.Global.ZEN_MODE`（值 0 关闭；1/2/3 都表示某种勿扰开启）；
 * - 普通 App **只读** global setting 不需要额外权限；注册 ContentObserver 监听
 *   `Settings.Global.getUriFor("zen_mode")` 也不需要权限；
 * - 但不同 ROM 的 ContentObserver 触发时机/可靠性有差异，所以再加一个 10s 轮询兜底
 *   （睡眠检测本身通常有数分钟延迟，10s 轮询对产品目标足够便宜）。
 *
 * 只有真正翻转时才回调 [onChanged]；重复触发由 [DndEdgeDetector] 去抖。
 *
 * 局限（写进代码而不是藏起来）：zen_mode 无法区分「系统睡眠检测自动开启」还是
 * 「用户手动开启」，也无法区分勿扰模式种类；产品用置信度 0.6 + 手环校准 + 早醒取消
 * 来缓解误判。来源区分如需扩展，可再读 `Settings.Secure.ZEN_DURATION` 等厂商字段，
 * 但不属于当前契约。
 *
 * 线程：ContentObserver 与轮询都跑在主线程 Handler 上；[onChanged] 回调也在主线程。
 * start/stop 应在主线程调用（Service.onCreate/onDestroy 天然满足）。
 */
class DndWatcher(
    context: Context,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val onChanged: (active: Boolean, at: Instant) -> Unit,
) {

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val detector = DndEdgeDetector()

    @Volatile
    private var started = false

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            dispatch(readZenMode())
        }

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            dispatch(readZenMode())
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            dispatch(readZenMode())
            handler.postDelayed(this, pollIntervalMs)
        }
    }

    /** 当前系统勿扰是否开启（读不到时按关闭处理，避免误触发闹钟）。 */
    fun isDndOn(): Boolean = readZenMode()

    /** 开始监听。重复调用是幂等的。 */
    fun start() {
        if (started) return
        started = true
        // 先记下当前值且不回调：Service 启动时会显式 report 一次当前状态，
        // 避免同一个状态被“启动回调 + report”报两遍。
        detector.reset(readZenMode())
        val uri = Settings.Global.getUriFor(ZenMode.SETTING_NAME)
        runCatching {
            appContext.contentResolver.registerContentObserver(uri, false, observer)
        }.onFailure {
            Log.w(TAG, "registerContentObserver failed", it)
        }
        handler.postDelayed(pollRunnable, pollIntervalMs)
        // 注册 observer 与读取初始值之间存在极小竞态窗口，注册后再读一次兜住。
        dispatch(readZenMode())
    }

    /** 停止监听并清理主线程队列。重复调用是幂等的。 */
    fun stop() {
        if (!started) return
        started = false
        runCatching {
            appContext.contentResolver.unregisterContentObserver(observer)
        }.onFailure {
            Log.w(TAG, "unregisterContentObserver failed", it)
        }
        handler.removeCallbacks(pollRunnable)
    }

    // ---------------------------------------------------------------- internals

    private fun dispatch(active: Boolean) {
        val flipped = detector.update(active) ?: return
        runCatching { onChanged(flipped, Instant.now()) }
            .onFailure { Log.w(TAG, "onChanged callback failed", it) }
    }

    private fun readZenMode(): Boolean = try {
        val raw = Settings.Global.getInt(appContext.contentResolver, ZenMode.SETTING_NAME, 0)
        ZenMode.isActive(raw)
    } catch (t: Throwable) {
        // 某些 ROM 在特殊状态下读 global setting 可能抛 SecurityException；
        // 读不到就当“未开启”，宁可漏触发也不能误设闹钟。
        Log.w(TAG, "read zen_mode failed: ${t.javaClass.simpleName}: ${t.message}")
        false
    }

    companion object {
        private const val TAG = "SleepChimeDnd"

        /** 轮询兜底间隔：睡眠检测本身有分钟级延迟，10s 对功耗与实时性都合适。 */
        const val DEFAULT_POLL_INTERVAL_MS = 10_000L
    }
}
