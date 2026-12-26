package com.halo.sleepchime.core

import com.halo.sleepchime.core.model.CloudSleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class DndContinuationGuardTest {

    private val base = Instant.parse("2026-10-19T00:50:00Z") // 本地 08:50

    private fun session(start: String, end: String, nap: Boolean = false) = CloudSleepSession(
        start = Instant.parse(start),
        end = Instant.parse(end),
        durationMinutes = 0,
        isNap = nap,
    )

    @Test
    fun `DND onset 落在睡眠段中间 - 识别为延续`() {
        val sessions = listOf(session("2026-10-18T20:34:00Z", "2026-10-19T01:53:00Z"))
        val s = DndContinuationGuard.findOngoingSession(sessions, base)
        requireNotNull(s)
        assertEquals(Instant.parse("2026-10-18T20:34:00Z"), s.start)
    }

    @Test
    fun `睡眠段在 onset 前结束 - 不是延续`() {
        val sessions = listOf(session("2026-10-18T20:34:00Z", "2026-10-19T00:38:00Z"))
        assertNull(DndContinuationGuard.findOngoingSession(sessions, base))
    }

    @Test
    fun `睡眠段在 onset 后才开始 - 不是延续`() {
        val sessions = listOf(session("2026-10-19T01:10:00Z", "2026-10-19T02:30:00Z"))
        assertNull(DndContinuationGuard.findOngoingSession(sessions, base))
    }

    @Test
    fun `多段候选选结束时间最晚的一条`() {
        val sessions = listOf(
            session("2026-10-18T20:34:00Z", "2026-10-19T01:14:00Z"),
            session("2026-10-18T20:34:00Z", "2026-10-19T01:53:00Z"),
        )
        val s = DndContinuationGuard.findOngoingSession(sessions, base)
        requireNotNull(s)
        assertEquals(Instant.parse("2026-10-19T01:53:00Z"), s.end)
    }

    @Test
    fun `同一段睡眠已结束 - 识别为同一睡眠段（误触发候选）`() {
        val sessions = listOf(session("2026-10-18T20:34:00Z", "2026-10-19T00:38:00Z"))
        val s = DndContinuationGuard.findSameSleepEpisodeSession(sessions, base)
        requireNotNull(s)
        assertEquals(Instant.parse("2026-10-19T00:38:00Z"), s.end)
    }

    @Test
    fun `上一晚更早结束的睡眠不算同一段`() {
        val sessions = listOf(session("2026-10-17T21:42:00Z", "2026-10-18T04:46:00Z"))
        assertNull(DndContinuationGuard.findSameSleepEpisodeSession(sessions, base))
    }

    @Test
    fun `开始时间太近的短睡不算同一段`() {
        val sessions = listOf(session("2026-10-19T00:30:00Z", "2026-10-19T00:45:00Z"))
        assertNull(DndContinuationGuard.findSameSleepEpisodeSession(sessions, base))
    }

    @Test
    fun `刚压线不足两分钟不算延续`() {
        val sessions = listOf(session("2026-10-18T20:34:00Z", "2026-10-19T00:51:00Z"))
        assertNull(DndContinuationGuard.findOngoingSession(sessions, base))
    }
}
