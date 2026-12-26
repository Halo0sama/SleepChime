package com.halo.sleepchime.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * 数值步进器（− / 值 / ＋），v1.1 从 Settings 抽出的通用组件，v0.2 供 Settings 与计划页共用。
 */
@Composable
fun NumberStepper(
    value: Int,
    min: Int,
    max: Int,
    step: Int,
    suffix: String,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val canDecrease = enabled && value > min
    val canIncrease = enabled && value < max
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = { if (canDecrease) onChange((value - step).coerceAtLeast(min)) },
            enabled = canDecrease,
            modifier = Modifier
                .width(44.dp)
                .semantics { contentDescription = "减少 $step$suffix" },
        ) { Text("−", style = MaterialTheme.typography.titleMediumEmphasized) }
        Text(
            text = "$value$suffix",
            style = MaterialTheme.typography.titleSmallEmphasized.copy(
                fontFeatureSettings = "tnum",
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        )
        TextButton(
            onClick = { if (canIncrease) onChange((value + step).coerceAtMost(max)) },
            enabled = canIncrease,
            modifier = Modifier
                .width(44.dp)
                .semantics { contentDescription = "增加 $step$suffix" },
        ) { Text("＋", style = MaterialTheme.typography.titleMediumEmphasized) }
    }
}
