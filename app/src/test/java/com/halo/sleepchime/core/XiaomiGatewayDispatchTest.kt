package com.halo.sleepchime.core

import com.halo.sleepchime.core.gateway.XiaomiHealthGateway
import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * v0.2.3 回归：接口方法有默认参数时，1 参调用必须命中实现，不能走接口默认实现。
 * 之前接口同时存在 1 参默认体 + 2 参重载，导致 `syncCloud(7)` 静默返回 null；
 * 修复为「抽象方法 + 默认参数」后，这里用只 override 2 参的假实现验证 1 参调用分发。
 */
class XiaomiGatewayDispatchTest {

    private class FakeGateway : XiaomiHealthGateway {
        var oneArgCalls = 0
        var lastDays = 0
        var lastForce: Boolean? = null

        override fun isLoggedIn(): Boolean = true
        override fun nickname(): String = "fake"
        override suspend fun fetchHealthSummary(days: Int): String = "{}"
        override fun logout() = Unit
        override suspend fun syncCloud(days: Int, force: Boolean): XiaomiCloudSnapshot? {
            lastDays = days
            lastForce = force
            return XiaomiCloudSnapshot(syncedAt = Instant.parse("2026-10-19T15:00:00Z"), days = days)
        }
    }

    @Test
    fun `syncCloud 单参调用命中实现并应用默认 force=false`() = runBlocking {
        val gateway = FakeGateway()
        val snapshot = gateway.syncCloud(7)
        assertTrue(snapshot != null)
        assertEquals(7, gateway.lastDays)
        assertEquals(false, gateway.lastForce)
    }

    @Test
    fun `syncCloud 双参 force 透传`() = runBlocking {
        val gateway = FakeGateway()
        gateway.syncCloud(3, force = true)
        assertEquals(3, gateway.lastDays)
        assertEquals(true, gateway.lastForce)
    }

    @Test
    fun `syncCloud 无参调用使用默认 days=7`() = runBlocking {
        val gateway = FakeGateway()
        gateway.syncCloud()
        assertEquals(7, gateway.lastDays)
    }
}
