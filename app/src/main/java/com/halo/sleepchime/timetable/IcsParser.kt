package com.halo.sleepchime.timetable

import com.halo.sleepchime.core.model.CourseEvent
import com.halo.sleepchime.core.model.Timetable
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * WakeUp（YZune）课程表 .ics 解析结果。
 *
 * 坏数据不抛异常：能解析的课程段照常返回，无法处理的行/事件进入 [errors]（跳过）或
 * [warnings]（容错处理）。UI 导入失败时用 [errors]/[warnings] 拼接可读提示。
 */
data class IcsParseResult(
    val timetable: Timetable,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    /** 无错误（warnings 不影响成功导入）。 */
    val ok: Boolean get() = errors.isEmpty()

    val hasCourses: Boolean get() = timetable.events.isNotEmpty()

    /** 给用户看的一句话诊断（去掉警告前缀，最多 3 条）。 */
    fun diagnosticsText(): String {
        val all = errors + warnings
        if (all.isEmpty()) return ""
        return all.take(3).joinToString("；")
    }
}

/**
 * ICS 解析器（纯 JVM，无 Android 依赖）。
 *
 * 支持范围（按真机 WakeUp 导出格式实测 + RFC 5545 常见子集）：
 * - VCALENDAR/VEVENT；忽略 VTIMEZONE/VALARM 内部属性（组件栈按深度过滤，避免 VALARM 的
 *   DESCRIPTION 覆盖课程描述）；
 * - 折行（CRLF/LF + 行首空格/Tab 续行）；
 * - 时间三种写法：`DTSTART;TZID=Asia/Shanghai:20260831T081500`、`DTSTART:...Z`（UTC）、
 *   `DTSTART:20260831T081500`（floating，按本机时区）；
 * - RRULE `FREQ=WEEKLY;INTERVAL=n;UNTIL=...`（UNTIL 支持 UTC / 本地 / 纯日期，统一换算为
 *   Instant 后比较，避免「周日 16:00Z = 本地周一 00:00」多算一周）、`COUNT`；
 * - EXDATE（多个值 / 带 TZID / 纯日期 → 按本地日期排除）；
 * - TEXT 转义 `\n \, \; \\`；SUMMARY/LOCATION/DESCRIPTION 反转义；
 * - 事件按 DTSTART 推导星期；BYDAY 非 WakeUp 格式，忽略并记 warning。
 *
 * 时区语义：[zone] 是「展示/存储时区」（默认本机）。TZID 事件先换算成 Instant，再落到
 * 展示时区的本地日期/时间；这样跨时区导出、UTC 导出都得到正确墙上时间。
 */
class IcsParser(private val zone: ZoneId = ZoneId.systemDefault()) {

    // ---------------------------------------------------------------- public

    fun parse(icsText: String, sourceName: String? = null): IcsParseResult {
        // 容忍 UTF-8 BOM（部分导出工具会带，否则首行 BEGIN:VCALENDAR 无法识别）
        val text = icsText.removePrefix("\uFEFF")
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val rawEvents = mutableListOf<RawEvent>()
        val zoneCache = HashMap<String, ZoneId>()

        var current: RawEvent? = null
        var calendarName: String? = null
        val stack = ArrayDeque<String>()

        for (line in unfold(text)) {
            if (line.isBlank()) continue
            val prop = parseProperty(line)
            if (prop == null) {
                if (line.length > 3) warnings += "无法解析的行：${line.take(60)}"
                continue
            }
            when (prop.name) {
                "BEGIN" -> {
                    val component = prop.value.trim().uppercase(Locale.ROOT)
                    stack.addLast(component)
                    if (component == "VEVENT") {
                        val parent = stack.elementAtOrNull(stack.size - 2)
                        if (stack.size == 1 || parent == "VCALENDAR") {
                            current = RawEvent(index = rawEvents.size + 1)
                        } else {
                            warnings += "发现嵌套 VEVENT（忽略）：${stack.joinToString(">")}"
                        }
                    }
                }

                "END" -> {
                    val component = prop.value.trim().uppercase(Locale.ROOT)
                    if (component == "VEVENT") {
                        current?.let { rawEvents += it }
                        current = null
                    }
                    popTo(stack, component)
                }

                else -> {
                    // X-WR-CALNAME 在 VCALENDAR 级，用于来源名
                    if (prop.name == "X-WR-CALNAME" && stack.size == 1 && stack.firstOrNull() == "VCALENDAR") {
                        calendarName = unescapeText(prop.value).takeIf { it.isNotBlank() }
                        continue
                    }
                    val event = current ?: continue
                    // 只接收 VEVENT 直接子属性；VALARM/VTIMEZONE 里的同名属性一律忽略。
                    if (stack.lastOrNull() != "VEVENT") continue
                    event.accept(prop, warnings)
                }
            }
        }
        // 文件在 VEVENT 内截断：尽量保留已读到的字段
        current?.let {
            warnings += "文件在事件中途结束，已尝试保留该事件"
            rawEvents += it
        }

        if (text.isBlank()) {
            errors += "ICS 内容为空"
        }
        if (rawEvents.isEmpty() && text.isNotBlank()) {
            errors += "未找到任何 VEVENT（可能不是 WakeUp 导出的课程表）"
        }

        val events = mutableListOf<CourseEvent>()
        for (raw in rawEvents) {
            val label = "事件#${raw.index}" + (raw.summary?.let { "（${it.take(16)}）" } ?: "")
            val event = buildEvent(raw, label, zoneCache, errors, warnings) ?: continue
            events += event
        }
        val sorted = events.sortedWith(compareBy({ it.startDate }, { it.start }, { it.summary }))
        val timetable = Timetable(
            events = sorted,
            sourceName = sourceName ?: calendarName ?: "WakeUp",
            importedAt = Instant.now(),
            timeZoneId = zone.id,
        )
        return IcsParseResult(timetable, errors.take(MAX_DIAGNOSTICS), warnings.take(MAX_DIAGNOSTICS))
    }

    // ---------------------------------------------------------------- event building

    private fun buildEvent(
        raw: RawEvent,
        label: String,
        zoneCache: MutableMap<String, ZoneId>,
        errors: MutableList<String>,
        warnings: MutableList<String>,
    ): CourseEvent? {
        val summary = raw.summary?.let { unescapeText(it) }?.trim()
        if (summary.isNullOrBlank()) {
            errors += "$label 缺少 SUMMARY，已跳过"
            return null
        }
        val dtStartProp = raw.dtStart
        if (dtStartProp == null) {
            errors += "$label 缺少 DTSTART，已跳过"
            return null
        }
        val dtStart = parseIcsDateTime(dtStartProp, label, zoneCache, warnings)
        if (dtStart == null) {
            errors += "$label DTSTART 无法解析：${dtStartProp.value.take(40)}，已跳过"
            return null
        }
        if (dtStart.dateOnly) {
            warnings += "$label 是全天事件（VALUE=DATE），课程表忽略"
            return null
        }
        val dtEndProp = raw.dtEnd
        val durationValue = raw.duration
        val dtEnd: IcsDateTime = when {
            dtEndProp != null -> {
                val parsed = parseIcsDateTime(dtEndProp, label, zoneCache, warnings)
                if (parsed == null || parsed.dateOnly) {
                    errors += "$label DTEND 无效，已跳过"
                    return null
                }
                parsed
            }

            durationValue != null -> {
                val minutes = parseIsoDurationMinutes(durationValue)
                if (minutes == null || minutes <= 0) {
                    errors += "$label DURATION 无法解析：${durationValue.take(24)}，已跳过"
                    return null
                }
                IcsDateTime(
                    date = dtStart.date,
                    time = dtStart.time.plusMinutes(minutes),
                    instant = dtStart.instant.plusSeconds(minutes * 60),
                    dateOnly = false,
                )
            }

            else -> {
                errors += "$label 缺少 DTEND/DURATION，已跳过"
                return null
            }
        }
        val durationMinutes = Duration.between(dtStart.instant, dtEnd.instant).toMinutes()
        if (durationMinutes <= 0) {
            errors += "$label DTEND 不晚于 DTSTART，已跳过"
            return null
        }
        // 没有 RRULE = 单次事件（DTSTART 当天只有一次课）
        val hasRecurrence = !raw.rRule.isNullOrBlank()
        val recurrence = if (hasRecurrence) {
            parseRRule(raw.rRule, label, warnings) ?: run {
                errors += "$label 的 RRULE 不受支持，已跳过"
                return null
            }
        } else {
            Recurrence()
        }
        val endDate = if (hasRecurrence) {
            computeEndDate(dtStart, recurrence, label, warnings)
        } else {
            dtStart.date
        }
        val excludedDates = mutableSetOf<LocalDate>()
        for (exDateProp in raw.exDateProps) {
            for (token in exDateProp.value.split(',')) {
                if (token.isBlank()) continue
                val single = IcsProperty(exDateProp.name, exDateProp.params, token.trim())
                val parsed = parseIcsDateTime(single, label, zoneCache, warnings)
                if (parsed == null) {
                    warnings += "$label 无法解析 EXDATE：${token.take(40)}"
                } else {
                    excludedDates += parsed.date
                }
            }
        }

        val endTime = dtStart.time.plusMinutes(durationMinutes)
        if (endTime <= dtStart.time) {
            warnings += "$label 上课时间跨午夜，结束时间按次日处理（当前模型只存时刻）"
        }
        return CourseEvent(
            id = raw.uid?.trim()?.takeIf { it.isNotBlank() } ?: "ics-event-${raw.index}",
            summary = summary,
            location = raw.location?.let { unescapeText(it) }?.trim()?.takeIf { it.isNotBlank() },
            weekdays = setOf(dtStart.date.dayOfWeek),
            start = dtStart.time,
            end = endTime,
            startDate = dtStart.date,
            endDate = endDate,
            intervalWeeks = recurrence.intervalWeeks,
            description = raw.description?.let { unescapeText(it) }?.trim()?.takeIf { it.isNotBlank() },
            excludedDates = excludedDates,
        )
    }

    // ---------------------------------------------------------------- duration

    /**
     * 解析 RFC 5545 DURATION（如 `PT1H35M`、`PT45M`、`P1DT2H`）→ 分钟数。
     * WakeUp 不使用 DURATION，但其他导出工具常见，作为 DTEND 的兼容替代。
     */
    private fun parseIsoDurationMinutes(value: String): Long? {
        val match = DURATION_PATTERN.matchEntire(value.trim().uppercase(Locale.ROOT)) ?: return null
        val groups = match.groupValues
        fun group(index: Int): Long = groups.getOrNull(index)?.toLongOrNull() ?: 0L
        val weeks = group(1)
        val days = group(2)
        val hours = group(3)
        val minutes = group(4)
        val seconds = group(5)
        return weeks * 7 * 24 * 60 + days * 24 * 60 + hours * 60 + minutes + seconds / 60
    }

    // ---------------------------------------------------------------- recurrence

    private data class Recurrence(
        val intervalWeeks: Int = 1,
        /** 包含边界的 UNTIL 瞬时；纯日期 UNTIL 已换算成当天 23:59:59.999 本地时间。 */
        val untilInstant: Instant? = null,
        val count: Int? = null,
    )

    private fun parseRRule(
        value: String?,
        label: String,
        warnings: MutableList<String>,
    ): Recurrence? {
        if (value.isNullOrBlank()) return Recurrence()
        var freq: String? = null
        var interval = 1
        var until: Instant? = null
        var count: Int? = null
        for (part in value.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = part.substring(0, eq).trim().uppercase(Locale.ROOT)
            val raw = part.substring(eq + 1).trim()
            when (key) {
                "FREQ" -> freq = raw.uppercase(Locale.ROOT)
                "INTERVAL" -> interval = raw.toIntOrNull()?.coerceIn(1, 52) ?: 1
                "UNTIL" -> until = parseUntil(raw, label, warnings)
                "COUNT" -> count = raw.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(MAX_COUNT)
                "BYDAY" -> warnings += "$label 忽略 BYDAY=$raw（WakeUp 不导出；按 DTSTART 星期处理）"
                "WKST", "BYMONTH", "BYSETPOS", "BYMONTHDAY" -> warnings += "$label 忽略 RRULE 参数 $key=$raw"
            }
        }
        val normalizedFreq = freq ?: return null
        if (normalizedFreq != "WEEKLY") {
            warnings += "$label RRULE FREQ=$normalizedFreq 不受支持（仅 WEEKLY）"
            return null
        }
        return Recurrence(intervalWeeks = interval, untilInstant = until, count = count)
    }

    private fun parseUntil(raw: String, label: String, warnings: MutableList<String>): Instant? {
        if (raw.isBlank()) return null
        // 纯日期：RFC 允许（VALUE=DATE），按“当天结束”作为包含边界
        if (raw.length == 8 && raw.all { it.isDigit() }) {
            val date = runCatching { LocalDate.parse(raw, DATE_FORMAT) }.getOrNull()
            if (date == null) {
                warnings += "$label UNTIL 日期无效：$raw"
                return null
            }
            return date.atTime(LocalTime.MAX).atZone(zone).toInstant()
        }
        val utc = raw.endsWith("Z", ignoreCase = true)
        val core = if (utc) raw.dropLast(1) else raw
        val local = parseLocalDateTime(core)
        if (local == null) {
            warnings += "$label UNTIL 无法解析：$raw"
            return null
        }
        val parseZone = if (utc) ZoneOffset.UTC else zone
        return local.atZone(parseZone).toInstant()
    }

    private fun computeEndDate(
        start: IcsDateTime,
        recurrence: Recurrence,
        label: String,
        warnings: MutableList<String>,
    ): LocalDate {
        recurrence.untilInstant?.let { until ->
            val local = until.atZone(zone)
            // WakeUp 的 UNTIL 是「周日 16:00Z」= 本地周一 00:00；
            // 此时“含当天”的最后一天应是前一天（否则会多展开一周）。
            return if (local.toLocalTime() == LocalTime.MIDNIGHT) {
                local.toLocalDate().minusDays(1)
            } else {
                local.toLocalDate()
            }
        }
        recurrence.count?.let { count ->
            return start.date.plusWeeks(((count - 1).toLong() * recurrence.intervalWeeks).coerceAtLeast(0))
        }
        warnings += "$label RRULE 无 UNTIL/COUNT，按 52 周上界处理"
        return start.date.plusWeeks(52)
    }

    // ---------------------------------------------------------------- date time

    private data class IcsDateTime(
        val date: LocalDate,
        val time: LocalTime,
        val instant: Instant,
        val dateOnly: Boolean,
    )

    private fun parseIcsDateTime(
        prop: IcsProperty,
        label: String,
        zoneCache: MutableMap<String, ZoneId>,
        warnings: MutableList<String>,
    ): IcsDateTime? {
        val raw = prop.value.trim()
        if (raw.isEmpty()) return null
        val dateOnlyHint = prop.params["VALUE"]?.equals("DATE", true) == true
        if (dateOnlyHint || (raw.length == 8 && raw.all { it.isDigit() })) {
            val date = runCatching { LocalDate.parse(raw, DATE_FORMAT) }.getOrNull() ?: return null
            return IcsDateTime(date, LocalTime.MIDNIGHT, date.atStartOfDay(zone).toInstant(), dateOnly = true)
        }
        val utc = raw.endsWith("Z", ignoreCase = true)
        val core = if (utc) raw.dropLast(1) else raw
        val local = parseLocalDateTime(core) ?: return null
        val tzid = prop.params["TZID"]?.trim()?.takeIf { it.isNotEmpty() && it != "UTC" }
        val parseZone = when {
            utc -> ZoneOffset.UTC
            tzid != null -> zoneCache.getOrPut(tzid) {
                runCatching { ZoneId.of(tzid) }.getOrElse {
                    warnings += "$label 未知 TZID=$tzid，按本机时区处理"
                    zone
                }
            }

            else -> zone // floating：按本机时区
        }
        val instant = local.atZone(parseZone).toInstant()
        val display = instant.atZone(zone)
        return IcsDateTime(display.toLocalDate(), display.toLocalTime(), instant, dateOnly = false)
    }

    private fun parseLocalDateTime(value: String): java.time.LocalDateTime? {
        val normalized = value.uppercase(Locale.ROOT)
        return runCatching { java.time.LocalDateTime.parse(normalized, DATETIME_SECONDS) }
            .recoverCatching { java.time.LocalDateTime.parse(normalized, DATETIME_MINUTES) }
            .getOrNull()
    }

    // ---------------------------------------------------------------- ics primitives

    private data class IcsProperty(
        val name: String,
        val params: Map<String, String>,
        val value: String,
    )

    /** 一个 VEVENT 的原始字段（解析后、构建 CourseEvent 前）。 */
    private class RawEvent(val index: Int) {
        var uid: String? = null
        var summary: String? = null
        var location: String? = null
        var description: String? = null
        var dtStart: IcsProperty? = null
        var dtEnd: IcsProperty? = null
        var duration: String? = null
        var rRule: String? = null
        val exDateProps: MutableList<IcsProperty> = mutableListOf()

        fun accept(prop: IcsProperty, warnings: MutableList<String>) {
            when (prop.name) {
                "UID" -> uid = prop.value
                "SUMMARY" -> summary = prop.value
                "LOCATION" -> location = prop.value
                "DESCRIPTION" -> description = prop.value
                "DTSTART" -> {
                    if (dtStart != null) warnings += "事件#$index 有多个 DTSTART，取最后一个"
                    dtStart = prop
                }

                "DTEND" -> {
                    if (dtEnd != null) warnings += "事件#$index 有多个 DTEND，取最后一个"
                    dtEnd = prop
                }

                "DURATION" -> duration = prop.value

                "RRULE" -> {
                    if (rRule != null) warnings += "事件#$index 有多个 RRULE，仅取第一个"
                    else rRule = prop.value
                }

                "EXDATE" -> exDateProps += prop
                else -> Unit
            }
        }
    }

    private fun unfold(raw: String): List<String> {
        val out = ArrayList<String>()
        for (rawLine in raw.split('\n')) {
            val line = rawLine.removeSuffix("\r")
            if (line.isEmpty()) continue
            if ((line[0] == ' ' || line[0] == '\t') && out.isNotEmpty()) {
                out[out.size - 1] = out.last() + line.substring(1)
            } else {
                out.add(line)
            }
        }
        return out
    }

    private fun parseProperty(line: String): IcsProperty? {
        var quoted = false
        var colon = -1
        for (i in line.indices) {
            val c = line[i]
            when {
                c == '"' -> quoted = !quoted
                c == ':' && !quoted -> {
                    colon = i
                    break
                }
            }
        }
        if (colon <= 0) return null
        val head = line.substring(0, colon)
        val value = line.substring(colon + 1)
        val segments = splitOutsideQuotes(head, ';')
        if (segments.isEmpty()) return null
        val name = segments.first().trim().substringAfterLast('.').uppercase(Locale.ROOT)
        if (name.isEmpty()) return null
        val params = LinkedHashMap<String, String>()
        for (segment in segments.drop(1)) {
            val eq = segment.indexOf('=')
            if (eq <= 0) continue
            val key = segment.substring(0, eq).trim().uppercase(Locale.ROOT)
            var paramValue = segment.substring(eq + 1).trim()
            if (paramValue.length >= 2 && paramValue.first() == '"' && paramValue.last() == '"') {
                paramValue = paramValue.substring(1, paramValue.length - 1)
            }
            params[key] = paramValue
        }
        return IcsProperty(name, params, value)
    }

    private fun splitOutsideQuotes(value: String, delimiter: Char): List<String> {
        val parts = ArrayList<String>()
        val builder = StringBuilder()
        var quoted = false
        for (c in value) {
            when {
                c == '"' -> {
                    quoted = !quoted
                    builder.append(c)
                }

                c == delimiter && !quoted -> {
                    parts.add(builder.toString())
                    builder.clear()
                }

                else -> builder.append(c)
            }
        }
        parts.add(builder.toString())
        return parts
    }

    private fun popTo(stack: ArrayDeque<String>, component: String) {
        if (stack.isEmpty()) return
        if (stack.last() == component) {
            stack.removeLast()
            return
        }
        val index = stack.indexOfLast { it == component }
        if (index >= 0) {
            while (stack.size > index) stack.removeLast()
        }
    }

    /** ICS TEXT 反转义：`\n`→换行、`\\`→反斜杠、`\,`→逗号、`\;`→分号。 */
    internal fun unescapeText(value: String): String {
        if (!value.contains('\\')) return value
        val builder = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    'n', 'N' -> builder.append('\n')
                    '\\' -> builder.append('\\')
                    ',', ';' -> builder.append(next)
                    else -> builder.append(next)
                }
                i += 2
            } else {
                builder.append(c)
                i++
            }
        }
        return builder.toString()
    }

    companion object {
        private const val MAX_DIAGNOSTICS = 100
        private const val MAX_COUNT = 500
        private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT)
        private val DATETIME_SECONDS: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.ROOT)
        private val DATETIME_MINUTES: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmm", Locale.ROOT)
        private val DURATION_PATTERN = Regex("""P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?""")
    }
}
