package com.halo.sleepchime.ui.theme

import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/**
 * 动效取用入口：一律从 `MaterialTheme.motionScheme` 取 spec，不硬编码 tween。
 * 唯一例外：[ringingPulse]（RINGING 的装饰性脉冲，见设计规范 §5.3）。
 */
object SleepChimeMotion {

    @Composable
    fun fastSpatial(): FiniteAnimationSpec<Float> =
        MaterialTheme.motionScheme.fastSpatialSpec()

    @Composable
    fun defaultSpatial(): FiniteAnimationSpec<Float> =
        MaterialTheme.motionScheme.defaultSpatialSpec()

    @Composable
    fun slowSpatial(): FiniteAnimationSpec<Float> =
        MaterialTheme.motionScheme.slowSpatialSpec()

    @Composable
    fun fastEffects(): FiniteAnimationSpec<Float> =
        MaterialTheme.motionScheme.fastEffectsSpec()

    @Composable
    fun defaultEffects(): FiniteAnimationSpec<Float> =
        MaterialTheme.motionScheme.defaultEffectsSpec()

    /** RINGING 睡眠球呼吸/光爆脉冲（decorative only）。 */
    val ringingPulse: InfiniteRepeatableSpec<Float>
        get() = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        )

    /** 星点漂移（极慢，仅装饰）。 */
    val starDrift: InfiniteRepeatableSpec<Float>
        get() = infiniteRepeatable(
            animation = tween(durationMillis = 60_000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        )
}
