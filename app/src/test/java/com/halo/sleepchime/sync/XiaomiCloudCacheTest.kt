package com.halo.sleepchime.sync

import com.halo.sleepchime.core.model.CloudSleepSession
import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 云端快照缓存测试：codec roundtrip / 坏数据容错 / 新鲜度策略（30 分钟）。
 * 纯 JVM，不涉及任何凭证。
 */
class XiaomiCloudCacheTest {

    private val syncedAt = Instant.parse("2026-10-19T07:00:00Z")

    private val snapshot = XiaomiCloudSnapshot(
        syncedAt = syncedAt,
        days = 7,
        sleepSessions = listOf(
            CloudSleepSession(
                start = Instant.ofEpochSecond(1792260000L),
                end = Instant.ofEpochSecond(1792287000L),
                durationMinutes = 450,
                deepMinutes = 100,
                lightMinutes = 250,
                awakeMinutes = 25,
                remMinutes = 0,
                isNap = false,
            ),
            CloudSleepSession(
                start = Instant.ofEpochSecond(1792316400L),
                end = Instant.ofEpochSecond(1792319400L),
                durationMinutes = 50,
                deepMinutes = 0,
                lightMinutes = 50,
                awakeMinutes = 0,
                remMinutes = 0,
                isNap = true,
            ),
        ),
        stepsTotal = 4400,
        stepsDays = 1,
        avgHeartRateBpm = 65,
        latestHeartRateBpm = 58,
        latestHeartRateAt = Instant.ofEpochSecond(1792350000L),
        rawSummaryJson = "{\"source\":\"xiaomi_cloud\",\"sleepNights\":1}",
    )

    @Test
    fun `快照编码解码往返一致`() {
        val decoded = XiaomiCloudSnapshotCodec.decode(XiaomiCloudSnapshotCodec.encode(snapshot))
        assertEquals(snapshot, decoded)
    }

    @Test
    fun `空字段快照往返一致`() {
        val empty = XiaomiCloudSnapshot(syncedAt = syncedAt)
        val decoded = XiaomiCloudSnapshotCodec.decode(XiaomiCloudSnapshotCodec.encode(empty))
        assertEquals(empty, decoded)
        assertNull(decoded!!.stepsTotal)
        assertNull(decoded.avgHeartRateBpm)
    }

    @Test
    fun `坏缓存数据解码为 null 不崩溃`() {
        assertNull(XiaomiCloudSnapshotCodec.decode(null))
        assertNull(XiaomiCloudSnapshotCodec.decode(""))
        assertNull(XiaomiCloudSnapshotCodec.decode("not-json"))
        assertNull(XiaomiCloudSnapshotCodec.decode("{}"))
        assertNull(XiaomiCloudSnapshotCodec.decode("{\"syncedAt\":0}"))
    }

    @Test
    fun `缺字段的旧缓存宽容解码`() {
        val decoded = XiaomiCloudSnapshotCodec.decode(
            "{\"syncedAt\":1792354800000,\"sleepSessions\":[{\"start\":1792260000,\"end\":1792287000}],\"stepsDays\":0}",
        )
        assertTrue(decoded != null)
        assertEquals(1, decoded!!.sleepSessions.size)
        assertEquals(450, decoded.sleepSessions[0].durationMinutes)
        assertNull(decoded.stepsTotal)
    }

    // ---------------------------------------------------------------- 新鲜度

    @Test
    fun `30 分钟内缓存新鲜`() {
        val now = syncedAt.toEpochMilli() + 10 * 60 * 1000L
        assertTrue(XiaomiCloudCachePolicy.isFresh(snapshot, now))
    }

    @Test
    fun `超过 30 分钟缓存过期`() {
        val now = syncedAt.toEpochMilli() + 40 * 60 * 1000L
        assertFalse(XiaomiCloudCachePolicy.isFresh(snapshot, now))
    }

    @Test
    fun `null 与异常时间不算新鲜`() {
        assertFalse(XiaomiCloudCachePolicy.isFresh(null, 1_792_354_800_000L))
        val future = XiaomiCloudSnapshot(syncedAt = Instant.ofEpochMilli(2_000_000_000_000L))
        assertFalse(XiaomiCloudCachePolicy.isFresh(future, 1_792_354_800_000L))
        assertFalse(XiaomiCloudCachePolicy.isFresh(snapshot, syncedAt.toEpochMilli(), maxAgeMillis = 0))
    }
}
