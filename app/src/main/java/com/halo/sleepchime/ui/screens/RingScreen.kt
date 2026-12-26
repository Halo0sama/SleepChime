package com.halo.sleepchime.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.core.model.AppUiState
import com.halo.sleepchime.core.model.Phase
import com.halo.sleepchime.ui.components.BigClock
import com.halo.sleepchime.ui.components.ChipTone
import com.halo.sleepchime.ui.components.SleepOrb
import com.halo.sleepchime.ui.components.SourceBadge
import com.halo.sleepchime.ui.components.StatusChip
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.formatDate
import com.halo.sleepchime.ui.util.formatElapsed
import com.halo.sleepchime.ui.util.formatNowClock
import com.halo.sleepchime.ui.util.formatWeekday
import com.halo.sleepchime.ui.util.kindLabel
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

/**
 * 全屏响铃页。签名冻结：由 RingActivity 或 AppRoot 调用。
 * 负责视觉与交互回调，不直接操作 Repository。
 */
@Composable
fun RingScreen(
    state: AppUiState,
    onDismiss: () -> Unit,
    onSnooze: (Int) -> Unit,
) {
    // 响铃页会被独立的 RingActivity 直接 setContent，因此这里自带主题；
    // 响铃固定品牌夜息（晨光色 + 深色底），不使用动态取色，避免壁纸色破坏"第一束光"。
    com.halo.sleepchime.ui.theme.SleepChimeTheme(
        themeMode = com.halo.sleepchime.ui.theme.ThemeMode.NIGHT,
        dynamicColor = false,
    ) {
        RingContent(state = state, onDismiss = onDismiss, onSnooze = onSnooze)
    }
}

@Composable
private fun RingContent(
    state: AppUiState,
    onDismiss: () -> Unit,
    onSnooze: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors
    val plan = state.plan
    val nowMillis by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1000)
        }
    }
    val sleptMinutes = plan?.let {
        Duration.between(it.onsetAt, Instant.ofEpochMilli(nowMillis)).toMinutes().coerceAtLeast(0)
    }
    val snoozeMinutes = state.settings.snoozeMinutes

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .drawBehind {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            semantic.calibrated.copy(alpha = 0.32f),
                            semantic.calibratedContainer.copy(alpha = 0.22f),
                            scheme.background,
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.26f),
                        radius = size.height * 0.95f,
                    ),
                )
            }
            .safeDrawingPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                StatusChip("眠钟 · 该起床了", tone = ChipTone.CALIBRATED)
                Text(
                    text = "${formatDate(Instant.ofEpochMilli(nowMillis))} ${formatWeekday(Instant.ofEpochMilli(nowMillis))}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.weight(1f))

            Box(contentAlignment = Alignment.Center) {
                SleepOrb(phase = Phase.RINGING, size = 264.dp)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    BigClock(
                        timeText = formatNowClock(nowMillis),
                        color = scheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "该起床啦",
                        style = MaterialTheme.typography.headlineLargeEmphasized,
                        color = scheme.onSurface,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Text(
                text = buildString {
                    if (sleptMinutes != null) append("已睡 ${formatElapsed(sleptMinutes)}")
                    plan?.let {
                        append(" · ")
                        append(kindLabel(it.kind))
                    }
                },
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                plan?.let { SourceBadge(it.source) }
                if ((plan?.snoozeCount ?: 0) > 0) {
                    Spacer(Modifier.width(8.dp))
                    StatusChip("第 ${plan?.snoozeCount} 次稍后", tone = ChipTone.ONSET)
                }
            }

            Spacer(Modifier.weight(1f))

            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                shape = MaterialTheme.shapes.largeIncreased,
            ) {
                Icon(Icons.Rounded.WbSunny, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("我起来了", style = MaterialTheme.typography.titleMediumEmphasized)
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = { onSnooze(snoozeMinutes) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = MaterialTheme.shapes.large,
            ) {
                Text("稍后 $snoozeMinutes 分钟")
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "闹钟将持续响铃，直到你选择操作",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
