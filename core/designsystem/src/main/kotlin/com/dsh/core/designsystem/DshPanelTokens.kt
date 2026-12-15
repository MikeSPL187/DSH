package com.dsh.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Панельные токены Дизайн-системы DSH 2.0 для меню, панелей плагинов и диалогов.
 */
data class DshPanelColors(
    val isDark: Boolean,
    val labelPrimary: Color,
    val labelSecondary: Color,
    val labelTertiary: Color,
    val labelCaption: Color,
    val labelPrimaryForeground: Color,
    val menuIcon: Color,
    val bgBase: Color,
    val bgLayer2: Color,
    val bgLayer3: Color,
    val bgModulePlatform: Color,
    val bgMask1: Color,
    val borderL1: Color,
    val borderL2: Color,
    val borderL3: Color,
    val borderL4: Color,
    val interactiveHover: Color,
    val interactiveHoverDanger: Color,
    val interactiveActive: Color,
    val stateErrorPrimary: Color,
    val menuSurfaceFill: Color,
    val menuGroupHeaderFill: Color,
    val skeleton: Color,
    val buttonPrimaryFill: Color,
    val buttonPrimaryHover: Color,
    val switchThumb: Color,
) {
    val dialogFill: Color get() = bgLayer2
}

/** Панельные токены 2.0, выведенные из палитры [DshColors]. */
internal fun panelColorsFor(c: DshColors) = DshPanelColors(
    isDark = c.isDark,
    labelPrimary = c.ink,
    labelSecondary = c.soft,
    labelTertiary = c.muted,
    labelCaption = c.muted,
    labelPrimaryForeground = Color.White,
    menuIcon = c.soft,
    bgBase = c.bg,
    bgLayer2 = c.bg,
    bgLayer3 = c.low,
    bgModulePlatform = c.low,
    bgMask1 = c.scrim,
    borderL1 = c.line,
    borderL2 = c.line,
    borderL3 = c.line,
    borderL4 = c.muted.copy(alpha = 0.45f),
    interactiveHover = c.ink.copy(alpha = 0.05f),
    interactiveHoverDanger = c.dangerSoft,
    interactiveActive = c.ink.copy(alpha = 0.09f),
    stateErrorPrimary = c.danger,
    menuSurfaceFill = c.glass,
    menuGroupHeaderFill = c.bg.copy(alpha = 0.96f),
    skeleton = c.low,
    buttonPrimaryFill = c.primaryBtn,
    buttonPrimaryHover = c.accent2,
    switchThumb = Color.White,
)

/** Light-theme panel tokens (DS 2.0). */
val DshLightPanelColors = panelColorsFor(DshLight)

/** Dark-theme panel tokens (DS 2.0). */
val DshDarkPanelColors = panelColorsFor(DshDark)

/** Resolve the panel tokens for the current light/dark mode. */
@Composable
fun dshPanelColors(): DshPanelColors =
    if (LocalDshThemeProvided.current) {
        LocalDshPanelColors.current
    } else if (isSystemInDarkTheme()) {
        DshDarkPanelColors
    } else {
        DshLightPanelColors
    }

/** Внутренний признак того, что цвета явно заданы через [DshTheme]. */
internal val LocalDshThemeProvided = staticCompositionLocalOf { false }

/** Panel palette for descendants; defaults to light so previews stay deterministic. */
val LocalDshPanelColors = staticCompositionLocalOf { DshLightPanelColors }
