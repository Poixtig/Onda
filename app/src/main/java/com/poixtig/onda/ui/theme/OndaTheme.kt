package com.poixtig.onda.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.poixtig.onda.data.prefs.ThemeMode

data class OndaPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val glassNav: Color,
    /** Dynamic primary brand accent: Sky Blue (#00AEEC) in Light Mode, Sakura Pink (#FB7299) in Dark Mode. */
    val pink: Color,
    val blue: Color,
    val accent: Color,
    val accentText: Color,
    val warning: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val border: Color,
    val focusFill: Color,
    val focusText: Color
)

val OndaLightPalette = OndaPalette(
    isDark = false,
    background = Color(0xFFDDE4EC),
    surface = Color(0xFFE7EDF4),
    surfaceElevated = Color(0xFFCFD9E5),
    glassNav = Color(0xE8E2E8F0),
    pink = Color(0xFF0095D4),
    blue = Color(0xFF0095D4),
    accent = Color(0xFF0095D4),
    accentText = Color(0xFF007AB3),
    warning = Color(0xFFD97706),
    textPrimary = Color(0xFF161B22),
    textSecondary = Color(0xFF465160),
    border = Color(0x1C000000),
    focusFill = Color(0xFF0095D4),
    focusText = Color(0xFFF2F6FA)
)

val OndaDarkPalette = OndaPalette(
    isDark = true,
    background = Color(0xFF111318),
    surface = Color(0xFF1A1D24),
    surfaceElevated = Color(0xFF242833),
    glassNav = Color(0xDD1C2029),
    pink = Color(0xFFFB7299),
    blue = Color(0xFF00AEEC),
    accent = Color(0xFFFB7299),
    accentText = Color(0xFFFB7299),
    warning = Color(0xFFF59E0B),
    textPrimary = Color(0xFFE4E7ED),
    textSecondary = Color(0xFF9AA3B2),
    border = Color(0x20DCE2EC),
    focusFill = Color(0xFFE2E6EE),
    focusText = Color(0xFF12141A)
)

val LocalOndaPalette = staticCompositionLocalOf { OndaLightPalette }
val LocalOndaGlassMode = staticCompositionLocalOf { com.poixtig.onda.data.prefs.LiquidGlassMode.BALANCED }
val LocalOndaReduceMotion = staticCompositionLocalOf { false }

@Composable
fun OndaTheme(
    mode: ThemeMode,
    glassMode: com.poixtig.onda.data.prefs.LiquidGlassMode = com.poixtig.onda.data.prefs.LiquidGlassMode.BALANCED,
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit
) {
    val dark = when (mode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    CompositionLocalProvider(
        LocalOndaPalette provides if (dark) OndaDarkPalette else OndaLightPalette,
        LocalOndaGlassMode provides glassMode,
        LocalOndaReduceMotion provides reduceMotion
    ) {
        content()
    }
}
