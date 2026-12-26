package com.halo.sleepchime.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import com.halo.sleepchime.core.model.Phase
import com.halo.sleepchime.ui.theme.sleepChimeColors

/**
 * 「睡眠球」形状：随三态在 Circle → Cookie9Sided → SoftBurst 之间 morph。
 *
 * 用 [Shape.createOutline] 实现（而不是在 Canvas 里手写矩阵），与 material3
 * `RoundedPolygon.toShape()` 的做法一致：单位归一化多边形按组件尺寸缩放后居中。
 * 形状对象随动画进度每帧重建（clip/background 才能逐帧更新）；Morph 本体缓存复用。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private object OrbMorphs {
    val circleToCookie: Morph = Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided)
    val cookieToBurst: Morph = Morph(MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private class SleepOrbMorphShape(private val progress: Float) : Shape {

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val value = progress.coerceIn(0f, 2f)
        val path = Path()
        if (value <= 1f) {
            OrbMorphs.circleToCookie.toPath(progress = value, path = path, startAngle = 0)
        } else {
            OrbMorphs.cookieToBurst.toPath(progress = value - 1f, path = path, startAngle = 0)
        }
        val matrix = Matrix().apply { scale(x = size.width, y = size.height) }
        path.transform(matrix)
        path.translate(size.center - path.getBounds().center)
        return Outline.Generic(path)
    }
}

/**
 * 品牌核心图形「睡眠球」：三态形状 morph + 呼吸/自转 + 渐变光晕。
 * 形状技术来自 material3 1.5.0-alpha29 的 MaterialShapes + graphics-shapes Morph（实验 API）。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SleepOrb(
    phase: Phase,
    modifier: Modifier = Modifier,
    size: Dp = 220.dp,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.sleepChimeColors

    val target = when (phase) {
        Phase.IDLE -> 0f
        Phase.ARMED -> 1f
        Phase.RINGING -> 2f
    }
    val morph by animateFloatAsState(
        targetValue = target,
        animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
        label = "orbMorph",
    )
    // 形状随进度每帧重建（Morph 本体缓存），保证 clip/border 逐帧更新。
    val shape: Shape = remember(morph) { SleepOrbMorphShape(morph) }

    val transition = rememberInfiniteTransition(label = "orb")
    val breath by transition.animateFloat(
        initialValue = if (phase == Phase.RINGING) 0.95f else 0.985f,
        targetValue = if (phase == Phase.RINGING) 1.07f else 1.012f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (phase == Phase.RINGING) 900 else 4800,
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "orbBreath",
    )
    val rotate by transition.animateFloat(
        initialValue = 0f,
        targetValue = if (phase == Phase.ARMED) 4f else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 24000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "orbRotate",
    )

    val coreColor: Color = if (phase == Phase.RINGING) semantic.calibrated else scheme.primary
    val edgeColor: Color = if (phase == Phase.RINGING) semantic.calibratedContainer else scheme.primaryContainer
    val innerPadding = size * 0.045f

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        // 装饰层：呼吸缩放 + 缓慢自转（内容层不参与变换）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = breath
                    scaleY = breath
                    rotationZ = rotate
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                },
        ) {
            // 外层光晕
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                coreColor.copy(alpha = 0.20f),
                                coreColor.copy(alpha = 0.06f),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
            // 形状填充
            Box(
                Modifier
                    .matchParentSize()
                    .padding(innerPadding)
                    .clip(shape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                coreColor.copy(alpha = 0.42f),
                                edgeColor.copy(alpha = 0.55f),
                                scheme.surfaceContainerHigh.copy(alpha = 0.92f),
                            ),
                        ),
                    ),
            )
            // 形状描边
            Box(
                Modifier
                    .matchParentSize()
                    .padding(innerPadding)
                    .border(
                        width = 1.dp,
                        color = scheme.outlineVariant.copy(alpha = 0.35f),
                        shape = shape,
                    ),
            )
        }
        content()
    }
}
