package com.halo.sleepchime.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import com.halo.sleepchime.BuildConfig
import com.halo.sleepchime.core.facade.SleepChimeFacade
import com.halo.sleepchime.core.gateway.AlarmGateway
import com.halo.sleepchime.core.gateway.RecommendationGateway
import com.halo.sleepchime.core.gateway.ReminderGateway
import com.halo.sleepchime.core.gateway.ShellExecutor
import com.halo.sleepchime.core.gateway.SleepDataGateway
import com.halo.sleepchime.core.gateway.TimetableGateway
import com.halo.sleepchime.core.gateway.XiaomiHealthGateway
import com.halo.sleepchime.core.model.AiUi
import com.halo.sleepchime.core.model.AlarmPlan
import com.halo.sleepchime.core.model.CloudSleepSession
import com.halo.sleepchime.core.model.AppSettings
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.core.model.DetectionSource
import com.halo.sleepchime.core.model.HealthConnectStatus
import com.halo.sleepchime.core.model.HealthConnectUi
import com.halo.sleepchime.core.model.HistoryEntry
import com.halo.sleepchime.core.model.HistoryOutcome
import com.halo.sleepchime.core.model.PermissionSnapshot
import com.halo.sleepchime.core.model.Phase
import com.halo.sleepchime.core.model.ShizukuUi
import com.halo.sleepchime.core.model.SleepKind
import com.halo.sleepchime.core.model.CourseOccurrence
import com.halo.sleepchime.core.model.ReminderPlan
import com.halo.sleepchime.core.model.ReminderUi
import com.halo.sleepchime.core.model.RecommendationInput
import com.halo.sleepchime.core.model.SleepOnset
import com.halo.sleepchime.core.model.SleepRecommendation
import com.halo.sleepchime.core.model.SleepSession
import com.halo.sleepchime.core.model.Timetable
import com.halo.sleepchime.core.model.TimetableUi
import com.halo.sleepchime.core.model.UiMessage
import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import com.halo.sleepchime.core.model.XiaomiUi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 应用唯一的业务状态机。所有信号（勿扰变化、手环记录、手动操作、闹钟事件）
 * 都收敛到这里，UI 只读 [state]。
 *
 * 核心流程：
 *  勿扰打开 / 手动「我睡了」 → 生成 [AlarmPlan] → AlarmManager 精确闹钟
 *  Health Connect 出现手环记录 → 用真实入睡时刻校准/重排闹钟
 *  勿扰关闭 / 手环记录醒来 → 宽限期后取消闹钟
 *  到点 → RingActivity → 起床 / 稍后提醒
 */
class AppRepository(
    context: Context,
    private val settingsStore: SettingsStore,
    private val notifications: NotificationCenter,
    private val permissions: PermissionCenter,
    private val alarmGateway: () -> AlarmGateway,
    private val sleepDataGateway: () -> SleepDataGateway,
    private val shellExecutor: () -> ShellExecutor,
    private val integration: () -> SleepChimeIntegration,
    private val timetableGateway: () -> TimetableGateway = { com.halo.sleepchime.core.gateway.NoTimetableGateway },
    private val recommendationGateway: () -> RecommendationGateway = { com.halo.sleepchime.core.gateway.NoRecommendationGateway },
    private val reminderGateway: () -> ReminderGateway = { com.halo.sleepchime.core.gateway.NoReminderGateway },
    private val xiaomiGateway: () -> XiaomiHealthGateway = { com.halo.sleepchime.core.gateway.NoXiaomiHealthGateway },
    private val provisioner: ShizukuProvisioner = ShizukuProvisioner(),
) : SleepChimeFacade {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(AppUiState())
    override val state: StateFlow<AppUiState> = _state.asStateFlow()

    private val timetableGw: TimetableGateway get() = timetableGateway()
    private val recommendationGw: RecommendationGateway get() = recommendationGateway()
    private val reminderGw: ReminderGateway get() = reminderGateway()
    private val xiaomiGw: XiaomiHealthGateway get() = xiaomiGateway()

    /** 已导入的课程表（内存态；持久化 JSON 由 SettingsStore 保存）。 */
    private var timetable: Timetable? = null

    private var started = false
    @Volatile
    private var stateLoaded = false
    private var cloudSyncJob: Job? = null

    /**
     * 屏幕仍在使用时收到 DND-on：先不 arm，记住原始 onset；
     * 等屏幕熄灭（ticker 检测）且 DND 仍开着时再补设闹钟（backdated 到原始 onset）。
     */
    @Volatile
    private var pendingDndOnsetAt: Instant? = null

    /** 调试：覆盖系统 `Settings.Secure.REASON`，用于无真机勿扰事件时验证来源识别。 */
    @Volatile
    private var debugDndReasonOverride: String? = null

    /** 屏幕亮/灭广播：屏幕熄灭时尝试补设被挂起的 DND 闹钟（比 ticker 更及时）。 */
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                maybeArmPendingDnd()
            }
        }
    }

    private fun maybeArmPendingDnd() {
        val pending = pendingDndOnsetAt ?: return
        val current = _state.value
        if (current.phase != Phase.IDLE || !current.dndActive ||
            !current.settings.useDndTrigger || isDeviceInteractive()
        ) return
        pendingDndOnsetAt = null
        val plan = AlarmMath.planFor(pending, DetectionSource.DND, current.settings)
        arm(plan, confidence = 0.6f, dndAt = pending)
        if (_state.value.settings.xiaomiCloudEnabled) {
            scope.launch { verifyDndTriggerAgainstCloud(plan) }
        }
    }

    /** 调试：查看被挂起的 DND onset（QA 用）。 */
    fun debugPendingDndOnset(): String = pendingDndOnsetAt?.toString() ?: "none"

    /**
     * 调试/运维：从一行历史编码恢复一条历史记录（格式与 SettingsStore 内 `history` 相同：
     * `id|onsetAt|kind|source|target|ringAt|bandStart|bandEnd|lag|dismissedAt|outcome|calibrated`）。
     * 仅用于恢复被误删的本机历史；不参与生产逻辑。
     */
    fun debugRestoreHistoryLine(raw: String?): Boolean = runCatching {
        val line = raw?.trim().orEmpty()
        if (line.isEmpty()) return false
        val p = line.split('|')
        if (p.size < 12) return false
        fun ts(i: Int): Instant? = p.getOrNull(i)?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        fun tsSec(i: Int): Instant? = p.getOrNull(i)?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { Instant.ofEpochSecond(it) }
        // 编码里的时间字段是 epoch millis；兼容部分旧数据用秒。
        val onset = ts(1) ?: tsSec(1) ?: return false
        val ring = ts(5) ?: tsSec(5)
        val kind = runCatching { SleepKind.valueOf(p[2]) }.getOrNull() ?: return false
        val source = runCatching { DetectionSource.valueOf(p[3]) }.getOrNull() ?: DetectionSource.DND
        val target = p[4].toIntOrNull()?.coerceIn(1, 24 * 60) ?: return false
        val bandStart = ts(6)
        val bandEnd = ts(7)
        val lag = p[8].toLongOrNull()?.takeIf { it in -5..180 }
        val dismissed = ts(9)
        val outcome = runCatching { HistoryOutcome.valueOf(p[10]) }.getOrNull()
        val calibrated = p[11].toIntOrNull() == 1
        val entry = HistoryEntry(
            id = p[0].toLongOrNull() ?: System.currentTimeMillis(),
            onsetAt = onset,
            kind = kind,
            source = source,
            targetMinutes = target,
            ringAt = ring,
            bandStart = bandStart,
            bandEnd = bandEnd,
            detectionLagMinutes = lag,
            dismissedAt = dismissed,
            outcome = outcome,
            calibrated = calibrated,
        )
        if (_state.value.history.any { it.id == entry.id }) return true
        _state.value = _state.value.copy(history = (listOf(entry) + _state.value.history).sortedByDescending { it.onsetAt })
        schedulePersist()
        true
    }.getOrDefault(false)
    private var persistJob: Job? = null
    private var earlyWakeJob: Job? = null
    private var messageId = 0L

    /**
     * HC 冷启动重试的延迟（见 [retryHealthConnectIfAvailable]）。
     * 累计探测时刻约为 1.5 / 5.5 / 15.5 / 35.5 / 55.5 / 75.5s：
     * emulator 重启后 Health Connect provider/module 冷启动 bind 实测要 40~60s，
     * 之前 1.5s/4s 两次不够（QA P2③ final smoke 仍能看到 NOT_INSTALLED），
     * 现在覆盖到 75s，且拿到 READY 立即停止。
     */
    private val HEALTH_CONNECT_RETRY_DELAYS_MS =
        longArrayOf(1_500L, 4_000L, 10_000L, 20_000L, 20_000L, 20_000L)

    private val alarm: AlarmGateway get() = alarmGateway()
    private val sleepData: SleepDataGateway get() = sleepDataGateway()

    // ---------------------------------------------------------------- lifecycle

    fun start() {
        if (started) return
        started = true
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                screenStateReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        scope.launch {
            val settings = settingsStore.loadSettings()
            val runtime = settingsStore.loadRuntime()
            _state.value = _state.value.copy(
                settings = settings,
                phase = runtime.phase,
                plan = runtime.plan,
                dndActive = runtime.dndActive,
                dndDetectedAt = runtime.dndDetectedAt,
                lastOnset = runtime.lastOnset,
                lastWakeAt = runtime.lastWakeAt,
                lastSession = runtime.lastSession,
                calibrationLagMinutes = runtime.calibrationLagMinutes,
                history = runtime.history,
                now = Instant.now(),
            )
            // A plan that is far in the past is stale (alarm already handled/missed).
            val plan = runtime.plan
            if (plan != null && runtime.phase == Phase.ARMED &&
                plan.ringAt.isBefore(Instant.now().minus(Duration.ofHours(12)))
            ) {
                _state.value = _state.value.copy(phase = Phase.IDLE, plan = null)
            }
            // Re-register the persisted alarm with AlarmManager (process may have died).
            if (_state.value.phase == Phase.ARMED) {
                _state.value.plan?.let { alarm.schedule(it) }
            }
            // 倒计时 ticker 是永不返回的 suspend 循环，必须放到独立协程；
            // 否则下面冷启动初始化（权限刷新 / HC 探测 / 重试 / 监测启动）永远不会执行，
            // 表现为「重启后 HC 一直 NOT_INSTALLED、健康检查状态不刷新」。
            launch { ticker() }
            refreshPermissions()
            refreshHealthConnect()
            ensureMonitoring()
            retryHealthConnectIfAvailable()
            // v0.2：课程表 / 推荐 / 睡前提醒 / AI 可用性
            runCatching {
                val json = settingsStore.loadTimetableJson()
                timetable = json?.let { runCatching { timetableGw.decode(it) }.getOrNull() }
                _state.value = _state.value.copy(
                    timetable = TimetableUi(
                        imported = timetable != null,
                        sourceName = timetable?.sourceName,
                        importedAt = timetable?.importedAt,
                        courseCount = timetable?.courseCount ?: 0,
                    ),
                )
            }.onFailure { Log.w(TAG, "load timetable failed", it) }
            refreshAiStatus()
            recomputeRecommendation()
            // 已登录且允许使用云端健康时，冷启动后台同步一次（实现内部有缓存新鲜度短路）。
            if (_state.value.xiaomi.loggedIn && settings.xiaomiCloudEnabled) {
                syncXiaomiHealth()
            }
            stateLoaded = true
        }
    }

    /** 冷进程是否已完成 DataStore 恢复（供电台/广播兜底判断）。 */
    fun isStateLoaded(): Boolean = stateLoaded

    /**
     * 冷启动/开机初期 Health Connect 提供方可能尚未就绪，start() 里的第一次
     * refreshHealthConnect() 会得到 NOT_INSTALLED/ERROR，UI 首屏因此短暂显示“未安装”。
     * 这里在 1.5s / 4s 后各重试一次；拿到 READY 或确定的 NEEDS_PERMISSION 即停
     * （真的没装 HC 时最多多查两次状态，代价可忽略）。
     */
    private fun retryHealthConnectIfAvailable() {
        scope.launch {
            for (delayMs in HEALTH_CONNECT_RETRY_DELAYS_MS) {
                delay(delayMs)
                val status = _state.value.healthConnect.status
                if (status == HealthConnectStatus.READY) {
                    Log.i(TAG, "Health Connect 冷启动重试：已就绪，停止重试")
                    return@launch
                }
                // 冷启动初期 getSdkStatus 可能暂时不可用，getGrantedPermissions 也可能返回空集，
                // 因此 NEEDS_PERMISSION 也继续重试（真的未授权时最终状态仍是 NEEDS_PERMISSION，无副作用）。
                Log.i(TAG, "Health Connect 冷启动重试：status=$status，${delayMs}ms 后重试")
                refreshHealthConnect()
            }
        }
    }

    private suspend fun ticker() {
        while (true) {
            val delayMs = if (_state.value.phase == Phase.ARMED) 1_000L else 10_000L
            delay(delayMs)
            _state.value = _state.value.copy(now = Instant.now())
            // v0.2.3：屏幕在使用时挂起的 DND 触发，锁屏后补设（backdated 到原始 onset）。
            maybeArmPendingDnd()
            // Safety net: if the system alarm never reached us, surface the ring UI.
            val plan = _state.value.plan
            if (_state.value.phase == Phase.ARMED && plan != null &&
                _state.value.now.isAfter(plan.ringAt.plusSeconds(90)) &&
                !_state.value.now.isAfter(plan.ringAt.plus(Duration.ofHours(2)))
            ) {
                onAlarmRinging()
            }
        }
    }

    // ---------------------------------------------------------------- signals

    /** 来自 [com.halo.sleepchime.detect.SleepMonitorService] 的勿扰状态变化。 */
    fun onDndChanged(active: Boolean, at: Instant = Instant.now()) {
        val current = _state.value
        if (current.dndActive == active) {
            // Still update the detection timestamp for the "asleep since" display.
            if (active && current.dndDetectedAt == null) {
                _state.value = current.copy(dndDetectedAt = at)
            }
            return
        }
        if (active) {
            earlyWakeJob?.cancel()
            notifications.cancelEarlyWakeNotice()
            _state.value = current.copy(dndActive = true, dndDetectedAt = at, now = at)
            if (current.settings.useDndTrigger && current.phase == Phase.IDLE) {
                // v0.2.4：手机「时钟 · 就寝模式」每天 00:00 会把勿扰打开 —— 这不是入睡信号，
                // 必须忽略，否则每天都从 00:00 算 7 小时产生假闹钟（真机已连续两周复现）。
                if (DndSourceInspector.isClockBedtimeReason(currentDndReason())) {
                    pendingDndOnsetAt = null
                    _state.value = _state.value.copy(
                        message = message(
                            "本次勿扰未设闹钟",
                            "检测到「手机时钟 · 就寝模式」开启了勿扰，这不是入睡信号；" +
                                "建议在时钟 App 关闭就寝模式，让手环的入睡勿扰能正常触发。若已入睡可点「我睡了」",
                        ),
                    )
                    notifications.postEvent(
                        "本次勿扰未设闹钟",
                        "手机时钟就寝模式开启了勿扰。建议关闭时钟就寝模式，让手环入睡信号生效；否则请手动点「我睡了」。",
                    )
                    schedulePersist()
                    return
                }
                // v0.2.3 防误触发：屏幕仍在使用时（用户清醒、只是手动/自动开了勿扰）不当作入睡。
                if (isDeviceInteractive()) {
                    // 先挂起：屏幕熄灭后 ticker 会补设（用户可能只是先开勿扰再锁屏睡觉）。
                    pendingDndOnsetAt = at
                    _state.value = _state.value.copy(
                        message = message(
                            "本次勿扰暂未设闹钟",
                            "屏幕仍在使用，等你锁屏后会自动按这次勿扰时间补设闹钟",
                        ),
                    )
                } else {
                    pendingDndOnsetAt = null
                    val plan = AlarmMath.planFor(at, DetectionSource.DND, current.settings)
                    arm(plan, confidence = 0.6f, dndAt = at)
                    // 用云端睡眠数据识别「同一段睡眠中的勿扰再次触发」，避免重置 7 小时。
                    if (current.settings.xiaomiCloudEnabled) {
                        scope.launch { verifyDndTriggerAgainstCloud(plan) }
                    }
                }
            }
        } else {
            earlyWakeJob?.cancel()
            pendingDndOnsetAt = null
            _state.value = current.copy(dndActive = false, lastWakeAt = at, now = at)
            val plan = current.plan
            if (current.phase == Phase.ARMED && plan != null &&
                AlarmMath.shouldCheckEarlyWake(plan, at, current.settings)
            ) {
                scheduleEarlyWakeCheck(plan)
            } else if (current.phase == Phase.ARMED && plan != null &&
                !AlarmMath.isCloseToAlarm(plan, at)
            ) {
                // 默认策略是"宁可多响一次"：不自动取消，只给一个可一键取消的提醒。
                notifications.postEarlyWakeNotice(plan)
            }
            scope.launch { refreshHealthConnect() }
        }
        schedulePersist()
    }

    /** 手动「我睡了」：快捷开关 / 通知动作 / 首页大按钮。 */
    fun manualSleep(at: Instant = Instant.now()) {
        startSleepTimer(kind = null, minutes = null, at = at)
    }

    /**
     * 显式开始一次睡眠计时（手动按钮 / 云雀工具）：
     * - [kind] 为 null 时按当前时段自动判断夜/昼；非 null 时强制类型（如“午睡”即使在夜间窗口内）；
     * - [minutes] 为 null 时用该类型默认时长；否则用用户指定值（5..720）；
     * - 如果当前已有计划（例如勿扰刚设的），用户明确开始的这次计时会**替换**旧计划。
     * 返回是否成功进入 ARMED（周计划可能拒绝夜间计划；小睡默认不受限）。
     */
    fun startSleepTimer(
        kind: SleepKind? = null,
        minutes: Int? = null,
        at: Instant = Instant.now(),
    ): Boolean {
        val current = _state.value
        if (current.phase == Phase.RINGING) return false
        val zone = ZoneId.systemDefault()
        val resolvedKind = kind ?: AlarmMath.kindFor(at, current.settings, zone)
        val target = (minutes ?: AlarmMath.targetMinutesFor(at, resolvedKind, current.settings, zone))
            .coerceIn(5, 12 * 60)
        // 显式开始新计时：移除旧计划（不写历史，否则会出现“刚入睡就取消”的脏记录）。
        if (current.plan != null) {
            earlyWakeJob?.cancel()
            alarm.cancel()
            notifications.cancelSleepDetected()
            notifications.cancelEarlyWakeNotice()
            notifications.cancelRing()
            pendingDndOnsetAt = null
            _state.value = _state.value.copy(phase = Phase.IDLE, plan = null, dndDetectedAt = null)
        }
        val plan = AlarmMath.customPlan(at, resolvedKind, target, DetectionSource.MANUAL)
        arm(plan, confidence = 0.95f, dndAt = null)
        return _state.value.phase == Phase.ARMED
    }

    /** 手动「我醒了」。 */
    fun manualWake() {
        when (_state.value.phase) {
            Phase.ARMED -> cancelPlan(HistoryOutcome.MANUAL_CANCEL, "已取消闹钟")
            Phase.RINGING -> dismissAlarm()
            Phase.IDLE -> Unit
        }
    }

    fun cancelAlarm() = cancelPlan(HistoryOutcome.MANUAL_CANCEL, "已取消闹钟")

    // ---------------------------------------------------------------- alarm

    fun onAlarmRinging() {
        val plan = _state.value.plan ?: return
        if (_state.value.phase == Phase.RINGING) return
        _state.value = _state.value.copy(phase = Phase.RINGING, alarmFiredAt = Instant.now(), now = Instant.now())
        notifications.postRing(plan)
        schedulePersist()
    }

    fun dismissAlarm() {
        _state.value.plan?.let { com.halo.sleepchime.SleepHub.ended(it.onsetAt.toEpochMilli().toString()) }
        val current = _state.value
        val plan = current.plan
        val outcome = if ((plan?.snoozeCount ?: 0) > 0) {
            HistoryOutcome.SNOOZED_THEN_DISMISSED
        } else {
            HistoryOutcome.DISMISSED
        }
        val history = recordHistory(current, outcome, dismissedAt = Instant.now())
        earlyWakeJob?.cancel()
        alarm.cancel()
        notifications.cancelRing()
        notifications.cancelSleepDetected()
        notifications.cancelEarlyWakeNotice()
        _state.value = current.copy(
            phase = Phase.IDLE,
            plan = null,
            dndDetectedAt = null,
            lastWakeAt = Instant.now(),
            history = history,
            message = message("早安", "本次计划已完成"),
            now = Instant.now(),
        )
        schedulePersist()
    }

    fun snoozeAlarm(minutes: Int = _state.value.settings.snoozeMinutes) {
        val current = _state.value
        val plan = current.plan ?: return
        val snooze = minutes.coerceIn(1, 120)
        val newPlan = plan.copy(
            ringAt = Instant.now().plusSeconds(snooze * 60L),
            snoozeCount = plan.snoozeCount + 1,
            snoozeMinutes = snooze,
        )
        notifications.cancelRing()
        alarm.schedule(newPlan)
        _state.value = current.copy(phase = Phase.ARMED, plan = newPlan, alarmFiredAt = null, now = Instant.now())
        notifications.postEvent(
            "已稍后提醒",
            "将在 ${formatClock(newPlan.ringAt)} 再次响铃（第 ${newPlan.snoozeCount} 次稍后）",
        )
        schedulePersist()
    }

    private fun scheduleEarlyWakeCheck(plan: AlarmPlan) {
        val grace = _state.value.settings.wakeGraceMinutes
        earlyWakeJob?.cancel()
        earlyWakeJob = scope.launch {
            delay(grace.coerceAtLeast(1) * 60_000L)
            val current = _state.value
            if (current.phase == Phase.ARMED && current.plan?.ringAt == plan.ringAt && !current.dndActive) {
                cancelPlan(HistoryOutcome.AUTO_CANCELLED, "检测到已醒来，闹钟已取消")
            }
        }
    }

    private fun cancelPlan(outcome: HistoryOutcome, messageText: String) {
        val current = _state.value
        if (current.plan == null && current.phase == Phase.IDLE) return
        current.plan?.let { com.halo.sleepchime.SleepHub.ended(it.onsetAt.toEpochMilli().toString()) }
        val history = recordHistory(current, outcome, dismissedAt = Instant.now())
        earlyWakeJob?.cancel()
        alarm.cancel()
        notifications.cancelSleepDetected()
        notifications.cancelRing()
        notifications.cancelEarlyWakeNotice()
        _state.value = current.copy(
            phase = Phase.IDLE,
            plan = null,
            dndDetectedAt = null,
            lastWakeAt = Instant.now(),
            history = history,
            message = message("闹钟已取消", messageText),
            now = Instant.now(),
        )
        schedulePersist()
    }

    // ---------------------------------------------------------------- health connect

    fun refreshHealthConnectAsync() {
        scope.launch { refreshHealthConnect() }
    }

    suspend fun refreshHealthConnect() {
        val current = _state.value
        if (!current.settings.useHealthConnect) {
            _state.value = current.copy(
                healthConnect = current.healthConnect.copy(status = HealthConnectStatus.NOT_INSTALLED),
            )
            return
        }
        try {
            val status = sleepData.status()
            if (status != HealthConnectStatus.READY) {
                _state.value = _state.value.copy(
                    healthConnect = HealthConnectUi(status = status),
                    permissions = _state.value.permissions.copy(
                        healthConnectInstalled = status != HealthConnectStatus.NOT_INSTALLED,
                        healthConnectGranted = false,
                    ),
                )
                return
            }
            val now = Instant.now()
            val sessions = sleepData.recentSessions(now.minus(Duration.ofDays(8)), now.plus(Duration.ofHours(1)))
            val latest = sleepData.latestSleepSession(Duration.ofHours(16))
            val sorted = sessions.sortedByDescending { it.start }
            _state.value = _state.value.copy(
                healthConnect = HealthConnectUi(
                    status = status,
                    lastSyncAt = latest?.end ?: latest?.start,
                    recent = sorted.take(14),
                ),
                permissions = _state.value.permissions.copy(
                    healthConnectInstalled = true,
                    healthConnectGranted = true,
                ),
                lastSession = latest ?: _state.value.lastSession,
            )
            latest?.let { applyBandSession(it) }
        } catch (t: Throwable) {
            _state.value = _state.value.copy(
                healthConnect = _state.value.healthConnect.copy(
                    status = HealthConnectStatus.ERROR,
                    lastError = t.message ?: t.javaClass.simpleName,
                ),
            )
        }
    }

    /** 手环记录到达：校准已设闹钟，或（若数据源支持进行中会话）直接作为入睡信号。 */
    private fun applyBandSession(session: SleepSession) {
        val current = _state.value
        val plan = current.plan
        val now = Instant.now()
        if (current.phase == Phase.ARMED && plan != null) {
            val calibrated = AlarmMath.calibrate(plan, session.start, now) ?: return
            val lag = Duration.between(session.start, plan.onsetAt).toMinutes()
            alarm.schedule(calibrated)
            notifications.postSleepDetected(calibrated)
            // 校准会改变响铃时间：若之前因早醒发过“闹钟仍将在 X 响铃”的提醒，
            // 同步刷新它的文案，避免通知里的时间与真实 ringAt 不一致（QA P2①）。
            notifications.refreshEarlyWakeNotice(calibrated)
            _state.value = _state.value.copy(
                plan = calibrated,
                lastOnset = current.lastOnset?.copy(bandOnsetAt = session.start)
                    ?: SleepOnset(
                        at = plan.onsetAt,
                        kind = plan.kind,
                        source = plan.source,
                        confidence = 0.6f,
                        dndAt = plan.onsetAt,
                        bandOnsetAt = session.start,
                    ),
                calibrationLagMinutes = lag.takeIf { it in -5..180 } ?: current.calibrationLagMinutes,
                message = message("已按手环校准", "真实入睡 ${formatClock(session.start)}，闹钟调整为 ${formatClock(calibrated.ringAt)}"),
                now = now,
            )
            schedulePersist()
            return
        }
        // Health Connect 通常只在醒来后才写入。若未来某些版本写入进行中会话，
        // 这里把它当作高置信度入睡信号（仅在空闲且记录明显是"刚刚入睡"时）。
        if (current.phase == Phase.IDLE && session.isOngoing &&
            session.start.isAfter(now.minus(Duration.ofHours(2))) &&
            session.start.isBefore(now)
        ) {
            arm(
                AlarmMath.planFor(session.start, DetectionSource.HEALTH_CONNECT, current.settings),
                confidence = 0.98f,
                dndAt = null,
            )
        }
    }

    // ---------------------------------------------------------------- arm / history

    private fun arm(plan: AlarmPlan, confidence: Float, dndAt: Instant?) {
        pendingDndOnsetAt = null
        val current = _state.value
        if (plan.source != DetectionSource.DEMO) com.halo.sleepchime.SleepHub.started(plan.onsetAt.toEpochMilli().toString(), plan.source.name, plan.onsetAt.toEpochMilli())
        val onset = SleepOnset(
            at = plan.onsetAt,
            kind = plan.kind,
            source = plan.source,
            confidence = confidence,
            dndAt = dndAt,
            bandOnsetAt = null,
        )
        // v0.2 星期计划：演示模式跳过限制，方便 QA/演示；其余按「响铃当天」判断。
        if (plan.source != DetectionSource.DEMO && !AlarmMath.isRingingDayAllowed(plan, current.settings)) {
            _state.value = current.copy(
                lastOnset = onset,
                message = message("今天不响铃", AlarmMath.describeSkippedDay(plan) + "；可在「计划」页调整"),
                now = Instant.now(),
            )
            scope.launch { refreshHealthConnect() }
            schedulePersist()
            // 仍然刷新一次推荐，保证 UI 有最新的作息建议
            refreshRecommendation()
            return
        }
        alarm.schedule(plan)
        notifications.postSleepDetected(plan)
        _state.value = current.copy(
            phase = Phase.ARMED,
            plan = plan,
            lastOnset = onset,
            alarmFiredAt = null,
            message = message(
                if (plan.kind == SleepKind.NIGHT) "晚安，已开始计时" else "小睡已开始计时",
                "预计 ${formatClock(plan.ringAt)} 叫醒你",
            ),
            now = Instant.now(),
        )
        scope.launch { refreshHealthConnect() }
        schedulePersist()
    }

    private fun recordHistory(
        current: AppUiState,
        outcome: HistoryOutcome,
        dismissedAt: Instant?,
    ): List<HistoryEntry> {
        val plan = current.plan ?: return current.history
        val band = current.lastSession
        val bandStart = band?.start
        val bandEnd = band?.end
        val lag = bandStart?.let { Duration.between(it, plan.onsetAt).toMinutes() }
        val entry = HistoryEntry(
            id = System.currentTimeMillis(),
            onsetAt = plan.onsetAt,
            kind = plan.kind,
            source = plan.source,
            targetMinutes = plan.targetMinutes,
            ringAt = plan.ringAt,
            bandStart = bandStart,
            bandEnd = bandEnd,
            detectionLagMinutes = lag?.takeIf { it in -5..180 },
            dismissedAt = dismissedAt,
            outcome = outcome,
            calibrated = plan.calibrated,
        )
        return (listOf(entry) + current.history).take(40)
    }

    // ---------------------------------------------------------------- permissions / shizuku

    suspend fun refreshPermissions() {
        val system = permissions.systemSnapshot()
        val shell = shellExecutor()
        val shizuku = ShizukuUi(
            available = shell.isAvailable(),
            authorized = shell.isAuthorized(),
        )
        val hcStatus = _state.value.healthConnect.status
        val merged = system.copy(
            healthConnectInstalled = hcStatus != HealthConnectStatus.NOT_INSTALLED,
            healthConnectGranted = hcStatus == HealthConnectStatus.READY,
            shizukuAvailable = shizuku.available,
            shizukuAuthorized = shizuku.authorized,
        )
        _state.value = _state.value.copy(permissions = merged, shizuku = shizuku)
        // DND access 可能是刚授予的：此时才能创建"穿透勿扰"的闹钟频道。
        if (merged.dndAccess) notifications.ensureBypassAlarmChannel()
        // 精确闹钟权限可能是"设了闹钟之后"才补授的（Setup 引导晚于自动触发）。
        // AlarmManager 不会追溯升级已排的 inexact 闹钟，这里主动重排一次走 setAlarmClock。
        if (_state.value.phase == Phase.ARMED) {
            _state.value.plan?.let { alarm.schedule(it) }
        }
    }

    suspend fun requestShizukuPermission(): Boolean {
        val shell = shellExecutor()
        if (!shell.isAvailable()) {
            postMessage("Shizuku 未运行", "请先启动 Shizuku（无线调试启动或 ADB 启动），再回来点一次「一键授权」。")
            return false
        }
        val granted = shell.requestPermission()
        refreshPermissions()
        return granted
    }

    suspend fun provisionViaShizuku(): ProvisionReport {
        val shell = shellExecutor()
        if (!shell.isAvailable()) {
            return ProvisionReport(
                lines = listOf(GrantLine("Shizuku", false, "Shizuku 未运行")),
                allOk = false,
            )
        }
        if (!shell.isAuthorized()) {
            shell.requestPermission()
        }
        val report = provisioner.provision(appContext.packageName, shell)
        refreshPermissions()
        postMessage(
            if (report.allOk) "权限已就绪" else "部分权限需要手动授予",
            report.lines.filterNot { it.ok }.joinToString("；") { it.label }.takeIf { it.isNotBlank() },
        )
        return report
    }

    fun permissionSettingsIntent(permission: AppPermission) = permissions.settingsIntent(permission)

    // ---------------------------------------------------------------- monitoring

    /** 开机/时间变化后：把持久化的计划重新交给 AlarmManager。 */
    fun rescheduleAlarm() {
        val s = _state.value
        val plan = s.plan ?: return
        if (s.phase != Phase.ARMED) return
        val now = Instant.now()
        when {
            plan.ringAt.isAfter(now) -> alarm.schedule(plan)
            plan.ringAt.isAfter(now.minus(Duration.ofHours(2))) -> onAlarmRinging()
            else -> {
                _state.value = s.copy(phase = Phase.IDLE, plan = null)
                schedulePersist()
            }
        }
    }

    fun refreshPermissionsAsync() {
        scope.launch { refreshPermissions() }
    }

    fun ensureMonitoring() {
        scope.launch {
            if (!_state.value.settings.onboarded) return@launch
            integration().startMonitor(appContext)
            _state.value = _state.value.copy(monitorRunning = true)
        }
    }

    fun setMonitorRunning(running: Boolean) {
        _state.value = _state.value.copy(monitorRunning = running)
    }

    /** 勿扰监听服务在启动时会调用一次，同步当前状态，避免错过启动前的切换。 */
    fun reportCurrentDnd(active: Boolean, at: Instant = Instant.now()) {
        onDndChanged(active, at)
    }

    // ---------------------------------------------------------------- settings / demo

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val newSettings = transform(_state.value.settings)
        _state.value = _state.value.copy(settings = newSettings)
        scope.launch {
            settingsStore.saveSettings(newSettings)
            refreshPermissions()
            ensureMonitoring()
            // 星期计划可能改变了：若当前闹钟的响铃日被关闭，取消计划
            val s = _state.value
            val p = s.plan
            if (s.phase == Phase.ARMED && p != null && p.source != DetectionSource.DEMO &&
                !AlarmMath.isRingingDayAllowed(p, s.settings)
            ) {
                cancelPlan(HistoryOutcome.MANUAL_CANCEL, "今日不在响铃计划内，闹钟已取消")
            }
            refreshAiStatus()
            recomputeRecommendation()
        }
        schedulePersist()
    }

    fun markOnboarded() = updateSettings { it.copy(onboarded = true) }

    /** 演示模式：模拟器验收时用短倒计时，方便端到端跑通响铃。 */
    fun setDemoMode(enabled: Boolean, alarmAfterSeconds: Int = _state.value.settings.demo.alarmAfterSeconds) {
        updateSettings {
            it.copy(demo = it.demo.copy(enabled = enabled, alarmAfterSeconds = alarmAfterSeconds.coerceIn(5, 3600)))
        }
        _state.value = _state.value.copy(demoRunning = enabled)
    }

    fun simulateSleep(offsetMinutes: Long = 0) {
        val onset = Instant.now().minusSeconds(offsetMinutes * 60L)
        val settings = _state.value.settings
        val plan = AlarmMath.planFor(onset, DetectionSource.DEMO, settings)
        arm(plan, confidence = 0.8f, dndAt = onset)
        _state.value = _state.value.copy(demoRunning = true)
    }

    fun simulateWake() {
        onDndChanged(false, Instant.now())
        if (_state.value.plan != null) cancelPlan(HistoryOutcome.MANUAL_CANCEL, "模拟醒来")
    }

    /** 调试：伪造一条手环记录，用于验证校准/重排（不写入 Health Connect）。 */
    /** 调试/演示：注入最近 N 天的假历史（用于推荐引擎/历史页/AI 上下文联调）。 */
    fun seedDemoHistory(nights: Int = 7, seedMinutesAgo: Long = 0) {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val entries = (0 until nights).map { i ->
            val day = now.atZone(zone).toLocalDate().minusDays((i + 1).toLong())
            val onset = day.atTime(23, 10).atZone(zone).toInstant().plusSeconds(i * 7 * 60L)
            val ring = onset.plusSeconds(7 * 3600L)
            val woke = ring.minusSeconds((i % 3) * 240L)
            HistoryEntry(
                id = now.toEpochMilli() - i * 1000L,
                onsetAt = onset,
                kind = SleepKind.NIGHT,
                source = DetectionSource.DND,
                targetMinutes = 7 * 60,
                ringAt = ring,
                bandStart = onset.plusSeconds(300L),
                bandEnd = woke,
                detectionLagMinutes = 5L + i,
                dismissedAt = woke,
                outcome = HistoryOutcome.DISMISSED,
                calibrated = true,
            )
        }
        _state.value = _state.value.copy(history = entries + _state.value.history)
        refreshRecommendation()
        schedulePersist()
        postMessage("已注入 $nights 天演示历史")
    }

    fun simulateBandRecord(offsetMinutes: Long = 25) {
        val plan = _state.value.plan
        val now = Instant.now()
        val onset = plan?.onsetAt?.minusSeconds(offsetMinutes * 60L)
            ?: now.minusSeconds(offsetMinutes * 60L)
        val session = SleepSession(start = onset, end = null, sourceLabel = "DEMO 手环")
        _state.value = _state.value.copy(
            lastSession = session,
            healthConnect = _state.value.healthConnect.copy(
                recent = (listOf(session) + _state.value.healthConnect.recent).take(14),
            ),
        )
        applyBandSession(session)
    }

    fun postMessage(text: String, detail: String? = null) {
        _state.value = _state.value.copy(message = message(text, detail))
    }

    fun clearMessage() {
        _state.value = _state.value.copy(message = null)
    }

    private fun message(text: String, detail: String?): UiMessage =
        UiMessage(id = ++messageId, text = text, detail = detail, at = Instant.now())

    private fun formatClock(instant: Instant): String {
        val local = instant.atZone(java.time.ZoneId.systemDefault())
        return String.format("%02d:%02d", local.hour, local.minute)
    }

    // ================================================================
    // v0.2：课程表导入 / 作息推荐 / 睡前提醒
    // ================================================================

    /** UI 调用：导入 WakeUp 导出的 .ics 文本；返回课程门数或错误。 */
    fun importTimetable(icsText: String, sourceName: String? = null): Result<Int> = runCatching {
        val parsed = timetableGw.parseIcs(icsText, sourceName)
        val json = timetableGw.encode(parsed)
        timetable = parsed
        val count = parsed.courseCount
        scope.launch {
            settingsStore.saveTimetableJson(json)
            recomputeRecommendation()
        }
        _state.value = _state.value.copy(
            timetable = TimetableUi(
                imported = true,
                sourceName = parsed.sourceName,
                importedAt = parsed.importedAt,
                courseCount = count,
            ),
            message = message("课程表已导入", "共 $count 门课 · ${parsed.sourceName ?: "WakeUp"}"),
        )
        count
    }

    /** 调试/QA：立即展示一次睡前提醒通知（用当前推荐/默认值构造 plan）。 */
    fun debugShowBedtimeReminderNow(): Boolean = runCatching {
        val rec = _state.value.recommendation ?: fallbackRecommendation(
            RecommendationInput(Instant.now(), _state.value.settings, _state.value.upcomingClasses, _state.value.history),
        )
        if (rec == null) return false
        val plan = ReminderPlan(
            remindAt = Instant.now(),
            recommendedBedtime = rec.recommendedBedtime,
            targetWake = rec.targetWake,
            leadMinutes = _state.value.settings.bedtimeReminderLeadMinutes,
            body = buildReminderBody(rec, _state.value.settings),
        )
        reminderGw.showNow(plan)
        true
    }.getOrDefault(false)

    fun clearTimetable() {
        timetable = null
        scope.launch {
            settingsStore.saveTimetableJson(null)
            recomputeRecommendation()
        }
        _state.value = _state.value.copy(timetable = TimetableUi())
    }

    override fun refreshRecommendation() {
        scope.launch { recomputeRecommendation() }
    }

    private suspend fun recomputeRecommendation() {
        runCatching {
            val current = _state.value
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            val settings = current.settings
            val tt = timetable
            val upcoming = tt?.let {
                runCatching { timetableGw.upcoming(it, LocalDate.now(zone), 8, zone) }.getOrElse { emptyList() }
            } ?: emptyList()
            val input = RecommendationInput(now, settings, upcoming, current.history, zone.id)
            val rec = runCatching { recommendationGw.recommend(input) }.getOrNull()
                ?: fallbackRecommendation(input)
            val remindAt = rec?.recommendedBedtime?.minusSeconds(settings.bedtimeReminderLeadMinutes * 60L)
            val reminderPlan = if (settings.bedtimeReminderEnabled && rec != null &&
                remindAt != null && remindAt.isAfter(now)
            ) {
                ReminderPlan(
                    remindAt = remindAt,
                    recommendedBedtime = rec.recommendedBedtime,
                    targetWake = rec.targetWake,
                    leadMinutes = settings.bedtimeReminderLeadMinutes,
                    body = buildReminderBody(rec, settings),
                )
            } else {
                null
            }
            val scheduled = if (settings.bedtimeReminderEnabled) {
                runCatching { reminderGw.scheduleNext(reminderPlan) }.getOrNull()
            } else {
                runCatching { reminderGw.cancel() }
                null
            }
            _state.value = _state.value.copy(
                upcomingClasses = upcoming,
                timetable = current.timetable.copy(
                    imported = tt != null,
                    sourceName = tt?.sourceName,
                    importedAt = tt?.importedAt,
                    courseCount = tt?.courseCount ?: 0,
                    upcoming = upcoming,
                ),
                recommendation = rec,
                reminder = ReminderUi(
                    enabled = settings.bedtimeReminderEnabled,
                    leadMinutes = settings.bedtimeReminderLeadMinutes,
                    nextReminderAt = scheduled?.remindAt,
                    nextRecommendedBedtime = rec?.recommendedBedtime,
                ),
            )
        }.onFailure { Log.w(TAG, "recomputeRecommendation failed", it) }
    }

    private fun buildReminderBody(rec: SleepRecommendation, settings: AppSettings): String {
        val zone = ZoneId.systemDefault()
        val bed = rec.recommendedBedtime.atZone(zone)
        val wake = rec.targetWake.atZone(zone)
        val bedText = String.format("%02d:%02d", bed.hour, bed.minute)
        val wakeText = String.format("%02d:%02d", wake.hour, wake.minute)
        val classText = rec.earliestClass?.let { "（${it.summary} ${String.format("%02d:%02d", it.start.hour, it.start.minute)}）" } ?: ""
        return "建议 $bedText 前上床，明早 $wakeText 起床$classText；目标睡眠 ${AlarmMath.formatMinutes(rec.targetSleepMinutes)}"
    }

    /** 推荐引擎未接入时的本地兜底（保证 UI/AI 有可用建议）。 */
    private fun fallbackRecommendation(input: RecommendationInput): SleepRecommendation? {
        val zone = ZoneId.of(input.timeZoneId)
        val now = input.now
        val settings = input.settings
        val wakeDate = now.atZone(zone).toLocalDate().plusDays(1)
        val nextClass = input.upcomingClasses
            .filter { it.date == wakeDate }
            .minByOrNull { it.start }
        var wake = wakeDate.atTime(settings.fallbackWakeTime).atZone(zone).toInstant()
        if (nextClass != null) {
            val classStart = nextClass.startInstant(zone)
            val candidate = classStart.minusSeconds(settings.wakePrepMinutes * 60L)
            if (candidate.isBefore(wake)) wake = candidate
        }
        val targetSleep = settings.nightMinutesFor(wakeDate.dayOfWeek)
        val bedtime = wake.minusSeconds((targetSleep + settings.sleepLatencyMinutes) * 60L)
        if (!bedtime.isAfter(now)) return null
        val reasons = mutableListOf<String>()
        reasons += if (nextClass != null) "明天最早课 ${nextClass.summary} ${nextClass.start}，提前 ${settings.wakePrepMinutes} 分钟起床" else "明天没有早课，按默认起床时间 ${settings.fallbackWakeTime} 安排"
        reasons += "目标睡眠 ${AlarmMath.formatMinutes(targetSleep)} + 预留入睡 ${settings.sleepLatencyMinutes} 分钟"
        return SleepRecommendation(
            recommendedBedtime = bedtime,
            targetWake = wake,
            earliestClass = nextClass,
            expectedSleepMinutes = targetSleep,
            targetSleepMinutes = targetSleep,
            confidence = if (nextClass != null) 0.55f else 0.4f,
            cycleAligned = false,
            reasons = reasons,
            generatedAt = now,
        )
    }

    // ================================================================
    // v0.2：AI 睡眠管家 facade（工具调用入口）
    // ================================================================

    fun deepSeekApiKey(): String =
        (_state.value.settings.ai.apiKeyOverride.takeIf { it.isNotBlank() } ?: BuildConfig.DEEPSEEK_API_KEY).ifBlank { if(com.halo.skylark.sdk.HubClient.followsHub()) "skylark-proxy" else "" }

    fun refreshAiStatus() {
        val settings = _state.value.settings
        val key = runCatching { deepSeekApiKey() }.getOrDefault("")
        val xi = xiaomiGw
        val cached = runCatching { xi.cachedCloudSnapshot() }.getOrNull()
        val xiaomi = XiaomiUi(
            loggedIn = runCatching { xi.isLoggedIn() }.getOrDefault(false),
            nickname = runCatching { xi.nickname() }.getOrNull(),
            cloudHealthEnabled = settings.xiaomiCloudEnabled,
            lastSyncAt = cached?.syncedAt,
            lastError = runCatching { xi.lastCloudError() }.getOrNull(),
            cloudSleepNights = cached?.sleepNights ?: 0,
            cloudLastSleepText = cached?.lastSleepText(),
        )
        _state.value = _state.value.copy(
            ai = AiUi(
                enabled = settings.ai.enabled,
                model = settings.ai.model,
                hasApiKey = key.isNotBlank(),
                usingDefaultKey = !com.halo.skylark.sdk.HubClient.followsHub() && settings.ai.apiKeyOverride.isBlank() && BuildConfig.DEEPSEEK_API_KEY.isNotBlank(),
            ),
            xiaomi = xiaomi,
        )
    }

    /**
     * 同步小米云端健康数据（网络，后台线程）。force=false 时实现可自行用本地缓存新鲜度短路。
     * 成功后更新 [AppUiState.xiaomi] 的云端睡眠摘要；失败保留旧缓存并写脱敏错误文案。
     */
    fun syncXiaomiHealth(force: Boolean = false) {
        val current = _state.value
        if (!current.xiaomi.loggedIn) {
            postMessage("小米账号未登录", "先登录小米账号才能同步云端健康数据")
            return
        }
        cloudSyncJob?.cancel()
        cloudSyncJob = scope.launch {
            val snapshot = runCatching { xiaomiGw.syncCloud(7, force = force) }.getOrNull()
            if (snapshot != null) {
                _state.value = _state.value.copy(
                    xiaomi = _state.value.xiaomi.copy(
                        lastSyncAt = snapshot.syncedAt,
                        lastError = null,
                        cloudSleepNights = snapshot.sleepNights,
                        cloudLastSleepText = snapshot.lastSleepText(),
                    ),
                )
                postMessage(
                    "云端健康已同步",
                    "近 ${snapshot.days} 天 ${snapshot.sleepNights} 晚睡眠" +
                        (snapshot.stepsTotal?.let { " · ${it} 步" } ?: ""),
                )
                applyCloudWakeAndContinuation(snapshot)
            } else {
                val reason = runCatching { xiaomiGw.lastCloudError() }.getOrNull()
                    ?: "云端健康数据同步失败，请稍后重试"
                _state.value = _state.value.copy(
                    xiaomi = _state.value.xiaomi.copy(lastError = reason),
                )
                postMessage("云端健康同步失败", reason)
            }
        }
    }

    /** 调试：注入「已登录 + 已有云端缓存」的假 UI 状态（仅 QA 截图用，不改真实 session/cache）。 */
    fun debugInjectFakeCloudUi(
        nights: Int = 7,
        lastSleepText: String = "00:12–07:31 · 7h19m",
        nickname: String = "小米账号",
    ) {
        _state.value = _state.value.copy(
            xiaomi = XiaomiUi(
                loggedIn = true,
                nickname = nickname,
                cloudHealthEnabled = true,
                lastSyncAt = Instant.now(),
                lastError = null,
                cloudSleepNights = nights,
                cloudLastSleepText = lastSleepText,
            ),
        )
    }

    /** 调试：清除假 UI 状态，回到真实 session/cache 派生的状态。 */
    fun debugClearFakeCloudUi() = refreshAiStatus()

    /**
     * 调试（QA/真机演示）：模拟「DND 在已有睡眠中间再次触发」并验证重算逻辑。
     * 会在 IDLE 时先按 30 分钟前设一个 DND 计划，再用合成会话（2 小时前开始、20 分钟后结束）
     * 触发重算；仅用于调试命令，不参与生产逻辑。
     */
    fun debugSimulateDndContinuation() {
        val now = Instant.now()
        if (_state.value.phase == Phase.IDLE) {
            val fakeOnset = now.minusSeconds(30 * 60)
            arm(AlarmMath.planFor(fakeOnset, DetectionSource.DND, _state.value.settings), 0.6f, fakeOnset)
        }
        val session = CloudSleepSession(
            start = now.minusSeconds(120 * 60),
            end = now.plusSeconds(20 * 60),
            durationMinutes = 140,
        )
        applyCloudWakeAndContinuation(
            XiaomiCloudSnapshot(syncedAt = now, days = 7, sleepSessions = listOf(session)),
        )
    }

    // ---------------------------------------------------------------- v0.2.3 勿扰误触发守卫

    /** 读取系统勿扰来源说明（Settings.Secure.REASON；部分 ROM 可能为空）。 */
    private fun currentDndReason(): String? = debugDndReasonOverride ?: runCatching {
        android.provider.Settings.Secure.getString(appContext.contentResolver, "REASON")
    }.getOrNull()

    /** 调试：设置/清除勿扰来源覆盖（`reason=null` 清除）。 */
    fun debugSetDndReasonOverride(reason: String?) {
        debugDndReasonOverride = reason?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** 调试：读取当前系统勿扰来源（脱敏，仅字符串本身）。 */
    fun debugCurrentDndReason(): String = currentDndReason() ?: "none"

    /** 屏幕是否处于交互状态（用户正在用手机）。 */
    private fun isDeviceInteractive(): Boolean = runCatching {
        (appContext.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager)
            ?.isInteractive ?: false
    }.getOrDefault(false)

    /**
     * DND 触发后（已按常规流程 armed）用云端睡眠数据复核：
     * 如果本次「勿扰 onset」落在某段已有睡眠的中间（start 明显更早、end 仍晚于 onset），
     * 说明这不是新一轮入睡，而是同一段睡眠内的勿扰抖动/延续 —— 按最初入睡时间重算闹钟，
     * 避免从 08:50 重新算 7 小时到 15:50 这种错误。
     */
    private suspend fun verifyDndTriggerAgainstCloud(plan: AlarmPlan) {
        if (!runCatching { xiaomiGw.isLoggedIn() }.getOrDefault(false)) return
        val snapshot = runCatching { xiaomiGw.syncCloud(7, force = true) }.getOrNull() ?: return
        val current = _state.value
        if (current.phase != Phase.ARMED || current.plan != plan) {
            applyCloudWakeAndContinuation(snapshot)
            return
        }
        applyCloudWakeAndContinuation(snapshot)
    }

    /**
     * 每次云端同步成功后调用：①把最近一次睡眠结束时间记为 lastWakeAt；
     * ②如果当前 ARMED 的 DND 计划其实落在同一段睡眠中间 → 按最初入睡时间重算。
     */
    private fun applyCloudWakeAndContinuation(snapshot: XiaomiCloudSnapshot) {
        val now = Instant.now()
        val latestEnd = snapshot.sleepSessions.asSequence()
            .map { it.end }
            .filter { !it.isAfter(now) }
            .maxOrNull()
        if (latestEnd != null) {
            val prev = _state.value.lastWakeAt
            if (prev == null || latestEnd.isAfter(prev)) {
                _state.value = _state.value.copy(lastWakeAt = latestEnd)
            }
        }
        val current = _state.value
        val plan = current.plan ?: return
        if (current.phase != Phase.ARMED || plan.source == DetectionSource.DEMO) return
        val sameEpisode = DndContinuationGuard.findSameSleepEpisodeSession(snapshot.sleepSessions, plan.onsetAt)
            ?: return
        // 情况 A：DND onset 时这段睡眠已经结束（例如 08:38 已醒、08:50 勿扰误触发）
        // → 视为误触发，取消本次闹钟（不写入历史，避免出现「08:50 入睡 7 小时」的脏记录）。
        if (!sameEpisode.end.isAfter(plan.onsetAt)) {
            cancelDndPlanAsFalseTrigger(sameEpisode)
            return
        }
        // 情况 B：DND onset 仍在这段睡眠中（勿扰抖动/中途醒来又睡）→ 按最初入睡时间重算，
        // 而不是从本次 onset 重新计 7 小时。
        recalibrateFromContinuation(sameEpisode)
    }

    /** DND 误触发：同一段睡眠已结束又再次勿扰 → 取消计划但不写历史。 */
    private fun cancelDndPlanAsFalseTrigger(session: CloudSleepSession) {
        val current = _state.value
        if (current.phase != Phase.ARMED) return
        earlyWakeJob?.cancel()
        alarm.cancel()
        notifications.cancelSleepDetected()
        notifications.cancelEarlyWakeNotice()
        notifications.cancelRing()
        val wakeText = formatClock(session.end)
        _state.value = current.copy(
            phase = Phase.IDLE,
            plan = null,
            dndDetectedAt = null,
            lastWakeAt = session.end,
            message = message(
                "本次勿扰未设闹钟",
                "云端显示你在 $wakeText 已经醒来，这次勿扰疑似误触发，未设置闹钟；若已重新入睡可点「我睡了」",
            ),
        )
        notifications.postEvent(
            "本次勿扰未设闹钟",
            "检测到你 $wakeText 已醒，勿扰可能误触发；如已入睡可手动开始",
        )
        schedulePersist()
    }

    private fun recalibrateFromContinuation(session: CloudSleepSession) {
        val current = _state.value
        val plan = current.plan ?: return
        if (current.phase != Phase.ARMED) return
        val newPlan = AlarmMath.planFor(session.start, plan.source, current.settings)
        val sessionStartText = formatClock(session.start)
        if (newPlan.ringAt.isBefore(Instant.now().plusSeconds(60))) {
            // 按最初入睡计算，目标时间已过：不再设置（避免把已满足的睡眠再延长 7 小时）。
            earlyWakeJob?.cancel()
            alarm.cancel()
            notifications.cancelSleepDetected()
            notifications.cancelEarlyWakeNotice()
            notifications.cancelRing()
            _state.value = current.copy(
                phase = Phase.IDLE,
                plan = null,
                dndDetectedAt = null,
                lastWakeAt = Instant.now(),
                message = message(
                    "未重复设置闹钟",
                    "检测到你在 ${sessionStartText} 已开始这段睡眠且目标时间已过，未按本次勿扰重新计时",
                ),
            )
            notifications.postEvent("未重复设置闹钟", "检测到同一段睡眠已持续较久，目标时间已过，未重置闹钟")
            schedulePersist()
            return
        }
        alarm.schedule(newPlan)
        notifications.postSleepDetected(newPlan)
        _state.value = current.copy(
            phase = Phase.ARMED,
            plan = newPlan,
            lastOnset = SleepOnset(
                at = session.start,
                kind = newPlan.kind,
                source = plan.source,
                confidence = 0.75f,
                dndAt = plan.onsetAt,
                bandOnsetAt = session.start,
            ),
            message = message(
                "继续计算本段睡眠",
                "检测到 ${sessionStartText} 已入睡，本次勿扰是同一段睡眠的延续；闹钟按最初入睡时间调整为 ${formatClock(newPlan.ringAt)}",
            ),
        )
        notifications.postEvent(
            "闹钟已调整",
            "本次勿扰属于同一段睡眠的延续，闹钟按最初入睡 ${formatClock(session.start)} 计算：${formatClock(newPlan.ringAt)}",
        )
        schedulePersist()
    }

    /** 打开小米账号登录页（sync.XiaomiLoginActivity）。 */
    fun xiaomiLoginIntent(): android.content.Intent? = runCatching {
        com.halo.sleepchime.sync.XiaomiLoginActivity.intent(appContext)
    }.getOrNull()

    /** 退出小米账号并清理本地会话。 */
    fun xiaomiLogout() {
        cloudSyncJob?.cancel()
        runCatching { xiaomiGw.logout() }
        _state.value = _state.value.copy(
            xiaomi = XiaomiUi(),
        )
        refreshAiStatus()
        postMessage("已退出小米账号", "云端健康数据缓存已清除，将不再用于 AI 上下文")
    }

    /** 登录 Activity 返回后由 UI 调用：刷新状态，并在已登录且开启云端健康时触发一次同步。 */
    fun refreshXiaomiStatus() {
        refreshAiStatus()
        if (_state.value.xiaomi.loggedIn && _state.value.settings.xiaomiCloudEnabled) {
            syncXiaomiHealth(force = true)
        }
    }

    override fun snapshotJson(): String = runCatching {
        val s = _state.value
        val zone = ZoneId.systemDefault()
        val settings = s.settings
        val plan = s.plan
        val root = JSONObject()
        root.put("ok", true)
        root.put("now", Instant.now().toString())
        root.put("timezone", zone.id)
        root.put("phase", s.phase.name)
        root.put("dndActive", s.dndActive)
        root.put("monitorRunning", s.monitorRunning)
        root.put("trustedPermissions", s.permissions.coreReady)
        root.put("weekdays", AlarmMath.formatWeekdays(settings.alarmWeekdays))
        root.put("napAlwaysOn", settings.napAlarmsAlwaysOn)
        root.put("todayWouldRing", runCatching {
            val probe = AlarmMath.planFor(Instant.now(), DetectionSource.MANUAL, settings)
            AlarmMath.isRingingDayAllowed(probe, settings)
        }.getOrDefault(true))
        plan?.let {
            root.put("plan", JSONObject()
                .put("onsetAt", it.onsetAt.toString())
                .put("ringAt", it.ringAt.toString())
                .put("targetMinutes", it.targetMinutes)
                .put("kind", it.kind.name)
                .put("source", it.source.name)
                .put("snoozeCount", it.snoozeCount)
                .put("calibrated", it.calibrated))
        }
        root.put("settings", settingsJson(settings))
        root.put("healthConnect", JSONObject()
            .put("status", s.healthConnect.status.name)
            .put("sleepRecords", s.healthConnect.recent.size))
        s.lastOnset?.let {
            root.put("lastOnset", JSONObject()
                .put("at", it.at.toString())
                .put("kind", it.kind.name)
                .put("source", it.source.name))
        }
        root.put("history", historyJson(s.history.take(5)))
        root.put("timetable", timetableJson(s))
        root.put("recommendation", recommendationJson(s.recommendation))
        root.put("reminder", JSONObject()
            .put("enabled", s.reminder.enabled)
            .put("leadMinutes", s.reminder.leadMinutes)
            .put("nextReminderAt", s.reminder.nextReminderAt?.toString()))
        root.put("ai", JSONObject()
            .put("enabled", s.ai.enabled)
            .put("model", s.ai.model)
            .put("hasApiKey", s.ai.hasApiKey))
        root.put("xiaomi", JSONObject()
            .put("loggedIn", s.xiaomi.loggedIn)
            .put("cloudHealthEnabled", s.xiaomi.cloudHealthEnabled)
            .put("nickname", s.xiaomi.nickname)
            .put("cloudSleepNights", s.xiaomi.cloudSleepNights)
            .put("cloudLastSleep", s.xiaomi.cloudLastSleepText)
            .put("lastSyncAt", s.xiaomi.lastSyncAt?.toString())
            .put("lastError", s.xiaomi.lastError))
        root.toString()
    }.getOrElse { errorJson(it) }

    private fun settingsJson(settings: AppSettings): JSONObject = JSONObject()
        .put("nightMinutes", settings.nightMinutes)
        .put("dayMinutes", settings.dayMinutes)
        .put("nightStart", settings.nightStart.toString())
        .put("nightEnd", settings.nightEnd.toString())
        .put("snoozeMinutes", settings.snoozeMinutes)
        .put("autoCancelOnWake", settings.autoCancelOnWake)
        .put("wakeGraceMinutes", settings.wakeGraceMinutes)
        .put("useDndTrigger", settings.useDndTrigger)
        .put("useHealthConnect", settings.useHealthConnect)
        .put("alarmWeekdays", JSONArray(settings.alarmWeekdays.sortedBy { it.value }.map { it.name }))
        .put("weekdayNightMinutes", JSONObject().apply {
            settings.weekdayNightMinutes.forEach { (day, minutes) -> put(day.name, minutes) }
        })
        .put("napAlarmsAlwaysOn", settings.napAlarmsAlwaysOn)
        .put("sleepLatencyMinutes", settings.sleepLatencyMinutes)
        .put("wakePrepMinutes", settings.wakePrepMinutes)
        .put("fallbackWakeTime", settings.fallbackWakeTime.toString())
        .put("cycleAlignment", settings.cycleAlignment)
        .put("bedtimeReminderEnabled", settings.bedtimeReminderEnabled)
        .put("bedtimeReminderLeadMinutes", settings.bedtimeReminderLeadMinutes)
        .put("xiaomiCloudEnabled", settings.xiaomiCloudEnabled)

    private fun historyJson(entries: List<HistoryEntry>): JSONArray = JSONArray().apply {
        entries.forEach { e ->
            put(JSONObject()
                .put("onsetAt", e.onsetAt.toString())
                .put("kind", e.kind.name)
                .put("source", e.source.name)
                .put("targetMinutes", e.targetMinutes)
                .put("ringAt", e.ringAt?.toString())
                .put("bandStart", e.bandStart?.toString())
                .put("bandEnd", e.bandEnd?.toString())
                .put("detectionLagMinutes", e.detectionLagMinutes)
                .put("outcome", e.outcome?.name)
                .put("calibrated", e.calibrated)
                .put("dismissedAt", e.dismissedAt?.toString()))
        }
    }

    private fun timetableJson(s: AppUiState): JSONObject = JSONObject()
        .put("imported", s.timetable.imported)
        .put("sourceName", s.timetable.sourceName)
        .put("courseCount", s.timetable.courseCount)
        .put("importedAt", s.timetable.importedAt?.toString())
        .put("upcoming", JSONArray().apply {
            s.upcomingClasses.take(10).forEach { c ->
                put(JSONObject()
                    .put("date", c.date.toString())
                    .put("start", c.start.toString())
                    .put("end", c.end.toString())
                    .put("summary", c.summary)
                    .put("location", c.location)
                    .put("periods", c.periodLabel))
            }
        })

    private fun recommendationJson(rec: SleepRecommendation?): JSONObject? = rec?.let {
        JSONObject()
            .put("recommendedBedtime", it.recommendedBedtime.toString())
            .put("targetWake", it.targetWake.toString())
            .put("targetSleepMinutes", it.targetSleepMinutes)
            .put("expectedSleepMinutes", it.expectedSleepMinutes)
            .put("confidence", it.confidence)
            .put("cycleAligned", it.cycleAligned)
            .put("reasons", JSONArray(it.reasons))
            .put("earliestClass", it.earliestClass?.let { c -> JSONObject()
                .put("date", c.date.toString()).put("start", c.start.toString())
                .put("summary", c.summary).put("location", c.location) })
            .put("generatedAt", it.generatedAt.toString())
    }

    private fun errorJson(t: Throwable): String = JSONObject()
        .put("ok", false)
        .put("error", t.message ?: t.javaClass.simpleName)
        .toString()

    override fun toolUpdateSettings(patchJson: String): String = runCatching {
        val obj = JSONObject(patchJson)
        var s = _state.value.settings
        var changed = false
        for (key in obj.keys()) {
            val v = obj.get(key)
            s = when (key) {
                "nightMinutes" -> s.copy(nightMinutes = v.toString().toInt().coerceIn(60, 12 * 60))
                "dayMinutes" -> s.copy(dayMinutes = v.toString().toInt().coerceIn(10, 4 * 60))
                "nightStart" -> s.copy(nightStart = LocalTime.parse(v.toString()))
                "nightEnd" -> s.copy(nightEnd = LocalTime.parse(v.toString()))
                "snoozeMinutes" -> s.copy(snoozeMinutes = v.toString().toInt().coerceIn(1, 120))
                "autoCancelOnWake" -> s.copy(autoCancelOnWake = v.toString().toBoolean())
                "wakeGraceMinutes" -> s.copy(wakeGraceMinutes = v.toString().toInt().coerceIn(1, 120))
                "useDndTrigger" -> s.copy(useDndTrigger = v.toString().toBoolean())
                "useHealthConnect" -> s.copy(useHealthConnect = v.toString().toBoolean())
                "napAlarmsAlwaysOn" -> s.copy(napAlarmsAlwaysOn = v.toString().toBoolean())
                "sleepLatencyMinutes" -> s.copy(sleepLatencyMinutes = v.toString().toInt().coerceIn(0, 120))
                "wakePrepMinutes" -> s.copy(wakePrepMinutes = v.toString().toInt().coerceIn(0, 180))
                "fallbackWakeTime" -> s.copy(fallbackWakeTime = LocalTime.parse(v.toString()))
                "cycleAlignment" -> s.copy(cycleAlignment = v.toString().toBoolean())
                "bedtimeReminderEnabled" -> s.copy(bedtimeReminderEnabled = v.toString().toBoolean())
                "bedtimeReminderLeadMinutes" -> s.copy(bedtimeReminderLeadMinutes = v.toString().toInt().coerceIn(10, 240))
                "xiaomiCloudEnabled" -> s.copy(xiaomiCloudEnabled = v.toString().toBoolean())
                "weekdayNightMinutes" -> {
                    val obj = v as? JSONObject
                        ?: throw IllegalArgumentException("weekdayNightMinutes 需要 JSON 对象，如 {\"SATURDAY\":480}")
                    val map = buildMap {
                        for (dayName in obj.keys()) {
                            val day = runCatching { DayOfWeek.valueOf(dayName) }.getOrNull()
                            val minutes = runCatching { obj.getInt(dayName) }.getOrNull()
                            if (day != null && minutes != null) put(day, minutes.coerceIn(60, 12 * 60))
                        }
                    }
                    s.copy(weekdayNightMinutes = map)
                }
                else -> throw IllegalArgumentException("不支持的设置字段: $key")
            }
            changed = true
        }
        if (changed) updateSettings { s }
        JSONObject().put("ok", true).put("settings", settingsJson(_state.value.settings)).toString()
    }.getOrElse { errorJson(it) }

    override fun toolManualSleep(offsetMinutes: Long): String = runCatching {
        manualSleep(Instant.now().minusSeconds(offsetMinutes * 60L))
        val p = _state.value.plan
        JSONObject().put("ok", true)
            .put("phase", _state.value.phase.name)
            .put("ringAt", p?.ringAt?.toString())
            .put("message", if (p != null) "已按星期计划设置闹钟" else "今天不在响铃计划内，未设闹钟")
            .toString()
    }.getOrElse { errorJson(it) }

    override fun toolStartSleepTimer(kind: String?, minutes: Int?, offsetMinutes: Long): String = runCatching {
        val parsedKind = when (kind?.trim()?.lowercase()) {
            null, "" -> null
            "nap", "小睡", "午睡", "day" -> SleepKind.NAP
            "night", "夜间", "夜睡" -> SleepKind.NIGHT
            else -> throw IllegalArgumentException("kind 只支持 nap/night（收到: $kind）")
        }
        if (minutes != null && minutes !in 5..720) {
            throw IllegalArgumentException("minutes 需在 5..720 之间（收到: $minutes）")
        }
        val at = Instant.now().minusSeconds(offsetMinutes.coerceIn(0, 720) * 60L)
        val ok = startSleepTimer(parsedKind, minutes, at)
        val p = _state.value.plan
        JSONObject().put("ok", true)
            .put("armed", ok)
            .put("phase", _state.value.phase.name)
            .put("kind", p?.kind?.name ?: parsedKind?.name ?: "NIGHT")
            .put("minutes", p?.targetMinutes ?: minutes ?: 0)
            .put("ringAt", p?.ringAt?.toString())
            .put("message", if (p != null) {
                "已开始${if (p.kind == SleepKind.NAP) "小睡" else "睡眠"}计时，${p.targetMinutes} 分钟后（${formatClock(p.ringAt)}）叫醒你"
            } else {
                "未进入睡眠计时（可能今天不在响铃计划内，或正在响铃）"
            })
            .toString()
    }.getOrElse { errorJson(it) }

    override fun toolCancelAlarm(): String = runCatching {
        cancelAlarm()
        JSONObject().put("ok", true).put("phase", _state.value.phase.name).toString()
    }.getOrElse { errorJson(it) }

    override fun toolSnoozeAlarm(minutes: Int): String = runCatching {
        snoozeAlarm(minutes)
        JSONObject().put("ok", true)
            .put("phase", _state.value.phase.name)
            .put("ringAt", _state.value.plan?.ringAt?.toString())
            .toString()
    }.getOrElse { errorJson(it) }

    override fun toolSetWeekdaySchedule(days: String): String = runCatching {
        val raw = days.trim()
        val set: Set<DayOfWeek> = when {
            raw.isEmpty() || raw.equals("NONE", true) || raw == "关闭" -> emptySet()
            raw.equals("ALL", true) || raw == "每天" -> DayOfWeek.entries.toSet()
            raw.equals("WORKDAYS", true) || raw == "工作日" -> setOf(
                DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY,
            )
            else -> raw.split(',').mapNotNull { token ->
                when (token.trim().uppercase()) {
                    "MON", "MONDAY", "周一", "1" -> DayOfWeek.MONDAY
                    "TUE", "TUESDAY", "周二", "2" -> DayOfWeek.TUESDAY
                    "WED", "WEDNESDAY", "周三", "3" -> DayOfWeek.WEDNESDAY
                    "THU", "THURSDAY", "周四", "4" -> DayOfWeek.THURSDAY
                    "FRI", "FRIDAY", "周五", "5" -> DayOfWeek.FRIDAY
                    "SAT", "SATURDAY", "周六", "6" -> DayOfWeek.SATURDAY
                    "SUN", "SUNDAY", "周日", "7" -> DayOfWeek.SUNDAY
                    else -> null
                }
            }.toSet()
        }
        updateSettings { it.copy(alarmWeekdays = set) }
        JSONObject().put("ok", true)
            .put("weekdays", AlarmMath.formatWeekdays(set))
            .put("count", set.size)
            .toString()
    }.getOrElse { errorJson(it) }

    override fun toolSetBedtimeReminder(enabled: Boolean, leadMinutes: Int?): String = runCatching {
        updateSettings {
            it.copy(
                bedtimeReminderEnabled = enabled,
                bedtimeReminderLeadMinutes = (leadMinutes ?: it.bedtimeReminderLeadMinutes).coerceIn(10, 240),
            )
        }
        JSONObject().put("ok", true)
            .put("enabled", enabled)
            .put("leadMinutes", _state.value.settings.bedtimeReminderLeadMinutes)
            .toString()
    }.getOrElse { errorJson(it) }

    override fun toolGetHistory(days: Int): String = runCatching {
        val since = Instant.now().minusSeconds(days.coerceIn(1, 90) * 86400L)
        historyJson(_state.value.history.filter { it.onsetAt.isAfter(since) }).let {
            JSONObject().put("ok", true).put("days", days).put("entries", it).toString()
        }
    }.getOrElse { errorJson(it) }

    override fun toolGetTimetable(daysAhead: Int): String = runCatching {
        JSONObject().put("ok", true).put("timetable", timetableJson(_state.value)).toString()
    }.getOrElse { errorJson(it) }

    override fun toolGetRecommendation(daysAhead: Int): String = runCatching {
        JSONObject().put("ok", true)
            .put("recommendation", recommendationJson(_state.value.recommendation))
            .put("reminder", JSONObject()
                .put("enabled", _state.value.reminder.enabled)
                .put("nextReminderAt", _state.value.reminder.nextReminderAt?.toString()))
            .toString()
    }.getOrElse { errorJson(it) }

    override suspend fun toolGetHealthSummary(): String = runCatching {
        val s = _state.value
        val cloud = runCatching { xiaomiGw.fetchHealthSummary(7) }.getOrNull()
        JSONObject().put("ok", true)
            .put("healthConnect", JSONObject()
                .put("status", s.healthConnect.status.name)
                .put("sleepRecords", s.healthConnect.recent.size)
                .put("lastSessionStart", s.lastSession?.start?.toString())
                .put("lastSessionEnd", s.lastSession?.end?.toString()))
            .put("xiaomi", JSONObject()
                .put("loggedIn", s.xiaomi.loggedIn)
                .put("nickname", s.xiaomi.nickname)
                .put("cloudEnabled", s.xiaomi.cloudHealthEnabled)
                .put("cloudSummary", cloud))
            .put("localHistory", historyJson(s.history.take(7)))
            .toString()
    }.getOrElse { errorJson(it) }

    // ---------------------------------------------------------------- v0.2.1 历史管理

    /** 删除单条睡眠历史（UI 手动删除）；返回是否真的删了一条。 */
    fun deleteHistoryEntry(id: Long): Boolean {
        val current = _state.value
        val remaining = current.history.filterNot { it.id == id }
        if (remaining.size == current.history.size) return false
        _state.value = current.copy(history = remaining)
        schedulePersist()
        refreshRecommendation()
        postMessage("已删除该条睡眠记录")
        return true
    }

    /** 清空全部睡眠历史（UI 二次确认后调用）。 */
    fun clearHistory() {
        val current = _state.value
        if (current.history.isEmpty()) return
        _state.value = current.copy(history = emptyList())
        schedulePersist()
        refreshRecommendation()
        postMessage("已清空睡眠历史")
    }

    // ---------------------------------------------------------------- persistence

    private companion object {
        private const val TAG = "SleepChimeRepo"
    }

    private fun schedulePersist() {
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(150)
            val s = _state.value
            settingsStore.saveRuntime(
                PersistedRuntime(
                    phase = s.phase,
                    plan = s.plan,
                    dndActive = s.dndActive,
                    dndDetectedAt = s.dndDetectedAt,
                    lastOnset = s.lastOnset,
                    lastWakeAt = s.lastWakeAt,
                    lastSession = s.lastSession,
                    calibrationLagMinutes = s.calibrationLagMinutes,
                    history = s.history,
                ),
            )
        }
    }
}
