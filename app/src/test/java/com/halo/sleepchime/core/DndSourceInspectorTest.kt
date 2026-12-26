package com.halo.sleepchime.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DndSourceInspectorTest {

    @Test
    fun `时钟就寝模式 REASON 被识别`() {
        assertTrue(DndSourceInspector.isClockBedtimeReason("set zenMode for deskclock"))
        assertTrue(DndSourceInspector.isClockBedtimeReason("setZenMode: com.android.deskclock"))
        assertTrue(DndSourceInspector.isClockBedtimeReason("就寝模式已开启"))
    }

    @Test
    fun `手表睡眠规则 REASON 不被误判`() {
        assertFalse(DndSourceInspector.isClockBedtimeReason("updateZenRules"))
        assertFalse(DndSourceInspector.isClockBedtimeReason("set zenMode for com.mi.health"))
        assertFalse(DndSourceInspector.isClockBedtimeReason("set_manual_rule"))
        assertFalse(DndSourceInspector.isClockBedtimeReason(null))
        assertFalse(DndSourceInspector.isClockBedtimeReason(""))
    }
}
