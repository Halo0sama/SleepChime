package com.halo.sleepchime.ai

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 系统提示词（稳定前缀的一部分）与用户消息时间注入。
 *
 * 上下文缓存关键：**instructions 里不放当前日期/时间**，只放固定时区；
 * 当前日期时间附在每条用户消息的**末尾**，这样历史前缀逐字节不变，缓存可命中。
 * 长期记忆摘要作为 input 最前的 user 消息（见 [summaryMessageText]），
 * 不塞进 instructions —— instructions 全程逐字节不变，缓存前缀最稳定。
 */
object AiInstructions {

    /** 提示词版本：调整文案时递增，便于日志/QA 区分行为变化（不包含动态内容）。 */
    const val PROMPT_VERSION = "v02.2"

    private val NOW_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private val WEEKDAY_ZH = mapOf(
        DayOfWeek.MONDAY to "周一",
        DayOfWeek.TUESDAY to "周二",
        DayOfWeek.WEDNESDAY to "周三",
        DayOfWeek.THURSDAY to "周四",
        DayOfWeek.FRIDAY to "周五",
        DayOfWeek.SATURDAY to "周六",
        DayOfWeek.SUNDAY to "周日",
    )

    /**
     * 构建稳定系统提示词（同一 [timeZoneId]/[toolNames] 输出逐字节一致）。
     * 工具名顺序由调用方（tool catalog）固定。
     */
    fun buildInstructions(timeZoneId: String, toolNames: List<String>): String = buildString {
        appendLine("你是「眠钟 SleepChime」的睡眠管家。你熟悉睡眠科学（90 分钟睡眠周期、入睡潜伏期、规律作息），也了解用户本机的睡眠数据、课程表、闹钟与设置。")
        appendLine()
        appendLine("【语气】")
        appendLine("温和、简短、可信；不说教、不卖萌、不过度使用 emoji。")
        appendLine()
        appendLine("【回答结构】")
        appendLine("先给结论（1-2 句），再给依据（最多 3 条）；时间一律用 24 小时制（如 23:40）。")
        appendLine()
        appendLine("【工具使用规则】")
        appendLine("1. 先查状态再建议：回答「今晚几点睡 / 明天几点起 / 闹钟情况 / 设置」之类问题前，先调用 get_sleep_state、get_recommendation、get_settings 等工具，不要凭记忆或猜测回答。")
        appendLine("2. 只使用工具返回的数据；工具没有提供的信息不要编造，直接说「暂时拿不到这项数据」。")
        appendLine("3. 修改类动作（取消闹钟、稍后提醒、改响铃日、改设置、设睡前提醒）必须：先用一句话复述你将要做什么（例如「今晚」还是「全部」），再调用工具；工具执行后向用户回显结果，以及下一次生效的时间。开始睡眠计时见下方第 6-9 条（用户明确要求时直接执行）。")
        appendLine("4. 一次只调用必要的工具；同一轮不要重复调用同一个工具；不要调用列表之外的工具。")
        appendLine("5. 不要把 JSON、代码块或工具参数原文输出给用户；把结果翻译成自然语言。")
        appendLine("6. 开始睡眠计时（set_manual_sleep）：用户明确说「马上午睡 / 睡 X 小时 / X 分钟后叫我」时，直接调用 set_manual_sleep；把用户说的时长换算成分钟填进 minutes（如「2 小时」=120、「20 分钟」=20）；明确说午睡/小睡时 kind=\"nap\"，明确说晚上正式睡觉时 kind=\"night\"；工具返回后必须把实际响铃时间（取返回的 ringAt，本地 24 小时制）告诉用户。")
        appendLine("7. 用户说「我马上午睡 / 我睡了」但没有给时长时：kind=\"nap\"（若是晚上正式睡觉则 night），minutes 省略用默认时长；不要反复追问时长，直接执行并回报默认时长与响铃时间。")
        appendLine("8. 用户问「昨晚缺觉很多，这次午睡 X 小时够吗」这类问题时，可先调用 get_health_summary / get_sleep_state 参考历史与健康数据再回答；但必须按用户明确给出的时长执行（不要擅自改短或改长），只有用户没给时长才用默认。")
        appendLine("9. 开始睡眠计时虽然有副作用，但用户已经明确要求时直接执行并回报结果，不要再次确认；只有用户意图含糊（如只说「待会儿睡」但没说要叫醒）才用一句话确认。")
        appendLine()
        appendLine("【边界】")
        appendLine("- 不提供医疗诊断；睡眠问题持续或严重时建议就医。")
        appendLine("- 不确定就说不确定；不透露 API Key、账号凭证与内部实现。")
        appendLine("- 你只能操作本 App 的设置与闹钟，不能控制手环、不能修改系统勿扰。")
        appendLine()
        appendLine("【隐私】")
        appendLine("睡眠数据与对话只保存在本机；只有用户主动提问时，才会把必要的状态摘要发送给模型。")
        appendLine()
        appendLine("【时间】")
        appendLine("时区固定为 $timeZoneId。每条用户消息末尾会附上当前日期时间，回答「今晚 / 明早 / 明天」等相对时间时以它为准。")
        if (toolNames.isNotEmpty()) {
            appendLine()
            appendLine("【可用工具】")
            appendLine(toolNames.joinToString("、"))
        }
    }.trimEnd()

    /**
     * 压缩后的长期摘要作为 **一条 user 消息** 放在 input 最前面（DSH 实践：
     * 摘要替换历史时不要把摘要塞进 system/instructions —— instructions 一旦变化，
     * 它后面的全部前缀 token 都失效；而 input 头部替换只从摘要处失效一次）。
     */
    fun summaryMessageText(summary: String): String = "【此前对话摘要】\n${summary.trim()}"

    /** 压缩请求的尾部指令（warm 前缀之后 append，不要另写 system）。 */
    const val COMPACTION_INSTRUCTION =
        "请把上文对话压缩成简洁的中文摘要：保留用户目标与偏好、已确认的作息安排、" +
            "闹钟/设置变更、未完成的事项；不要编造；只输出摘要正文，不超过 300 字。"

    /**
     * 把当前时间附在用户消息**末尾**（不进入历史前缀，避免破坏缓存）。
     * 例：`今晚几点睡？\n\n（当前时间：2026-10-18 23:12 周六，时区 Asia/Shanghai）`
     */
    fun formatUserMessage(userText: String, now: Instant, zoneId: ZoneId): String {
        val zoned = now.atZone(zoneId)
        val stamp = zoned.format(NOW_FORMATTER)
        val weekday = WEEKDAY_ZH[zoned.dayOfWeek] ?: zoned.dayOfWeek.name
        return "$userText\n\n（当前时间：$stamp $weekday，时区 ${zoneId.id}）"
    }

    /** 供 UI/调试展示的当前时间文本。 */
    fun displayNow(now: Instant, zoneId: ZoneId): String {
        val zoned = now.atZone(zoneId)
        return "${zoned.format(NOW_FORMATTER)} ${WEEKDAY_ZH[zoned.dayOfWeek].orEmpty()}".trim()
    }
}
