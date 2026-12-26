package com.halo.sleepchime.sync

import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import org.json.JSONArray
import org.json.JSONObject

/**
 * 小米云端健康摘要 JSON（供云雀 AI/UI 使用）。
 *
 * - 已登录且可用：[cloudJson]（真实数据 + 是否来自缓存，不含 cookie/token）；
 * - 未登录：[notLoggedInJson]；
 * - 已登录但同步失败：[degradedJson]（`available:false` + 脱敏原因，绝不编造数据）。
 *
 * 协议见 `docs/research/v021-xiaomi-cloud-protocol.md`；纯逻辑、无 Android 依赖，便于单测。
 */
object XiaomiHealthSummary {

    /** 已登录但云端暂时不可用（网络/接口异常）时的兜底原因。 */
    const val REASON_CLOUD_UNAVAILABLE = "小米健康云暂时不可用（网络或登录态异常），请稍后重试"

    /** 未登录时的原因。 */
    const val REASON_NOT_LOGGED_IN = "未登录小米账号"

    /** `cloudJson.sessions` 最多携带的逐晚明细条数（按开始时间倒序）。 */
    const val MAX_SUMMARY_SESSIONS = 10

    /** 已登录且同步成功：真实云端数据摘要（不写日志；不含任何凭证）。 */
    fun cloudJson(snapshot: XiaomiCloudSnapshot, fromCache: Boolean): String {
        val json = JSONObject()
        json.put("ok", true)
        json.put("available", true)
        json.put("source", "xiaomi_cloud")
        json.put("fromCache", fromCache)
        json.put("syncedAt", snapshot.syncedAt.toString())
        json.put("days", snapshot.days)
        json.put("sleepSessions", snapshot.sleepSessions.size)
        json.put("sleepNights", snapshot.sleepNights)
        snapshot.lastSleepText()?.let { json.put("lastSleep", it) }
        snapshot.stepsTotal?.let { json.put("stepsTotal", it) }
        if (snapshot.stepsDays > 0) json.put("stepsDays", snapshot.stepsDays)
        snapshot.avgHeartRateBpm?.let { json.put("avgHeartRateBpm", it) }
        snapshot.latestHeartRateBpm?.let { json.put("latestHeartRateBpm", it) }
        snapshot.latestHeartRateAt?.let { json.put("latestHeartRateAt", it.toString()) }
        // 逐晚明细（最近 ≤10 条，供云雀做逐晚分析；不含凭证/原始加密数据/未知字段）
        val sessions = JSONArray()
        snapshot.sleepSessions
            .sortedByDescending { it.start }
            .take(MAX_SUMMARY_SESSIONS)
            .forEach { session ->
                sessions.put(
                    JSONObject()
                        .put("start", session.start.toString())
                        .put("end", session.end.toString())
                        .put("startEpochSecond", session.startEpochSecond)
                        .put("endEpochSecond", session.endEpochSecond)
                        .put("durationMinutes", session.durationMinutes)
                        .put("deepMinutes", session.deepMinutes)
                        .put("lightMinutes", session.lightMinutes)
                        .put("remMinutes", session.remMinutes)
                        .put("awakeMinutes", session.awakeMinutes)
                        .put("isNap", session.isNap),
                )
            }
        json.put("sessions", sessions)
        val summary = runCatching { JSONObject(snapshot.rawSummaryJson) }.getOrNull()
        if (summary != null) json.put("summary", summary)
        return json.toString()
    }

    /** 已登录但同步失败：诚实降级（不编造数据）。 */
    fun degradedJson(reason: String?): String = JSONObject()
        .put("ok", false)
        .put("available", false)
        .put("reason", reason?.takeIf { it.isNotBlank() } ?: REASON_CLOUD_UNAVAILABLE)
        .toString()

    /** 已登录但云端不可用的旧降级 JSON（保留给历史调用方）。 */
    fun unavailableJson(): String = degradedJson(REASON_CLOUD_UNAVAILABLE)

    /** 未登录（连账号态都没有）。 */
    fun notLoggedInJson(): String = JSONObject()
        .put("ok", false)
        .put("available", false)
        .put("reason", REASON_NOT_LOGGED_IN)
        .toString()

    /**
     * 诊断状态（脱敏）：给 QA/设置页「登录状态」展示用，含 cookie 是否存在，
     * **不含 cookie 明文**；有缓存时补充云端摘要/同步时间。
     */
    fun statusJson(session: XiaomiSession, cloud: XiaomiCloudSnapshot? = null): String {
        val s = XiaomiSessionCodec.sanitize(session)
        val json = JSONObject()
            .put("loggedIn", s.loggedIn)
            .put("nickname", s.nickname)
            .put("hasAccountCookie", !s.accountCookie.isNullOrBlank())
            .put("hasHlthCookie", !s.hlthCookie.isNullOrBlank())
            .put("hasIMiCookie", !s.iMiCookie.isNullOrBlank())
            .put("savedAt", s.savedAt)
        if (cloud != null) {
            json.put("cloudAvailable", true)
            json.put("cloudSyncedAt", cloud.syncedAt.toString())
            json.put("cloudSleepNights", cloud.sleepNights)
            json.put("cloudSleepSessions", cloud.sleepSessions.size)
        } else {
            json.put("cloudAvailable", false)
            json.put("reason", REASON_CLOUD_UNAVAILABLE)
        }
        return json.toString()
    }
}
