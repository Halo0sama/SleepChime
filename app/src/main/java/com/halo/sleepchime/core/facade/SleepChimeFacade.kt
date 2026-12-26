package com.halo.sleepchime.core.facade

import com.halo.sleepchime.core.model.AppUiState
import kotlinx.coroutines.flow.StateFlow

/**
 * AI 睡眠管家工具调用的唯一入口：把 App 的读取/控制能力收敛为一组
 * 稳定的、返回 JSON 字符串的 API。ai/ 包只依赖本接口，不直接依赖
 * AppRepository，便于单测与 mock。
 *
 * 返回约定：所有 tool* 方法返回 JSON 字符串（UTF-8）；失败时返回
 * `{"ok":false,"error":"..."}`，成功时 `{"ok":true,...}`。
 */
interface SleepChimeFacade {

    val state: StateFlow<AppUiState>

    /** 全量状态快照（睡眠状态/计划/设置/今日与明日课程/推荐/云端健康摘要）。 */
    fun snapshotJson(): String

    /** 按 JSON object 更新设置（白名单字段，未知字段返回错误）。 */
    fun toolUpdateSettings(patchJson: String): String

    /** 手动开始睡眠（等价于「我现在睡了」）；offsetMinutes 用于补录。 */
    fun toolManualSleep(offsetMinutes: Long = 0): String

    /**
     * 显式定时（云雀自然语言午睡/定时）：
     * [kind] 取 "nap"/"night"（大小写不敏感，null=按当前时段自动判断）；
     * [minutes] 5..720（null=该类型默认时长）；会替换当前已设计划。
     */
    fun toolStartSleepTimer(kind: String? = null, minutes: Int? = null, offsetMinutes: Long = 0): String

    fun toolCancelAlarm(): String

    fun toolSnoozeAlarm(minutes: Int = 10): String

    /** days 形如 "MON,TUE,..."；也支持 ALL / NONE / WORKDAYS。空字符串表示关闭计划。 */
    fun toolSetWeekdaySchedule(days: String): String

    /** 开启/关闭睡前提醒；leadMinutes 为 null 时保留现值。 */
    fun toolSetBedtimeReminder(enabled: Boolean, leadMinutes: Int?): String

    fun toolGetHistory(days: Int = 7): String

    fun toolGetTimetable(daysAhead: Int = 7): String

    fun toolGetRecommendation(daysAhead: Int = 2): String

    /** 健康数据摘要：本地 Health Connect 状态 + （若登录）小米云端数据。 */
    suspend fun toolGetHealthSummary(): String

    /** 立即重算课程表展开 / 推荐并刷新 UI 状态。 */
    fun refreshRecommendation()
}
