package com.halo.sleepchime.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.core.AppRepository
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.core.model.Phase
import com.halo.sleepchime.core.model.shortLabel
import com.halo.sleepchime.core.model.sortedWeekdays
import com.halo.sleepchime.ui.components.BedtimeReminderCard
import com.halo.sleepchime.ui.components.ChipTone
import com.halo.sleepchime.ui.components.ConfirmDialog
import com.halo.sleepchime.ui.components.LoadingOverlay
import com.halo.sleepchime.ui.components.RecommendationCard
import com.halo.sleepchime.ui.components.SectionHeader
import com.halo.sleepchime.ui.components.SleepChimeCard
import com.halo.sleepchime.ui.components.StatusChip
import com.halo.sleepchime.ui.components.TimetableCompactSummary
import com.halo.sleepchime.ui.components.TimetableDayList
import com.halo.sleepchime.ui.components.TimetableTimeline
import com.halo.sleepchime.ui.components.WeekdayPreset
import com.halo.sleepchime.ui.components.WeekdaySelector
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.formatImportTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

private enum class PlanRange { WEEK, NEXT_7 }

/**
 * v0.2「计划」页：响铃日 / 作息建议 / 睡前提醒 / 课程表（导入 + 时间轴 + 逐日列表）。
 */
@Composable
fun PlanScreen(
    state: AppUiState,
    repository: AppRepository,
    contentPadding: PaddingValues = PaddingValues(),
    onOpenSettings: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var range by rememberSaveable { mutableStateOf(PlanRange.WEEK) }
    var importing by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var confirmClearTimetable by remember { mutableStateOf(false) }
    var confirmApplyRecommendation by remember { mutableStateOf(false) }
    var showAllClasses by rememberSaveable { mutableStateOf(false) }

    val recommendation = state.recommendation
    LaunchedEffect(Unit) {
        repository.refreshRecommendation()
        repository.refreshAiStatus()
    }
    LaunchedEffect(recommendation?.generatedAt) {
        if (recommendation != null) refreshing = false
    }

    fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    fun readAndImport(uri: Uri) {
        scope.launch {
            importing = true
            importError = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("无法读取文件")
                    val name = queryDisplayName(uri) ?: "WakeUp.ics"
                    repository.importTimetable(text, name)
                }.getOrElse { Result.failure(it) }
            }
            importing = false
            result.onFailure { importError = it.message ?: "导入失败，请确认是 WakeUp 导出的 .ics 文件" }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(::readAndImport)
    }
    fun launchImport() {
        runCatching { importLauncher.launch(arrayOf("text/calendar", "application/octet-stream", "*/*")) }
    }

    val today = LocalDate.now()
    val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val days: List<LocalDate> = when (range) {
        PlanRange.WEEK -> (0..6).map { weekStart.plusDays(it.toLong()) }
        PlanRange.NEXT_7 -> (0..6).map { today.plusDays(it.toLong()) }
    }
    val occurrencesInRange = state.upcomingClasses.filter { it.date in days }
    val dataDays = state.upcomingClasses.map { it.date }.distinct()
    val missingCoverage = range == PlanRange.NEXT_7 && dataDays.size < 7

    val todayRinging = settingsAllowsToday(state)
    val lockedDays: Set<DayOfWeek> = when {
        state.demoRunning -> DayOfWeek.entries.toSet()
        state.phase == Phase.ARMED || state.phase == Phase.RINGING -> setOf(today.dayOfWeek)
        else -> emptySet()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("计划", style = MaterialTheme.typography.headlineMediumEmphasized)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "本周作息与课程",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = ::launchImport,
                    modifier = Modifier.semantics { contentDescription = "导入课程表" },
                ) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.width(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("导入")
                }
            }
            Spacer(Modifier.height(16.dp))

            // ① 响铃日
            SleepChimeCard(shape = MaterialTheme.shapes.largeIncreased) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionHeader("响铃日", modifier = Modifier.weight(1f))
                    StatusChip(
                        text = state.settings.alarmWeekdays.shortLabel(),
                        tone = alarmWeekdayTone(state),
                    )
                }
                Spacer(Modifier.height(10.dp))
                WeekdaySelector(
                    selected = state.settings.alarmWeekdays,
                    onToggle = { day ->
                        repository.updateSettings { s ->
                            val next = if (day in s.alarmWeekdays) s.alarmWeekdays - day else s.alarmWeekdays + day
                            s.copy(alarmWeekdays = next)
                        }
                    },
                    onPreset = { preset ->
                        repository.updateSettings { s ->
                            s.copy(
                                alarmWeekdays = when (preset) {
                                    WeekdayPreset.WORKDAYS -> setOf(
                                        DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                                        DayOfWeek.THURSDAY, DayOfWeek.FRIDAY,
                                    )

                                    WeekdayPreset.EVERYDAY -> DayOfWeek.entries.toSet()
                                    WeekdayPreset.OFF -> emptySet()
                                },
                            )
                        }
                    },
                    lockedDays = lockedDays,
                )
                Spacer(Modifier.height(8.dp))
                if (lockedDays.isNotEmpty()) {
                    Text(
                        text = if (state.demoRunning) "演示中，响铃日暂不可改。"
                        else "今天已生效，明天起按新设置。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = if (state.settings.napAlarmsAlwaysOn) "白天小睡不受响铃日限制"
                    else "白天小睡也按响铃日",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(12.dp))

            // ② 作息建议
            RecommendationCard(
                recommendation = recommendation,
                loading = refreshing || (recommendation == null && state.timetable.imported),
                error = null,
                todayRinging = todayRinging,
                ringingDayLabel = shortWeekday(today.dayOfWeek),
                onRetry = {
                    refreshing = true
                    repository.refreshRecommendation()
                },
                onApply = { confirmApplyRecommendation = true },
                onOpenSettings = onOpenSettings,
                onImportTimetable = ::launchImport,
            )
            Spacer(Modifier.height(12.dp))

            // ③ 睡前提醒
            BedtimeReminderCard(
                reminder = state.reminder,
                notifPermission = state.permissions.notifications,
                onChangeEnabled = { enabled ->
                    repository.updateSettings { it.copy(bedtimeReminderEnabled = enabled) }
                    repository.refreshRecommendation()
                },
                onLeadChange = { minutes ->
                    repository.updateSettings { it.copy(bedtimeReminderLeadMinutes = minutes) }
                    repository.refreshRecommendation()
                },
                onRetry = { repository.refreshRecommendation() },
            )
            Spacer(Modifier.height(12.dp))

            // ④ 课程表
            SleepChimeCard(shape = MaterialTheme.shapes.largeIncreased) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionHeader("课程表", modifier = Modifier.weight(1f))
                    StatusChip(
                        text = if (state.timetable.imported) "已导入 ${state.timetable.courseCount} 门" else "未导入",
                        tone = if (state.timetable.imported) ChipTone.READY else ChipTone.NEUTRAL,
                    )
                }
                if (state.timetable.imported) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = buildString {
                                append(state.timetable.sourceName ?: "WakeUp.ics")
                                append(" · ${state.timetable.courseCount} 门课")
                                state.timetable.importedAt?.let { append(" · ${formatImportTime(it)}") }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { contentDescription = "课程表已导入" },
                        )
                        TextButton(onClick = ::launchImport) { Text("重新导入") }
                    }
                    Spacer(Modifier.height(8.dp))
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = range == PlanRange.WEEK,
                            onClick = {
                                range = PlanRange.WEEK
                                showAllClasses = false
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            label = { Text("本周") },
                        )
                        SegmentedButton(
                            selected = range == PlanRange.NEXT_7,
                            onClick = {
                                range = PlanRange.NEXT_7
                                showAllClasses = false
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            label = { Text("未来 7 天") },
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    if (occurrencesInRange.isEmpty() && state.upcomingClasses.isNotEmpty()) {
                        Text(
                            text = if (range == PlanRange.WEEK) {
                                "本周剩余日期没有课程；可切换到「未来 7 天」查看后续课程。"
                            } else {
                                "未来 7 天暂无课程。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    TimetableTimeline(
                        occurrences = occurrencesInRange,
                        days = days,
                        today = today,
                    )
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = scheme.outlineVariant)
                    Spacer(Modifier.height(10.dp))
                    if (occurrencesInRange.isEmpty()) {
                        Text(
                            text = if (range == PlanRange.WEEK) {
                                "本周没有课程。"
                            } else {
                                "未来 7 天没有课程。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    } else {
                        TimetableCompactSummary(
                            occurrences = occurrencesInRange,
                            today = today,
                            rangeLabel = if (range == PlanRange.WEEK) "本周" else "未来 7 天",
                        )
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            onClick = { showAllClasses = !showAllClasses },
                            modifier = Modifier.semantics {
                                contentDescription = if (showAllClasses) "收起全部课程" else "展开全部课程"
                            },
                        ) {
                            Text(if (showAllClasses) "收起全部 ▴" else "展开全部 ▾")
                        }
                        if (showAllClasses) {
                            HorizontalDivider(color = scheme.outlineVariant)
                            Spacer(Modifier.height(4.dp))
                            TimetableDayList(
                                occurrences = occurrencesInRange,
                                days = days,
                                today = today,
                            )
                        }
                    }
                    if (missingCoverage) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "课程表当前仅展开最近 ${dataDays.size} 天，更多日期会在同步后显示。",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = { confirmClearTimetable = true },
                        modifier = Modifier.semantics { contentDescription = "移除课程表" },
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.width(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("移除课程表")
                    }
                } else {
                    Spacer(Modifier.height(12.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "还没有课程表",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "在 WakeUp 课程表里导出 .ics，再导入到这里，作息建议会避开早课。",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = ::launchImport,
                            modifier = Modifier.semantics { contentDescription = "导入课程表" },
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.width(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("导入 WakeUp 课程表（.ics）")
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "支持 WakeUp 导出的 .ics 文件（含 RRULE/EXDATE）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                text = "作息建议基于睡眠科学与课程表/历史，不替代医疗建议。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.navigationBarsPadding())
            Spacer(Modifier.height(20.dp))
        }

        LoadingOverlay(visible = importing, text = "正在解析课程表…")
    }

    if (importError != null) {
        ConfirmDialog(
            title = "导入失败",
            text = importError.orEmpty(),
            confirmText = "重新选择",
            onConfirm = {
                importError = null
                launchImport()
            },
            onDismiss = { importError = null },
        )
    }
    if (confirmClearTimetable) {
        ConfirmDialog(
            title = "移除课程表？",
            text = "将删除本机已导入的课程表，作息建议会回到无课程数据的模式。",
            confirmText = "移除",
            danger = true,
            onConfirm = {
                confirmClearTimetable = false
                repository.clearTimetable()
            },
            onDismiss = { confirmClearTimetable = false },
        )
    }
    if (confirmApplyRecommendation) {
        val rec = state.recommendation
        val bedText = rec?.let { com.halo.sleepchime.ui.util.formatClock(it.recommendedBedtime) } ?: "--:--"
        ConfirmDialog(
            title = "按建议设置今晚",
            text = "将开启睡前提醒：$bedText 提醒你上床。\n检测到你入睡后，眠钟会照常把闹钟设在你睡够目标时长时。",
            confirmText = "开启提醒",
            onConfirm = {
                confirmApplyRecommendation = false
                repository.updateSettings { it.copy(bedtimeReminderEnabled = true) }
                repository.refreshRecommendation()
                repository.postMessage("已按建议开启睡前提醒", "建议 $bedText 上床；睡前 ${state.settings.bedtimeReminderLeadMinutes} 分钟提醒")
            },
            onDismiss = { confirmApplyRecommendation = false },
        )
    }
}

private fun settingsAllowsToday(state: AppUiState): Boolean =
    state.settings.alarmWeekdays.contains(LocalDate.now().dayOfWeek)

private fun alarmWeekdayTone(state: AppUiState): ChipTone = when {
    state.settings.alarmWeekdays.isEmpty() -> ChipTone.WARN
    state.settings.alarmWeekdays.size == 7 -> ChipTone.READY
    else -> ChipTone.NEUTRAL
}

private fun shortWeekday(day: DayOfWeek): String = when (day) {
    DayOfWeek.MONDAY -> "周一"
    DayOfWeek.TUESDAY -> "周二"
    DayOfWeek.WEDNESDAY -> "周三"
    DayOfWeek.THURSDAY -> "周四"
    DayOfWeek.FRIDAY -> "周五"
    DayOfWeek.SATURDAY -> "周六"
    DayOfWeek.SUNDAY -> "周日"
}
