package com.imediax.tunnel.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val LocalTunnelColors = staticCompositionLocalOf { DarkTunnelColors }

object TunnelTheme {
    val colors: TunnelColors
        @Composable
        @ReadOnlyComposable
        get() = LocalTunnelColors.current
}

private val TunnelDarkColorScheme = darkColorScheme(
    primary = DarkTunnelColors.accentPrimary,
    onPrimary = DarkTunnelColors.accentOnPrimary,
    primaryContainer = DarkTunnelColors.bubbleMe,
    onPrimaryContainer = DarkTunnelColors.bubbleMeText,
    secondary = DarkTunnelColors.accentSecondary,
    onSecondary = DarkTunnelColors.bgCanvas,
    secondaryContainer = DarkTunnelColors.bgElevated,
    onSecondaryContainer = DarkTunnelColors.textPrimary,
    background = DarkTunnelColors.bgCanvas,
    onBackground = DarkTunnelColors.textPrimary,
    surface = DarkTunnelColors.bgSurface,
    onSurface = DarkTunnelColors.textPrimary,
    surfaceVariant = DarkTunnelColors.bgElevated,
    onSurfaceVariant = DarkTunnelColors.textSecondary,
    surfaceContainerLowest = DarkTunnelColors.bgInset,
    surfaceContainerLow = DarkTunnelColors.bgCanvas,
    surfaceContainer = DarkTunnelColors.bgSurface,
    surfaceContainerHigh = DarkTunnelColors.bgElevated,
    surfaceContainerHighest = DarkTunnelColors.bgElevated,
    outline = DarkTunnelColors.borderSubtle,
    outlineVariant = DarkTunnelColors.borderHighlight,
    error = DarkTunnelColors.dangerPrimary,
    onError = DarkTunnelColors.dangerOnPrimary,
    errorContainer = DarkTunnelColors.dangerSoft,
    onErrorContainer = DarkTunnelColors.dangerPrimary,
)

private val TunnelLightColorScheme = lightColorScheme(
    primary = LightTunnelColors.accentPrimary,
    onPrimary = LightTunnelColors.accentOnPrimary,
    primaryContainer = LightTunnelColors.bubbleMe,
    onPrimaryContainer = LightTunnelColors.bubbleMeText,
    secondary = LightTunnelColors.accentSecondary,
    onSecondary = LightTunnelColors.accentOnPrimary,
    secondaryContainer = LightTunnelColors.bgElevated,
    onSecondaryContainer = LightTunnelColors.textPrimary,
    background = LightTunnelColors.bgCanvas,
    onBackground = LightTunnelColors.textPrimary,
    surface = LightTunnelColors.bgSurface,
    onSurface = LightTunnelColors.textPrimary,
    surfaceVariant = LightTunnelColors.bgElevated,
    onSurfaceVariant = LightTunnelColors.textSecondary,
    surfaceContainerLowest = LightTunnelColors.bgSurface,
    surfaceContainerLow = LightTunnelColors.bgCanvas,
    surfaceContainer = LightTunnelColors.bgSurface,
    surfaceContainerHigh = LightTunnelColors.bgElevated,
    surfaceContainerHighest = LightTunnelColors.bgInset,
    outline = LightTunnelColors.borderSubtle,
    outlineVariant = LightTunnelColors.borderHighlight,
    error = LightTunnelColors.dangerPrimary,
    onError = LightTunnelColors.dangerOnPrimary,
    errorContainer = LightTunnelColors.dangerSoft,
    onErrorContainer = LightTunnelColors.dangerPrimary,
)

private val TunnelTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.1).sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.6.sp,
    ),
)

@Composable
fun TunnelTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val colors = if (useDark) DarkTunnelColors else LightTunnelColors
    val materialScheme = if (useDark) TunnelDarkColorScheme else TunnelLightColorScheme

    CompositionLocalProvider(LocalTunnelColors provides colors) {
        MaterialTheme(
            colorScheme = materialScheme,
            typography = TunnelTypography,
            content = content,
        )
    }
}
