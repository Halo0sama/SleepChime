package com.halo.sleepchime.sync

import com.halo.sleepchime.core.model.CloudSleepSession
import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 云端数据解析测试：使用 `docs/research/xiaomi-cloud-samples/` 的**合成样本**
 * （直接内嵌为常量，避免测试依赖仓库相对路径）。
 *
 * 语义依据（真实账号交叉验证）：统计以聚合字段为权威；items.state 映射
 * 2=deep/3=light/4=rem/5=awake，1/6=unknown 不计入；小睡用启发式。
 */
class MiFitnessCloudParserTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    // 合成睡眠样本：1 条主睡（450 分钟）+ 1 条小睡（50 分钟）；主睡聚合与 items 之和偏差 >10%
    private val sleepResponse = """
        {"code":0,"message":"ok","result":{"data_list":[
          {"key":"sleep","sid":"synthetic","time":1792354800,"update_time":1792354800,
           "value":"{\"awake_count\":3,\"bedtime\":1792260000,\"device_bedtime\":1792260060,\"device_wake_up_time\":1792287000,\"duration\":450,\"is_uncomplete\":false,\"items\":[{\"start_time\":1792260000,\"end_time\":1792265400,\"state\":2},{\"start_time\":1792265400,\"end_time\":1792269000,\"state\":1},{\"start_time\":1792269000,\"end_time\":1792272600,\"state\":5},{\"start_time\":1792272600,\"end_time\":1792278300,\"state\":2},{\"start_time\":1792278300,\"end_time\":1792280400,\"state\":4},{\"start_time\":1792280400,\"end_time\":1792284000,\"state\":2}],\"sleep_awake_duration\":25,\"sleep_deep_duration\":100,\"sleep_light_duration\":250,\"timezone\":\"Asia/Shanghai\",\"wake_up_time\":1792287000}",
           "zone_name":"Asia/Shanghai","zone_offset":28800},
          {"key":"sleep","sid":"synthetic","time":1792354800,"update_time":1792354800,
           "value":"{\"awake_count\":0,\"bedtime\":1792316400,\"device_bedtime\":1792316400,\"device_wake_up_time\":1792319400,\"duration\":50,\"is_uncomplete\":false,\"items\":[{\"start_time\":1792316400,\"end_time\":1792319400,\"state\":2}],\"sleep_awake_duration\":0,\"sleep_deep_duration\":0,\"sleep_light_duration\":50,\"timezone\":\"Asia/Shanghai\",\"wake_up_time\":1792319400}",
           "zone_name":"Asia/Shanghai","zone_offset":28800}
        ],"has_more":false}}
    """.trimIndent()

    private val stepsResponse = """
        {"code":0,"message":"ok","result":{"data_list":[
          {"key":"steps","sid":"synthetic","time":1792300000,"update_time":1792354800,
           "value":"{\"calories\":120,\"distance\":1800,\"steps\":2600,\"time\":1792300000}","zone_name":"Asia/Shanghai","zone_offset":28800},
          {"key":"steps","sid":"synthetic","time":1792310000,"update_time":1792354800,
           "value":"{\"calories\":90,\"distance\":1200,\"steps\":1800,\"time\":1792310000}","zone_name":"Asia/Shanghai","zone_offset":28800}
        ],"has_more":false}}
    """.trimIndent()

    private val heartRateResponse = """
        {"code":0,"message":"ok","result":{"data_list":[
          {"key":"heart_rate","sid":"synthetic","time":1792350000,"update_time":1792354800,
           "value":"{\"bpm\":58,\"time\":1792350000,\"type\":0}","zone_name":"Asia/Shanghai","zone_offset":28800},
          {"key":"heart_rate","sid":"synthetic","time":1792340000,"update_time":1792354800,
           "value":"{\"bpm\":72,\"time\":1792340000,\"type\":1}","zone_name":"Asia/Shanghai","zone_offset":28800}
        ],"has_more":false}}
    """.trimIndent()

    private fun dataList(response: String): List<JSONObject> {
        val array = JSONObject(response).getJSONObject("result").getJSONArray("data_list")
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    private fun sleepItem(value: JSONObject): JSONObject =
        JSONObject().put("key", "sleep").put("value", value.toString())

    // ---------------------------------------------------------------- sleep

    @Test
    fun `解析睡眠样本：两条会话且小睡正确识别`() {
        val sessions = MiFitnessCloudParser.parseSleepSessions(dataList(sleepResponse), zone)
        assertEquals(2, sessions.size)

        val night = sessions.first { !it.isNap }
        assertEquals(Instant.ofEpochSecond(1792260000L), night.start)
        assertEquals(Instant.ofEpochSecond(1792287000L), night.end)
        assertEquals(450, night.durationMinutes)

        val nap = sessions.first { it.isNap }
        assertEquals(50, nap.durationMinutes)
        assertTrue(nap.isNap) // 17:40 开始、50 分钟 → 小睡（推断）
    }

    @Test
    fun `睡眠阶段以聚合字段为权威 stage 明细偏差大时丢弃`() {
        // 独立复核 P0：样本 duration=450，items 之和仅 400（偏差 >10%）→ 丢弃 stage 明细，
        // 只保留聚合字段（deep=100 / light=250 / awake=25，rem 无聚合字段 → 0）。
        val night = MiFitnessCloudParser.parseSleepSessions(dataList(sleepResponse), zone).first { !it.isNap }
        assertEquals(100, night.deepMinutes)
        assertEquals(250, night.lightMinutes)
        assertEquals(25, night.awakeMinutes)
        assertEquals(0, night.remMinutes)
    }

    @Test
    fun `无聚合字段且阶段明细自洽时按已验证映射兜底`() {
        val items = JSONArray()
            .put(JSONObject().put("start_time", 1792260000L).put("end_time", 1792261800L).put("state", 2)) // 30 deep
            .put(JSONObject().put("start_time", 1792261800L).put("end_time", 1792263000L).put("state", 3)) // 20 light
            .put(JSONObject().put("start_time", 1792263000L).put("end_time", 1792264200L).put("state", 4)) // 20 rem
            .put(JSONObject().put("start_time", 1792264200L).put("end_time", 1792265400L).put("state", 5)) // 20 awake
            .put(JSONObject().put("start_time", 1792265400L).put("end_time", 1792265700L).put("state", 6)) // 5 unknown
            .put(JSONObject().put("start_time", 1792265700L).put("end_time", 1792266000L).put("state", 1)) // 5 unknown
        val value = JSONObject()
            .put("bedtime", 1792260000L)
            .put("wake_up_time", 1792266000L)
            .put("duration", 100)
            .put("items", items)
        val session = MiFitnessCloudParser.parseSleepSession(sleepItem(value))!!
        assertEquals(30, session.deepMinutes)
        assertEquals(20, session.lightMinutes)
        assertEquals(20, session.remMinutes)
        assertEquals(20, session.awakeMinutes)
    }

    @Test
    fun `is_nap 字段优先于启发式`() {
        // 02:00 开始、450 分钟：启发式不是小睡，但显式 is_nap=true 时以小睡为准
        val value = JSONObject()
            .put("bedtime", 1792260000L)
            .put("wake_up_time", 1792287000L)
            .put("duration", 450)
            .put("is_nap", true)
        assertTrue(MiFitnessCloudParser.parseSleepSession(sleepItem(value))!!.isNap)
    }

    @Test
    fun `小睡启发式 时长小于 180 且开始于 10 点到 20 点`() {
        assertTrue(MiFitnessCloudParser.isProbableNap(1792316400L, 50, zone)) // 17:40 开始
        assertFalse(MiFitnessCloudParser.isProbableNap(1792260000L, 450, zone)) // 02:00 主睡
        assertFalse(MiFitnessCloudParser.isProbableNap(1792260000L, 50, zone)) // 凌晨短睡不标小睡
    }

    @Test
    fun `sleep 字段 fallback 链与 awake 别名`() {
        val value = JSONObject()
            .put("bed_timestamp", 1792260000L)
            .put("out_bed_timestamp", 1792287000L)
            .put("awake_duration", 25)
            .put("sleep_deep_duration", 100)
            .put("sleep_light_duration", 250)
        val session = MiFitnessCloudParser.parseSleepSession(sleepItem(value))!!
        assertEquals(Instant.ofEpochSecond(1792260000L), session.start)
        assertEquals(Instant.ofEpochSecond(1792287000L), session.end)
        assertEquals(25, session.awakeMinutes)
    }

    @Test
    fun `坏睡眠数据被忽略`() {
        val items = listOf(
            JSONObject().put("key", "sleep").put("value", "not-json"),
            JSONObject().put("key", "sleep").put("value", """{"bedtime":0,"wake_up_time":0}"""),
            JSONObject().put("key", "sleep"),
            JSONObject().put("key", "sleep").put("value", """{"bedtime":1792260000,"wake_up_time":1792260000}"""),
        )
        assertTrue(MiFitnessCloudParser.parseSleepSessions(items, zone).isEmpty())
    }

    // ---------------------------------------------------------------- steps / hr

    @Test
    fun `步数聚合为总量与天数`() {
        val summary = MiFitnessCloudParser.summarizeSteps(dataList(stepsResponse), zone)
        assertEquals(4400L, summary.total)
        val expectedDays = listOf(1792300000L, 1792310000L)
            .map { Instant.ofEpochSecond(it).atZone(zone).toLocalDate() }
            .distinct().size
        assertEquals(expectedDays, summary.days)
    }

    @Test
    fun `步数同一分钟去重取较大值 防双设备重复`() {
        val items = listOf(
            JSONObject().put("key", "steps").put("time", 1792300000L)
                .put("value", JSONObject().put("steps", 100).put("time", 1792300000L).toString()),
            JSONObject().put("key", "steps").put("time", 1792300000L)
                .put("value", JSONObject().put("steps", 150).put("time", 1792300000L).toString()),
            JSONObject().put("key", "steps").put("time", 1792300060L)
                .put("value", JSONObject().put("steps", 50).put("time", 1792300060L).toString()),
        )
        val summary = MiFitnessCloudParser.summarizeSteps(items, zone)
        assertEquals(200L, summary.total) // 150 + 50（同一分钟 100 被 150 覆盖）
    }

    @Test
    fun `心率聚合为平均值与最新值`() {
        val summary = MiFitnessCloudParser.summarizeHeartRate(dataList(heartRateResponse))
        assertEquals(65, summary.averageBpm)
        assertEquals(58, summary.latestBpm)
        assertEquals(Instant.ofEpochSecond(1792350000L), summary.latestAt)
    }

    @Test
    fun `空数据返回空摘要`() {
        val steps = MiFitnessCloudParser.summarizeSteps(emptyList(), zone)
        assertNull(steps.total)
        assertEquals(0, steps.days)
        val hr = MiFitnessCloudParser.summarizeHeartRate(emptyList())
        assertNull(hr.averageBpm)
        assertNull(hr.latestBpm)
        assertNull(hr.latestAt)
        assertTrue(MiFitnessCloudParser.parseSleepSessions(emptyList(), zone).isEmpty())
    }

    // ---------------------------------------------------------------- 快照

    @Test
    fun `构建快照：睡眠晚数 最近一晚摘要与摘要 JSON`() {
        val syncedAt = Instant.parse("2026-10-19T07:00:00Z")
        val snapshot = MiFitnessCloudParser.buildSnapshot(
            syncedAt = syncedAt,
            days = 7,
            sleepSessions = MiFitnessCloudParser.parseSleepSessions(dataList(sleepResponse), zone),
            steps = MiFitnessCloudParser.summarizeSteps(dataList(stepsResponse), zone),
            heartRate = MiFitnessCloudParser.summarizeHeartRate(dataList(heartRateResponse)),
            zone = zone,
        )
        assertEquals(syncedAt, snapshot.syncedAt)
        assertEquals(2, snapshot.sleepSessions.size)
        assertEquals(1, snapshot.sleepNights) // 小睡不计入晚数
        assertNotNull(snapshot.lastNight(zone))
        val lastText = snapshot.lastSleepText(zone)
        assertNotNull(lastText)
        assertTrue(Regex("""^\d{2}:\d{2}–\d{2}:\d{2} · \d+h(\d+m)?$""").matches(lastText!!))
        assertEquals(4400L, snapshot.stepsTotal)
        assertEquals(65, snapshot.avgHeartRateBpm)
        assertEquals(58, snapshot.latestHeartRateBpm)

        val summary = JSONObject(snapshot.rawSummaryJson)
        assertEquals("xiaomi_cloud", summary.getString("source"))
        assertEquals(1, summary.getInt("sleepNights"))
        assertEquals(2, summary.getInt("sleepSessions"))
        assertEquals(4400L, summary.getLong("stepsTotal"))
        assertEquals(65, summary.getInt("avgHeartRateBpm"))
        assertTrue(summary.has("lastSleep"))
        // 摘要不得包含任何凭证字段
        assertFalse(snapshot.rawSummaryJson.contains("passToken"))
        assertFalse(snapshot.rawSummaryJson.contains("ssecurity"))
        assertFalse(snapshot.rawSummaryJson.contains("cookie", ignoreCase = true))
    }

    @Test
    fun `快照会话列表按开始时间倒序`() {
        val sessions = MiFitnessCloudParser.parseSleepSessions(dataList(sleepResponse), zone)
        assertEquals(sessions.sortedByDescending { it.start }, sessions)
    }

    // ---------------------------------------------------------------- 多记录去重（v0.2.3）

    private fun session(
        startEpoch: Long,
        endEpoch: Long,
        isNap: Boolean = false,
        deep: Int = 0,
        light: Int = 0,
        rem: Int = 0,
        awake: Int = 0,
        score: Int? = null,
    ): CloudSleepSession = CloudSleepSession(
        start = Instant.ofEpochSecond(startEpoch),
        end = Instant.ofEpochSecond(endEpoch),
        durationMinutes = ((endEpoch - startEpoch) / 60L).toInt(),
        deepMinutes = deep,
        lightMinutes = light,
        remMinutes = rem,
        awakeMinutes = awake,
        isNap = isNap,
        score = score,
    )

    @Test
    fun `同 start 多 end 只留一条且选有阶段数据的记录`() {
        // 真机数据形态：start 均 04:34，end 分别 08:38/09:14/09:53/10:05；
        // 有阶段数据的记录 end 恰是 08:38（最短），也应胜出。
        val base = 1792260000L
        val sessions = listOf(
            session(base, base + 4 * 3600L, deep = 0, light = 0, rem = 0, awake = 0), // 08:00 纯聚合
            session(base, base + 4 * 3600L + 38 * 60L, deep = 100, light = 150, rem = 60, awake = 25), // 08:38 staged
            session(base, base + 5 * 3600L + 14 * 60L), // 09:14 纯聚合
            session(base, base + 5 * 3600L + 53 * 60L), // 09:53 纯聚合
            session(base, base + 6 * 3600L + 5 * 60L), // 10:05 纯聚合
        )
        val deduped = MiFitnessCloudParser.dedupeSleepSessions(sessions)
        assertEquals(1, deduped.size)
        val kept = deduped[0]
        assertEquals(Instant.ofEpochSecond(base + 4 * 3600L + 38 * 60L), kept.end)
        assertTrue(kept.deepMinutes + kept.lightMinutes + kept.remMinutes > 0)
    }

    @Test
    fun `start 相差远但重叠超过 80 的 session 合并`() {
        val base = 1792260000L
        val long = session(base, base + 8 * 3600L) // 00:00-08:00
        val shifted = session(base + 20 * 60L, base + 8 * 3600L) // 00:20-08:00（start 差 20min，重叠 100%）
        val deduped = MiFitnessCloudParser.dedupeSleepSessions(listOf(long, shifted))
        assertEquals(1, deduped.size)
        assertEquals(long.end, deduped[0].end) // 时长更长者胜出
    }

    @Test
    fun `不同晚的 session 不合并`() {
        val base = 1792260000L
        val night1 = session(base, base + 8 * 3600L)
        val night2 = session(base + 86_400L, base + 86_400L + 8 * 3600L)
        assertEquals(2, MiFitnessCloudParser.dedupeSleepSessions(listOf(night1, night2)).size)
    }

    @Test
    fun `小睡与主睡眠不互相合并 小睡之间可去重`() {
        val base = 1792260000L
        val night = session(base, base + 5 * 3600L) // 300min 主睡
        val nap = session(base + 5 * 3600L, base + 5 * 3600L + 50 * 60L, isNap = true)
        val napDuplicate = session(base + 5 * 3600L + 3 * 60L, base + 5 * 3600L + 53 * 60L, isNap = true)
        val deduped = MiFitnessCloudParser.dedupeSleepSessions(listOf(night, nap, napDuplicate))
        assertEquals(2, deduped.size) // 主睡 1 + 小睡 1
        assertEquals(1, deduped.count { it.isNap })
        assertEquals(1, deduped.count { !it.isNap })
    }

    @Test
    fun `输出按 start 倒序`() {
        val base = 1792260000L
        val older = session(base, base + 8 * 3600L)
        val newer = session(base + 86_400L, base + 86_400L + 8 * 3600L)
        val deduped = MiFitnessCloudParser.dedupeSleepSessions(listOf(older, newer))
        assertEquals(newer.start, deduped.first().start)
    }

    @Test
    fun `sleepNights 统计去重后主睡眠组数`() {
        // 3 个夜晚 × 2 条重叠记录 + 1 条小睡 → 去重后 4 条会话、sleepNights=3
        val base = 1792260000L
        val items = mutableListOf<JSONObject>()
        for (night in 0 until 3) {
            val start = base + night * 86_400L
            val duration = 450
            // 带阶段数据的记录
            val stagedValue = JSONObject()
                .put("bedtime", start)
                .put("wake_up_time", start + duration * 60L)
                .put("duration", duration)
                .put("sleep_deep_duration", 100)
                .put("sleep_light_duration", 250)
                .put("sleep_awake_duration", 25)
            items.add(JSONObject().put("key", "sleep").put("value", stagedValue.toString()))
            // 纯聚合、end 更晚的重复记录
            val aggregateValue = JSONObject()
                .put("bedtime", start)
                .put("wake_up_time", start + (duration + 40) * 60L)
                .put("duration", duration + 40)
            items.add(JSONObject().put("key", "sleep").put("value", aggregateValue.toString()))
        }
        items.add(
            JSONObject().put("key", "sleep").put(
                "value",
                JSONObject()
                    .put("bedtime", base + 86_400L + 15 * 3600L)
                    .put("wake_up_time", base + 86_400L + 15 * 3600L + 50 * 60L)
                    .put("duration", 50)
                    .toString(),
            ),
        )
        val sessions = MiFitnessCloudParser.parseSleepSessions(items, zone)
        assertEquals(4, sessions.size)
        val snapshot = MiFitnessCloudParser.buildSnapshot(
            syncedAt = Instant.parse("2026-10-19T07:00:00Z"),
            days = 7,
            sleepSessions = sessions,
            steps = MiFitnessCloudParser.StepsSummary(null, 0),
            heartRate = MiFitnessCloudParser.HeartRateSummary(null, null, null),
            zone = zone,
        )
        assertEquals(3, snapshot.sleepNights)
    }

    @Test
    fun `lastSleep 取非小睡中结束时间最新的一条`() {
        val base = 1792260000L
        val earlierEnd = session(base, base + 8 * 3600L) // end 08:00
        val laterEnd = session(base - 86_400L + 2 * 3600L, base + 8 * 3600L + 38 * 60L) // 前一日开始但 end 08:38
        val nap = session(base + 5 * 3600L, base + 5 * 3600L + 50 * 60L, isNap = true)
        val latest = MiFitnessCloudParser.latestNonNapSession(listOf(earlierEnd, laterEnd, nap))
        assertNotNull(latest)
        assertEquals(laterEnd.end, latest!!.end)
        assertFalse(latest.isNap)
    }

    @Test
    fun `模型 lastSleepText 使用给定时区`() {
        val session = CloudSleepSession(
            start = Instant.ofEpochSecond(1792260000L),
            end = Instant.ofEpochSecond(1792260000L + 7 * 3600 + 19 * 60),
            durationMinutes = 439,
        )
        val snapshot = XiaomiCloudSnapshot(syncedAt = Instant.EPOCH, sleepSessions = listOf(session))
        val fmt = DateTimeFormatter.ofPattern("HH:mm")
        val expectedStart = session.start.atZone(zone).format(fmt)
        val expectedEnd = session.end.atZone(zone).format(fmt)
        assertTrue(snapshot.lastSleepText(zone)!!.startsWith("$expectedStart–$expectedEnd · 7h19m"))
    }
}
