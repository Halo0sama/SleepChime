package com.halo.sleepchime.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.sleepchime.core.model.DetectionSource
import com.halo.sleepchime.ui.theme.SleepChimeMotion
import com.halo.sleepchime.ui.theme.sleepChimeColors
import com.halo.sleepchime.ui.util.sourceLabel
import kotlin.math.min
import kotlin.random.Random

// ---------------------------------------------------------------------------
// 状态 chip / 徽章
// ---------------------------------------------------------------------------

enum class ChipTone { NEUTRAL, ARMED, READY, WARN, ONSET, CALIBRATED, DEMO }

@Composable
fun chipColors(tone: ChipTone): Pair<Color, Color> {
    val semantic = MaterialTheme.sleepChimeColors
    val scheme = MaterialTheme.colorScheme
    return when (tone) {
        ChipTone.NEUTRAL -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
        ChipTone.ARMED -> semantic.alarmContainer to semantic.onAlarmContainer
        ChipTone.READY -> semantic.successContainer to semantic.onSuccessContainer
        ChipTone.WARN -> semantic.warningContainer to semantic.onWarningContainer
        ChipTone.ONSET -> semantic.onsetContainer to semantic.onOnsetContainer
        ChipTone.CALIBRATED -> semantic.calibratedContainer to semantic.onCalibratedContainer
        ChipTone.DEMO -> scheme.surfaceContainerHigh to scheme.onSurfaceVariant
    }
}

@Composable
fun StatusChip(
    text: String,
    modifier: Modifier = Modifier,
    tone: ChipTone = ChipTone.NEUTRAL,
    icon: ImageVector? = null,
) {
    val (container, content) = chipColors(tone)
    Surface(modifier = modifier, shape = CircleShape, color = container, contentColor = content) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
            }
            Text(text = text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun SourceBadge(source: DetectionSource?, modifier: Modifier = Modifier) {
    val tone = when (source) {
        DetectionSource.DND -> ChipTone.ONSET
        DetectionSource.HEALTH_CONNECT -> ChipTone.CALIBRATED
        DetectionSource.MANUAL -> ChipTone.NEUTRAL
        DetectionSource.DEMO -> ChipTone.DEMO
        else -> ChipTone.NEUTRAL
    }
    val icon = when (source) {
        DetectionSource.DND -> Icons.Rounded.DoNotDisturbOn
        DetectionSource.HEALTH_CONNECT -> Icons.Rounded.MonitorHeart
        DetectionSource.MANUAL -> Icons.Filled.Check
        DetectionSource.DEMO -> Icons.Filled.PlayArrow
        else -> Icons.Filled.Check
    }
    StatusChip(text = sourceLabel(source), tone = tone, icon = icon, modifier = modifier)
}

/** 圆点脉冲指示器（守护中）。 */
@Composable
fun PulsingDot(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "dot")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1200), RepeatMode.Reverse),
        label = "dotAlpha",
    )
    Box(
        modifier = modifier
            .size(8.dp)
            .background(color.copy(alpha = alpha), CircleShape),
    )
}

// ---------------------------------------------------------------------------
// 卡片 / 分组 / 统计
// ---------------------------------------------------------------------------

@Composable
fun SleepChimeCard(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = MaterialTheme.shapes.large,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    outlined: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val clickable = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Surface(
        modifier = modifier.then(clickable),
        shape = shape,
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = if (outlined) {
            androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant,
            )
        } else {
            null
        },
    ) {
        Column(modifier = Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (trailing != null) trailing()
    }
}

@Composable
fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    tone: Color = MaterialTheme.colorScheme.onSurface,
    caption: String? = null,
) {
    SleepChimeCard(modifier = modifier, shape = MaterialTheme.shapes.medium) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                color = tone,
            )
            if (unit != null) {
                Spacer(Modifier.width(2.dp))
                Text(
                    text = unit,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
        }
        if (caption != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 权限 tile
// ---------------------------------------------------------------------------

enum class TileState { OK, MISSING, UNKNOWN }

@Composable
fun PermissionTile(
    icon: ImageVector,
    title: String,
    description: String,
    state: TileState,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val semantic = MaterialTheme.sleepChimeColors
    val tone = when (state) {
        TileState.OK -> semantic.success
        TileState.MISSING -> semantic.warning
        TileState.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    SleepChimeCard(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        onClick = onClick,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = tone.copy(alpha = 0.14f), contentColor = tone) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmallEmphasized)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(10.dp))
            when (state) {
                TileState.OK -> Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = "已完成",
                    tint = tone,
                    modifier = Modifier.size(22.dp),
                )

                TileState.MISSING -> StatusChip("待授权", tone = ChipTone.WARN)
                TileState.UNKNOWN -> StatusChip("未知", tone = ChipTone.NEUTRAL)
            }
        }
        if (state != TileState.OK && actionLabel != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** 权限健康卡片里的迷你状态行（可点）。 */
@Composable
fun PermissionMiniRow(
    title: String,
    ok: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val semantic = MaterialTheme.sleepChimeColors
    val tone = if (ok) semantic.success else semantic.warning
    val clickable = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickable)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(tone, CircleShape),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (ok) "已就绪" else "去授权",
            style = MaterialTheme.typography.labelMedium,
            color = if (ok) semantic.success else tone,
        )
    }
}

// ---------------------------------------------------------------------------
// 装饰：星点背景 / 波浪进度 / 加载遮罩
// ---------------------------------------------------------------------------

@Composable
fun StarField(modifier: Modifier = Modifier, starCount: Int = 24, alpha: Float = 0.32f) {
    val stars = remember(starCount) {
        val random = Random(42)
        List(starCount) {
            // x, y, radius(px 基准), speed
            floatArrayOf(
                random.nextFloat(),
                random.nextFloat(),
                0.7f + random.nextFloat() * 1.3f,
                0.4f + random.nextFloat() * 0.8f,
            )
        }
    }
    val transition = rememberInfiniteTransition(label = "stars")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = SleepChimeMotion.starDrift,
        label = "starDrift",
    )
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier) {
        stars.forEach { star ->
            val x = star[0] * size.width
            val y = ((star[1] + drift * 0.02f * star[3]) % 1f) * size.height
            drawCircle(
                color = color.copy(alpha = alpha * (0.45f + star[3] * 0.55f)),
                radius = star[2] * density * 0.8f,
                center = Offset(x, y),
            )
        }
    }
}

@Composable
fun WavyProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    labelStart: String? = null,
    labelEnd: String? = null,
) {
    val p = progress.coerceIn(0f, 1f)
    Column(modifier = modifier) {
        LinearWavyProgressIndicator(
            progress = { p },
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        if (labelStart != null || labelEnd != null) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = labelStart.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = labelEnd.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoadingOverlay(visible: Boolean, text: String = "正在处理…", modifier: Modifier = Modifier) {
    if (!visible) return
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
            .clickable(onClick = {})
            .semantics { liveRegion = LiveRegionMode.Polite },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LoadingIndicator(modifier = Modifier.size(44.dp))
                Spacer(Modifier.height(12.dp))
                Text(text = text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 空态 / 确认弹窗
// ---------------------------------------------------------------------------

@Composable
fun EmptyState(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    ctaText: String? = null,
    onCta: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 40.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(shape = CircleShape, color = scheme.surfaceContainerHigh) {
            Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(56.dp)) {
                    val brush = Brush.radialGradient(
                        colors = listOf(
                            scheme.primary.copy(alpha = 0.85f),
                            scheme.primaryContainer.copy(alpha = 0.35f),
                        ),
                    )
                    drawCircle(brush = brush, radius = min(size.width, size.height) * 0.42f)
                    drawCircle(
                        color = scheme.primary,
                        radius = min(size.width, size.height) * 0.46f,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.2.dp.toPx()),
                    )
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(text = title, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (ctaText != null && onCta != null) {
            Spacer(Modifier.height(20.dp))
            TextButton(onClick = onCta) { Text(ctaText) }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLargeEmphasized) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = confirmText,
                    color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        shape = MaterialTheme.shapes.extraLarge,
    )
}

/** 通用警告条（权限缺失 / 错误提示）。 */
@Composable
fun WarningBanner(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.sleepChimeColors
    val clickable = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(clickable),
        shape = MaterialTheme.shapes.medium,
        color = colors.warningContainer,
        contentColor = colors.onWarningContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
    }
}

/** 插画：月牙 + 星点（无网络图片，纯 Canvas）。 */
@Composable
fun MoonIllustration(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Canvas(modifier = modifier) {
        val r = min(size.width, size.height) * 0.32f
        val outerCenter = Offset(size.width * 0.50f, size.height * 0.50f)
        val innerCenter = Offset(outerCenter.x + r * 0.30f, outerCenter.y - r * 0.12f)
        // 外圈光晕
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(color.copy(alpha = 0.16f), Color.Transparent),
                center = outerCenter,
                radius = r * 2.1f,
            ),
            radius = r * 2.0f,
            center = outerCenter,
        )
        // 月牙：外圆 XOR 内圆（偏移的内圆完全落在外圆内，得到干净的月牙）
        val crescent = Path().apply {
            fillType = PathFillType.EvenOdd
            addOval(
                androidx.compose.ui.geometry.Rect(center = outerCenter, radius = r),
            )
            addOval(
                androidx.compose.ui.geometry.Rect(center = innerCenter, radius = r * 0.68f),
            )
        }
        drawPath(
            path = crescent,
            brush = Brush.radialGradient(
                colors = listOf(
                    color.copy(alpha = 0.96f),
                    color.copy(alpha = 0.60f),
                ),
                center = Offset(outerCenter.x - r * 0.25f, outerCenter.y - r * 0.25f),
                radius = r * 1.5f,
            ),
        )
        // 星点
        drawCircle(color.copy(alpha = 0.45f), radius = r * 0.055f, center = Offset(size.width * 0.22f, size.height * 0.26f))
        drawCircle(color.copy(alpha = 0.30f), radius = r * 0.040f, center = Offset(size.width * 0.79f, size.height * 0.22f))
        drawCircle(color.copy(alpha = 0.38f), radius = r * 0.048f, center = Offset(size.width * 0.80f, size.height * 0.74f))
    }
}

/** 睡眠球里的小月亮图标（替代 emoji）。 */
@Composable
fun TinyMoonIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val r = min(size.width, size.height) * 0.42f
        val crescent = Path().apply {
            fillType = PathFillType.EvenOdd
            addOval(
                androidx.compose.ui.geometry.Rect(
                    center = Offset(size.width * 0.45f, size.height * 0.42f),
                    radius = r,
                ),
            )
            addOval(
                androidx.compose.ui.geometry.Rect(
                    center = Offset(size.width * 0.57f, size.height * 0.35f),
                    radius = r * 0.75f,
                ),
            )
        }
        drawPath(crescent, color = color)
    }
}
