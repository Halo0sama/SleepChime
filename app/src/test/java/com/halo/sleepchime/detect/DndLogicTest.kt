package com.halo.sleepchime.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 勿扰去抖纯逻辑测试：ContentObserver 重复触发 + 10s 轮询兜底都会把同一个状态报多次，
 * 只有真正翻转才应回调上层（否则状态机会把重复信号当成新事件）。
 */
class DndLogicTest {

    // ---------------------------------------------------------------- zen_mode 解析

    @Test
    fun `zen_mode 0 表示勿扰关闭`() {
        assertFalse(ZenMode.isActive(0))
    }

    @Test
    fun `zen_mode 1 2 3 都表示勿扰开启`() {
        assertTrue(ZenMode.isActive(1)) // 仅重要/优先
        assertTrue(ZenMode.isActive(2)) // 完全静音
        assertTrue(ZenMode.isActive(3)) // 仅闹钟
    }

    @Test
    fun `未知非0值 保守视为勿扰开启`() {
        assertTrue(ZenMode.isActive(4))
        assertTrue(ZenMode.isActive(-1))
    }

    // ---------------------------------------------------------------- 边沿检测

    @Test
    fun `同状态重复上报不回调`() {
        val detector = DndEdgeDetector(initial = false)
        assertNull(detector.update(false))
        assertNull(detector.update(false))
        assertNull(detector.update(false))
        assertEquals(false, detector.lastKnown)
    }

    @Test
    fun `状态翻转时返回新状态`() {
        val detector = DndEdgeDetector(initial = false)
        assertEquals(true, detector.update(true))
        assertNull(detector.update(true))
        assertEquals(false, detector.update(false))
        assertNull(detector.update(false))
        assertEquals(true, detector.update(true))
    }

    @Test
    fun `未知初始状态 第一次 update 一定回调`() {
        val detector = DndEdgeDetector(initial = null)
        assertEquals(false, detector.update(false))
        val detector2 = DndEdgeDetector(initial = null)
        assertEquals(true, detector2.update(true))
    }

    @Test
    fun `reset 不触发回调地校准当前状态`() {
        val detector = DndEdgeDetector(initial = false)
        detector.reset(true)
        assertEquals(true, detector.lastKnown)
        // reset 后同值不回调，翻转才回调
        assertNull(detector.update(true))
        assertEquals(false, detector.update(false))
    }

    @Test
    fun `模拟一次睡眠会话的勿扰序列`() {
        // 真实设备上典型序列：打开勿扰 → 多次重复上报 → 早上关闭 → 重复上报
        val detector = DndEdgeDetector(initial = false)
        val events = mutableListOf<Boolean>()
        listOf(false, true, true, true, false, false, true, false, false).forEach { raw ->
            detector.update(raw)?.let { events.add(it) }
        }
        assertEquals(listOf(true, false, true, false), events)
    }
}
