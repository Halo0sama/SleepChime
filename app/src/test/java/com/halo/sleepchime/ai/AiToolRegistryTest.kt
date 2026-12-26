package com.halo.sleepchime.ai

import com.halo.sleepchime.ai.tools.AiToolCatalog
import com.halo.sleepchime.ai.tools.AiToolRegistry
import com.halo.sleepchime.ai.tools.ToolCallRequest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 工具 catalog（schema 准确性）+ registry 参数校验/facade 分发。 */
class AiToolRegistryTest {

    private val facade = FakeFacade()
    private val registry = AiToolRegistry(facade)

    private fun exec(name: String, args: String = "{}") = runBlocking {
        registry.execute(ToolCallRequest(callId = "call_test", name = name, argumentsJson = args))
    }

    // ------------------------------------------------------------------ catalog

    @Test
    fun `catalog 12 个工具 名称唯一且顺序固定`() {
        assertEquals(12, AiToolCatalog.definitions.size)
        assertEquals(12, AiToolCatalog.toolNames.size)
        assertEquals(AiToolCatalog.toolNames.toSet(), AiToolCatalog.definitions.map { it.name }.toSet())
        assertEquals(AiToolCatalog.toolNames, AiToolCatalog.definitions.map { it.name })
        assertEquals(
            listOf(
                "get_sleep_state", "get_settings", "update_settings", "set_manual_sleep",
                "cancel_alarm", "snooze_alarm", "get_history", "get_recommendation",
                "get_timetable", "set_weekday_schedule", "set_bedtime_reminder", "get_health_summary",
            ),
            AiToolCatalog.toolNames,
        )
    }

    @Test
    fun `每个工具 schema 都是严格 object 且 required 字段在 properties 中`() {
        for (tool in AiToolCatalog.definitions) {
            val params = tool.parameters
            assertEquals("${tool.name} 的 parameters.type", "object", params.getString("type"))
            assertFalse("${tool.name} 必须禁止额外参数", params.getBoolean("additionalProperties"))
            assertTrue("${tool.name} 描述不能为空", tool.description.isNotBlank())
            val properties = params.getJSONObject("properties")
            val required = params.optJSONArray("required")
            if (required != null) {
                for (i in 0 until required.length()) {
                    val key = required.getString(i)
                    assertTrue("${tool.name} 的 required 字段 $key 缺少 schema", properties.has(key))
                }
            }
            for (key in properties.keys()) {
                val prop = properties.getJSONObject(key)
                assertNotNull("${tool.name}.$key 缺少 type", prop.optString("type").takeIf { it.isNotEmpty() })
                assertTrue("${tool.name}.$key 缺少 description", prop.optString("description").isNotEmpty())
            }
        }
    }

    @Test
    fun `update_settings schema 列出白名单字段`() {
        val tool = AiToolCatalog.byName(AiToolCatalog.UPDATE_SETTINGS)!!
        val properties = tool.parameters.getJSONObject("properties")
        for (key in listOf(
            "nightMinutes", "dayMinutes", "nightStart", "nightEnd", "snoozeMinutes",
            "autoCancelOnWake", "wakeGraceMinutes", "useDndTrigger", "useHealthConnect",
            "napAlarmsAlwaysOn", "sleepLatencyMinutes", "wakePrepMinutes", "fallbackWakeTime",
            "cycleAlignment", "bedtimeReminderEnabled", "bedtimeReminderLeadMinutes", "xiaomiCloudEnabled",
        )) {
            assertTrue("缺少设置字段 $key", properties.has(key))
        }
    }

    // ------------------------------------------------------------------ 错误路径

    @Test
    fun `未知工具返回结构化错误 不抛异常`() {
        val outcome = exec("not_a_tool")
        assertTrue(outcome.isError)
        assertTrue(outcome.output.contains("未知工具"))
        assertTrue(outcome.output.contains("get_sleep_state"))
    }

    @Test
    fun `非法参数 JSON 返回错误`() {
        val outcome = exec(AiToolCatalog.GET_SETTINGS, "not json")
        assertTrue(outcome.isError)
        assertTrue(outcome.output.contains("JSON"))
    }

    @Test
    fun `facade 返回 ok false 时标记为工具错误`() {
        facade.cancelResult = """{"ok":false,"error":"当前没有闹钟"}"""
        val outcome = exec(AiToolCatalog.CANCEL_ALARM)
        assertTrue(outcome.isError)
        assertTrue(outcome.output.contains("没有闹钟"))
    }

    @Test
    fun `facade 抛异常时返回错误文本且脱敏`() {
        val throwingFacade = object : FakeFacade() {
            override fun toolCancelAlarm(): String = throw IllegalStateException("boom key=sk-abcdef123456")
        }
        val outcome = runBlocking {
            AiToolRegistry(throwingFacade).execute(
                ToolCallRequest("call_x", AiToolCatalog.CANCEL_ALARM, "{}"),
            )
        }
        assertTrue(outcome.isError)
        assertTrue(outcome.output.contains("工具执行失败"))
        assertFalse(outcome.output.contains("sk-abcdef123456"))
    }

    // ------------------------------------------------------------------ 读工具

    @Test
    fun `get_sleep_state 返回 facade 快照`() {
        val outcome = exec(AiToolCatalog.GET_SLEEP_STATE)
        assertFalse(outcome.isError)
        assertTrue(outcome.output.contains("\"phase\":\"IDLE\""))
        assertTrue(facade.calls.contains("snapshotJson"))
    }

    @Test
    fun `get_settings 只返回 settings 与 ai`() {
        facade.snapshotResult = """{"ok":true,"phase":"IDLE","settings":{"nightMinutes":420},"ai":{"enabled":true},"plan":null}"""
        val outcome = exec(AiToolCatalog.GET_SETTINGS)
        assertFalse(outcome.isError)
        val json = JSONObject(outcome.output)
        assertTrue(json.getBoolean("ok"))
        assertEquals(420, json.getJSONObject("settings").getInt("nightMinutes"))
        assertTrue(json.getJSONObject("ai").getBoolean("enabled"))
        assertFalse(json.has("plan"))
    }

    @Test
    fun `get_history 默认 7 天 可显式指定`() {
        exec(AiToolCatalog.GET_HISTORY)
        assertEquals(7, facade.lastHistoryDays)
        exec(AiToolCatalog.GET_HISTORY, """{"days":3}""")
        assertEquals(3, facade.lastHistoryDays)
    }

    @Test
    fun `get_recommendation 默认 2 天`() {
        exec(AiToolCatalog.GET_RECOMMENDATION)
        assertEquals(2, facade.lastRecommendationDaysAhead)
        exec(AiToolCatalog.GET_RECOMMENDATION, """{"daysAhead":1}""")
        assertEquals(1, facade.lastRecommendationDaysAhead)
    }

    @Test
    fun `get_timetable 默认 7 天`() {
        exec(AiToolCatalog.GET_TIMETABLE)
        assertEquals(7, facade.lastTimetableDaysAhead)
    }

    @Test
    fun `get_health_summary 调 suspend facade`() {
        val outcome = exec(AiToolCatalog.GET_HEALTH_SUMMARY)
        assertFalse(outcome.isError)
        assertTrue(outcome.output.contains("healthConnect"))
        assertTrue(facade.calls.contains("toolGetHealthSummary"))
    }

    // ------------------------------------------------------------------ 写工具

    @Test
    fun `update_settings 传递合法 patch 并追加 state 摘要`() {
        val outcome = exec(
            AiToolCatalog.UPDATE_SETTINGS,
            """{"nightMinutes":450,"fallbackWakeTime":"07:15","autoCancelOnWake":true}""",
        )
        assertFalse(outcome.isError)
        val patch = JSONObject(facade.lastSettingsPatch!!)
        assertEquals(450, patch.getInt("nightMinutes"))
        assertEquals("07:15", patch.getString("fallbackWakeTime"))
        assertTrue(patch.getBoolean("autoCancelOnWake"))
        // 写操作追加最新状态摘要（研究要求执行后回显）
        val json = JSONObject(outcome.output)
        assertTrue(json.has("state"))
        assertEquals("IDLE", json.getJSONObject("state").getString("phase"))
        assertTrue(json.getJSONObject("state").getBoolean("todayWouldRing"))
    }

    @Test
    fun `update_settings 拒绝白名单外字段`() {
        val outcome = exec(AiToolCatalog.UPDATE_SETTINGS, """{"alarmWeekdays":["MONDAY"]}""")
        assertTrue(outcome.isError)
        assertTrue(outcome.output.contains("不支持修改设置字段"))
        assertNull(facade.lastSettingsPatch)
    }

    @Test
    fun `update_settings 拒绝越界与错误类型`() {
        assertTrue(exec(AiToolCatalog.UPDATE_SETTINGS, """{"nightMinutes":30}""").isError)
        assertTrue(exec(AiToolCatalog.UPDATE_SETTINGS, """{"nightMinutes":"abc"}""").isError)
        assertTrue(exec(AiToolCatalog.UPDATE_SETTINGS, """{"cycleAlignment":"yes"}""").isError)
        assertTrue(exec(AiToolCatalog.UPDATE_SETTINGS, """{"fallbackWakeTime":"25:00"}""").isError)
        assertTrue(exec(AiToolCatalog.UPDATE_SETTINGS, "{}").isError)
    }

    @Test
    fun `set_manual_sleep schema 含 kind 枚举与 minutes 5-720 范围`() {
        val tool = AiToolCatalog.byName(AiToolCatalog.SET_MANUAL_SLEEP)!!
        val props = tool.parameters.getJSONObject("properties")
        assertEquals("string", props.getJSONObject("kind").getString("type"))
        val kindEnum = props.getJSONObject("kind").getJSONArray("enum")
        assertEquals(2, kindEnum.length())
        assertEquals("nap", kindEnum.getString(0))
        assertEquals("night", kindEnum.getString(1))
        val minutes = props.getJSONObject("minutes")
        assertEquals("integer", minutes.getString("type"))
        assertEquals(5, minutes.getInt("minimum"))
        assertEquals(720, minutes.getInt("maximum"))
        assertTrue(props.has("offsetMinutes"))
        // 工具描述要引导模型「用户给时长→minutes（2 小时=120）、没给时长→默认」
        assertTrue(tool.description.contains("午睡"))
        assertTrue(tool.description.contains("分钟"))
        assertTrue(tool.description.contains("默认"))
        // schema 变更 → 版本号递增（缓存前缀变更可追溯）
        assertEquals("v2", AiToolCatalog.SCHEMA_VERSION)
    }

    @Test
    fun `set_manual_sleep 午睡 2 小时映射 kind minutes offset 到 facade`() {
        val outcome = exec(
            AiToolCatalog.SET_MANUAL_SLEEP,
            """{"kind":"nap","minutes":120,"offsetMinutes":10}""",
        )
        assertFalse(outcome.isError)
        assertEquals(Triple("nap", 120, 10L), facade.lastSleepTimer)
        assertTrue(facade.calls.contains("toolStartSleepTimer"))
        assertFalse("不应再走旧的 toolManualSleep", facade.calls.contains("toolManualSleep"))
        val json = JSONObject(outcome.output)
        assertTrue(json.has("state")) // 写操作回显最新状态
        assertEquals("ARMED", json.getString("phase"))
    }

    @Test
    fun `set_manual_sleep 缺省参数使用默认时长并传 null`() {
        val outcome = exec(AiToolCatalog.SET_MANUAL_SLEEP)
        assertFalse(outcome.isError)
        assertEquals(Triple(null, null, 0L), facade.lastSleepTimer)

        exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"kind":"night","minutes":420}""")
        assertEquals(Triple("night", 420, 0L), facade.lastSleepTimer)
    }

    @Test
    fun `set_manual_sleep kind 大小写与中文同义归一化`() {
        exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"kind":"NAP"}""")
        assertEquals("nap", facade.lastSleepTimer?.first)
        exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"kind":"  小睡  "}""")
        assertEquals("nap", facade.lastSleepTimer?.first)
        exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"kind":"午睡","minutes":120}""")
        assertEquals("nap", facade.lastSleepTimer?.first)
        exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"kind":"NIGHT"}""")
        assertEquals("night", facade.lastSleepTimer?.first)
    }

    @Test
    fun `set_manual_sleep 非法 kind 报参数错误且不调用 facade`() {
        val bad = exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"kind":"sleep","minutes":120}""")
        assertTrue(bad.isError)
        assertTrue(bad.output.contains("nap/night"))
        assertNull(facade.lastSleepTimer)

        val badType = exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"kind":123,"minutes":120}""")
        assertTrue(badType.isError)
        assertNull(facade.lastSleepTimer)
    }

    @Test
    fun `set_manual_sleep minutes 越界与非整数报参数错误 边界值可用`() {
        for (bad in listOf("""{"minutes":4}""", """{"minutes":721}""", """{"minutes":"abc"}""")) {
            val outcome = exec(AiToolCatalog.SET_MANUAL_SLEEP, bad)
            assertTrue("应拒绝: $bad", outcome.isError)
            assertTrue(outcome.output.contains("minutes"))
        }
        assertNull(facade.lastSleepTimer)

        exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"minutes":5}""")
        assertEquals(5, facade.lastSleepTimer?.second)
        exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"minutes":720}""")
        assertEquals(720, facade.lastSleepTimer?.second)
    }

    @Test
    fun `set_manual_sleep facade 返回 ok false 标记工具错误`() {
        facade.sleepTimerResult = """{"ok":false,"error":"正在响铃，无法开始计时"}"""
        val outcome = exec(AiToolCatalog.SET_MANUAL_SLEEP, """{"kind":"nap","minutes":120}""")
        assertTrue(outcome.isError)
        assertTrue(outcome.output.contains("正在响铃"))
    }

    @Test
    fun `cancel_alarm 与 snooze_alarm`() {
        assertFalse(exec(AiToolCatalog.CANCEL_ALARM).isError)
        assertTrue(facade.calls.contains("toolCancelAlarm"))

        exec(AiToolCatalog.SNOOZE_ALARM)
        assertEquals(10, facade.lastSnoozeMinutes)
        exec(AiToolCatalog.SNOOZE_ALARM, """{"minutes":30}""")
        assertEquals(30, facade.lastSnoozeMinutes)
        assertTrue(exec(AiToolCatalog.SNOOZE_ALARM, """{"minutes":999}""").isError)
    }

    @Test
    fun `set_weekday_schedule 转换为 facade 字符串`() {
        val outcome = exec(
            AiToolCatalog.SET_WEEKDAY_SCHEDULE,
            """{"weekdays":["MONDAY","FRIDAY"]}""",
        )
        assertFalse(outcome.isError)
        assertEquals("MON,FRI", facade.lastWeekdays)
        assertTrue(JSONObject(outcome.output).has("state"))

        exec(AiToolCatalog.SET_WEEKDAY_SCHEDULE, """{"weekdays":[]}""")
        assertEquals("", facade.lastWeekdays)

        assertTrue(exec(AiToolCatalog.SET_WEEKDAY_SCHEDULE, """{"weekdays":["FUNDAY"]}""").isError)
        assertTrue(exec(AiToolCatalog.SET_WEEKDAY_SCHEDULE, """{"weekdays":"MON"}""").isError)
        assertTrue(exec(AiToolCatalog.SET_WEEKDAY_SCHEDULE, "{}").isError)
    }

    @Test
    fun `set_bedtime_reminder 校验必填 enabled`() {
        val outcome = exec(
            AiToolCatalog.SET_BEDTIME_REMINDER,
            """{"enabled":true,"leadMinutes":90}""",
        )
        assertFalse(outcome.isError)
        assertEquals(true to 90, facade.lastReminder)
        exec(AiToolCatalog.SET_BEDTIME_REMINDER, """{"enabled":false}""")
        assertEquals(false to null, facade.lastReminder)
        assertTrue(exec(AiToolCatalog.SET_BEDTIME_REMINDER, "{}").isError)
        assertTrue(exec(AiToolCatalog.SET_BEDTIME_REMINDER, """{"enabled":true,"leadMinutes":5}""").isError)
    }

    @Test
    fun `超长工具输出被截断`() {
        facade.snapshotResult = JSONObject()
            .put("ok", true)
            .put("big", "x".repeat(20_000))
            .toString()
        val outcome = exec(AiToolCatalog.GET_SLEEP_STATE)
        assertFalse(outcome.isError)
        assertTrue(outcome.output.length <= 8_100)
        assertTrue(outcome.output.contains("已截断"))
    }
}
