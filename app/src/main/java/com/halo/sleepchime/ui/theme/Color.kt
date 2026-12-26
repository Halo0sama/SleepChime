package com.halo.sleepchime.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// ---------------------------------------------------------------------------
// 眠钟品牌色：夜息（默认，深色） / 晨光（浅色）
// 取值与对比度见 docs/design/m3-expressive-spec.md §2
// ---------------------------------------------------------------------------

/** 夜息 / 深色。默认主题。 */
fun nightColorScheme(): ColorScheme = darkColorScheme(
    primary = Color(0xFFC6BFFF),
    onPrimary = Color(0xFF241A4D),
    primaryContainer = Color(0xFF483A86),
    onPrimaryContainer = Color(0xFFE9E1FF),
    inversePrimary = Color(0xFF5F4EB8),
    secondary = Color(0xFFA9D6FF),
    onSecondary = Color(0xFF003046),
    secondaryContainer = Color(0xFF0E4A66),
    onSecondaryContainer = Color(0xFFCDE9FF),
    tertiary = Color(0xFFFFCFA3),
    onTertiary = Color(0xFF3F2400),
    tertiaryContainer = Color(0xFF5C3A12),
    onTertiaryContainer = Color(0xFFFFE1C4),
    background = Color(0xFF0A0912),
    onBackground = Color(0xFFE8E4FF),
    surface = Color(0xFF101019),
    onSurface = Color(0xFFE8E4FF),
    surfaceVariant = Color(0xFF1C1830),
    onSurfaceVariant = Color(0xFFC9C3E6),
    surfaceTint = Color(0xFFC6BFFF),
    inverseSurface = Color(0xFFE8E4FF),
    inverseOnSurface = Color(0xFF1B1730),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8F89B4),
    outlineVariant = Color(0xFF46416B),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF2E2848),
    surfaceDim = Color(0xFF0A0912),
    surfaceContainerLowest = Color(0xFF0D0B17),
    surfaceContainerLow = Color(0xFF171426),
    surfaceContainer = Color(0xFF1B1730),
    surfaceContainerHigh = Color(0xFF221D3A),
    surfaceContainerHighest = Color(0xFF2A2446),
    primaryFixed = Color(0xFFE9E1FF),
    primaryFixedDim = Color(0xFFC6BFFF),
    onPrimaryFixed = Color(0xFF1D1145),
    onPrimaryFixedVariant = Color(0xFF483A86),
    secondaryFixed = Color(0xFFCDE9FF),
    secondaryFixedDim = Color(0xFFA9D6FF),
    onSecondaryFixed = Color(0xFF001E2E),
    onSecondaryFixedVariant = Color(0xFF0E4A66),
    tertiaryFixed = Color(0xFFFFE1C4),
    tertiaryFixedDim = Color(0xFFFFCFA3),
    onTertiaryFixed = Color(0xFF271300),
    onTertiaryFixedVariant = Color(0xFF5C3A12),
)

/** 晨光 / 浅色。 */
fun morningColorScheme(): ColorScheme = lightColorScheme(
    primary = Color(0xFF5446A8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE5DEFF),
    onPrimaryContainer = Color(0xFF201457),
    inversePrimary = Color(0xFFC6BFFF),
    secondary = Color(0xFF17608A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC8E6FF),
    onSecondaryContainer = Color(0xFF001E2E),
    tertiary = Color(0xFF7A5200),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDEA6),
    onTertiaryContainer = Color(0xFF271300),
    background = Color(0xFFFAF6FF),
    onBackground = Color(0xFF1B1730),
    surface = Color(0xFFFAF6FF),
    onSurface = Color(0xFF1B1730),
    surfaceVariant = Color(0xFFE8E2FA),
    onSurfaceVariant = Color(0xFF49436B),
    surfaceTint = Color(0xFF5446A8),
    inverseSurface = Color(0xFF312D44),
    inverseOnSurface = Color(0xFFF3EEFF),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    outline = Color(0xFF6F6789),
    outlineVariant = Color(0xFFC9C2E0),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFAF6FF),
    surfaceDim = Color(0xFFD8D2EC),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5F1FF),
    surfaceContainer = Color(0xFFEFEAFF),
    surfaceContainerHigh = Color(0xFFE8E2FA),
    surfaceContainerHighest = Color(0xFFE1DBF4),
    primaryFixed = Color(0xFFE5DEFF),
    primaryFixedDim = Color(0xFFC6BFFF),
    onPrimaryFixed = Color(0xFF201457),
    onPrimaryFixedVariant = Color(0xFF5446A8),
    secondaryFixed = Color(0xFFC8E6FF),
    secondaryFixedDim = Color(0xFFA9D6FF),
    onSecondaryFixed = Color(0xFF001E2E),
    onSecondaryFixedVariant = Color(0xFF17608A),
    tertiaryFixed = Color(0xFFFFDEA6),
    tertiaryFixedDim = Color(0xFFFFCFA3),
    onTertiaryFixed = Color(0xFF271300),
    onTertiaryFixedVariant = Color(0xFF7A5200),
)

// ---------------------------------------------------------------------------
// 语义色：叠加在 M3 ColorScheme 之上，动态取色时自动跟随角色派生
// ---------------------------------------------------------------------------

/** 眠钟语义色（入睡检测 / 手环校准 / 权限告警 / 闹钟 / 手动 / 就绪）。 */
data class SleepChimeColors(
    val onset: Color,
    val onsetContainer: Color,
    val onOnsetContainer: Color,
    val calibrated: Color,
    val calibratedContainer: Color,
    val onCalibratedContainer: Color,
    val manual: Color,
    val alarm: Color,
    val alarmContainer: Color,
    val onAlarmContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
)

/** 夜息语义色（显式品牌值；仅用于静态主题。动态取色走 [semanticColorsFor]）。 */
fun nightSleepChimeColors(): SleepChimeColors = SleepChimeColors(
    onset = Color(0xFFA9D6FF),
    onsetContainer = Color(0xFF0E4A66),
    onOnsetContainer = Color(0xFFCDE9FF),
    calibrated = Color(0xFFFFCFA3),
    calibratedContainer = Color(0xFF5C3A12),
    onCalibratedContainer = Color(0xFFFFE1C4),
    manual = Color(0xFFC9C3E6),
    alarm = Color(0xFFC6BFFF),
    alarmContainer = Color(0xFF483A86),
    onAlarmContainer = Color(0xFFE9E1FF),
    warning = Color(0xFFFFB4AB),
    warningContainer = Color(0xFF93000A),
    onWarningContainer = Color(0xFFFFDAD6),
    success = Color(0xFF9DE8D2),
    successContainer = Color(0xFF123A35),
    onSuccessContainer = Color(0xFFB9F5E7),
)

/** 晨光语义色。 */
fun morningSleepChimeColors(): SleepChimeColors = SleepChimeColors(
    onset = Color(0xFF17608A),
    onsetContainer = Color(0xFFC8E6FF),
    onOnsetContainer = Color(0xFF001E2E),
    calibrated = Color(0xFF7A5200),
    calibratedContainer = Color(0xFFFFDEA6),
    onCalibratedContainer = Color(0xFF271300),
    manual = Color(0xFF49436B),
    alarm = Color(0xFF5446A8),
    alarmContainer = Color(0xFFE5DEFF),
    onAlarmContainer = Color(0xFF201457),
    warning = Color(0xFFB3261E),
    warningContainer = Color(0xFFF9DEDC),
    onWarningContainer = Color(0xFF410E0B),
    success = Color(0xFF0F6B5A),
    successContainer = Color(0xFFC6F2E8),
    onSuccessContainer = Color(0xFF00201B),
)

/** 从任意 ColorScheme 派生语义色——动态取色（Material You）下保持语义映射不脱节。 */
fun semanticColorsFor(scheme: ColorScheme): SleepChimeColors = SleepChimeColors(
    onset = scheme.secondary,
    onsetContainer = scheme.secondaryContainer,
    onOnsetContainer = scheme.onSecondaryContainer,
    calibrated = scheme.tertiary,
    calibratedContainer = scheme.tertiaryContainer,
    onCalibratedContainer = scheme.onTertiaryContainer,
    manual = scheme.onSurfaceVariant,
    alarm = scheme.primary,
    alarmContainer = scheme.primaryContainer,
    onAlarmContainer = scheme.onPrimaryContainer,
    warning = scheme.error,
    warningContainer = scheme.errorContainer,
    onWarningContainer = scheme.onErrorContainer,
    success = scheme.tertiary,
    successContainer = scheme.tertiaryContainer,
    onSuccessContainer = scheme.onTertiaryContainer,
)

val LocalSleepChimeColors = staticCompositionLocalOf { nightSleepChimeColors() }

/** `MaterialTheme.sleepChimeColors` 语义色入口。 */
val MaterialTheme.sleepChimeColors: SleepChimeColors
    @Composable
    @ReadOnlyComposable
    get() = LocalSleepChimeColors.current
