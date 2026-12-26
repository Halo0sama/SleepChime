package com.halo.sleepchime.timetable

import com.halo.sleepchime.core.model.CourseEvent
import com.halo.sleepchime.core.model.Timetable
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * 课程表 JSON 编解码（org.json；用 Android runtime 自带实现，不新增运行时依赖）。
 *
 * 用途：SettingsStore 只存字符串 → `TimetableJson.encode(timetable)` 写入，读回
 * `TimetableJson.decode(json)`。设计原则：
 * - 带 `schemaVersion`，未来字段演进可兼容；
 * - decode 容错：JSON 坏 → null；单个 event 字段坏 → 跳过该 event，不影响其它；
 *   缺 `timeZoneId` 默认 Asia/Shanghai；
 * - 不持久化原始 ICS 文本（`Timetable` 里没有 rawText 字段；体积与隐私都更干净）；
 * - `excludedDates`（EXDATE）按 ISO 日期数组存取。
 *
 * 注意：JVM 单测里 android.jar 的 org.json 是 stub，需 `testImplementation("org.json:json")`
 * （仓库已配置），运行时仍用 Android 平台实现。
 */
object TimetableJson {

    const val SCHEMA_VERSION = 1

    private const val KEY_SCHEMA = "schemaVersion"
    private const val KEY_SOURCE = "sourceName"
    private const val KEY_IMPORTED_AT = "importedAt"
    private const val KEY_TZ = "timeZoneId"
    private const val KEY_EVENTS = "events"
    private const val DEFAULT_TIME_ZONE = "Asia/Shanghai"

    // ---------------------------------------------------------------- encode

    fun encode(timetable: Timetable): String {
        val root = JSONObject()
        root.put(KEY_SCHEMA, SCHEMA_VERSION)
        root.put(KEY_SOURCE, timetable.sourceName ?: JSONObject.NULL)
        root.put(KEY_IMPORTED_AT, timetable.importedAt.toEpochMilli())
        root.put(KEY_TZ, timetable.timeZoneId)
        val events = JSONArray()
        for (event in timetable.events) {
            events.put(encodeEvent(event))
        }
        root.put(KEY_EVENTS, events)
        return root.toString()
    }

    private fun encodeEvent(event: CourseEvent): JSONObject = JSONObject().apply {
        put("id", event.id)
        put("summary", event.summary)
        put("location", event.location ?: JSONObject.NULL)
        put("weekdays", JSONArray(event.weekdays.sortedBy { it.value }.map { it.name }))
        put("start", event.start.toString())
        put("end", event.end.toString())
        put("startDate", event.startDate.toString())
        put("endDate", event.endDate.toString())
        put("intervalWeeks", event.intervalWeeks)
        put("description", event.description ?: JSONObject.NULL)
        put("excludedDates", JSONArray(event.excludedDates.sorted().map { it.toString() }))
    }

    // ---------------------------------------------------------------- decode

    fun decode(json: String?): Timetable? {
        if (json.isNullOrBlank()) return null
        val root = try {
            JSONObject(json)
        } catch (_: Throwable) {
            return null
        }
        val eventsArray = root.optJSONArray(KEY_EVENTS) ?: JSONArray()
        val events = ArrayList<CourseEvent>(eventsArray.length())
        for (i in 0 until eventsArray.length()) {
            val obj = eventsArray.optJSONObject(i) ?: continue
            decodeEvent(obj)?.let { events += it }
        }
        val importedAtMillis = root.optLong(KEY_IMPORTED_AT, 0L)
        return Timetable(
            events = events.sortedWith(compareBy({ it.startDate }, { it.start }, { it.summary })),
            sourceName = root.optNullableString(KEY_SOURCE),
            importedAt = if (importedAtMillis > 0L) Instant.ofEpochMilli(importedAtMillis) else Instant.now(),
            timeZoneId = root.optString(KEY_TZ).takeIf { it.isNotBlank() } ?: DEFAULT_TIME_ZONE,
        )
    }

    private fun decodeEvent(obj: JSONObject): CourseEvent? {
        val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return null
        val summary = obj.optString("summary").takeIf { it.isNotBlank() } ?: return null
        val start = parseTime(obj.optString("start")) ?: return null
        val end = parseTime(obj.optString("end")) ?: return null
        val startDate = parseDate(obj.optString("startDate")) ?: return null
        val endDate = parseDate(obj.optString("endDate")) ?: startDate
        val weekdays = LinkedHashSet<DayOfWeek>()
        val weekdaysArray = obj.optJSONArray("weekdays")
        if (weekdaysArray != null) {
            for (i in 0 until weekdaysArray.length()) {
                val name = weekdaysArray.optString(i)
                runCatching { DayOfWeek.valueOf(name.uppercase()) }.getOrNull()?.let { weekdays += it }
            }
        }
        val excluded = LinkedHashSet<LocalDate>()
        val excludedArray = obj.optJSONArray("excludedDates")
        if (excludedArray != null) {
            for (i in 0 until excludedArray.length()) {
                parseDate(excludedArray.optString(i))?.let { excluded += it }
            }
        }
        return CourseEvent(
            id = id,
            summary = summary,
            location = obj.optNullableString("location"),
            weekdays = if (weekdays.isEmpty()) setOf(startDate.dayOfWeek) else weekdays,
            start = start,
            end = end,
            startDate = startDate,
            endDate = endDate,
            intervalWeeks = obj.optInt("intervalWeeks", 1).coerceIn(1, 52),
            description = obj.optNullableString("description"),
            excludedDates = excluded,
        )
    }

    private fun parseTime(raw: String?): LocalTime? {
        if (raw.isNullOrBlank()) return null
        return runCatching { LocalTime.parse(raw) }.getOrNull()
    }

    private fun parseDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        return runCatching { LocalDate.parse(raw) }.getOrNull()
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() }
    }
}
