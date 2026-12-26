package com.halo.sleepchime.ai.tools

import com.halo.sleepchime.ai.protocol.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

/**
 * 睡眠管家的 12 个 function 工具定义（名称/中文描述/严格 JSON Schema）。
 *
 * 约定：
 * - 顺序固定（稳定前缀的一部分，影响上下文缓存）；
 * - 所有 schema `additionalProperties: false`，可选参数带 `default`；
 * - 参数名与 `SleepChimeFacade` 的 tool* 语义一一对应；
 * - 写操作工具执行后由 [AiToolRegistry] 追加 `state` 摘要回显最新状态。
 */
object AiToolCatalog {

    const val GET_SLEEP_STATE = "get_sleep_state"
    const val GET_SETTINGS = "get_settings"
    const val UPDATE_SETTINGS = "update_settings"
    const val SET_MANUAL_SLEEP = "set_manual_sleep"
    const val CANCEL_ALARM = "cancel_alarm"
    const val SNOOZE_ALARM = "snooze_alarm"
    const val GET_HISTORY = "get_history"
    const val GET_RECOMMENDATION = "get_recommendation"
    const val GET_TIMETABLE = "get_timetable"
    const val SET_WEEKDAY_SCHEDULE = "set_weekday_schedule"
    const val SET_BEDTIME_REMINDER = "set_bedtime_reminder"
    const val GET_HEALTH_SUMMARY = "get_health_summary"

    /** 固定顺序（不要按名称排序，避免无意义的缓存前缀变化）。 */
    val toolNames: List<String> = listOf(
        GET_SLEEP_STATE,
        GET_SETTINGS,
        UPDATE_SETTINGS,
        SET_MANUAL_SLEEP,
        CANCEL_ALARM,
        SNOOZE_ALARM,
        GET_HISTORY,
        GET_RECOMMENDATION,
        GET_TIMETABLE,
        SET_WEEKDAY_SCHEDULE,
        SET_BEDTIME_REMINDER,
        GET_HEALTH_SUMMARY,
    )

    /** schema 版本号（改 schema 时递增，便于排查模型行为变化）。 */
    const val SCHEMA_VERSION = "v2"

    val definitions: List<ToolDefinition> = listOf(
        ToolDefinition(
            name = GET_SLEEP_STATE,
            description = "查询当前睡眠管家状态：当前阶段（IDLE/ARMED/RINGING）、勿扰是否开启、监测是否运行、" +
                "当前闹钟计划（上床/响铃时间）、今天是否在响铃计划内、明日课程与作息推荐、权限/健康数据摘要。" +
                "回答「我现在什么状态」「今晚闹钟定了吗」等问题前先调用。",
            parameters = emptyObjectSchema(),
        ),
        ToolDefinition(
            name = GET_SETTINGS,
            description = "读取用户当前设置：夜间/白天睡眠时长、夜间时段、星期响铃计划、入睡潜伏期、起床缓冲、" +
                "无课日起床时间、90 分钟周期对齐、白天小睡闹钟、睡前提醒、AI 开关等。" +
                "回答涉及「我的设置/作息规则」的问题前先调用。",
            parameters = emptyObjectSchema(),
        ),
        ToolDefinition(
            name = UPDATE_SETTINGS,
            description = "修改作息设置（白名单字段，返回修改后的设置）。修改前先用一句话复述要改什么；" +
                "执行后向用户回显结果。改「星期响铃日」请用 set_weekday_schedule，不要用本工具。",
            parameters = objectSchema(
                properties = JSONObject().apply {
                    put("nightMinutes", intProp("夜间目标睡眠时长（分钟）", 60, 720))
                    put("dayMinutes", intProp("白天小睡目标时长（分钟）", 10, 240))
                    put("nightStart", timeProp("夜间时段开始，24 小时制 HH:mm"))
                    put("nightEnd", timeProp("夜间时段结束，24 小时制 HH:mm"))
                    put("snoozeMinutes", intProp("摇后提醒间隔（分钟）", 1, 120))
                    put("autoCancelOnWake", boolProp("早醒后是否自动取消闹钟"))
                    put("wakeGraceMinutes", intProp("早醒后多少分钟才自动取消闹钟", 1, 120))
                    put("useDndTrigger", boolProp("是否用系统勿扰作为入睡信号"))
                    put("useHealthConnect", boolProp("是否读取手环 Health Connect 睡眠记录"))
                    put("napAlarmsAlwaysOn", boolProp("白天小睡闹钟是否不受星期计划限制"))
                    put("sleepLatencyMinutes", intProp("入睡潜伏期估计（分钟）", 0, 120))
                    put("wakePrepMinutes", intProp("起床到出门需要的缓冲（分钟）", 0, 180))
                    put("fallbackWakeTime", timeProp("没有早课时的默认起床时间，HH:mm"))
                    put("cycleAlignment", boolProp("是否按 90 分钟睡眠周期对齐推荐入睡时间"))
                    put("bedtimeReminderEnabled", boolProp("是否开启睡前提醒"))
                    put("bedtimeReminderLeadMinutes", intProp("睡前提醒提前量（分钟）", 10, 240))
                    put("xiaomiCloudEnabled", boolProp("是否允许把小米云端健康摘要作为上下文"))
                },
            ),
        ),
        ToolDefinition(
            name = SET_MANUAL_SLEEP,
            description = "开始一次睡眠计时（等同按下「我睡了」）：立即开始检测，并在指定时长后叫醒。" +
                "用户说「马上午睡 / 睡 X 小时 / X 分钟后再叫我」时调用，把时长填进 minutes（如 2 小时=120），" +
                "午睡传 kind=\"nap\"；用户说「我睡了/准备睡了」但没给时长时省略 minutes（用该类型默认时长）。" +
                "offsetMinutes 可用于补录（例如「10 分钟前就睡了」）。会替换当前已设计的闹钟计划。",
            parameters = objectSchema(
                properties = JSONObject().apply {
                    put(
                        "kind",
                        enumStringProp(
                            "强制睡眠类型：nap=午睡/小睡，night=夜间正式睡眠；用户明确说午睡时传 nap，" +
                                "不传或 null 时按当前时段自动判断",
                            listOf("nap", "night"),
                        ),
                    )
                    put(
                        "minutes",
                        intProp("自定义本次睡眠时长（分钟，5-720）；如用户说 2 小时=120、20 分钟=20；省略=用该类型默认时长", 5, 720),
                    )
                    put("offsetMinutes", intProp("补录：多少分钟前已经入睡（0=现在）", 0, 720, default = 0))
                },
            ),
        ),
        ToolDefinition(
            name = CANCEL_ALARM,
            description = "取消当前已设置的闹钟（今晚/当前计划）。有副作用：先向用户确认要取消的是哪一个，再调用；" +
                "执行后向用户回显结果。若当前没有闹钟会返回相应提示。",
            parameters = emptyObjectSchema(),
        ),
        ToolDefinition(
            name = SNOOZE_ALARM,
            description = "把当前闹钟/正在响的闹钟推迟若干分钟（稍后提醒）。先确认用户意图；" +
                "返回推迟后的响铃时间。",
            parameters = objectSchema(
                properties = JSONObject().apply {
                    put("minutes", intProp("推迟多少分钟", 1, 120, default = 10))
                },
            ),
        ),
        ToolDefinition(
            name = GET_HISTORY,
            description = "查询最近 N 天的睡眠/闹钟历史：入睡时间、目标时长、计划响铃、手环真实睡眠、" +
                "勿扰与手环的校准偏差、最终结果（起床/稍后/取消/错过）。回答「这周睡得怎么样」时先调用。",
            parameters = objectSchema(
                properties = JSONObject().apply {
                    put("days", intProp("查询最近几天（1-30）", 1, 30, default = 7))
                },
            ),
        ),
        ToolDefinition(
            name = GET_RECOMMENDATION,
            description = "获取作息推荐：建议上床时间、目标起床时间、次日最早课程、目标/预计睡眠时长、" +
                "理由列表、置信度、是否按睡眠周期对齐、睡前提醒时间。回答「今晚几点睡/明天几点起」前先调用。",
            parameters = objectSchema(
                properties = JSONObject().apply {
                    put("daysAhead", intProp("看未来几天的推荐（0-7，默认 2）", 0, 7, default = 2))
                },
            ),
        ),
        ToolDefinition(
            name = GET_TIMETABLE,
            description = "读取已导入的课程表及未来 N 天的课程安排（日期/起止时间/课程名/地点/节次）。" +
                "回答「明天有早课吗/我有哪些课」前先调用。",
            parameters = objectSchema(
                properties = JSONObject().apply {
                    put("daysAhead", intProp("看未来几天的课程（0-14，默认 7）", 0, 14, default = 7))
                },
            ),
        ),
        ToolDefinition(
            name = SET_WEEKDAY_SCHEDULE,
            description = "设置哪些天闹钟会响（按起床日星期判断）。空数组表示全部关闭。" +
                "改之前先确认用户意图（如「工作日」「每天」「只保留周五」），执行后回显新的响铃日。",
            parameters = objectSchema(
                properties = JSONObject().apply {
                    put(
                        "weekdays",
                        JSONObject().apply {
                            put("type", "array")
                            put(
                                "description",
                                "需要响铃的星期（按起床日）；空数组=全部关闭",
                            )
                            put(
                                "items",
                                JSONObject().apply {
                                    put("type", "string")
                                    put(
                                        "enum",
                                        JSONArray(
                                            listOf(
                                                "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY",
                                                "FRIDAY", "SATURDAY", "SUNDAY",
                                            ),
                                        ),
                                    )
                                },
                            )
                        },
                    )
                },
                required = listOf("weekdays"),
            ),
        ),
        ToolDefinition(
            name = SET_BEDTIME_REMINDER,
            description = "开启/关闭睡前提醒，并可设置提前量（相对推荐上床时间提前多少分钟）。" +
                "执行后回显下一次提醒时间。",
            parameters = objectSchema(
                properties = JSONObject().apply {
                    put("enabled", boolProp("是否开启睡前提醒", required = true))
                    put("leadMinutes", intProp("提前多少分钟提醒（10-240）", 10, 240))
                },
                required = listOf("enabled"),
            ),
        ),
        ToolDefinition(
            name = GET_HEALTH_SUMMARY,
            description = "读取健康数据摘要：Health Connect 授权/最近睡眠记录、手环最近一次睡眠、" +
                "小米云端健康（若已登录并开启）、本地最近 7 条历史。回答手环/健康数据相关问题前先调用。",
            parameters = emptyObjectSchema(),
        ),
    )

    private val definitionsByName: Map<String, ToolDefinition> = definitions.associateBy { it.name }

    fun byName(name: String): ToolDefinition? = definitionsByName[name]

    // ------------------------------------------------------------------ schema 构造

    private fun emptyObjectSchema(): JSONObject = JSONObject().apply {
        put("type", "object")
        put("properties", JSONObject())
        put("additionalProperties", false)
    }

    private fun objectSchema(
        properties: JSONObject,
        required: List<String> = emptyList(),
    ): JSONObject = JSONObject().apply {
        put("type", "object")
        put("properties", properties)
        if (required.isNotEmpty()) put("required", JSONArray(required))
        put("additionalProperties", false)
    }

    private fun intProp(description: String, min: Int, max: Int, default: Int? = null): JSONObject =
        JSONObject().apply {
            put("type", "integer")
            put("description", description)
            put("minimum", min)
            put("maximum", max)
            default?.let { put("default", it) }
        }

    private fun enumStringProp(description: String, values: List<String>): JSONObject =
        JSONObject().apply {
            put("type", "string")
            put("description", description)
            put("enum", JSONArray(values))
        }

    private fun boolProp(description: String, required: Boolean = false): JSONObject =
        JSONObject().apply {
            put("type", "boolean")
            put("description", if (required) "$description（必填）" else description)
        }

    private fun timeProp(description: String): JSONObject = JSONObject().apply {
        put("type", "string")
        put("description", "$description，格式 HH:mm，例如 22:30")
        put("pattern", "^([01]\\d|2[0-3]):[0-5]\\d$")
    }
}
