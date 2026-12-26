package com.halo.sleepchime.alarm

import android.util.Log
import com.halo.sleepchime.core.AppRepository
import com.halo.sleepchime.core.model.AlarmPlan
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.core.model.Phase
import kotlinx.coroutines.delay

/**
 * 闹钟/开机广播的「冷进程恢复」辅助。
 *
 * 为什么需要它：`AlarmManager.setAlarmClock` 到点时会**冷启动进程**，Android 先创建
 * Application、再投递广播；而 [AppRepository.start] 从 DataStore 恢复运行态是异步的
 * （suspend），广播处理的那一刻 `state.plan` 很可能还是空的。如果直接
 * `onAlarmRinging()`，闹钟会被静默丢掉——这正是最不能接受的 bug。
 *
 * 因此广播里用 `goAsync()` 挂住广播，短轮询等待状态恢复（最多 [DEFAULT_TIMEOUT_MS]），
 * 拿到 plan 再继续响铃。AppRepository.start() 本身幂等，可在冷进程重复调用。
 */
internal object AlarmRecovery {

    private const val TAG = "SleepChimeAlarm"

    /** 等待持久化计划恢复；超时返回当前（可能为 null）的计划。 */
    suspend fun awaitRestoredPlan(
        repository: AppRepository,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): AlarmPlan? {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        var plan = repository.state.value.plan
        while (plan == null && System.nanoTime() < deadline) {
            delay(POLL_INTERVAL_MS)
            plan = repository.state.value.plan
        }
        if (plan == null) {
            Log.w(TAG, "等待 ${timeoutMs}ms 后仍未恢复闹钟计划（phase=${repository.state.value.phase}）")
        }
        return plan
    }

    /**
     * 等待持久化状态恢复（开机/时间变更用）：至少等到 phase 不是默认 IDLE，
     * 或超时。IDLE 用户等满超时也无害（随后 reschedule 是幂等的）。
     */
    suspend fun awaitRestoredState(
        repository: AppRepository,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): AppUiState {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            val state = repository.state.value
            if (state.phase != Phase.IDLE || state.plan != null || state.lastWakeAt != null) {
                return state
            }
            delay(POLL_INTERVAL_MS)
        }
        return repository.state.value
    }

    private const val DEFAULT_TIMEOUT_MS = 4_000L
    private const val POLL_INTERVAL_MS = 100L
}
