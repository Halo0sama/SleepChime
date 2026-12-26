package com.halo.sleepchime.timetable

/**
 * 合成样例课程表（demo / QA 用），**不含任何真实课表数据**。
 *
 * 内容与 `app/src/main/assets/timetable-sample.ics` 一致，格式完全模拟 WakeUp 导出：
 * 11 门合成课程 / 46 个 VEVENT（同一门课按周次拆成多段 RRULE）、VTIMEZONE(Asia/Shanghai)、
 * VALARM、ICAL 折行、TEXT 转义、EXDATE 示例。学期 2026-08-31 ~ 2027-01。
 *
 * 用途：QA 导入验收、UI 空态/示例数据、单测读取 asset 回归。
 */
object TimetableSample {

    const val FILE_NAME = "timetable-sample.ics"
    const val SOURCE_NAME = "示例课表"
    const val NOTE = "合成样例数据，不含任何真实课程信息；仅用于演示与验收"

    /** 解析样例文本（传入从 assets 读到的内容）。 */
    fun parse(icsText: String, parser: IcsParser = IcsParser()): IcsParseResult =
        parser.parse(icsText, SOURCE_NAME)
}
