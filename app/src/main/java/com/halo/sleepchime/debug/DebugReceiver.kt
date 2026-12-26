package com.halo.sleepchime.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.halo.sleepchime.BuildConfig
import com.halo.sleepchime.ai.AiChatFeature
import com.halo.sleepchime.core.Actions
import com.halo.sleepchime.core.AppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 仅用于开发/验收的 adb 调试入口：
 *
 *   adb shell am broadcast -a com.halo.sleepchime.DEBUG --es cmd simulate_sleep
 *   adb shell am broadcast -a com.halo.sleepchime.DEBUG --es cmd demo_on --ei seconds 60
 *   adb shell am broadcast -a com.halo.sleepchime.DEBUG --es cmd fake_band --ei minutes 25
 *   adb shell am broadcast -a com.halo.sleepchime.DEBUG --es cmd status
 *
 * Release 构建里会忽略（BuildConfig.DEBUG == false 时仅打日志）。
 */
class DebugReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Actions.DEBUG) return
        val repository = AppGraph.init(context).let { AppGraph.repository }
        val command = intent.getStringExtra("cmd") ?: return
        if (!BuildConfig.DEBUG) {
            Log.w(TAG, "debug command ignored in release build: $command")
            return
        }
        when (command) {
            "simulate_sleep", "sleep" -> repository.simulateSleep(
                offsetMinutes = intent.getIntExtra("offset_minutes", 0).toLong(),
            )
            "simulate_wake", "wake" -> repository.simulateWake()
            "demo_on" -> repository.setDemoMode(true, intent.getIntExtra("seconds", 60))
            "demo_off" -> repository.setDemoMode(false)
            "fake_band" -> repository.simulateBandRecord(
                offsetMinutes = intent.getIntExtra("minutes", 25).toLong(),
            )
            "cancel" -> repository.cancelAlarm()
            "refresh_hc" -> repository.refreshHealthConnectAsync()
            "refresh_perms" -> repository.refreshPermissionsAsync()
            "onboard" -> {
                // E2E/演示用：跳过 Setup 引导直接进入待命（markOnboarded 会触发监测服务启动）。
                repository.markOnboarded()
                Log.i(TAG, "onboarded=true (monitoring should start)")
            }
            "provision" -> {
                // 一键授权（Shizuku）供 adb 验收：结果写 log，dialog 需用 adb input tap 允许。
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val report = repository.provisionViaShizuku()
                        Log.i(
                            TAG,
                            "PROVISION allOk=${report.allOk} " + report.lines.joinToString("; ") {
                                "${it.label}=${it.ok}(${it.detail.replace('\n', ' ').take(80)})"
                            },
                        )
                    } catch (t: Throwable) {
                        Log.e(TAG, "provision failed: ${t.javaClass.simpleName}: ${t.message}", t)
                    } finally {
                        pending.finish()
                    }
                }
                return
            }
            "import_sample_timetable" -> {
                val ics = runCatching {
                    context.assets.open("timetable-sample.ics").bufferedReader().readText()
                }.getOrNull()
                if (ics == null) {
                    Log.w(TAG, "sample timetable asset 不存在（等待 core-dev 产出）")
                } else {
                    val result = repository.importTimetable(ics, "WakeUp 示例")
                    Log.i(TAG, "import_sample_timetable result=$result")
                }
            }
            "refresh_recommendation" -> repository.refreshRecommendation()
            "set_weekdays" -> {
                val days = intent.getStringExtra("days") ?: ""
                Log.i(TAG, "set_weekdays result=${repository.toolSetWeekdaySchedule(days)}")
            }
            "set_reminder" -> {
                val enabled = intent.getBooleanExtra("enabled", true)
                val lead = if (intent.hasExtra("lead")) intent.getIntExtra("lead", 60) else null
                Log.i(TAG, "set_reminder result=${repository.toolSetBedtimeReminder(enabled, lead)}")
            }
            "seed_history" -> repository.seedDemoHistory(intent.getIntExtra("nights", 7))
            // ---- v0.2 AI 睡眠管家（QA/截图用；真实调用请走 UI 或低 token 提示词）----
            "chat_seed" -> runCatching { AiChatFeature.controller(context).seedDemoConversation() }
                .onFailure { Log.w(TAG, "chat_seed failed", it) }
            "chat_clear" -> runCatching { AiChatFeature.controller(context).clear() }
                .onFailure { Log.w(TAG, "chat_clear failed", it) }
            "chat_send" -> {
                val text = intent.getStringExtra("text") ?: "今晚几点睡比较合适？"
                runCatching { AiChatFeature.controller(context).send(text) }
                    .onFailure { Log.w(TAG, "chat_send failed", it) }
            }
            "recommend_dump" -> Log.i(TAG, "RECOMMEND ${repository.toolGetRecommendation(2)}")
            "reminder_now" -> Log.i(TAG, "REMINDER_NOW shown=${repository.debugShowBedtimeReminderNow()}")
            // ---- v0.2.1：按星期时长 / 历史管理 / 设置快照（QA 用）----
            "weekday_duration" -> {
                val dayName = intent.getStringExtra("day") ?: "SATURDAY"
                val minutes = intent.getIntExtra("minutes", 8 * 60)
                val day = runCatching { java.time.DayOfWeek.valueOf(dayName.uppercase()) }.getOrNull()
                if (day == null) {
                    Log.w(TAG, "weekday_duration 未知星期: $dayName")
                } else {
                    repository.updateSettings { s ->
                        s.copy(weekdayNightMinutes = s.weekdayNightMinutes + (day to minutes.coerceIn(60, 12 * 60)))
                    }
                    Log.i(TAG, "weekday_duration ok $day=$minutes")
                }
            }
            "clear_history" -> {
                repository.clearHistory()
                Log.i(TAG, "clear_history done count=${repository.state.value.history.size}")
            }
            "delete_history" -> {
                val id = intent.getLongExtra("id", -1L)
                Log.i(TAG, "delete_history id=$id deleted=${repository.deleteHistoryEntry(id)} count=${repository.state.value.history.size}")
            }
            "history_dump" -> {
                val h = repository.state.value.history
                Log.i(TAG, "HISTORY count=${h.size} ids=${h.take(10).joinToString(",") { it.id.toString() }}")
            }
            // ---- v0.2.2 小米云端健康 ----
            "xiaomi_sync" -> repository.syncXiaomiHealth(force = true)
            "xiaomi_health_dump" -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        Log.i(TAG, "XIAOMI_HEALTH ${repository.toolGetHealthSummary()}")
                    } finally {
                        pending.finish()
                    }
                }
                return
            }
            "xiaomi_fake_cloud" -> {
                repository.debugInjectFakeCloudUi(
                    nights = intent.getIntExtra("nights", 7),
                    lastSleepText = intent.getStringExtra("text") ?: "00:12–07:31 · 7h19m",
                )
                Log.i(TAG, "xiaomi_fake_cloud injected")
            }
            "dnd_continuation_demo" -> {
                repository.debugSimulateDndContinuation()
                Log.i(TAG, "dnd_continuation_demo done")
            }
            "xiaomi_fake_clear" -> {
                repository.debugClearFakeCloudUi()
                Log.i(TAG, "xiaomi_fake_clear done")
            }
            "dnd_pending_state" -> Log.i(TAG, "DND_PENDING ${repository.debugPendingDndOnset()}")
            "dnd_reason_dump" -> Log.i(TAG, "DND_REASON ${repository.debugCurrentDndReason()}")
            "sleep_timer" -> {
                val kind = intent.getStringExtra("kind")
                val minutes = if (intent.hasExtra("minutes")) intent.getIntExtra("minutes", 120) else null
                val offset = intent.getLongExtra("offset_minutes", 0L)
                Log.i(TAG, "sleep_timer result=${repository.toolStartSleepTimer(kind, minutes, offset)}")
            }
            "dnd_reason_override" -> {
                repository.debugSetDndReasonOverride(intent.getStringExtra("reason"))
                Log.i(TAG, "DND_REASON_OVERRIDE ${repository.debugCurrentDndReason()}")
            }
            "dnd_reason_clear" -> {
                repository.debugSetDndReasonOverride(null)
                Log.i(TAG, "DND_REASON_CLEAR ${repository.debugCurrentDndReason()}")
            }
            "history_restore_line" -> {
                val line = intent.getStringExtra("line")
                Log.i(TAG, "history_restore_line ok=${repository.debugRestoreHistoryLine(line)}")
            }
            "settings_dump" -> {
                val s = repository.state.value.settings
                Log.i(TAG, "SETTINGS night=${s.nightMinutes} weekdayNight=${s.weekdayNightMinutes} " +
                    "weekdays=${s.alarmWeekdays.sortedBy { it.value }} reminder=${s.bedtimeReminderEnabled}/${s.bedtimeReminderLeadMinutes} " +
                    "cycle=${s.cycleAlignment} latency=${s.sleepLatencyMinutes} wakePrep=${s.wakePrepMinutes}")
            }
            "reminder_dump" -> Log.i(
                TAG,
                "REMINDER enabled=${repository.state.value.reminder.enabled} " +
                    "lead=${repository.state.value.reminder.leadMinutes} " +
                    "nextAt=${repository.state.value.reminder.nextReminderAt} " +
                    "nextBedtime=${repository.state.value.reminder.nextRecommendedBedtime}",
            )
            "xiaomi_status" -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        Log.i(TAG, "XIAOMI ${repository.toolGetHealthSummary()}")
                    } finally {
                        pending.finish()
                    }
                }
                return
            }
            "chat_usage" -> runCatching {
                val c = AiChatFeature.controller(context)
                val st = c.state.value
                val u = st.sessionUsage
                Log.i(TAG, "AI_USAGE requests=${u.requests} input=${u.inputTokens} cached=${u.cachedTokens} " +
                    "output=${u.outputTokens} reasoning=${u.reasoningTokens} cacheRate=${st.cacheHitRate} " +
                    "messages=${st.messages.size} phase=${st.phase}")
            }.onFailure { Log.w(TAG, "chat_usage failed", it) }
            "status" -> Unit
            else -> Log.w(TAG, "unknown debug command: $command")
        }
        val s = repository.state.value
        val plan = s.plan
        Log.i(
            TAG,
            "cmd=$command phase=${s.phase} dnd=${s.dndActive} hc=${s.healthConnect.status} " +
                "ring=${plan?.ringAt} target=${plan?.targetMinutes} src=${plan?.source} calib=${plan?.calibrated} " +
                "countdown=${s.countdownSeconds}s history=${s.history.size} demo=${s.settings.demo.enabled} " +
                "hcRecent=${s.healthConnect.recent.size} hcLast=${s.healthConnect.recent.firstOrNull()?.start}" +
                "..${s.healthConnect.recent.firstOrNull()?.end}",
        )
        if (command == "status" || command == "hc_dump") {
            s.healthConnect.recent.take(14).forEachIndexed { i, session ->
                Log.i(
                    TAG,
                    "HC[$i] start=${session.start} end=${session.end} ongoing=${session.isOngoing} " +
                        "source=${session.sourceLabel} stages=${session.stages.size}",
                )
            }
            Log.i(
                TAG,
                "STATE_JSON phase=${s.phase} ringEpochMs=${plan?.ringAt?.toEpochMilli() ?: -1} " +
                    "countdown=${s.countdownSeconds} history=${s.history.size} monitor=${s.monitorRunning} " +
                    "hc=${s.healthConnect.status}",
            )
        }
    }

    companion object {
        private const val TAG = "SleepChimeDebug"
    }
}
