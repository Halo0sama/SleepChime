package com.halo.sleepchime.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * 主题形状 token（比 M3 默认更圆，但仍克制）。
 * 使用位置见 docs/design/m3-expressive-spec.md §4.1。
 */
fun sleepChimeShapes(): Shapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
    largeIncreased = RoundedCornerShape(24.dp),
    extraLargeIncreased = RoundedCornerShape(34.dp),
    extraExtraLarge = RoundedCornerShape(48.dp),
)
