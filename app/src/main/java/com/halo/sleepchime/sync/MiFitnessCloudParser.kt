package com.halo.sleepchime.sync

import com.halo.sleepchime.core.model.CloudSleepSession
import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * 小米健康云数据解析（纯逻辑，可用合成响应单测）。
 *
 * 数据来自 `get_fitness_data_by_time` 的 `result.data_list`，每条 item 的 `value` 是
 * JSON 字符串（见 `docs/research/xiaomi-cloud-samples/`，样本为合成数据）。
 *
 * **睡眠统计以聚合字段为权威**（独立复核 P0，见 `docs/research/v021-xiaomi-cloud-hardening.md`）：
 * `sleep_deep_duration/sleep_light_duration/sleep_awake_duration`（awake 兼容别名
 * `awake_duration`）优先；`items[].state` 映射已用 Lead 真实账号数据交叉验证：
 * **2=deep, 3=light, 4=rem, 5=awake；1/6 及其它 = unknown（不计入统计）**；
 * 且 `sum(items)` 与 `duration` 偏差 >10% 时丢弃阶段明细（只保留聚合值），
 * 避免把映射/数据问题放大到睡眠晚数/推荐/AI 主结论。
 *
 * 小睡判定：`is_nap` 字段优先；否则 `duration < 180min` 且本地开始时间在 10:00–20:00
 * 视为「小睡（推断）」。sleepNights 只数主睡眠（!isNap）。
 */
object MiFitnessCloudParser {

    const val NAP_MAX_MINUTES = 180

    /** 同一段睡眠的 start 容差（±10 分钟）。 */
    const val SLEEP_CLUSTER_START_TOLERANCE_SECONDS = 600L

    /** 两段睡眠重叠比例超过该值视为同一段。 */
    const val SLEEP_CLUSTER_OVERLAP_RATIO = 0.8

    /** 单条睡眠合理时长上限（16h，超过视为异常记录，质量排序降级）。 */
    const val MAX_SANE_SLEEP_MINUTES = 16 * 60

    data class StepsSummary(val total: Long?, val days: Int)

    data class HeartRateSummary(
        val averageBpm: Int?,
        val latestBpm: Int?,
        val latestAt: Instant?,
    )

    // ---------------------------------------------------------------- sleep

    /**
     * 解析 `data_list` 中的全部 sleep 记录并做**多记录去重**。
     *
     * 真实账号数据会出现同一晚多条重叠记录（多设备/分段上报，例如 start 均 04:34、
     * end 分别 08:38/09:14/09:53/10:05），直接计数会让 sleepNights 偏高、lastSleep 取错。
     * 去重规则见 [dedupeSleepSessions]；输出按 start 倒序（最新在前）。
     */
    fun parseSleepSessions(
        dataList: List<JSONObject>,
        zone: ZoneId = ZoneId.of(MiFitnessCloudProtocol.DEFAULT_ZONE_ID),
    ): List<CloudSleepSession> {
        val parsed = ArrayList<CloudSleepSession>(dataList.size)
        val exactSeen = HashSet<String>()
        for (item in dataList) {
            val session = parseSleepSession(item, zone) ?: continue
            val key = "${session.startEpochSecond}:${session.endEpochSecond}"
            if (exactSeen.add(key)) parsed.add(session)
        }
        return dedupeSleepSessions(parsed)
    }

    /**
     * 睡眠 session 去重（v0.2.3）：
     * 1. 按 start 聚类：start 相差 ≤ [SLEEP_CLUSTER_START_TOLERANCE_SECONDS] **或**
     *    重叠比例 > [SLEEP_CLUSTER_OVERLAP_RATIO] 视为同一段；
     * 2. 小睡与主睡眠不互相合并（isNap 必须一致）；
     * 3. 每组选「质量最好」一条：优先有阶段数据（deep+light+rem>0）→ 有 score →
     *    时长更长/阶段更全；纯聚合无阶段且时长异常（>16h/非正）的记录降级；
     * 4. 输出按 start 倒序（最新在前）；小睡保留（不同 start 不合并）。
     */
    fun dedupeSleepSessions(sessions: List<CloudSleepSession>): List<CloudSleepSession> {
        if (sessions.size <= 1) return sessions.sortedByDescending { it.start }
        val ordered = sessions.sortedWith(compareBy({ it.start }, { it.end }))
        val clusters = ArrayList<MutableList<CloudSleepSession>>()
        for (session in ordered) {
            val target = clusters.firstOrNull { cluster ->
                cluster.any { sameSleepSegment(it, session) }
            }
            if (target != null) target.add(session) else clusters.add(mutableListOf(session))
        }
        val best = ArrayList<CloudSleepSession>(clusters.size)
        for (cluster in clusters) {
            cluster.minWithOrNull(SLEEP_QUALITY_COMPARATOR)?.let { best.add(it) }
        }
        return best.sortedByDescending { it.start }
    }

    /**
     * 去重后最近一晚（非小睡中 **结束时间最新** 的一条）。
     * 注：`XiaomiCloudSnapshot.lastNight()`（core）按 start 选取；去重后每晚只剩一条，
     * 两者在跨晚场景一致，但本函数严格按 end 取，供 DND 误触发守卫等场景使用。
     */
    fun latestNonNapSession(sessions: List<CloudSleepSession>): CloudSleepSession? =
        sessions.filter { !it.isNap }.maxByOrNull { it.end }

    // ---------------------------------------------------------------- 去重辅助

    private fun sameSleepSegment(
        a: CloudSleepSession,
        b: CloudSleepSession,
    ): Boolean {
        if (a.isNap != b.isNap) return false
        val startDelta = kotlin.math.abs(a.startEpochSecond - b.startEpochSecond)
        if (startDelta <= SLEEP_CLUSTER_START_TOLERANCE_SECONDS) return true
        return overlapRatio(a, b) > SLEEP_CLUSTER_OVERLAP_RATIO
    }

    private fun overlapRatio(a: CloudSleepSession, b: CloudSleepSession): Double {
        val overlap = minOf(a.endEpochSecond, b.endEpochSecond) -
            maxOf(a.startEpochSecond, b.startEpochSecond)
        if (overlap <= 0L) return 0.0
        val minDuration = minOf(a.endEpochSecond - a.startEpochSecond, b.endEpochSecond - b.startEpochSecond)
        if (minDuration <= 0L) return 0.0
        return overlap.toDouble() / minDuration.toDouble()
    }

    /**
     * 组内质量排序（**最好在前**，配合 minWithOrNull 取最优）：
     * 阶段数据 > 正常时长聚合 > 异常时长；其次有 score、时长更长、阶段更多。
     */
    private val SLEEP_QUALITY_COMPARATOR: Comparator<CloudSleepSession> =
        compareByDescending<CloudSleepSession> { qualityTier(it) }
            .thenByDescending { it.score != null }
            .thenByDescending { it.durationMinutes }
            .thenByDescending { it.deepMinutes + it.lightMinutes + it.remMinutes }

    private fun qualityTier(session: CloudSleepSession): Int = when {
        session.deepMinutes + session.lightMinutes + session.remMinutes > 0 -> 3
        session.durationMinutes in 1..MAX_SANE_SLEEP_MINUTES -> 2
        else -> 1
    }

    /** 解析单条 sleep item；字段缺失/坏数据返回 null（不崩溃）。 */
    fun parseSleepSession(
        item: JSONObject,
        zone: ZoneId = ZoneId.of(MiFitnessCloudProtocol.DEFAULT_ZONE_ID),
    ): CloudSleepSession? {
        val value = itemValue(item) ?: return null
        val start = firstPositiveEpoch(
            value.optLong("bedtime", 0L),
            value.optLong("device_bedtime", 0L),
            value.optLong("bed_timestamp", 0L),
        ) ?: return null
        val end = firstPositiveEpoch(
            value.optLong("wake_up_time", 0L),
            value.optLong("device_wake_up_time", 0L),
            value.optLong("out_bed_timestamp", 0L),
            item.optLong("time", 0L),
        ) ?: return null
        if (end <= start) return null

        val fallbackDuration = ((end - start) / 60L).toInt()
        val duration = value.optInt("duration", fallbackDuration).takeIf { it > 0 } ?: fallbackDuration
        if (duration <= 0) return null
        // 时间戳 sanity：拒绝异常记录（远早/远晚于 2015-2100）
        if (start < MIN_SANE_EPOCH || end > MAX_SANE_EPOCH) return null

        // ---- 聚合字段（权威）
        val aggregateDeep = firstPositiveInt(
            value.optInt("sleep_deep_duration", 0),
            value.optInt("deep_duration", 0),
        )
        val aggregateLight = firstPositiveInt(
            value.optInt("sleep_light_duration", 0),
            value.optInt("light_duration", 0),
        )
        val aggregateAwake = firstPositiveInt(
            value.optInt("awake_duration", 0),
            value.optInt("sleep_awake_duration", 0),
        )

        // ---- 阶段明细（仅参考；映射不确定，unknown → light）
        var stageDeep = 0
        var stageLight = 0
        var stageAwake = 0
        var stageRem = 0
        var stagedMinutes = 0
        val stages = value.optJSONArray("items")
        if (stages != null) {
            for (index in 0 until stages.length()) {
                val stage = stages.optJSONObject(index) ?: continue
                val stageStart = stage.optLong("start_time", 0L)
                val stageEnd = stage.optLong("end_time", 0L)
                if (stageStart <= 0L || stageEnd <= stageStart) continue
                val minutes = ((stageEnd - stageStart) / 60L).toInt()
                if (minutes <= 0) continue
                when (stage.optInt("state", 0)) {
                    // 已用真实账号交叉验证的映射（见协议文档 §3.1）：
                    // 2=deep, 3=light, 4=rem, 5=awake；1/6 及其它 = unknown（不计入统计）
                    2 -> stageDeep += minutes
                    3 -> stageLight += minutes
                    4 -> stageRem += minutes
                    5 -> stageAwake += minutes
                    else -> Unit
                }
                stagedMinutes += minutes
            }
        }
        val stageDetailTrusted = stagedMinutes > 0 &&
            kotlin.math.abs(stagedMinutes - duration) <= (duration * 0.10).toInt().coerceAtLeast(1)

        // 有聚合字段就只用聚合（P0：stage 不参与权威统计）；否则若阶段明细可信则用阶段汇总兜底。
        val deep: Int
        val light: Int
        val awake: Int
        val rem: Int
        if (aggregateDeep + aggregateLight + aggregateAwake > 0) {
            deep = aggregateDeep
            light = aggregateLight
            awake = aggregateAwake
            rem = if (stageDetailTrusted) stageRem else 0
        } else if (stageDetailTrusted) {
            deep = stageDeep
            light = stageLight
            awake = stageAwake
            rem = stageRem
        } else {
            deep = 0
            light = 0
            awake = 0
            rem = 0
        }

        val isNap = value.optBoolean("is_nap", false) || run {
            if (value.has("is_nap")) false else isProbableNap(start, duration, zone)
        }

        return CloudSleepSession(
            start = Instant.ofEpochSecond(start),
            end = Instant.ofEpochSecond(end),
            durationMinutes = duration,
            deepMinutes = deep.coerceAtLeast(0),
            lightMinutes = light.coerceAtLeast(0),
            awakeMinutes = awake.coerceAtLeast(0),
            remMinutes = rem.coerceAtLeast(0),
            isNap = isNap,
        )
    }

    /** 小睡启发式：时长 < 180min 且本地开始时间在 10:00–20:00（标注为「推断」由 UI 处理）。 */
    fun isProbableNap(startEpochSecond: Long, durationMinutes: Int, zone: ZoneId): Boolean {
        if (durationMinutes <= 0 || durationMinutes >= NAP_MAX_MINUTES) return false
        val hour = Instant.ofEpochSecond(startEpochSecond).atZone(zone).hour
        return hour in NAP_START_HOUR_RANGE
    }

    // ---------------------------------------------------------------- steps / heart_rate

    /**
     * 聚合步数：总步数 + 有数据的天数（按 [zone] 日界）。
     *
     * 去重（P1）：同一本地分钟可能被双设备重复上报，按分钟取**较大值**再累加；
     * 空数据返回 (null, 0)。
     */
    fun summarizeSteps(
        dataList: List<JSONObject>,
        zone: ZoneId = ZoneId.of(MiFitnessCloudProtocol.DEFAULT_ZONE_ID),
    ): StepsSummary {
        val perMinute = HashMap<Long, Long>()
        val days = HashSet<String>()
        for (item in dataList) {
            val value = itemValue(item) ?: continue
            val steps = value.optLong("steps", 0L)
            if (steps <= 0L) continue
            val timestamp = value.optLong("time", 0L).takeIf { it > 0L } ?: item.optLong("time", 0L)
            if (timestamp <= 0L) continue
            val minute = timestamp / 60L
            val previous = perMinute[minute]
            if (previous == null || steps > previous) perMinute[minute] = steps
            days.add(Instant.ofEpochSecond(timestamp).atZone(zone).toLocalDate().toString())
        }
        if (perMinute.isEmpty()) return StepsSummary(total = null, days = 0)
        return StepsSummary(total = perMinute.values.sum(), days = days.size)
    }

    /** 聚合心率：平均 bpm + 最新 bpm/时间。空数据返回全 null。 */
    fun summarizeHeartRate(dataList: List<JSONObject>): HeartRateSummary {
        var count = 0
        var sum = 0L
        var latestBpm: Int? = null
        var latestAt: Instant? = null
        for (item in dataList) {
            val value = itemValue(item) ?: continue
            val bpm = value.optInt("bpm", 0)
            if (bpm <= 0) continue
            count++
            sum += bpm
            val timestamp = value.optLong("time", 0L).takeIf { it > 0L } ?: item.optLong("time", 0L)
            if (timestamp > 0L && (latestAt == null || timestamp > latestAt.epochSecond)) {
                latestAt = Instant.ofEpochSecond(timestamp)
                latestBpm = bpm
            }
        }
        val average = if (count > 0) (sum.toDouble() / count).roundToInt() else null
        return HeartRateSummary(averageBpm = average, latestBpm = latestBpm, latestAt = latestAt)
    }

    // ---------------------------------------------------------------- 快照

    /** 由已解析数据组装 [XiaomiCloudSnapshot]（含给 AI 的稳定摘要 JSON）。 */
    fun buildSnapshot(
        syncedAt: Instant,
        days: Int,
        sleepSessions: List<CloudSleepSession>,
        steps: StepsSummary,
        heartRate: HeartRateSummary,
        zone: ZoneId = ZoneId.of(MiFitnessCloudProtocol.DEFAULT_ZONE_ID),
    ): XiaomiCloudSnapshot {
        val base = XiaomiCloudSnapshot(
            syncedAt = syncedAt,
            days = days,
            sleepSessions = sleepSessions,
            stepsTotal = steps.total,
            stepsDays = steps.days,
            avgHeartRateBpm = heartRate.averageBpm,
            latestHeartRateBpm = heartRate.latestBpm,
            latestHeartRateAt = heartRate.latestAt,
            rawSummaryJson = "{}",
        )
        return base.copy(rawSummaryJson = buildSummaryJson(base, zone))
    }

    /**
     * 给云雀 AI 的稳定摘要 JSON（无 cookie/token，字段稳定便于上下文缓存）。
     * 示例：`{"source":"xiaomi_cloud","sleepNights":7,"lastSleep":"00:12–07:31 · 7h19m",...}`
     */
    fun buildSummaryJson(
        snapshot: XiaomiCloudSnapshot,
        zone: ZoneId = ZoneId.of(MiFitnessCloudProtocol.DEFAULT_ZONE_ID),
    ): String {
        val json = JSONObject()
        json.put("source", "xiaomi_cloud")
        json.put("syncedAt", snapshot.syncedAt.toString())
        json.put("days", snapshot.days)
        json.put("sleepSessions", snapshot.sleepSessions.size)
        json.put("sleepNights", snapshot.sleepNights)
        snapshot.lastSleepText(zone)?.let { json.put("lastSleep", it) }
        snapshot.stepsTotal?.let { json.put("stepsTotal", it) }
        if (snapshot.stepsDays > 0) json.put("stepsDays", snapshot.stepsDays)
        snapshot.avgHeartRateBpm?.let { json.put("avgHeartRateBpm", it) }
        snapshot.latestHeartRateBpm?.let { json.put("latestHeartRateBpm", it) }
        snapshot.latestHeartRateAt?.let { json.put("latestHeartRateAt", it.toString()) }
        return json.toString()
    }

    // ---------------------------------------------------------------- 辅助

    /** 时间戳合理区间（2015-01-01 ~ 2100-01-01），过滤明显异常记录。 */
    private const val MIN_SANE_EPOCH = 1_420_070_400L
    private const val MAX_SANE_EPOCH = 4_102_444_800L

    /** 小睡启发式开始小时范围（本地时间，含端点）。 */
    private val NAP_START_HOUR_RANGE = 10..20

    private fun firstPositiveEpoch(vararg candidates: Long): Long? =
        candidates.firstOrNull { it > 0L }

    private fun firstPositiveInt(vararg candidates: Int): Int =
        candidates.firstOrNull { it > 0 } ?: 0

    private fun itemValue(item: JSONObject): JSONObject? {
        val raw = item.optString("value", "").trim()
        if (raw.isEmpty()) return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    @Suppress("unused")
    private fun JSONArray.toJsonObjects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
}
