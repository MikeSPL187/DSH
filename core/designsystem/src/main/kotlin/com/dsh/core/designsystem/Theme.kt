package com.dsh.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density

/** Material-схема из токенов DSH 2.0: все модули и плагины наследуют единую палитру. */
private fun materialScheme(c: DshColors) = if (c.isDark) {
    darkColorScheme(
        primary = c.accent, onPrimary = c.onAccent, primaryContainer = c.accentSoft, onPrimaryContainer = c.ink,
        secondary = c.soft, onSecondary = c.bg, secondaryContainer = c.low, onSecondaryContainer = c.ink,
        tertiary = c.ok, onTertiary = c.bg, tertiaryContainer = c.okSoft, onTertiaryContainer = c.ink,
        background = c.bg, onBackground = c.ink, surface = c.bg, onSurface = c.ink,
        surfaceVariant = c.low, onSurfaceVariant = c.soft, surfaceTint = Color.Transparent,
        surfaceContainerLowest = c.bg, surfaceContainerLow = c.bg, surfaceContainer = c.low,
        surfaceContainerHigh = c.low, surfaceContainerHighest = c.line, surfaceBright = c.low, surfaceDim = c.bg,
        outline = c.muted, outlineVariant = c.line, error = c.danger, onError = c.bg,
        errorContainer = c.dangerSoft, onErrorContainer = c.ink, inverseSurface = c.ink, inverseOnSurface = c.bg,
        inversePrimary = c.primaryBtn, scrim = c.scrim,
    )
} else {
    lightColorScheme(
        primary = c.accent, onPrimary = c.onAccent, primaryContainer = c.accentSoft, onPrimaryContainer = c.ink,
        secondary = c.soft, onSecondary = c.bg, secondaryContainer = c.low, onSecondaryContainer = c.ink,
        tertiary = c.ok, onTertiary = Color.White, tertiaryContainer = c.okSoft, onTertiaryContainer = c.ink,
        background = c.bg, onBackground = c.ink, surface = c.bg, onSurface = c.ink,
        surfaceVariant = c.low, onSurfaceVariant = c.soft, surfaceTint = Color.Transparent,
        surfaceContainerLowest = c.bg, surfaceContainerLow = c.bg, surfaceContainer = c.low,
        surfaceContainerHigh = c.low, surfaceContainerHighest = c.line, surfaceBright = c.bg, surfaceDim = c.low,
        outline = c.muted, outlineVariant = c.line, error = c.danger, onError = c.bg,
        errorContainer = c.dangerSoft, onErrorContainer = c.ink, inverseSurface = c.ink, inverseOnSurface = c.bg,
        inversePrimary = c.accent2, scrim = c.scrim,
    )
}

/** Шрифты Дизайн-системы 2.0 (Noto Sans) для всех текстовых стилей Material. */
private fun materialTypography(): Typography {
    val base = Typography()
    fun TextStyle.body() = copy(fontFamily = DshFonts.body)
    fun TextStyle.display() = copy(fontFamily = DshFonts.display)
    return base.copy(
        displayLarge = base.displayLarge.display(), displayMedium = base.displayMedium.display(), displaySmall = base.displaySmall.display(),
        headlineLarge = base.headlineLarge.display(), headlineMedium = base.headlineMedium.display(), headlineSmall = base.headlineSmall.display(),
        titleLarge = base.titleLarge.display(), titleMedium = base.titleMedium.body(), titleSmall = base.titleSmall.body(),
        bodyLarge = base.bodyLarge.body(), bodyMedium = base.bodyMedium.body(), bodySmall = base.bodySmall.body(),
        labelLarge = base.labelLarge.body(), labelMedium = base.labelMedium.body(), labelSmall = base.labelSmall.body(),
    )
}

/**
 * Размер текста ленты сессии (sp) из `ui-theme.fontSize` Host.
 */
val LocalConversationFontSize = compositionLocalOf { 15 }

/**
 * Тёмная ли тема сейчас (задаёт DshTheme).
 */
val LocalDshDarkTheme = compositionLocalOf { false }

@Composable
fun DshTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    highContrast: Boolean = false,
    reducedMotion: Boolean = false,
    textScalePercent: Int = 100,
    content: @Composable () -> Unit,
) {
    val colors = when {
        darkTheme && highContrast -> DshDarkHighContrast
        darkTheme -> DshDark
        highContrast -> DshLightHighContrast
        else -> DshLight
    }
    val panelColors = remember(colors) { panelColorsFor(colors) }
    val baseDensity = LocalDensity.current
    val clampedScale = (textScalePercent.coerceIn(100, 200) / 100f)
    val effectiveDensity = remember(baseDensity, clampedScale) {
        if (clampedScale == 1f) baseDensity
        else Density(baseDensity.density, (baseDensity.fontScale * clampedScale).coerceAtMost(2.5f))
    }

    CompositionLocalProvider(
        LocalDshThemeProvided provides true,
        LocalDshPanelColors provides panelColors,
        LocalDshDarkTheme provides darkTheme,
        LocalDshColors provides colors,
        LocalHighContrast provides highContrast,
        LocalReducedMotion provides reducedMotion,
        LocalDensity provides effectiveDensity,
    ) {
        MaterialTheme(
            colorScheme = remember(colors) { materialScheme(colors) },
            typography = remember { materialTypography() },
            content = content,
        )
    }
}
