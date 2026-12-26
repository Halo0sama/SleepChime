package com.halo.sleepchime.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 睡前提醒时间纯函数单测：正常/已过顺延/跨午夜/边界。 */
class ReminderTimeCalculatorTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun instantAt(date: String, time: String): Instant =
        LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(zone).toInstant()

    // ---------------------------------------------------------------- 基础

    @Test
    fun `提醒时间未过 保持原样`() {
        val now = instantAt("2026-10-19", "20:00")
        val bedtime = instantAt("2026-10-19", "23:00")
        val wake = instantAt("2026-10-20", "07:00")
        val next = ReminderTimeCalculator.nextReminder(now, bedtime, wake, leadMinutes = 60, zone = zone)
        assertNotNull(next)
        requireNotNull(next)
        assertEquals(instantAt("2026-10-19", "22:00"), next.remindAt)
        assertEquals(bedtime, next.recommendedBedtime)
        assertEquals(wake, next.targetWake)
        assertEquals(0, next.daysAhead)
    }

    @Test
    fun `提醒时间已过 顺延到次日同一时刻`() {
        val now = instantAt("2026-10-19", "22:30") // 今晚 22:00 的提醒已过
        val bedtime = instantAt("2026-10-19", "23:00")
        val wake = instantAt("2026-10-20", "07:00")
        val next = ReminderTimeCalculator.nextReminder(now, bedtime, wake, leadMinutes = 60, zone = zone)
        requireNotNull(next)
        assertEquals(instantAt("2026-10-20", "22:00"), next.remindAt)
        assertEquals(instantAt("2026-10-20", "23:00"), next.recommendedBedtime)
        assertEquals(instantAt("2026-10-21", "07:00"), next.targetWake)
        assertEquals(1, next.daysAhead)
    }

    @Test
    fun `当前时刻恰好等于提醒时刻 视为已过并顺延`() {
        val now = instantAt("2026-10-19", "22:00")
        val next = ReminderTimeCalculator.nextReminder(
            now,
            instantAt("2026-10-19", "23:00"),
            instantAt("2026-10-20", "07:00"),
            leadMinutes = 60,
            zone = zone,
        )
        requireNotNull(next)
        assertEquals(instantAt("2026-10-20", "22:00"), next.remindAt)
        assertEquals(1, next.daysAhead)
    }

    @Test
    fun `跨午夜 - 上床在次日00点30 提前60分钟是前一天23点30`() {
        val now = instantAt("2026-10-19", "20:00")
        val bedtime = instantAt("2026-10-20", "00:30")
        val next = ReminderTimeCalculator.nextReminder(
            now,
            bedtime,
            instantAt("2026-10-20", "07:30"),
            leadMinutes = 60,
            zone = zone,
        )
        requireNotNull(next)
        assertEquals(instantAt("2026-10-19", "23:30"), next.remindAt)
        assertEquals(0, next.daysAhead)
    }

    @Test
    fun `提前量为0时提醒等于上床时间`() {
        val now = instantAt("2026-10-19", "20:00")
        val bedtime = instantAt("2026-10-19", "23:00")
        val next = ReminderTimeCalculator.nextReminder(now, bedtime, instantAt("2026-10-20", "07:00"), 0, zone)
        requireNotNull(next)
        assertEquals(bedtime, next.remindAt)
    }

    @Test
    fun `提前量过大也按分钟精确计算`() {
        val now = instantAt("2026-10-19", "12:00")
        val bedtime = instantAt("2026-10-19", "23:00")
        val next = ReminderTimeCalculator.nextReminder(now, bedtime, instantAt("2026-10-20", "07:00"), 8 * 60, zone)
        requireNotNull(next)
        // 23:00 - 8h = 15:00 当天
        assertEquals(instantAt("2026-10-19", "15:00"), next.remindAt)
    }

    @Test
    fun `提前量负数被夹到0 超上限被夹到1440`() {
        val now = instantAt("2026-10-19", "12:00")
        val bedtime = instantAt("2026-10-19", "23:00")
        val negative = ReminderTimeCalculator.nextReminder(now, bedtime, instantAt("2026-10-20", "07:00"), -100, zone)
        requireNotNull(negative)
        assertEquals(bedtime, negative.remindAt)

        val huge = ReminderTimeCalculator.nextReminder(now, bedtime, instantAt("2026-10-20", "07:00"), 99999, zone)
        requireNotNull(huge)
        // 23:00 - 24h = 前一天 23:00（已过）→ 顺延 1 天到当天 23:00
        assertEquals(instantAt("2026-10-19", "23:00"), huge.remindAt)
    }

    @Test
    fun `很久以前的提醒也能找到未来的下一次`() {
        val now = instantAt("2026-10-19", "12:00")
        val bedtime = instantAt("2026-10-14", "23:00") // 5 天前
        val next = ReminderTimeCalculator.nextReminder(now, bedtime, instantAt("2026-10-15", "07:00"), 60, zone)
        requireNotNull(next)
        assertTrue(next.remindAt.isAfter(now))
        assertEquals(5, next.daysAhead)
        assertEquals(instantAt("2026-10-19", "22:00"), next.remindAt)
    }

    // ---------------------------------------------------------------- calculateNextReminder

    @Test
    fun `calculateNextReminder 输出完整 ReminderPlan 且透传标题正文`() {
        val now = instantAt("2026-10-19", "20:00")
        val plan = ReminderTimeCalculator.calculateNextReminder(
            now = now,
            recommendedBedtime = instantAt("2026-10-19", "23:00"),
            targetWake = instantAt("2026-10-20", "07:00"),
            leadMinutes = 60,
            zone = zone,
            title = "准备睡觉",
            body = "建议 23:00 上床",
        )
        requireNotNull(plan)
        assertEquals("准备睡觉", plan.title)
        assertEquals("建议 23:00 上床", plan.body)
        assertEquals(60, plan.leadMinutes)
        assertEquals(instantAt("2026-10-19", "22:00"), plan.remindAt)
        assertTrue(plan.remindAt.isBefore(plan.recommendedBedtime))
        assertTrue(plan.recommendedBedtime.isBefore(plan.targetWake))
    }

    @Test
    fun `calculateNextReminder 已过时返回次日计划`() {
        val now = instantAt("2026-10-19", "23:30")
        val plan = ReminderTimeCalculator.calculateNextReminder(
            now = now,
            recommendedBedtime = instantAt("2026-10-19", "23:00"),
            targetWake = instantAt("2026-10-20", "07:00"),
            leadMinutes = 60,
            zone = zone,
        )
        requireNotNull(plan)
        assertEquals(instantAt("2026-10-20", "22:00"), plan.remindAt)
        assertFalse(plan.remindAt.isBefore(now))
    }

    // ---------------------------------------------------------------- 推迟/相等判断

    @Test
    fun `推迟30分钟从当前时刻起算`() {
        val now = instantAt("2026-10-19", "22:00")
        assertEquals(instantAt("2026-10-19", "22:30"), ReminderTimeCalculator.snoozeFrom(now, 30))
    }

    @Test
    fun `推迟分钟数被限制在1到1440`() {
        val now = instantAt("2026-10-19", "22:00")
        assertEquals(instantAt("2026-10-19", "22:01"), ReminderTimeCalculator.snoozeFrom(now, 0))
        assertEquals(instantAt("2026-10-19", "22:01"), ReminderTimeCalculator.snoozeFrom(now, -30))
        assertEquals(instantAt("2026-10-20", "22:00"), ReminderTimeCalculator.snoozeFrom(now, 99999))
    }

    @Test
    fun `重复提醒判断容忍一分钟`() {
        val a = instantAt("2026-10-19", "22:00")
        assertTrue(ReminderTimeCalculator.isSameReminder(a, a.plusSeconds(30)))
        assertFalse(ReminderTimeCalculator.isSameReminder(a, a.plusSeconds(120)))
    }
}
