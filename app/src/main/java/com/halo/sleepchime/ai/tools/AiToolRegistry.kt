package com.halo.sleepchime.ai.tools

import com.halo.sleepchime.ai.AiErrors
import com.halo.sleepchime.ai.protocol.ToolDefinition
import com.halo.sleepchime.core.facade.SleepChimeFacade
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * function call 的本地执行入口：校验参数（白名单/范围）→ 调 [SleepChimeFacade] →
 * 把 JSON 字符串结果回传给模型。
 *
 * 约定：
 * - 工具参数非法/未知字段/未知工具都返回结构化错误 JSON（`{"ok":false,"error":...}`），
 *   **绝不抛异常打断对话**；
 * - 写操作（manual_sleep/cancel_alarm/snooze/set_weekday_schedule/update_settings/
 *   set_bedtime_reminder）在 facade 返回结果上追加 `state` 摘要，让模型能复述最新状态；
 * - 返回给模型的 output 有长度上限（[MAX_OUTPUT_CHARS]），避免上下文爆炸；
 * - 输出不含 API key（facade 本身不返回 key；错误信息再经 [AiErrors.sanitize]）。
 */
class AiToolRegistry(
    private val facade: SleepChimeFacade,
) : AiToolExecutor {

    override val tools: List<ToolDefinition> = AiToolCatalog.definitions

    override suspend fun execute(call: ToolCallRequest): ToolOutcome {
        if (AiToolCatalog.byName(call.name) == null) {
            return ToolOutcome.error(
                "未知工具：${call.name}。可用工具：" + AiToolCatalog.toolNames.joinToString("、"),
            )
        }
        val args = parseArguments(call.argumentsJson)
            ?: return ToolOutcome.error("工具参数必须是合法的 JSON 对象字符串。")
        return try {
            dispatch(call.name, args)
        } catch (e: ToolArgumentException) {
            ToolOutcome.error(e.message ?: "参数不合法")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            ToolOutcome.error("工具执行失败：${AiErrors.sanitize(t.message ?: t.javaClass.simpleName, null)}")
        }
    }

    private suspend fun dispatch(name: String, args: JSONObject): ToolOutcome = when (name) {
        AiToolCatalog.GET_SLEEP_STATE -> rawOutcome(facade.snapshotJson())

        AiToolCatalog.GET_SETTINGS -> {
            val snapshotJson = facade.snapshotJson()
            val snapshot = runCatching { JSONObject(snapshotJson) }.getOrNull()
            if (snapshot == null || !snapshot.optBoolean("ok", true)) {
                rawOutcome(snapshotJson)
            } else {
                val result = JSONObject().put("ok", true)
                snapshot.optJSONObject("settings")?.let { result.put("settings", it) }
                snapshot.optJSONObject("ai")?.let { result.put("ai", it) }
                ToolOutcome.success(cap(result.toString()))
            }
        }

        AiToolCatalog.UPDATE_SETTINGS -> writeOutcome(
            facade.toolUpdateSettings(buildSettingsPatch(args)),
        )

        AiToolCatalog.SET_MANUAL_SLEEP -> writeOutcome(
            // 云雀自然语言定时：用户说「睡 2 小时再叫我」→ minutes=120（nap/night 明确时才传 kind）。
            // 会替换当前已设计划，用户明确要求时直接执行（见 system prompt 第 6-9 条）。
            facade.toolStartSleepTimer(
                kind = optionalSleepKind(args, "kind"),
                minutes = optionalIntOrNull(args, "minutes", 5, 720),
                offsetMinutes = optionalInt(args, "offsetMinutes", 0, 720, default = 0).toLong(),
            ),
        )

        AiToolCatalog.CANCEL_ALARM -> writeOutcome(facade.toolCancelAlarm())

        AiToolCatalog.SNOOZE_ALARM -> writeOutcome(
            facade.toolSnoozeAlarm(
                minutes = optionalInt(args, "minutes", 1, 120, default = 10),
            ),
        )

        AiToolCatalog.GET_HISTORY -> rawOutcome(
            facade.toolGetHistory(days = optionalInt(args, "days", 1, 30, default = 7)),
        )

        AiToolCatalog.GET_RECOMMENDATION -> rawOutcome(
            facade.toolGetRecommendation(
                daysAhead = optionalInt(args, "daysAhead", 0, 7, default = 2),
            ),
        )

        AiToolCatalog.GET_TIMETABLE -> rawOutcome(
            facade.toolGetTimetable(
                daysAhead = optionalInt(args, "daysAhead", 0, 14, default = 7),
            ),
        )

        AiToolCatalog.SET_WEEKDAY_SCHEDULE -> writeOutcome(
            facade.toolSetWeekdaySchedule(parseWeekdays(args)),
        )

        AiToolCatalog.SET_BEDTIME_REMINDER -> writeOutcome(
            facade.toolSetBedtimeReminder(
                enabled = requiredBool(args, "enabled"),
                leadMinutes = optionalIntOrNull(args, "leadMinutes", 10, 240),
            ),
        )

        AiToolCatalog.GET_HEALTH_SUMMARY -> rawOutcome(facade.toolGetHealthSummary())

        else -> ToolOutcome.error("未知工具：$name")
    }

    // ------------------------------------------------------------------ 结果包装

    /** 原样返回 facade JSON；`ok=false` 标记为工具错误（UI 卡片 ERROR 态）。 */
    private fun rawOutcome(raw: String): ToolOutcome {
        val json = runCatching { JSONObject(raw) }.getOrNull()
        return ToolOutcome(output = cap(raw), isError = json?.optBoolean("ok", true) == false)
    }

    /** 写操作：执行成功后追加 state 摘要（phase/plan/星期/今日是否响铃/推荐/提醒）。 */
    private fun writeOutcome(raw: String): ToolOutcome {
        val result = runCatching { JSONObject(raw) }.getOrNull()
            ?: return rawOutcome(raw)
        if (!result.optBoolean("ok", true)) return rawOutcome(raw)
        val snapshot = runCatching { JSONObject(facade.snapshotJson()) }.getOrNull()
        if (snapshot != null && snapshot.optBoolean("ok", true)) {
            val state = JSONObject().apply {
                put("phase", snapshot.optString("phase"))
                put("dndActive", snapshot.optBoolean("dndActive"))
                put("todayWouldRing", snapshot.optBoolean("todayWouldRing"))
                put("weekdays", snapshot.optString("weekdays"))
                snapshot.optJSONObject("plan")?.let { put("plan", it) }
                snapshot.optJSONObject("recommendation")?.let { put("recommendation", it) }
                snapshot.optJSONObject("reminder")?.let { put("reminder", it) }
            }
            result.put("state", state)
        }
        return rawOutcome(result.toString())
    }

    private fun cap(output: String): String =
        if (output.length <= MAX_OUTPUT_CHARS) output
        else output.take(MAX_OUTPUT_CHARS) + "…（结果过长已截断）"

    // ------------------------------------------------------------------ 参数解析

    private class ToolArgumentException(message: String) : Exception(message)

    private fun parseArguments(argumentsJson: String): JSONObject? {
        val trimmed = argumentsJson.trim()
        if (trimmed.isEmpty()) return JSONObject()
        if (!trimmed.startsWith("{")) return null
        return runCatching { JSONObject(trimmed) }.getOrNull()
    }

    private fun optionalInt(args: JSONObject, key: String, min: Int, max: Int, default: Int): Int {
        if (!args.has(key) || args.isNull(key)) return default
        return intValue(args, key, min, max)
    }

    private fun optionalIntOrNull(args: JSONObject, key: String, min: Int, max: Int): Int? {
        if (!args.has(key) || args.isNull(key)) return null
        return intValue(args, key, min, max)
    }

    private fun intValue(args: JSONObject, key: String, min: Int, max: Int): Int {
        val raw = args.opt(key)
        val value = when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
            else -> null
        } ?: throw ToolArgumentException("参数 $key 必须是整数。")
        if (value < min || value > max) {
            throw ToolArgumentException("参数 $key 需要在 $min..$max 之间，收到 $value。")
        }
        return value
    }

    /**
     * `kind` 参数：只接受 nap/night 及其常见中文同义写法，统一归一化为 "nap"/"night"；
     * 缺省/空串 → null（facade 按当前时段自动判断）；其他值报参数错误（与其它工具一致）。
     */
    private fun optionalSleepKind(args: JSONObject, key: String): String? {
        if (!args.has(key) || args.isNull(key)) return null
        val raw = args.opt(key)
        val value = when (raw) {
            is String -> raw.trim().lowercase(java.util.Locale.ROOT)
            else -> null
        } ?: throw ToolArgumentException("参数 $key 必须是字符串（nap/night）。")
        if (value.isEmpty()) return null
        return when (value) {
            "nap", "小睡", "午睡", "day" -> "nap"
            "night", "夜间", "夜睡" -> "night"
            else -> throw ToolArgumentException("参数 $key 只能是 nap/night，收到 $value。")
        }
    }

    private fun requiredBool(args: JSONObject, key: String): Boolean {
        if (!args.has(key) || args.isNull(key)) {
            throw ToolArgumentException("缺少必填参数 $key（true/false）。")
        }
        return when (val raw = args.opt(key)) {
            is Boolean -> raw
            is String -> raw.trim().toBooleanStrictOrNull()
                ?: throw ToolArgumentException("参数 $key 必须是 true/false。")
            else -> throw ToolArgumentException("参数 $key 必须是 true/false。")
        }
    }

    /** `update_settings` 白名单字段 → 类型/范围。与 AppRepository.toolUpdateSettings 对齐。 */
    private data class IntField(val min: Int, val max: Int)

    private val settingsIntFields: Map<String, IntField> = mapOf(
        "nightMinutes" to IntField(60, 720),
        "dayMinutes" to IntField(10, 240),
        "snoozeMinutes" to IntField(1, 120),
        "wakeGraceMinutes" to IntField(1, 120),
        "sleepLatencyMinutes" to IntField(0, 120),
        "wakePrepMinutes" to IntField(0, 180),
        "bedtimeReminderLeadMinutes" to IntField(10, 240),
    )

    private val settingsBoolFields: Set<String> = setOf(
        "autoCancelOnWake",
        "useDndTrigger",
        "useHealthConnect",
        "napAlarmsAlwaysOn",
        "cycleAlignment",
        "bedtimeReminderEnabled",
        "xiaomiCloudEnabled",
    )

    private val settingsTimeFields: Set<String> = setOf("nightStart", "nightEnd", "fallbackWakeTime")

    private fun buildSettingsPatch(args: JSONObject): String {
        if (args.length() == 0) throw ToolArgumentException("没有要修改的设置字段。")
        val patch = JSONObject()
        val keys = args.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when {
                settingsIntFields.containsKey(key) -> {
                    val field = settingsIntFields.getValue(key)
                    patch.put(key, intValue(args, key, field.min, field.max))
                }
                key in settingsBoolFields -> patch.put(key, requiredBool(args, key))
                key in settingsTimeFields -> patch.put(key, timeValue(args, key))
                else -> throw ToolArgumentException(
                    "不支持修改设置字段 $key。支持：" +
                        (settingsIntFields.keys + settingsBoolFields + settingsTimeFields).joinToString("、"),
                )
            }
        }
        return patch.toString()
    }

    private fun timeValue(args: JSONObject, key: String): String {
        val raw = args.opt(key) as? String
            ?: throw ToolArgumentException("参数 $key 必须是 HH:mm 字符串。")
        val time = runCatching { LocalTime.parse(raw.trim(), TIME_FORMATTER) }.getOrNull()
            ?: throw ToolArgumentException("参数 $key 不是合法时间（应为 HH:mm）。")
        return time.format(TIME_FORMATTER)
    }

    /** `weekdays: ["MONDAY", ...]` → facade 需要的 `"MON,TUE,..."`（空数组 → ""）。 */
    private fun parseWeekdays(args: JSONObject): String {
        if (!args.has("weekdays") || args.isNull("weekdays")) {
            throw ToolArgumentException("缺少必填参数 weekdays（星期数组，可为空数组）。")
        }
        val array = args.optJSONArray("weekdays")
            ?: throw ToolArgumentException("参数 weekdays 必须是数组。")
        val days = LinkedHashSet<DayOfWeek>()
        for (i in 0 until array.length()) {
            val value = array.opt(i)
            days += parseDayOfWeek(value)
                ?: throw ToolArgumentException("无法识别的星期：$value。可选：MONDAY…SUNDAY")
        }
        return days.sortedBy { it.value }.joinToString(",") { it.name.take(3) }
    }

    private fun parseDayOfWeek(value: Any?): DayOfWeek? {
        val text = when (value) {
            is Number -> value.toInt().toString()
            else -> value?.toString()?.trim().orEmpty()
        }.uppercase()
        return when (text) {
            "MON", "MONDAY", "周一", "1" -> DayOfWeek.MONDAY
            "TUE", "TUESDAY", "周二", "2" -> DayOfWeek.TUESDAY
            "WED", "WEDNESDAY", "周三", "3" -> DayOfWeek.WEDNESDAY
            "THU", "THURSDAY", "周四", "4" -> DayOfWeek.THURSDAY
            "FRI", "FRIDAY", "周五", "5" -> DayOfWeek.FRIDAY
            "SAT", "SATURDAY", "周六", "6" -> DayOfWeek.SATURDAY
            "SUN", "SUNDAY", "周日", "7" -> DayOfWeek.SUNDAY
            else -> null
        }
    }

    private companion object {
        /** 单次工具输出上限（字符）；超出截断并标注，避免上下文爆炸。 */
        const val MAX_OUTPUT_CHARS = 8_000

        val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
