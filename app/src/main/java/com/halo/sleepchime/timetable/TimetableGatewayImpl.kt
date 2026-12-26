package com.halo.sleepchime.timetable

import com.halo.sleepchime.core.gateway.TimetableGateway
import com.halo.sleepchime.core.model.CourseOccurrence
import com.halo.sleepchime.core.model.Timetable
import java.time.LocalDate
import java.time.ZoneId

/**
 * [TimetableGateway] 的真实实现：ICS 解析 + 展开 + JSON 存储。
 *
 * 无 Android 依赖（org.json 用 runtime 平台实现，JVM 测试用 org.json:json 依赖），
 * 由 Lead 在集成层注册到 AppGraph；UI/AppRepository 只依赖接口。
 *
 * [parseIcs] 的失败约定（接口注释允许抛异常）：完全解析不出课程时抛
 * [IllegalArgumentException]（message 可直接展示给用户）；部分事件坏掉但至少有一门课时
 * 返回成功结果。需要完整诊断（errors/warnings）时用 [parseWithDiagnostics]。
 */
class TimetableGatewayImpl(
    private val parser: IcsParser = IcsParser(),
) : TimetableGateway {

    /** 带诊断信息的解析入口（UI 导入页可展示 warnings/errors）。 */
    fun parseWithDiagnostics(icsText: String, sourceName: String? = null): IcsParseResult =
        parser.parse(icsText, sourceName)

    override fun parseIcs(icsText: String, sourceName: String?): Timetable {
        val result = parser.parse(icsText, sourceName)
        if (!result.hasCourses) {
            throw IllegalArgumentException(
                result.diagnosticsText().ifBlank { "课程表为空或格式无法识别（请确认是 WakeUp 导出的 .ics）" },
            )
        }
        return result.timetable
    }

    override fun encode(timetable: Timetable): String = TimetableJson.encode(timetable)

    override fun decode(json: String): Timetable? = TimetableJson.decode(json)

    override fun upcoming(
        timetable: Timetable,
        fromDate: LocalDate,
        days: Int,
        zoneId: ZoneId,
    ): List<CourseOccurrence> = TimetableExpander.upcoming(timetable, fromDate, days, zoneId)
}
