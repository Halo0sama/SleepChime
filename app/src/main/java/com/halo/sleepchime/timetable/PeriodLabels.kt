package com.halo.sleepchime.timetable

/**
 * 从课程 DESCRIPTION 中提取节次标签。
 *
 * WakeUp 导出的 DESCRIPTION 形如：
 * ```
 * 第1 - 6节
 * 汽车 A311 教室
 * 王京
 * ```
 * 也见过「第1-2节」「第3节」等写法。UI 展示用规范化后的「第1-2节」。
 */
internal object PeriodLabels {

    private val RANGE =
        Regex("""第\s*(\d+)\s*[-–—~～至]\s*(\d+)\s*节""")
    private val SINGLE = Regex("""第\s*(\d+)\s*节""")

    /** @return 规范化节次标签，如「第1-2节」；无法识别时返回 null。 */
    fun fromDescription(description: String?): String? {
        if (description.isNullOrBlank()) return null
        val firstLine = description.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        RANGE.find(firstLine)?.let { match ->
            return "第${match.groupValues[1]}-${match.groupValues[2]}节"
        }
        SINGLE.find(firstLine)?.let { match ->
            return "第${match.groupValues[1]}节"
        }
        return null
    }

    /** 直接从 ICS DESCRIPTION 原文提取（未反转义也可用，反斜杠不影响数字/节）。 */
    fun fromRawDescription(raw: String?): String? = fromDescription(raw)
}
