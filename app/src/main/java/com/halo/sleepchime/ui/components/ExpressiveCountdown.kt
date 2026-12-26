package com.halo.sleepchime.ui.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.halo.sleepchime.ui.theme.countdownSizeFor
import com.halo.sleepchime.ui.theme.countdownTextStyle
import com.halo.sleepchime.ui.util.formatCountdownPadded
import kotlin.math.roundToLong

/** 秒数 → 无障碍描述（不逐秒播报，每分钟更新即可）。 */
fun countdownDescription(totalSeconds: Long): String {
    val s = totalSeconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return when {
        h > 0 -> "距离响铃还有 $h 小时 $m 分"
        m > 0 -> "距离响铃还有 $m 分 $sec 秒"
        else -> "距离响铃还有 $sec 秒"
    }
}

/**
 * 首页 ARMED 大倒计时：tabular figures、宽度自适应字号。
 */
@Composable
fun ExpressiveCountdown(
    seconds: Long,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    maxSize: TextUnit? = null,
) {
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val widthDp = constraints.maxWidth.toFloat() / density.density
        val size = maxSize ?: countdownSizeFor(widthDp, density.fontScale)
        Text(
            text = formatCountdownPadded(seconds),
            style = countdownTextStyle(size).copy(color = color),
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics {
                contentDescription = countdownDescription(seconds)
            },
        )
    }
}

/**
 * 大时钟（RINGING 的当前时间 / 结算展示）。
 */
@Composable
fun BigClock(
    timeText: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val widthDp = constraints.maxWidth.toFloat() / density.density
        val size = (widthDp * 0.22f).coerceIn(52f, 96f).sp
        Text(
            text = timeText,
            style = countdownTextStyle(size).copy(color = color),
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

/** 圆环式“夜间进度”（当前睡眠进度），用于 ARMED。 */
@Composable
fun sleepProgress(fraction: Float): Float = fraction.coerceIn(0f, 1f)

@Composable
fun progressPercent(fraction: Float): Long = (fraction.coerceIn(0f, 1f) * 100f).roundToLong()

/** 便于首页/历史页共用的横排数字（tabular）。 */
@Composable
fun TabularNumber(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleLargeEmphasized,
) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Text(
            text = text,
            style = style.copy(fontFeatureSettings = "tnum"),
            color = color,
            maxLines = 1,
        )
    }
}
