package com.halo.sleepchime.sync

import android.content.Context
import android.content.SharedPreferences
import com.halo.sleepchime.core.model.CloudSleepSession
import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * 云端健康快照的本地缓存（App 私有 SharedPreferences，键名 [PREFS_NAME]）。
 *
 * - 只缓存云端数据快照，不含 cookie/token；
 * - 供离线 UI/AI 使用与「30 分钟内直接返回缓存」的新鲜度短路；
 * - 退出小米账号时由 [XiaomiHealthGatewayImpl.logout] 调用 [clear] 清除。
 */
interface XiaomiCloudCacheSource {
    fun load(): XiaomiCloudSnapshot?
    fun save(snapshot: XiaomiCloudSnapshot)
    fun clear()
}

/** 缓存策略（纯逻辑，便于单测）。 */
object XiaomiCloudCachePolicy {

    /** 默认新鲜期：30 分钟。 */
    const val MAX_AGE_MS = 30L * 60L * 1000L

    fun isFresh(
        snapshot: XiaomiCloudSnapshot?,
        nowMillis: Long,
        maxAgeMillis: Long = MAX_AGE_MS,
    ): Boolean {
        val value = snapshot ?: return false
        if (maxAgeMillis <= 0L) return false
        val syncedAtMillis = value.syncedAt.toEpochMilli()
        if (syncedAtMillis <= 0L) return false
        val age = nowMillis - syncedAtMillis
        return age in 0..maxAgeMillis
    }
}

/** 快照 JSON 编解码（纯逻辑，可 JVM 单测；不涉及任何凭证）。 */
object XiaomiCloudSnapshotCodec {

    private const val KEY_SYNCED_AT = "syncedAt"
    private const val KEY_DAYS = "days"
    private const val KEY_SESSIONS = "sleepSessions"
    private const val KEY_STEPS_TOTAL = "stepsTotal"
    private const val KEY_STEPS_DAYS = "stepsDays"
    private const val KEY_AVG_HR = "avgHeartRateBpm"
    private const val KEY_LATEST_HR = "latestHeartRateBpm"
    private const val KEY_LATEST_HR_AT = "latestHeartRateAt"
    private const val KEY_RAW_SUMMARY = "rawSummaryJson"

    /** 编码：失败返回 null（调用方静默跳过缓存，不影响主流程）。 */
    fun encode(snapshot: XiaomiCloudSnapshot): String? = runCatching {
        val root = JSONObject()
        root.put(KEY_SYNCED_AT, snapshot.syncedAt.toEpochMilli())
        root.put(KEY_DAYS, snapshot.days.coerceIn(1, 90))
        val sessions = JSONArray()
        for (session in snapshot.sleepSessions) {
            sessions.put(
                JSONObject()
                    .put("start", session.startEpochSecond)
                    .put("end", session.endEpochSecond)
                    .put("durationMinutes", session.durationMinutes)
                    .put("deepMinutes", session.deepMinutes)
                    .put("lightMinutes", session.lightMinutes)
                    .put("awakeMinutes", session.awakeMinutes)
                    .put("remMinutes", session.remMinutes)
                    .put("isNap", session.isNap),
            )
        }
        root.put(KEY_SESSIONS, sessions)
        snapshot.stepsTotal?.let { root.put(KEY_STEPS_TOTAL, it) }
        root.put(KEY_STEPS_DAYS, snapshot.stepsDays)
        snapshot.avgHeartRateBpm?.let { root.put(KEY_AVG_HR, it) }
        snapshot.latestHeartRateBpm?.let { root.put(KEY_LATEST_HR, it) }
        snapshot.latestHeartRateAt?.let { root.put(KEY_LATEST_HR_AT, it.toEpochMilli()) }
        root.put(KEY_RAW_SUMMARY, snapshot.rawSummaryJson)
        root.toString()
    }.getOrNull()

    /** 宽容解码：坏 JSON/字段缺失返回 null，绝不崩溃。 */
    fun decode(json: String?): XiaomiCloudSnapshot? {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null") return null
        return runCatching {
            val root = JSONObject(raw)
            val syncedAtMillis = root.optLong(KEY_SYNCED_AT, 0L)
            if (syncedAtMillis <= 0L) return null
            val sessions = ArrayList<CloudSleepSession>()
            val array = root.optJSONArray(KEY_SESSIONS)
            if (array != null) {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val start = item.optLong("start", 0L)
                    val end = item.optLong("end", 0L)
                    if (start <= 0L || end <= start) continue
                    sessions.add(
                        CloudSleepSession(
                            start = Instant.ofEpochSecond(start),
                            end = Instant.ofEpochSecond(end),
                            durationMinutes = item.optInt("durationMinutes", ((end - start) / 60L).toInt()),
                            deepMinutes = item.optInt("deepMinutes", 0),
                            lightMinutes = item.optInt("lightMinutes", 0),
                            awakeMinutes = item.optInt("awakeMinutes", 0),
                            remMinutes = item.optInt("remMinutes", 0),
                            isNap = item.optBoolean("isNap", false),
                        ),
                    )
                }
            }
            val latestHrAt = root.optLong(KEY_LATEST_HR_AT, 0L)
            XiaomiCloudSnapshot(
                syncedAt = Instant.ofEpochMilli(syncedAtMillis),
                days = root.optInt(KEY_DAYS, 7),
                sleepSessions = sessions,
                stepsTotal = root.optLong(KEY_STEPS_TOTAL, -1L).takeIf { it >= 0L },
                stepsDays = root.optInt(KEY_STEPS_DAYS, 0),
                avgHeartRateBpm = root.optInt(KEY_AVG_HR, 0).takeIf { it > 0 },
                latestHeartRateBpm = root.optInt(KEY_LATEST_HR, 0).takeIf { it > 0 },
                latestHeartRateAt = if (latestHrAt > 0L) Instant.ofEpochMilli(latestHrAt) else null,
                rawSummaryJson = root.optString(KEY_RAW_SUMMARY, "{}"),
            )
        }.getOrNull()
    }
}

/** SharedPreferences 缓存实现（App 私有；不写日志）。 */
class XiaomiCloudCache(context: Context) : XiaomiCloudCacheSource {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): XiaomiCloudSnapshot? = runCatching {
        XiaomiCloudSnapshotCodec.decode(prefs.getString(KEY_SNAPSHOT, null))
    }.getOrNull()

    override fun save(snapshot: XiaomiCloudSnapshot) {
        val payload = XiaomiCloudSnapshotCodec.encode(snapshot) ?: return
        runCatching { prefs.edit().putString(KEY_SNAPSHOT, payload).apply() }
    }

    override fun clear() {
        runCatching { prefs.edit().remove(KEY_SNAPSHOT).apply() }
    }

    companion object {
        const val PREFS_NAME = "xiaomi_health_cache"
        private const val KEY_SNAPSHOT = "snapshot_json_v1"
    }
}
