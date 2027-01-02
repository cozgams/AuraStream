package com.aurastream.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.aurastream.app.R
import com.aurastream.app.data.AccentColor
import com.aurastream.app.data.ThemePreference

// Single Regular weight entry lets Compose FontSynthesis render crisp SemiBold/Bold/ExtraBold weights
val PlusJakartaSans = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal)
)

val JetBrainsMono = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal)
)

object GoogleBrandColors {
    val Blue = Color(0xFF4285F4)
    val ActionBlue = Color(0xFF1A73E8)
    val Red = Color(0xFFEA4335)
    val Yellow = Color(0xFFFBBC05)
    val Green = Color(0xFF34A853)
    val ButtonLightBg = Color(0xFFFFFFFF)
    val ButtonLightBorder = Color(0xFFDADCE0)
    val ButtonLightText = Color(0xFF1F1F1F)
    val ButtonDarkBg = Color(0xFF131314)
    val ButtonDarkBorder = Color(0xFF8E918F)
    val ButtonDarkText = Color(0xFFE3E3E3)
}

object ProviderColors {
    val Groq = Color(0xFFF97316)
    fun groqLabel(isDark: Boolean): Color = if (isDark) Color(0xFFFB923C) else Color(0xFFC2410C)
}

object DockColors {
    val LightOverlay = Color(0xFFFFFFFF)
    val DarkOverlay = Color(0xF005070B)
    val LightCapsule = Color(0xFFFFFFFF)
}

@Immutable
data class AuraExtendedColors(
    val isDark: Boolean,
    val canvas: Color,
    val background: Color,
    val topGlow: Color,
    val surface1: Color,
    val surface2: Color,
    val surface3: Color,
    val glassBar: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val danger: Color,
    val success: Color,
    val warning: Color,
    val onWarning: Color = Color.White
) {
    /**
     * Scales [borderSubtle]'s existing alpha instead of overwriting it, preventing accidental
     * dark high-opacity wireframes when dimming borders/dividers.
     */
    fun borderAlpha(multiplier: Float): Color =
        borderSubtle.copy(alpha = (borderSubtle.alpha * multiplier).coerceIn(0f, 1f))
}

val LocalAuraColors = staticCompositionLocalOf {
    AuraExtendedColors(
        isDark = false,
        canvas = Color(0xFFEFF3F9),
        background = Color(0xFFEFF3F9),
        topGlow = Color(0xFFE4EDFF),
        surface1 = Color(0xFFFFFFFF),
        surface2 = Color(0xFFE7EDF6),
        surface3 = Color(0xFFD9E2EF),
        glassBar = Color(0xFFFFFFFF),
        borderSubtle = Color(0x280F172A),
        textPrimary = Color(0xFF0E131F),
        textSecondary = Color(0xFF424B5E),
        textMuted = Color(0xFF6B7487),
        accent = Color(0xFF1D4ED8),
        onAccent = Color.White,
        accentSoft = Color(0x1F1D4ED8),
        danger = Color(0xFFE53935),
        success = Color(0xFF047857),
        warning = Color(0xFFB45309),
        onWarning = Color.White
    )
}

val AuraTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.6).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp
    ),
    titleSmall = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 17.sp
    ),
    labelMedium = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    ),
    labelSmall = TextStyle(
        fontFamily = PlusJakartaSans,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp
    )
)

@Composable
fun AuraStreamTheme(
    themePreference: ThemePreference = ThemePreference.LIGHT,
    accentColor: AccentColor = AccentColor.BLUE,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themePreference) {
        ThemePreference.DARK -> true
        ThemePreference.LIGHT -> false
        ThemePreference.SYSTEM -> systemDark
    }

    val extended = remember(useDark, accentColor) {
        val primaryColor = if (useDark) {
            Color(accentColor.darkPrimaryHex)
        } else {
            Color(accentColor.lightPrimaryHex)
        }

        val darkBg = Color(0xFF080B10)
        val lightBg = Color(0xFFEFF3F9)

        val topGlowColor = if (useDark) {
            Color(
                red = (darkBg.red * 0.85f + primaryColor.red * 0.15f).coerceIn(0f, 1f),
                green = (darkBg.green * 0.85f + primaryColor.green * 0.15f).coerceIn(0f, 1f),
                blue = (darkBg.blue * 0.85f + primaryColor.blue * 0.15f).coerceIn(0f, 1f),
                alpha = 1f
            )
        } else {
            Color(
                red = (lightBg.red * 0.92f + primaryColor.red * 0.08f).coerceIn(0f, 1f),
                green = (lightBg.green * 0.92f + primaryColor.green * 0.08f).coerceIn(0f, 1f),
                blue = (lightBg.blue * 0.92f + primaryColor.blue * 0.08f).coerceIn(0f, 1f),
                alpha = 1f
            )
        }

        if (useDark) {
            AuraExtendedColors(
                isDark = true,
                canvas = Color(0xFF06080C),
                background = darkBg,
                topGlow = topGlowColor,
                surface1 = Color(0xFF10141D),
                surface2 = Color(0xFF171D29),
                surface3 = Color(0xFF212838),
                glassBar = Color(0xE80C0F16),
                borderSubtle = Color(0x22FFFFFF),
                textPrimary = Color(0xFFF5F7FA),
                textSecondary = Color(0xFFB3BCCB),
                textMuted = Color(0xFF7A8396),
                accent = primaryColor,
                onAccent = if (accentColor == AccentColor.AMBER || accentColor == AccentColor.CYAN || accentColor == AccentColor.EMERALD) {
                    Color(0xFF111827)
                } else {
                    Color.White
                },
                accentSoft = primaryColor.copy(alpha = 0.18f),
                danger = Color(0xFFFF4D4F),
                success = Color(0xFF32D768),
                warning = Color(0xFFFFB020),
                onWarning = Color(0xFF111827)
            )
        } else {
            AuraExtendedColors(
                isDark = false,
                canvas = lightBg,
                background = lightBg,
                topGlow = topGlowColor,
                surface1 = Color(0xFFFFFFFF),
                surface2 = Color(0xFFE7EDF6),
                surface3 = Color(0xFFD9E2EF),
                glassBar = Color(0xFFFFFFFF),
                borderSubtle = Color(0x280F172A),
                textPrimary = Color(0xFF0E131F),
                textSecondary = Color(0xFF424B5E),
                textMuted = Color(0xFF6B7487),
                accent = primaryColor,
                onAccent = Color.White,
                accentSoft = primaryColor.copy(alpha = 0.12f),
                danger = Color(0xFFE53935),
                success = Color(0xFF047857),
                warning = Color(0xFFB45309),
                onWarning = Color.White
            )
        }
    }

    val colorScheme = remember(extended) {
        if (extended.isDark) {
            darkColorScheme(
                primary = extended.accent,
                onPrimary = Color.White,
                primaryContainer = extended.accent.copy(alpha = 0.22f),
                onPrimaryContainer = extended.textPrimary,
                secondary = extended.accent,
                onSecondary = Color.White,
                secondaryContainer = extended.surface2,
                onSecondaryContainer = extended.textPrimary,
                tertiary = extended.success,
                background = extended.background,
                onBackground = extended.textPrimary,
                surface = extended.surface1,
                onSurface = extended.textPrimary,
                surfaceVariant = extended.surface2,
                onSurfaceVariant = extended.textSecondary,
                surfaceContainerLowest = extended.canvas,
                surfaceContainerLow = extended.background,
                surfaceContainer = extended.surface1,
                surfaceContainerHigh = extended.surface2,
                surfaceContainerHighest = extended.surface3,
                outline = Color(0xFF475569),
                outlineVariant = Color(0xFF334155),
                error = extended.danger,
                onError = Color.White
            )
        } else {
            lightColorScheme(
                primary = extended.accent,
                onPrimary = Color.White,
                primaryContainer = extended.accent.copy(alpha = 0.14f),
                onPrimaryContainer = extended.textPrimary,
                secondary = extended.accent,
                onSecondary = Color.White,
                secondaryContainer = extended.surface2,
                onSecondaryContainer = extended.textPrimary,
                tertiary = extended.success,
                background = extended.background,
                onBackground = extended.textPrimary,
                surface = extended.surface1,
                onSurface = extended.textPrimary,
                surfaceVariant = extended.surface2,
                onSurfaceVariant = extended.textSecondary,
                surfaceContainerLowest = extended.surface1,
                surfaceContainerLow = extended.background,
                surfaceContainer = extended.surface1,
                surfaceContainerHigh = extended.surface2,
                surfaceContainerHighest = extended.surface3,
                outline = Color(0xFF94A3B8),
                outlineVariant = Color(0xFFCBD5E1),
                error = extended.danger,
                onError = Color.White
            )
        }
    }

    CompositionLocalProvider(LocalAuraColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AuraTypography,
            content = content
        )
    }
}
