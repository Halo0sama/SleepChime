package com.halo.sleepchime.core

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.halo.sleepchime.core.model.AiSettings
import com.halo.sleepchime.core.model.AlarmPlan
import com.halo.sleepchime.core.model.AppSettings
import com.halo.sleepchime.core.model.DetectionSource
import com.halo.sleepchime.core.model.DemoConfig
import com.halo.sleepchime.core.model.HistoryEntry
import com.halo.sleepchime.core.model.HistoryOutcome
import com.halo.sleepchime.core.model.Phase
import com.halo.sleepchime.core.model.SleepKind
import com.halo.sleepchime.core.model.SleepOnset
import com.halo.sleepchime.core.model.SleepSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime

private val Context.sleepChimeDataStore by preferencesDataStore(name = "sleepchime_settings")

/** 冷启动需要恢复的运行态（闹钟计划、勿扰状态、最近一次入睡、历史）。 */
data class PersistedRuntime(
    val phase: Phase = Phase.IDLE,
    val plan: AlarmPlan? = null,
    val dndActive: Boolean = false,
    val dndDetectedAt: Instant? = null,
    val lastOnset: SleepOnset? = null,
    val lastWakeAt: Instant? = null,
    val lastSession: SleepSession? = null,
    val calibrationLagMinutes: Long? = null,
    val history: List<HistoryEntry> = emptyList(),
)

class SettingsStore(context: Context) {

    private val appContext = context.applicationContext

    suspend fun loadSettings(): AppSettings {
        val prefs = appContext.sleepChimeDataStore.data.first()
        return AppSettings(
            nightMinutes = prefs[KEY_NIGHT_MINUTES] ?: 7 * 60,
            dayMinutes = prefs[KEY_DAY_MINUTES] ?: 60,
            nightStart = prefs[KEY_NIGHT_START]?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
                ?: LocalTime.of(19, 0),
            nightEnd = prefs[KEY_NIGHT_END]?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
                ?: LocalTime.of(7, 0),
            useDndTrigger = prefs[KEY_USE_DND] ?: true,
            useHealthConnect = prefs[KEY_USE_HEALTH_CONNECT] ?: true,
            autoCancelOnWake = prefs[KEY_AUTO_CANCEL] ?: false,
            wakeGraceMinutes = prefs[KEY_WAKE_GRACE] ?: 15,
            continuousMonitoring = prefs[KEY_CONTINUOUS_MONITOR] ?: true,
            snoozeMinutes = prefs[KEY_SNOOZE_MINUTES] ?: 10,
            dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: true,
            onboarded = prefs[KEY_ONBOARDED] ?: false,
            demo = DemoConfig(
                enabled = prefs[KEY_DEMO_ENABLED] ?: false,
                alarmAfterSeconds = prefs[KEY_DEMO_SECONDS] ?: 60,
                fakeBandLagMinutes = prefs[KEY_DEMO_FAKE_LAG] ?: 25,
            ),
            alarmWeekdays = parseWeekdays(prefs[KEY_ALARM_WEEKDAYS]),
            weekdayNightMinutes = parseWeekdayMinutes(prefs[KEY_WEEKDAY_NIGHT_MINUTES]),
            napAlarmsAlwaysOn = prefs[KEY_NAP_ALWAYS] ?: true,
            sleepLatencyMinutes = prefs[KEY_SLEEP_LATENCY] ?: 15,
            wakePrepMinutes = prefs[KEY_WAKE_PREP] ?: 45,
            fallbackWakeTime = prefs[KEY_FALLBACK_WAKE]?.let {
                runCatching { LocalTime.parse(it) }.getOrNull()
            } ?: LocalTime.of(7, 30),
            cycleAlignment = prefs[KEY_CYCLE_ALIGN] ?: true,
            bedtimeReminderEnabled = prefs[KEY_BEDTIME_REMINDER] ?: true,
            bedtimeReminderLeadMinutes = prefs[KEY_BEDTIME_LEAD] ?: 60,
            ai = AiSettings(
                enabled = prefs[KEY_AI_ENABLED] ?: true,
                model = prefs[KEY_AI_MODEL] ?: "deepseek-flash",
                apiKeyOverride = prefs[KEY_AI_KEY_OVERRIDE] ?: "",
                showUsageStats = prefs[KEY_AI_SHOW_USAGE] ?: true,
            ),
            xiaomiCloudEnabled = prefs[KEY_XIAOMI_CLOUD] ?: false,
        )
    }

    suspend fun saveSettings(settings: AppSettings) {
        appContext.sleepChimeDataStore.edit { prefs ->
            prefs[KEY_NIGHT_MINUTES] = settings.nightMinutes
            prefs[KEY_DAY_MINUTES] = settings.dayMinutes
            prefs[KEY_NIGHT_START] = settings.nightStart.toString()
            prefs[KEY_NIGHT_END] = settings.nightEnd.toString()
            prefs[KEY_USE_DND] = settings.useDndTrigger
            prefs[KEY_USE_HEALTH_CONNECT] = settings.useHealthConnect
            prefs[KEY_AUTO_CANCEL] = settings.autoCancelOnWake
            prefs[KEY_WAKE_GRACE] = settings.wakeGraceMinutes
            prefs[KEY_CONTINUOUS_MONITOR] = settings.continuousMonitoring
            prefs[KEY_SNOOZE_MINUTES] = settings.snoozeMinutes
            prefs[KEY_DYNAMIC_COLOR] = settings.dynamicColor
            prefs[KEY_ALARM_WEEKDAYS] = encodeWeekdays(settings.alarmWeekdays)
            prefs[KEY_WEEKDAY_NIGHT_MINUTES] = encodeWeekdayMinutes(settings.weekdayNightMinutes)
            prefs[KEY_NAP_ALWAYS] = settings.napAlarmsAlwaysOn
            prefs[KEY_SLEEP_LATENCY] = settings.sleepLatencyMinutes
            prefs[KEY_WAKE_PREP] = settings.wakePrepMinutes
            prefs[KEY_FALLBACK_WAKE] = settings.fallbackWakeTime.toString()
            prefs[KEY_CYCLE_ALIGN] = settings.cycleAlignment
            prefs[KEY_BEDTIME_REMINDER] = settings.bedtimeReminderEnabled
            prefs[KEY_BEDTIME_LEAD] = settings.bedtimeReminderLeadMinutes
            prefs[KEY_AI_ENABLED] = settings.ai.enabled
            prefs[KEY_AI_MODEL] = settings.ai.model
            prefs[KEY_AI_KEY_OVERRIDE] = settings.ai.apiKeyOverride
            prefs[KEY_AI_SHOW_USAGE] = settings.ai.showUsageStats
            prefs[KEY_XIAOMI_CLOUD] = settings.xiaomiCloudEnabled
            prefs[KEY_ONBOARDED] = settings.onboarded
            prefs[KEY_DEMO_ENABLED] = settings.demo.enabled
            prefs[KEY_DEMO_SECONDS] = settings.demo.alarmAfterSeconds
            prefs[KEY_DEMO_FAKE_LAG] = settings.demo.fakeBandLagMinutes
        }
    }

    // ------------------------------------------------------------ v0.2 课程表 / 小米会话

    /** 课程表 JSON（由 timetable/ 包的 codec 生成；此处只做不透明存取）。 */
    suspend fun loadTimetableJson(): String? =
        appContext.sleepChimeDataStore.data.first()[KEY_TIMETABLE_JSON]

    suspend fun saveTimetableJson(json: String?) {
        appContext.sleepChimeDataStore.edit { prefs ->
            if (json.isNullOrBlank()) prefs.remove(KEY_TIMETABLE_JSON) else prefs[KEY_TIMETABLE_JSON] = json
        }
    }

    /** 小米云会话（凭证加密由后续 sync 模块负责；此处不透明存储）。 */
    suspend fun loadXiaomiSessionJson(): String? =
        appContext.sleepChimeDataStore.data.first()[KEY_XIAOMI_SESSION_JSON]

    suspend fun saveXiaomiSessionJson(json: String?) {
        appContext.sleepChimeDataStore.edit { prefs ->
            if (json.isNullOrBlank()) prefs.remove(KEY_XIAOMI_SESSION_JSON)
            else prefs[KEY_XIAOMI_SESSION_JSON] = json
        }
    }

    suspend fun loadRuntime(): PersistedRuntime {
        val prefs = appContext.sleepChimeDataStore.data.first()
        val phase = prefs[KEY_PHASE]?.let { runCatching { Phase.valueOf(it) }.getOrNull() } ?: Phase.IDLE
        val plan = prefs[KEY_PLAN_RING_AT]?.let { ringAt ->
            val onsetAt = prefs[KEY_PLAN_ONSET_AT] ?: return@let null
            val target = prefs[KEY_PLAN_TARGET] ?: 0
            val kind = runCatching { SleepKind.valueOf(prefs[KEY_PLAN_KIND] ?: "NIGHT") }.getOrDefault(SleepKind.NIGHT)
            val source = runCatching { DetectionSource.valueOf(prefs[KEY_PLAN_SOURCE] ?: "DND") }
                .getOrDefault(DetectionSource.DND)
            AlarmPlan(
                onsetAt = Instant.ofEpochMilli(onsetAt),
                ringAt = Instant.ofEpochMilli(ringAt),
                targetMinutes = target,
                kind = kind,
                source = source,
                snoozeCount = prefs[KEY_PLAN_SNOOZE_COUNT] ?: 0,
                snoozeMinutes = prefs[KEY_PLAN_SNOOZE_MINUTES] ?: 0,
                calibrated = prefs[KEY_PLAN_CALIBRATED] ?: false,
            )
        }
        val history = prefs[KEY_HISTORY].let { decodeHistory(it) }
        val lastOnset = prefs[KEY_ONSET_AT]?.let { at ->
            SleepOnset(
                at = Instant.ofEpochMilli(at),
                kind = runCatching { SleepKind.valueOf(prefs[KEY_ONSET_KIND] ?: "NIGHT") }
                    .getOrDefault(SleepKind.NIGHT),
                source = runCatching { DetectionSource.valueOf(prefs[KEY_ONSET_SOURCE] ?: "DND") }
                    .getOrDefault(DetectionSource.DND),
                confidence = (prefs[KEY_ONSET_CONFIDENCE] ?: 50) / 100f,
                dndAt = prefs[KEY_ONSET_DND_AT]?.let(Instant::ofEpochMilli),
                bandOnsetAt = prefs[KEY_ONSET_BAND_AT]?.let(Instant::ofEpochMilli),
            )
        }
        val lastSession = prefs[KEY_SESSION_START]?.let { start ->
            SleepSession(
                start = Instant.ofEpochMilli(start),
                end = prefs[KEY_SESSION_END]?.let(Instant::ofEpochMilli),
            )
        }
        return PersistedRuntime(
            phase = phase,
            plan = plan,
            dndActive = prefs[KEY_DND_ACTIVE] ?: false,
            dndDetectedAt = prefs[KEY_DND_AT]?.let(Instant::ofEpochMilli),
            lastOnset = lastOnset,
            lastWakeAt = prefs[KEY_WAKE_AT]?.let(Instant::ofEpochMilli),
            lastSession = lastSession,
            calibrationLagMinutes = prefs[KEY_CALIBRATION_LAG],
            history = history,
        )
    }

    suspend fun saveRuntime(runtime: PersistedRuntime) {
        appContext.sleepChimeDataStore.edit { prefs ->
            prefs[KEY_PHASE] = runtime.phase.name
            val plan = runtime.plan
            if (plan != null) {
                prefs[KEY_PLAN_RING_AT] = plan.ringAt.toEpochMilli()
                prefs[KEY_PLAN_ONSET_AT] = plan.onsetAt.toEpochMilli()
                prefs[KEY_PLAN_TARGET] = plan.targetMinutes
                prefs[KEY_PLAN_KIND] = plan.kind.name
                prefs[KEY_PLAN_SOURCE] = plan.source.name
                prefs[KEY_PLAN_SNOOZE_COUNT] = plan.snoozeCount
                prefs[KEY_PLAN_SNOOZE_MINUTES] = plan.snoozeMinutes
                prefs[KEY_PLAN_CALIBRATED] = plan.calibrated
            } else {
                prefs.remove(KEY_PLAN_RING_AT)
                prefs.remove(KEY_PLAN_ONSET_AT)
                prefs.remove(KEY_PLAN_TARGET)
                prefs.remove(KEY_PLAN_KIND)
                prefs.remove(KEY_PLAN_SOURCE)
                prefs.remove(KEY_PLAN_SNOOZE_COUNT)
                prefs.remove(KEY_PLAN_SNOOZE_MINUTES)
                prefs.remove(KEY_PLAN_CALIBRATED)
            }
            prefs[KEY_DND_ACTIVE] = runtime.dndActive
            runtime.dndDetectedAt?.let { prefs[KEY_DND_AT] = it.toEpochMilli() } ?: prefs.remove(KEY_DND_AT)
            val onset = runtime.lastOnset
            if (onset != null) {
                prefs[KEY_ONSET_AT] = onset.at.toEpochMilli()
                prefs[KEY_ONSET_KIND] = onset.kind.name
                prefs[KEY_ONSET_SOURCE] = onset.source.name
                prefs[KEY_ONSET_CONFIDENCE] = (onset.confidence * 100).toInt()
                onset.dndAt?.let { prefs[KEY_ONSET_DND_AT] = it.toEpochMilli() } ?: prefs.remove(KEY_ONSET_DND_AT)
                onset.bandOnsetAt?.let { prefs[KEY_ONSET_BAND_AT] = it.toEpochMilli() }
                    ?: prefs.remove(KEY_ONSET_BAND_AT)
            } else {
                prefs.remove(KEY_ONSET_AT)
                prefs.remove(KEY_ONSET_KIND)
                prefs.remove(KEY_ONSET_SOURCE)
                prefs.remove(KEY_ONSET_CONFIDENCE)
                prefs.remove(KEY_ONSET_DND_AT)
                prefs.remove(KEY_ONSET_BAND_AT)
            }
            runtime.lastWakeAt?.let { prefs[KEY_WAKE_AT] = it.toEpochMilli() } ?: prefs.remove(KEY_WAKE_AT)
            val session = runtime.lastSession
            if (session != null) {
                prefs[KEY_SESSION_START] = session.start.toEpochMilli()
                session.end?.let { prefs[KEY_SESSION_END] = it.toEpochMilli() }
                    ?: prefs.remove(KEY_SESSION_END)
            } else {
                prefs.remove(KEY_SESSION_START)
                prefs.remove(KEY_SESSION_END)
            }
            runtime.calibrationLagMinutes?.let { prefs[KEY_CALIBRATION_LAG] = it }
                ?: prefs.remove(KEY_CALIBRATION_LAG)
            prefs[KEY_HISTORY] = encodeHistory(runtime.history)
        }
    }

    // ---- history encoding (simple pipe format, no serialization dependency) ----

    private fun encodeHistory(entries: List<HistoryEntry>): String =
        entries.joinToString("\n") { e ->
            listOf(
                e.id.toString(),
                e.onsetAt.toEpochMilli().toString(),
                e.kind.name,
                e.source.name,
                e.targetMinutes.toString(),
                e.ringAt?.toEpochMilli()?.toString() ?: "",
                e.bandStart?.toEpochMilli()?.toString() ?: "",
                e.bandEnd?.toEpochMilli()?.toString() ?: "",
                e.detectionLagMinutes?.toString() ?: "",
                e.dismissedAt?.toEpochMilli()?.toString() ?: "",
                e.outcome?.name ?: "",
                if (e.calibrated) "1" else "0",
            ).joinToString("|")
        }

    private fun decodeHistory(encoded: String?): List<HistoryEntry> {
        if (encoded.isNullOrBlank()) return emptyList()
        return encoded.lineSequence().mapNotNull { line ->
            runCatching {
                val p = line.split("|")
                if (p.size < 12) return@runCatching null
                HistoryEntry(
                    id = p[0].toLong(),
                    onsetAt = Instant.ofEpochMilli(p[1].toLong()),
                    kind = SleepKind.valueOf(p[2]),
                    source = DetectionSource.valueOf(p[3]),
                    targetMinutes = p[4].toInt(),
                    ringAt = p[5].toLongOrNull()?.let(Instant::ofEpochMilli),
                    bandStart = p[6].toLongOrNull()?.let(Instant::ofEpochMilli),
                    bandEnd = p[7].toLongOrNull()?.let(Instant::ofEpochMilli),
                    detectionLagMinutes = p[8].toLongOrNull(),
                    dismissedAt = p[9].toLongOrNull()?.let(Instant::ofEpochMilli),
                    outcome = p[10].takeIf { it.isNotBlank() }?.let { HistoryOutcome.valueOf(it) },
                    calibrated = p[11] == "1",
                )
            }.getOrNull()
        }.toList()
    }

    companion object {
        private val KEY_NIGHT_MINUTES = intPreferencesKey("night_minutes")
        private val KEY_DAY_MINUTES = intPreferencesKey("day_minutes")
        private val KEY_NIGHT_START = stringPreferencesKey("night_start")
        private val KEY_NIGHT_END = stringPreferencesKey("night_end")
        private val KEY_USE_DND = booleanPreferencesKey("use_dnd")
        private val KEY_USE_HEALTH_CONNECT = booleanPreferencesKey("use_health_connect")
        private val KEY_AUTO_CANCEL = booleanPreferencesKey("auto_cancel")
        private val KEY_WAKE_GRACE = intPreferencesKey("wake_grace")
        private val KEY_CONTINUOUS_MONITOR = booleanPreferencesKey("continuous_monitor")
        private val KEY_SNOOZE_MINUTES = intPreferencesKey("snooze_minutes")
        private val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        private val KEY_ONBOARDED = booleanPreferencesKey("onboarded")
        private val KEY_DEMO_ENABLED = booleanPreferencesKey("demo_enabled")
        private val KEY_DEMO_SECONDS = intPreferencesKey("demo_seconds")
        private val KEY_DEMO_FAKE_LAG = intPreferencesKey("demo_fake_lag")

        // v0.2
        private val KEY_ALARM_WEEKDAYS = stringPreferencesKey("alarm_weekdays")
        private val KEY_WEEKDAY_NIGHT_MINUTES = stringPreferencesKey("weekday_night_minutes")
        private val KEY_NAP_ALWAYS = booleanPreferencesKey("nap_alarms_always_on")
        private val KEY_SLEEP_LATENCY = intPreferencesKey("sleep_latency_minutes")
        private val KEY_WAKE_PREP = intPreferencesKey("wake_prep_minutes")
        private val KEY_FALLBACK_WAKE = stringPreferencesKey("fallback_wake_time")
        private val KEY_CYCLE_ALIGN = booleanPreferencesKey("cycle_alignment")
        private val KEY_BEDTIME_REMINDER = booleanPreferencesKey("bedtime_reminder_enabled")
        private val KEY_BEDTIME_LEAD = intPreferencesKey("bedtime_reminder_lead_minutes")
        private val KEY_AI_ENABLED = booleanPreferencesKey("ai_enabled")
        private val KEY_AI_MODEL = stringPreferencesKey("ai_model")
        private val KEY_AI_KEY_OVERRIDE = stringPreferencesKey("ai_api_key_override")
        private val KEY_AI_SHOW_USAGE = booleanPreferencesKey("ai_show_usage")
        private val KEY_XIAOMI_CLOUD = booleanPreferencesKey("xiaomi_cloud_enabled")
        private val KEY_TIMETABLE_JSON = stringPreferencesKey("timetable_json")
        private val KEY_XIAOMI_SESSION_JSON = stringPreferencesKey("xiaomi_session_json")

        private fun parseWeekdays(raw: String?): Set<DayOfWeek> {
            if (raw.isNullOrBlank()) return DayOfWeek.entries.toSet()
            val parsed = raw.split(',').mapNotNull { it.trim().toIntOrNull()?.let { n -> DayOfWeek.of(n) } }
            return if (parsed.isEmpty()) DayOfWeek.entries.toSet() else parsed.toSet()
        }

        private fun encodeWeekdays(days: Set<DayOfWeek>): String =
            days.sortedBy { it.value }.joinToString(",") { it.value.toString() }

        /** "1:480,6:540" 形式存按周覆盖；空 map 存空串。 */
        private fun parseWeekdayMinutes(raw: String?): Map<DayOfWeek, Int> {
            if (raw.isNullOrBlank()) return emptyMap()
            return raw.split(',').mapNotNull { token ->
                val parts = token.split(':')
                val day = parts.getOrNull(0)?.trim()?.toIntOrNull()
                val minutes = parts.getOrNull(1)?.trim()?.toIntOrNull()
                if (day == null || minutes == null || day !in 1..7) null
                else DayOfWeek.of(day) to minutes.coerceIn(60, 12 * 60)
            }.toMap()
        }

        private fun encodeWeekdayMinutes(map: Map<DayOfWeek, Int>): String =
            map.toSortedMap(compareBy { it.value }).entries.joinToString(",") { (day, minutes) ->
                "${day.value}:${minutes.coerceIn(60, 12 * 60)}"
            }

        private val KEY_PHASE = stringPreferencesKey("phase")
        private val KEY_PLAN_RING_AT = longPreferencesKey("plan_ring_at")
        private val KEY_PLAN_ONSET_AT = longPreferencesKey("plan_onset_at")
        private val KEY_PLAN_TARGET = intPreferencesKey("plan_target")
        private val KEY_PLAN_KIND = stringPreferencesKey("plan_kind")
        private val KEY_PLAN_SOURCE = stringPreferencesKey("plan_source")
        private val KEY_PLAN_SNOOZE_COUNT = intPreferencesKey("plan_snooze_count")
        private val KEY_PLAN_SNOOZE_MINUTES = intPreferencesKey("plan_snooze_minutes")
        private val KEY_PLAN_CALIBRATED = booleanPreferencesKey("plan_calibrated")
        private val KEY_DND_ACTIVE = booleanPreferencesKey("dnd_active")
        private val KEY_DND_AT = longPreferencesKey("dnd_at")
        private val KEY_ONSET_AT = longPreferencesKey("onset_at")
        private val KEY_ONSET_KIND = stringPreferencesKey("onset_kind")
        private val KEY_ONSET_SOURCE = stringPreferencesKey("onset_source")
        private val KEY_ONSET_CONFIDENCE = intPreferencesKey("onset_confidence")
        private val KEY_ONSET_DND_AT = longPreferencesKey("onset_dnd_at")
        private val KEY_ONSET_BAND_AT = longPreferencesKey("onset_band_at")
        private val KEY_WAKE_AT = longPreferencesKey("wake_at")
        private val KEY_SESSION_START = longPreferencesKey("session_start")
        private val KEY_SESSION_END = longPreferencesKey("session_end")
        private val KEY_CALIBRATION_LAG = longPreferencesKey("calibration_lag")
        private val KEY_HISTORY = stringPreferencesKey("history")
    }
}
