package com.halo.sleepchime.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 「云雀」头像：M3 Expressive 形状（SoftBurst）+ 星点，无网络图片。
 * 用于 Home 顶栏入口、聊天欢迎态、Settings AI 区。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ButlerAvatar(
    size: Dp = 40.dp,
    modifier: Modifier = Modifier,
    showWarningDot: Boolean = false,
    contentDescription: String = "打开云雀",
    onClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialShapes.SoftBurst.toShape()
    val clickable = if (onClick != null) {
        Modifier.clickable(onClick = onClick)
    } else {
        Modifier
    }.semantics { this.contentDescription = contentDescription }
    Box(modifier = modifier.size(size).then(clickable), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            scheme.primaryContainer,
                            scheme.primaryContainer.copy(alpha = 0.72f),
                            scheme.tertiaryContainer.copy(alpha = 0.55f),
                        ),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = scheme.onPrimaryContainer,
                modifier = Modifier.size(size * 0.46f),
            )
        }
        if (showWarningDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(8.dp)
                    .background(scheme.error, CircleShape)
                    .border(1.dp, scheme.background, CircleShape),
            )
        }
    }
}
