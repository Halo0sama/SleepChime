package com.halo.sleepchime.core.gateway

import com.halo.sleepchime.core.model.CourseOccurrence
import com.halo.sleepchime.core.model.RecommendationInput
import com.halo.sleepchime.core.model.ReminderPlan
import com.halo.sleepchime.core.model.SleepRecommendation
import com.halo.sleepchime.core.model.Timetable
import com.halo.sleepchime.core.model.XiaomiCloudSnapshot

/**
 * 课程表解析/展开能力（timetable/ 包实现；未接入时使用 NoTimetableGateway，
 * 保证骨架可独立编译与运行）。
 */
interface TimetableGateway {
    /** 解析 WakeUp 导出的 .ics 文本；兼容错误时抛异常或返回 null。 */
    fun parseIcs(icsText: String, sourceName: String? = null): Timetable

    /** Timetable ↔ 存盘 JSON（SettingsStore 只存字符串）。 */
    fun encode(timetable: Timetable): String
    fun decode(json: String): Timetable?

    /** 展开 [fromDate] 起 days 天内的课程，按开始时间排序。 */
    fun upcoming(
        timetable: Timetable,
        fromDate: java.time.LocalDate,
        days: Int,
        zoneId: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): List<CourseOccurrence>
}

object NoTimetableGateway : TimetableGateway {
    override fun parseIcs(icsText: String, sourceName: String?): Timetable = Timetable(sourceName = sourceName)
    override fun encode(timetable: Timetable): String = "{\"events\":[]}"
    override fun decode(json: String): Timetable? = null
    override fun upcoming(
        timetable: Timetable,
        fromDate: java.time.LocalDate,
        days: Int,
        zoneId: java.time.ZoneId,
    ): List<CourseOccurrence> = emptyList()
}

/** 推荐引擎入口（recommend/ 包实现）。 */
interface RecommendationGateway {
    fun recommend(input: RecommendationInput): SleepRecommendation?
}

object NoRecommendationGateway : RecommendationGateway {
    override fun recommend(input: RecommendationInput): SleepRecommendation? = null
}

/** 睡前提醒调度入口（reminder/ 包实现）。 */
interface ReminderGateway {
    /** 重算并安排下一次提醒；返回计划（无则 null）。 */
    fun scheduleNext(plan: ReminderPlan?): ReminderPlan?

    /** 取消所有提醒。 */
    fun cancel()

    /** 立即展示一次提醒（调试/演示）。 */
    fun showNow(plan: ReminderPlan)
}

object NoReminderGateway : ReminderGateway {
    override fun scheduleNext(plan: ReminderPlan?): ReminderPlan? = plan
    override fun cancel() = Unit
    override fun showNow(plan: ReminderPlan) = Unit
}

/** 小米云端健康数据入口（sync/ 包实现；未登录/不可用时返回 no-op）。 */
interface XiaomiHealthGateway {
    fun isLoggedIn(): Boolean
    fun nickname(): String?

    /** 健康摘要 JSON：优先真实云端数据（已登录且可用），否则本地/降级原因。 */
    suspend fun fetchHealthSummary(days: Int = 7): String?

    fun logout()

    /**
     * 主动同步小米健康云端数据（网络）：成功返回最新快照并写本地缓存；失败返回 null，
     * 原因通过 [lastCloudError] 读取（脱敏中文）。实现需自行处理 token 刷新/重试/缓存新鲜度。
     *
     * `force=true` 绕过缓存新鲜度强制网络同步。
     *
     * 注意：必须是**抽象方法 + 默认参数**（不能给接口默认实现体）——
     * 否则 Kotlin 会生成 1 参桥接方法走接口默认实现，导致 `syncCloud(7)` 静默返回 null
     * （v0.2.3 实测踩过，已补 core 单测防回归）。
     */
    suspend fun syncCloud(days: Int = 7, force: Boolean = false): XiaomiCloudSnapshot?

    /** 最近一次成功同步的本地缓存（同步读，不触网；未登录/无缓存返回 null）。 */
    fun cachedCloudSnapshot(): XiaomiCloudSnapshot? = null

    /** 最近一次云端同步失败原因（脱敏）；成功后清空。 */
    fun lastCloudError(): String? = null
}

object NoXiaomiHealthGateway : XiaomiHealthGateway {
    override fun isLoggedIn(): Boolean = false
    override fun nickname(): String? = null
    override suspend fun fetchHealthSummary(days: Int): String? = null
    override suspend fun syncCloud(days: Int, force: Boolean): XiaomiCloudSnapshot? = null
    override fun logout() = Unit
}
