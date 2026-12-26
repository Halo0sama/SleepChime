package com.halo.sleepchime.sync

import com.halo.sleepchime.core.model.CloudSleepSession
import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * XiaomiHealthGatewayImpl 测试：账号态 / syncCloud 缓存 / fetchHealthSummary 真实数据与降级 /
 * 退出清除 / 脱敏诊断。网络客户端用假实现，不触网、不含真实凭证。
 */
class XiaomiHealthGatewayTest {

    private val nowMillis = 1_792_354_800_000L

    private class FakeSessionSource(var session: XiaomiSession = XiaomiSession.EMPTY) : XiaomiSessionSource {
        var clearCount = 0
            private set
        var saveCount = 0
            private set

        override fun load(): XiaomiSession = session

        override fun clear() {
            clearCount++
            session = XiaomiSession.EMPTY
        }

        override fun save(session: XiaomiSession): Boolean {
            saveCount++
            this.session = session
            return true
        }
    }

    private class FakeCache : XiaomiCloudCacheSource {
        var snapshot: XiaomiCloudSnapshot? = null
        var clearCount = 0
            private set

        override fun load(): XiaomiCloudSnapshot? = snapshot

        override fun save(snapshot: XiaomiCloudSnapshot) {
            this.snapshot = snapshot
        }

        override fun clear() {
            clearCount++
            snapshot = null
        }
    }

    private class FakeClient(var result: MiFitnessCloudSyncResult) : XiaomiCloudClient {
        var callCount = 0
            private set

        override suspend fun sync(days: Int): MiFitnessCloudSyncResult {
            callCount++
            return result
        }
    }

    private val loggedIn = XiaomiSession(
        loggedIn = true,
        accountCookie = "serviceToken=FAKE-SERVICE-TOKEN; userId=1234567; passToken=FAKE-PASS-TOKEN",
        nickname = "小米测试用户",
        savedAt = 1_792_354_800_000L,
    )

    private fun snapshot(syncedAtMillis: Long): XiaomiCloudSnapshot = XiaomiCloudSnapshot(
        syncedAt = Instant.ofEpochMilli(syncedAtMillis),
        days = 7,
        sleepSessions = listOf(
            CloudSleepSession(
                start = Instant.ofEpochSecond(1_792_260_000L),
                end = Instant.ofEpochSecond(1_792_287_000L),
                durationMinutes = 450,
            ),
        ),
        stepsTotal = 4400,
        stepsDays = 1,
        avgHeartRateBpm = 65,
        latestHeartRateBpm = 58,
        latestHeartRateAt = Instant.ofEpochSecond(1_792_350_000L),
        rawSummaryJson = "{\"source\":\"xiaomi_cloud\"}",
    )

    private fun snapshotWithSessions(count: Int): XiaomiCloudSnapshot {
        val base = Instant.ofEpochSecond(1_792_260_000L)
        val sessions = (0 until count).map { index ->
            CloudSleepSession(
                start = base.plusSeconds(index * 86_400L),
                end = base.plusSeconds(index * 86_400L + 450 * 60L),
                durationMinutes = 450,
                deepMinutes = 100,
                lightMinutes = 250,
                remMinutes = 75,
                awakeMinutes = 25,
                isNap = index % 2 == 1,
            )
        }
        return XiaomiCloudSnapshot(
            syncedAt = Instant.ofEpochMilli(nowMillis),
            days = 7,
            sleepSessions = sessions,
        )
    }

    private fun gateway(
        store: FakeSessionSource = FakeSessionSource(loggedIn),
        cache: FakeCache = FakeCache(),
        client: FakeClient = FakeClient(MiFitnessCloudSyncResult.Failure("网络异常")),
    ): XiaomiHealthGatewayImpl = XiaomiHealthGatewayImpl(store, cache, { nowMillis }, client)

    // ---------------------------------------------------------------- 账号态

    @Test
    fun `isLoggedIn 与 nickname 同步读取会话`() {
        val gateway = gateway()
        assertTrue(gateway.isLoggedIn())
        assertEquals("小米测试用户", gateway.nickname())
    }

    @Test
    fun `未登录时 cachedCloudSnapshot 返回 null`() {
        val cache = FakeCache().apply { snapshot = snapshot(nowMillis) }
        val gateway = gateway(store = FakeSessionSource(XiaomiSession.EMPTY), cache = cache)
        assertNull(gateway.cachedCloudSnapshot())
    }

    @Test
    fun `logout 清除会话与云端缓存`() {
        val store = FakeSessionSource(loggedIn)
        val cache = FakeCache().apply { snapshot = snapshot(nowMillis) }
        val gateway = gateway(store = store, cache = cache)
        gateway.logout()
        assertEquals(1, store.clearCount)
        assertEquals(1, cache.clearCount)
        assertNull(gateway.cachedCloudSnapshot())
        assertNull(gateway.lastCloudError())
    }

    // ---------------------------------------------------------------- syncCloud

    @Test
    fun `syncCloud 成功写缓存并清空错误`() = runBlocking {
        val cache = FakeCache()
        val fresh = snapshot(nowMillis - 60_000)
        val client = FakeClient(MiFitnessCloudSyncResult.Success(fresh))
        val gateway = gateway(cache = cache, client = client)

        val result = gateway.syncCloud(7, force = false)
        assertEquals(fresh, result)
        assertTrue(client.callCount == 1)
        assertEquals(fresh, cache.snapshot)
        assertNull(gateway.lastCloudError())
    }

    @Test
    fun `syncCloud 失败设置脱敏错误并保留旧缓存`() = runBlocking {
        val old = snapshot(nowMillis - 3_600_000)
        val cache = FakeCache().apply { snapshot = old }
        val client = FakeClient(
            MiFitnessCloudSyncResult.Failure("小米健康云暂时不可用（HTTP 503）", authExpired = true),
        )
        val gateway = gateway(cache = cache, client = client)

        assertNull(gateway.syncCloud(7, force = false))
        assertEquals("小米健康云暂时不可用（HTTP 503）", gateway.lastCloudError())
        assertEquals(old, cache.snapshot) // 失败不清缓存
    }

    @Test
    fun `未登录时 syncCloud 不触网`() = runBlocking {
        val client = FakeClient(MiFitnessCloudSyncResult.Success(snapshot(nowMillis)))
        val gateway = gateway(store = FakeSessionSource(XiaomiSession.EMPTY), client = client)
        assertNull(gateway.syncCloud(7, force = false))
        assertEquals(0, client.callCount)
        assertEquals(MiFitnessCloudClient.REASON_NOT_LOGGED_IN, gateway.lastCloudError())
    }

    @Test
    fun `force=false 且缓存新鲜时 syncCloud 直接返回缓存不触网`() = runBlocking {
        val fresh = snapshot(nowMillis - 5 * 60_000)
        val cache = FakeCache().apply { snapshot = fresh }
        val client = FakeClient(MiFitnessCloudSyncResult.Failure("should-not-be-called"))
        val gateway = gateway(cache = cache, client = client)

        val result = gateway.syncCloud(7, force = false)
        assertEquals(fresh, result)
        assertEquals(0, client.callCount)
        assertNull(gateway.lastCloudError())
    }

    @Test
    fun `force=true 绕过缓存新鲜度强制网络同步`() = runBlocking {
        val fresh = snapshot(nowMillis - 5 * 60_000)
        val cache = FakeCache().apply { snapshot = fresh }
        val newer = snapshot(nowMillis)
        val client = FakeClient(MiFitnessCloudSyncResult.Success(newer))
        val gateway = gateway(cache = cache, client = client)

        val result = gateway.syncCloud(7, force = true)
        assertEquals(newer, result)
        assertEquals(1, client.callCount)
        assertEquals(newer, cache.snapshot) // 缓存被刷新
    }

    @Test
    fun `force=true 同步失败时保留旧缓存并写 lastCloudError`() = runBlocking {
        val fresh = snapshot(nowMillis - 5 * 60_000)
        val cache = FakeCache().apply { snapshot = fresh }
        val client = FakeClient(MiFitnessCloudSyncResult.Failure("云端健康同步超时，请稍后重试"))
        val gateway = gateway(cache = cache, client = client)

        assertNull(gateway.syncCloud(7, force = true))
        assertEquals(1, client.callCount)
        assertEquals(fresh, cache.snapshot) // 失败不删旧缓存
        assertEquals("云端健康同步超时，请稍后重试", gateway.lastCloudError())
    }

    // ---------------------------------------------------------------- fetchHealthSummary

    @Test
    fun `未登录返回 notLoggedIn`() = runBlocking {
        val gateway = gateway(store = FakeSessionSource(XiaomiSession.EMPTY))
        val json = JSONObject(gateway.fetchHealthSummary(7))
        assertFalse(json.getBoolean("ok"))
        assertFalse(json.getBoolean("available"))
        assertEquals(XiaomiHealthSummary.REASON_NOT_LOGGED_IN, json.getString("reason"))
    }

    @Test
    fun `缓存新鲜时直接返回真实数据且不触网`() = runBlocking {
        val fresh = snapshot(nowMillis - 5 * 60_000)
        val cache = FakeCache().apply { snapshot = fresh }
        val client = FakeClient(MiFitnessCloudSyncResult.Failure("should-not-be-called"))
        val gateway = gateway(cache = cache, client = client)

        val json = JSONObject(gateway.fetchHealthSummary(7))
        assertTrue(json.getBoolean("ok"))
        assertTrue(json.getBoolean("available"))
        assertTrue(json.getBoolean("fromCache"))
        assertEquals("xiaomi_cloud", json.getString("source"))
        assertEquals(1, json.getInt("sleepNights"))
        assertEquals(4400L, json.getLong("stepsTotal"))
        assertEquals(65, json.getInt("avgHeartRateBpm"))
        assertEquals(0, client.callCount)
    }

    @Test
    fun `缓存过期时触发同步并返回新数据`() = runBlocking {
        val stale = snapshot(nowMillis - 45 * 60_000)
        val cache = FakeCache().apply { snapshot = stale }
        val fresh = snapshot(nowMillis)
        val client = FakeClient(MiFitnessCloudSyncResult.Success(fresh))
        val gateway = gateway(cache = cache, client = client)

        val json = JSONObject(gateway.fetchHealthSummary(7))
        assertTrue(json.getBoolean("ok"))
        assertFalse(json.getBoolean("fromCache"))
        assertEquals(1, client.callCount)
        assertEquals(fresh, cache.snapshot)
    }

    @Test
    fun `同步失败返回降级 JSON available=false 与脱敏原因`() = runBlocking {
        val cache = FakeCache().apply { snapshot = snapshot(nowMillis - 45 * 60_000) }
        val client = FakeClient(MiFitnessCloudSyncResult.Failure("云端健康同步超时，请稍后重试"))
        val gateway = gateway(cache = cache, client = client)

        val json = JSONObject(gateway.fetchHealthSummary(7))
        assertFalse(json.getBoolean("ok"))
        assertFalse(json.getBoolean("available"))
        assertEquals("云端健康同步超时，请稍后重试", json.getString("reason"))
        assertFalse(json.has("sleepNights")) // 失败不编造数据
    }

    // ---------------------------------------------------------------- 诊断

    @Test
    fun `statusJson 含缓存摘要且不含 cookie 明文`() {
        val cache = FakeCache().apply { snapshot = snapshot(nowMillis) }
        val gateway = gateway(cache = cache)
        val status = gateway.statusJson()
        assertFalse(status.contains("FAKE-SERVICE-TOKEN"))
        assertFalse(status.contains("FAKE-PASS-TOKEN"))
        val json = JSONObject(status)
        assertTrue(json.getBoolean("cloudAvailable"))
        assertEquals(1, json.getInt("cloudSleepNights"))
        assertEquals("小米测试用户", json.getString("nickname"))
    }

    @Test
    fun `redactedSummary 不含 cookie 明文`() {
        val gateway = gateway()
        val summary = gateway.redactedSummary()
        assertFalse(summary.contains("FAKE"))
        assertTrue(summary.contains("loggedIn=true"))
    }

    // ---------------------------------------------------------------- JSON 结构

    @Test
    fun `降级 JSON 只含约定字段`() {
        val json = JSONObject(XiaomiHealthSummary.degradedJson("测试原因"))
        assertEquals(setOf("ok", "available", "reason"), json.keys().asSequence().toSet())
        assertEquals("测试原因", json.getString("reason"))
    }

    @Test
    fun `cloudJson 携带最近 10 条逐晚明细且字段完整`() {
        val json = JSONObject(XiaomiHealthSummary.cloudJson(snapshotWithSessions(12), fromCache = false))
        val sessions = json.getJSONArray("sessions")
        assertEquals(XiaomiHealthSummary.MAX_SUMMARY_SESSIONS, sessions.length())
        // 按开始时间倒序：第 0 条是最近一晚（index=11）
        val first = sessions.getJSONObject(0)
        val expectedLatest = Instant.ofEpochSecond(1_792_260_000L + 11 * 86_400L)
        assertEquals(expectedLatest.toString(), first.getString("start"))
        assertEquals(expectedLatest.epochSecond, first.getLong("startEpochSecond"))
        assertEquals(450, first.getInt("durationMinutes"))
        assertEquals(100, first.getInt("deepMinutes"))
        assertEquals(250, first.getInt("lightMinutes"))
        assertEquals(75, first.getInt("remMinutes"))
        assertEquals(25, first.getInt("awakeMinutes"))
        assertTrue(first.getBoolean("isNap")) // index=11 为奇数 → 小睡
        val second = sessions.getJSONObject(1)
        assertTrue(first.getLong("startEpochSecond") > second.getLong("startEpochSecond"))
        assertFalse(second.getBoolean("isNap")) // index=10 为偶数 → 主睡眠
    }

    @Test
    fun `cloudJson 逐晚明细字段白名单且无凭证`() {
        val raw = XiaomiHealthSummary.cloudJson(snapshotWithSessions(3), fromCache = true)
        assertFalse(raw.contains("passToken"))
        assertFalse(raw.contains("ssecurity"))
        assertFalse(raw.contains("serviceToken"))
        assertFalse(raw.contains("FAKE"))
        val sessions = JSONObject(raw).getJSONArray("sessions")
        assertEquals(3, sessions.length())
        val allowed = setOf(
            "start", "end", "startEpochSecond", "endEpochSecond",
            "durationMinutes", "deepMinutes", "lightMinutes", "remMinutes", "awakeMinutes", "isNap",
        )
        for (index in 0 until sessions.length()) {
            assertEquals(allowed, sessions.getJSONObject(index).keys().asSequence().toSet())
        }
    }

    @Test
    fun `云端 JSON 不含凭证字段`() {
        val json = XiaomiHealthSummary.cloudJson(snapshot(nowMillis), fromCache = false)
        assertFalse(json.contains("FAKE"))
        assertFalse(json.contains("passToken"))
        assertFalse(json.contains("ssecurity"))
        val parsed = JSONObject(json)
        assertEquals("xiaomi_cloud", parsed.getString("source"))
        assertEquals(1, parsed.getInt("sleepNights"))
        assertTrue(parsed.has("summary"))
    }
}
