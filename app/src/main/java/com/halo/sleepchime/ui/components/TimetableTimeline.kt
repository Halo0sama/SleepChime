package com.halo.sleepchime.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.core.model.CourseOccurrence
import com.halo.sleepchime.ui.util.formatCourseLine
import com.halo.sleepchime.ui.util.formatRelativeDay
import com.halo.sleepchime.ui.util.formatTime
import com.halo.sleepchime.ui.util.formatWeekdayCompact
import java.time.LocalDate

private const val START_MINUTE = 7 * 60
private const val END_MINUTE = 22 * 60

/** 课程色板（沿用主题 token；按课程名稳定分配）。 */
@Composable
fun rememberCoursePalette(): List<Pair<Color, Color>> {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme) {
        listOf(
            scheme.secondaryContainer to scheme.onSecondaryContainer,
            scheme.tertiaryContainer to scheme.onTertiaryContainer,
            scheme.primaryContainer to scheme.onPrimaryContainer,
            scheme.surfaceContainerHighest to scheme.onSurface,
        )
    }
}

@Composable
fun courseColorFor(summary: String, courseNames: List<String>): Color {
    val palette = rememberCoursePalette()
    val index = courseNames.indexOf(summary)
    val safe = if (index < 0) 0 else index % palette.size
    return palette[safe].first
}

/**
 * 未来 N 天课程时间轴（复用 v1.1 History 的 Canvas 时间轴风格）：
 * x = 天列，y = 07:00–22:00；今天列高亮；块 = 课程区间。
 */
@Composable
fun TimetableTimeline(
    occurrences: List<CourseOccurrence>,
    days: List<LocalDate>,
    today: LocalDate,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val byDay = remember(occurrences) { occurrences.groupBy { it.date } }
    val courseNames = remember(occurrences) { occurrences.map { it.summary }.distinct().sorted() }
    val palette = rememberCoursePalette()
    val hourLabels = listOf("07:00", "10:00", "13:00", "16:00", "19:00", "22:00")

    androidx.compose.foundation.layout.Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(172.dp)
                .semantics { contentDescription = "未来 ${days.size} 天课程时间轴，共 ${occurrences.size} 节课" },
        ) {
            Column(
                modifier = Modifier
                    .width(44.dp)
                    .fillMaxHeight()
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                hourLabels.forEach {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(vertical = 2.dp),
            ) {
                val dayCount = days.size.coerceAtLeast(1)
                val slot = size.width / dayCount
                val barWidth = (slot * 0.62f).coerceAtLeast(3.dp.toPx())
                val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                val span = (END_MINUTE - START_MINUTE).toFloat()

                // 网格
                val grid = scheme.outlineVariant.copy(alpha = 0.5f)
                (0..5).forEach { i ->
                    val y = size.height * (i / 5f)
                    drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                }

                days.forEachIndexed { index, date ->
                    val columnLeft = slot * index
                    if (date == today) {
                        drawRoundRect(
                            color = scheme.primary.copy(alpha = 0.07f),
                            topLeft = Offset(columnLeft + 1.dp.toPx(), 0f),
                            size = Size(slot - 2.dp.toPx(), size.height),
                            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                        )
                    }
                    byDay[date].orEmpty().sortedBy { it.start }.forEach { course ->
                        val start = course.start.hour * 60 + course.start.minute
                        val end = course.end.hour * 60 + course.end.minute
                        val from = start.coerceIn(START_MINUTE, END_MINUTE)
                        val to = end.coerceIn(START_MINUTE, END_MINUTE)
                        if (to <= from) return@forEach
                        val top = (from - START_MINUTE) / span * size.height
                        val bottom = (to - START_MINUTE) / span * size.height
                        val blockHeight = (bottom - top).coerceAtLeast(4.dp.toPx())
                        val colorIndex = courseNames.indexOf(course.summary).let { if (it < 0) 0 else it % palette.size }
                        drawRoundRect(
                            color = palette[colorIndex].first,
                            topLeft = Offset(columnLeft + (slot - barWidth) / 2f, top),
                            size = Size(barWidth, blockHeight),
                            cornerRadius = corner,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth().padding(start = 44.dp)) {
            days.forEach { date ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = formatWeekdayCompact(date.dayOfWeek),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (date == today) scheme.primary else scheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${date.monthValue}/${date.dayOfMonth}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (date == today) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
            }
        }
        // 图例
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            courseNames.take(6).forEach { name ->
                val color = courseColorFor(name, courseNames)
                Box(Modifier.size(8.dp).background(color, CircleShape))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = name,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
            }
            if (courseNames.size > 6) {
                Text(
                    text = "+${courseNames.size - 6}",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 未来 N 天逐日课程列表（时间轴的可读版，每天列出课程块+地点+节次）。 */
@Composable
fun TimetableDayList(
    occurrences: List<CourseOccurrence>,
    days: List<LocalDate>,
    today: LocalDate,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val byDay = remember(occurrences) { occurrences.groupBy { it.date } }
    Column(modifier = modifier) {
        days.forEach { date ->
            val courses = byDay[date].orEmpty().sortedBy { it.start }
            if (courses.isEmpty()) return@forEach
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(
                    text = formatRelativeDay(date, today),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = if (date == today) scheme.primary else scheme.onSurface,
                )
                courses.forEach { course ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = formatCourseLine(course),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                }
            }
        }
    }
}

/** v0.2.1 紧凑课表：一行摘要（范围 · 节数 · 下一节）+ 最多 [maxItems] 条紧凑课次。 */
@Composable
fun TimetableCompactSummary(
    occurrences: List<CourseOccurrence>,
    today: LocalDate,
    rangeLabel: String,
    modifier: Modifier = Modifier,
    maxItems: Int = 3,
) {
    val scheme = MaterialTheme.colorScheme
    val sorted = remember(occurrences) { occurrences.sortedWith(compareBy({ it.date }, { it.start })) }
    val upcoming = sorted.filter { it.date >= today }
    Column(modifier = modifier.fillMaxWidth()) {
        val first = (upcoming.ifEmpty { sorted }).firstOrNull()
        Text(
            text = buildString {
                append("$rangeLabel · ${sorted.size} 节课")
                first?.let {
                    append(" · 最近 ")
                    append(formatRelativeDay(it.date, today).substringBefore(' '))
                    append(" ")
                    append(formatTime(it.start))
                    append(" ")
                    append(it.summary)
                }
            },
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
        )
        val rows = (upcoming.ifEmpty { sorted }).take(maxItems)
        rows.forEach { occurrence ->
            Spacer(Modifier.height(6.dp))
            CompactCourseRow(occurrence = occurrence, today = today)
        }
        if (upcoming.isEmpty() && sorted.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "本范围课程已结束，可切换「未来 7 天」查看。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CompactCourseRow(occurrence: CourseOccurrence, today: LocalDate) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = formatRelativeDay(occurrence.date, today).substringBefore(' '),
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.width(48.dp),
        )
        Text(
            text = "${formatTime(occurrence.start)}",
            style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
            color = scheme.primary,
            modifier = Modifier.width(52.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = occurrence.summary,
                style = MaterialTheme.typography.titleSmallEmphasized,
                maxLines = 1,
            )
            val meta = listOfNotNull(
                occurrence.location?.takeIf { it.isNotBlank() },
                occurrence.periodLabel?.takeIf { it.isNotBlank() },
                "${formatTime(occurrence.start)}–${formatTime(occurrence.end)}",
            ).joinToString(" · ")
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
