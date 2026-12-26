package com.halo.sleepchime.alarm

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.halo.sleepchime.core.AppGraph
import com.halo.sleepchime.core.NotificationCenter
import com.halo.sleepchime.core.model.AlarmPlan
import com.halo.sleepchime.core.model.Phase

/**
 * 响铃前台服务：闹钟到点后负责「一定有声音 + 震动」，不依赖 Activity 能否被拉起。
 *
 * 为什么用前台服务而不是只靠 RingActivity：
 * - Android 14+ 对后台启动 Activity 有严格限制，锁屏/后台时 RingActivity 可能起不来；
 * - 前台服务 + 高优先级全屏通知（[NotificationCenter.ringNotification] 带 fullScreenIntent，
 *   有勿扰访问权时走穿透频道）才是可靠主路径；
 * - 播报用 USAGE_ALARM 的 MediaPlayer 循环播放系统 ALARM 铃声，配合震动波形。
 *
 * 生命周期：
 * - [onCreate] 5 秒内 startForeground（通知文案/内容由 NotificationCenter 统一生成），
 *   然后开始响铃 + 震动 + 持 PARTIAL_WAKE_LOCK 保证熄屏也能响；
 * - 用户「起床/稍后提醒/下拉通知按钮」→ NotificationActionReceiver 或 RingActivity 走
 *   Repository 状态机并 stopService → [onDestroy] 释放全部资源；
 * - 无人处理时 [RING_TIMEOUT_MS] 后自动 dismiss（避免无限响铃），再 stopSelf。
 *
 * 冷进程注意：服务可能被 AlarmReceiver 在刚冷启动的进程里拉起，plan 可能还没从 DataStore
 * 恢复；此时先用轻量占位通知前台化，1.5s 后由 [stateCheckRunnable] 复查，拿到 plan 后
 * 换成正式响铃通知（见 [refreshForegroundNotification]）。
 */
class AlarmRingService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var foregroundStarted = false

    private val ringTimeoutRunnable = Runnable {
        Log.i(TAG, "响铃超时（${RING_TIMEOUT_MS / 60_000} 分钟）自动结束")
        runCatching { AppGraph.repository.dismissAlarm() }
        stopSelf()
    }

    private val stateCheckRunnable = Runnable {
        val repository = AppGraph.repository
        val state = repository.state.value
        if (state.phase == Phase.IDLE || state.plan == null) {
            Log.i(TAG, "响铃状态已结束（phase=${state.phase}），停止响铃服务")
            stopSelf()
        } else {
            // 冷启动竞态兜底：onCreate 时 plan 可能还没恢复，导致 onAlarmRinging 空转；
            // 等 DataStore 恢复后补一次状态机迁移，再换成正式响铃通知。
            if (state.phase != Phase.RINGING) {
                runCatching { repository.onAlarmRinging() }
            }
            refreshForegroundNotification(repository.state.value.plan)
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        val repository = AppGraph.init(this)
        runCatching { repository.start() }

        // ① 5 秒硬限制：先前台化。plan 可能还没恢复，先用占位通知；随后 1.5s 复查换正式通知。
        val notification = runCatching { buildNotification(repository.state.value.plan) }
            .getOrElse { t ->
                Log.e(TAG, "构建响铃通知失败", t)
                return
            }
        try {
            startForeground(NotificationCenter.ID_ALARM, notification)
            foregroundStarted = true
        } catch (t: Throwable) {
            // Android 12+ 后台 FGS 限制 / 通知权限异常：前台化失败也无法可靠响铃，退出。
            Log.e(TAG, "startForeground 失败: ${t.javaClass.simpleName}: ${t.message}", t)
            runCatching { stopSelf() }
            return
        }

        // ② 状态机进入 RINGING（幂等）+ 响铃资源
        runCatching { repository.onAlarmRinging() }
        acquireWakeLock()
        startRinging()
        handler.postDelayed(ringTimeoutRunnable, RING_TIMEOUT_MS)
        handler.postDelayed(stateCheckRunnable, STATE_CHECK_DELAY_MS)
        Log.i(TAG, "响铃服务已启动")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregroundStarted) {
            return START_NOT_STICKY
        }
        // 计划可能已更新（稍后提醒会重新 schedule 并再次拉起），刷新通知内容；
        // 若状态已结束（用户抢在服务启动前取消），延迟一点复查再停，避免冷启动误判。
        refreshForegroundNotification(AppGraph.repository.state.value.plan)
        handler.removeCallbacks(stateCheckRunnable)
        handler.postDelayed(stateCheckRunnable, STATE_CHECK_DELAY_MS)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopRinging()
        releaseWakeLock()
        Log.i(TAG, "响铃服务已停止，资源已释放")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- ringing

    private fun buildNotification(plan: AlarmPlan?): Notification =
        if (plan != null) {
            AppGraph.notificationCenter.ringNotification(plan)
        } else {
            // 冷启动竞态兜底：先用常驻通知占位，1.5s 后换成正式响铃通知（含全屏 Intent）。
            AppGraph.notificationCenter.monitorNotification(AppGraph.repository.state.value)
        }

    private fun refreshForegroundNotification(plan: AlarmPlan?) {
        if (!foregroundStarted) return
        val notification = runCatching { buildNotification(plan) }.getOrNull() ?: return
        try {
            startForeground(NotificationCenter.ID_ALARM, notification)
        } catch (t: Throwable) {
            Log.w(TAG, "更新响铃前台通知失败", t)
        }
    }

    private fun startRinging() {
        playAlarmSound()
        startVibration()
    }

    private fun stopRinging() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    private fun playAlarmSound() {
        if (player != null) return
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(this@AlarmRingService, uri)
                isLooping = true
                prepare()
                start()
            }
            Log.i(TAG, "开始循环播放系统 ALARM 铃声")
        }.onFailure {
            // 没有可用的 ALARM 铃声（极少见）时至少保留震动 + 全屏通知。
            Log.w(TAG, "播放闹铃失败: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun startVibration() {
        if (vibrator != null) return
        runCatching {
            val v = getSystemService(Vibrator::class.java) ?: return
            if (!v.hasVibrator()) {
                Log.w(TAG, "设备无震动器")
                return
            }
            vibrator = v
            // 0ms 延迟、响 800ms、停 600ms，重复（repeat=0 表示从 index 0 无限循环）。
            val pattern = longArrayOf(0, 800, 600)
            v.vibrate(VibrationEffect.createWaveform(pattern, 0))
        }.onFailure { Log.w(TAG, "开始震动失败", it) }
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                // 比响铃超时多留 1 分钟，避免响铃中途被系统挂起 CPU。
                acquire(RING_TIMEOUT_MS + 60_000L)
            }
        }.onFailure { Log.w(TAG, "获取 WakeLock 失败", it) }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    companion object {
        private const val TAG = "SleepChimeAlarm"

        /** 响铃通知的 action（用于区分重复 start 的来源；当前逻辑不依赖）。 */
        const val ACTION_RING = "com.halo.sleepchime.action.ALARM_RING"

        /** 无人处理时最多响 10 分钟（每 0.8s/0.6s 循环震动也不会太久）。 */
        private const val RING_TIMEOUT_MS = 10 * 60_000L

        /** 冷启动后等待 Repository 从 DataStore 恢复计划的复查延迟。 */
        private const val STATE_CHECK_DELAY_MS = 1_500L

        private const val WAKE_LOCK_TAG = "SleepChime:AlarmRing"

        /** 启动响铃前台服务（供 AlarmReceiver / RingActivity 用）。 */
        @JvmStatic
        fun start(context: Context) {
            val intent = Intent(context.applicationContext, AlarmRingService::class.java)
                .setAction(ACTION_RING)
            context.applicationContext.startForegroundService(intent)
        }

        /** 停止响铃（用户起床/稍后提醒后调用，等价 stopService）。 */
        @JvmStatic
        fun stop(context: Context) {
            context.applicationContext.stopService(
                Intent(context.applicationContext, AlarmRingService::class.java),
            )
        }
    }
}
