package com.imediax.tunnel.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

enum class ThemeMode {
    SYSTEM,
    DARK,
    LIGHT,
}

@Immutable
data class TunnelColors(
    val bgCanvas: Color,
    val bgSurface: Color,
    val bgSurfaceGlass: Color,
    val bgElevated: Color,
    val bgInset: Color,
    val borderSubtle: Color,
    val borderHighlight: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accentPrimary: Color,
    val accentBright: Color,
    val accentOnPrimary: Color,
    val accentSoft: Color,
    val accentSecondary: Color,
    val accentSecondarySoft: Color,
    val warningPrimary: Color,
    val warningSoft: Color,
    val dangerPrimary: Color,
    val dangerOnPrimary: Color,
    val dangerSoft: Color,
    val bubbleMe: Color,
    val bubbleMeText: Color,
    val bubbleMeBorder: Color,
    val bubblePeer: Color,
    val bubblePeerText: Color,
    val bubblePeerBorder: Color,
    val ambientGlowPrimary: Color,
    val ambientGlowSecondary: Color,
    val isDark: Boolean = true,
)

/** Dark ("Obsidian Glass") palette. */
val DarkTunnelColors = TunnelColors(
    bgCanvas = Color(0xFF070A0F),
    bgSurface = Color(0xFF0E131C),
    bgSurfaceGlass = Color(0xD9111824),
    bgElevated = Color(0xFF161E2B),
    bgInset = Color(0xFF0A0E15),
    borderSubtle = Color(0xFF1E293B),
    borderHighlight = Color(0x18FFFFFF),
    textPrimary = Color(0xFFF1F5F9),
    textSecondary = Color(0xFF94A3B8),
    textTertiary = Color(0xFF64748B),
    accentPrimary = Color(0xFF10B981),
    accentBright = Color(0xFF34D399),
    accentOnPrimary = Color(0xFF032219),
    accentSoft = Color(0x2410B981),
    accentSecondary = Color(0xFF38BDF8),
    accentSecondarySoft = Color(0x2438BDF8),
    warningPrimary = Color(0xFFF59E0B),
    warningSoft = Color(0x24F59E0B),
    dangerPrimary = Color(0xFFF43F5E),
    dangerOnPrimary = Color(0xFFFFFFFF),
    dangerSoft = Color(0x24F43F5E),
    bubbleMe = Color(0xFF0B3B2C),
    bubbleMeText = Color(0xFFECFDF5),
    bubbleMeBorder = Color(0x4010B981),
    bubblePeer = Color(0xFF151D2B),
    bubblePeerText = Color(0xFFF1F5F9),
    bubblePeerBorder = Color(0xFF243247),
    ambientGlowPrimary = Color(0x1610B981),
    ambientGlowSecondary = Color(0x1238BDF8),
    isDark = true,
)

/** Light ("Alpine Porcelain") palette. */
val LightTunnelColors = TunnelColors(
    bgCanvas = Color(0xFFF4F7FA),
    bgSurface = Color(0xFFFFFFFF),
    bgSurfaceGlass = Color(0xE6FFFFFF),
    bgElevated = Color(0xFFEEF2F7),
    bgInset = Color(0xFFE8EEF5),
    borderSubtle = Color(0xFFD8E1EC),
    borderHighlight = Color(0x120F172A),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    textTertiary = Color(0xFF64748B),
    accentPrimary = Color(0xFF059669),
    accentBright = Color(0xFF047857),
    accentOnPrimary = Color(0xFFFFFFFF),
    accentSoft = Color(0x1C059669),
    accentSecondary = Color(0xFF0284C7),
    accentSecondarySoft = Color(0x1C0284C7),
    warningPrimary = Color(0xFFD97706),
    warningSoft = Color(0x1FD97706),
    dangerPrimary = Color(0xFFE11D48),
    dangerOnPrimary = Color(0xFFFFFFFF),
    dangerSoft = Color(0x1CE11D48),
    bubbleMe = Color(0xFFD1FAE5),
    bubbleMeText = Color(0xFF064E3B),
    bubbleMeBorder = Color(0x4D059669),
    bubblePeer = Color(0xFFFFFFFF),
    bubblePeerText = Color(0xFF0F172A),
    bubblePeerBorder = Color(0xFFD8E1EC),
    ambientGlowPrimary = Color(0x12059669),
    ambientGlowSecondary = Color(0x0E0284C7),
    isDark = false,
)

object TunnelSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 28.dp
}

object TunnelRadius {
    val chip = 10.dp
    val control = 14.dp
    val card = 20.dp
    val bento = 24.dp
    val sheet = 28.dp
    val pill = 999.dp
}
