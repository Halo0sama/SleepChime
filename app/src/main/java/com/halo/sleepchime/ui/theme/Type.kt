package com.halo.sleepchime.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** 系统字体；Emphasized 角色由 Material3 Typography 默认提供。 */
val SleepChimeTypography: Typography = Typography()

/**
 * 等宽大数字样式（tabular figures）。倒计时/时钟必须使用，避免每秒跳动。
 * 若个别 ROM 字体不支持 `tnum`，[com.halo.sleepchime.ui.components.ExpressiveCountdown]
 * 还会按固定槽位布局兜底。
 */
fun countdownTextStyle(
    size: TextUnit,
    weight: FontWeight = FontWeight.Medium,
): TextStyle = TextStyle(
    fontFeatureSettings = "tnum",
    fontWeight = weight,
    fontSize = size,
    lineHeight = size * 1.04f,
    letterSpacing = (-1).sp,
)

/** 倒计时可用宽度/字体缩放 → 字号档位（96/84/72/60sp 逻辑）。 */
fun countdownSizeFor(maxWidthDp: Float, fontScale: Float): TextUnit {
    val base = when {
        maxWidthDp >= 400f -> 84f
        maxWidthDp >= 340f -> 72f
        maxWidthDp >= 280f -> 64f
        else -> 56f
    }
    val scaled = if (fontScale > 1.3f) base / fontScale.coerceAtMost(2f) else base
    return scaled.coerceAtLeast(40f).sp
}
