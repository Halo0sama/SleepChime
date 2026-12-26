package com.halo.sleepchime.core

/**
 * 勿扰来源识别（纯逻辑）。
 *
 * 真机事故（2026-10-19 / 2026-10-26 两次）：手机「时钟 · 就寝模式」在 00:00 调用系统 DND，
 * `Settings.Secure.REASON` 记录为 `set zenMode for deskclock`。App 把这次勿扰当成入睡，
 * 从 00:00 计算 7 小时 → 07:00 的假闹钟；用户实际 02:00 才睡。
 *
 * 结论：**时钟就寝模式触发的勿扰不是入睡信号**，必须在 arm 前识别并忽略，
 * 否则每天 00:00 都会产生一次假闹钟。
 */
object DndSourceInspector {

    private val CLOCK_BEDTIME_MARKERS = listOf("deskclock", "com.android.deskclock", "就寝模式")

    /** 系统 `Settings.Secure.REASON` 是否指向手机时钟/就寝模式。 */
    fun isClockBedtimeReason(reason: String?): Boolean {
        val text = reason?.trim()?.lowercase().orEmpty()
        if (text.isEmpty()) return false
        return CLOCK_BEDTIME_MARKERS.any { text.contains(it.lowercase()) }
    }
}
