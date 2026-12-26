package com.halo.sleepchime.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/** 主题模式：夜息（默认）/ 晨光 / 跟随系统。 */
enum class ThemeMode { NIGHT, MORNING, SYSTEM }

fun ThemeMode.isDark(systemDark: Boolean): Boolean = when (this) {
    ThemeMode.NIGHT -> true
    ThemeMode.MORNING -> false
    ThemeMode.SYSTEM -> systemDark
}

/** 解析出的主题信息（测试与预览用）。 */
data class ResolvedTheme(val dark: Boolean, val scheme: ColorScheme, val dynamic: Boolean)

@Composable
fun rememberResolvedTheme(themeMode: ThemeMode, dynamicColor: Boolean): ResolvedTheme {
    val dark = themeMode.isDark(isSystemInDarkTheme())
    val context = LocalContext.current
    return remember(dark, dynamicColor, context) {
        val canDynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        if (canDynamic) {
            runCatching {
                val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                ResolvedTheme(dark, scheme, dynamic = true)
            }.getOrElse {
                ResolvedTheme(
                    dark = dark,
                    scheme = if (dark) nightColorScheme() else morningColorScheme(),
                    dynamic = false,
                )
            }
        } else {
            ResolvedTheme(
                dark = dark,
                scheme = if (dark) nightColorScheme() else morningColorScheme(),
                dynamic = false,
            )
        }
    }
}

/**
 * 眠钟主题：Material 3 Expressive。
 * - 夜间为默认主题（不随系统变浅色，直到用户选择"跟随系统"）。
 * - 动态取色（Material You）失败自动回退品牌色。
 */
@Composable
fun SleepChimeTheme(
    themeMode: ThemeMode = ThemeMode.NIGHT,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val resolved = rememberResolvedTheme(themeMode, dynamicColor)
    val semantic = if (resolved.dynamic) {
        semanticColorsFor(resolved.scheme)
    } else if (resolved.dark) {
        nightSleepChimeColors()
    } else {
        morningSleepChimeColors()
    }

    val view = LocalView.current
    val context = LocalContext.current
    SideEffect {
        (context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !resolved.dark
                isAppearanceLightNavigationBars = !resolved.dark
            }
        }
    }

    CompositionLocalProvider(LocalSleepChimeColors provides semantic) {
        MaterialExpressiveTheme(
            colorScheme = resolved.scheme,
            motionScheme = MotionScheme.expressive(),
            shapes = sleepChimeShapes(),
            typography = SleepChimeTypography,
            content = content,
        )
    }
}
