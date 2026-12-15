package com.dsh.core.designsystem

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI

/**
 * Цвета Дизайн-системы DSH 2.0 (`docs/design/DSH2-Tokens.json` + `DSH2.html`):
 * Светлая (`#FFFFFF` / `#13151B` / `#1D4BFA`) и Тёмная (`#13151B` / `#F6F7FA` / `#8FAAFF`).
 *
 * Основная кнопка сохраняет кобальт `#1D4BFA` с белым текстом в обеих темах,
 * опасная кнопка — `#C33230` с белым текстом, блок кода `.code` — тёмный `#161925`,
 * терминал — `#14171F`, затемнение листа — `#0A122D52`.
 */
@Immutable
data class DshColors(
    val isDark: Boolean,
    val bg: Color,
    val s1: Color,
    val s2: Color,
    val s3: Color,
    val t1: Color,
    val t2: Color,
    val t3: Color,
    val line: Color,
    val accent: Color,
    val accent2: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val ok: Color,
    val okSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val danger: Color,
    val dangerSoft: Color,
    val dangerFill: Color,
    val glass: Color,
    val glassLine: Color,
    val codeBg: Color,
    val scrim: Color,
    val primaryBtn: Color = Color(0xFF1D4BFA),
    val dangerBtn: Color = Color(0xFFC33230),
    val shade: Color = Color(0x0D1A2536),
    /** Фиксированно-тёмный блок кода `.code` (`#161925`) и подсветка синтаксиса 2.0. */
    val codeBlockBg: Color = Color(0xFF161925),
    val codeInk: Color = Color(0xFFE3E7F2),
    val codeKeyword: Color = Color(0xFF97BAFF),
    val codeString: Color = Color(0xFF87D9B8),
    val codeDanger: Color = Color(0xFFFF9F91),
    val codeMuted: Color = Color(0xFF98A1B5),
    /** Фирменное тёмное пространство терминала 2.0 (`#14171F`). */
    val termBg: Color = Color(0xFF14171F),
    val termText: Color = Color(0xFFE3E7F2),
    val termDim: Color = Color(0xFF98A1B5),
    val termPrompt: Color = Color(0xFF97BAFF),
    val termOk: Color = Color(0xFF87D9B8),
    val termErr: Color = Color(0xFFFF9F91),
    val termWarn: Color = Color(0xFFEFBF72),
) {
    /** Канонические семантические имена токенов из `DSH2-Tokens.json`. */
    val ink: Color get() = t1
    val soft: Color get() = t2
    val muted: Color get() = t3
    val low: Color get() = s2
    val blueSoft: Color get() = accentSoft
    val greenSoft: Color get() = okSoft
    val redSoft: Color get() = dangerSoft
    val amberSoft: Color get() = warnSoft
}

val DshLight = DshColors(
    isDark = false,
    bg = Color(0xFFFFFFFF),
    s1 = Color(0xFFFFFFFF),
    s2 = Color(0xFFF5F6F8),
    s3 = Color(0xFFE6E8ED),
    t1 = Color(0xFF13151B),
    t2 = Color(0xFF404550),
    t3 = Color(0xFF656B79),
    line = Color(0xFFE6E8ED),
    accent = Color(0xFF1D4BFA),
    accent2 = Color(0xFF2857FF),
    accentSoft = Color(0xFFEFF3FF),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF06704D),
    okSoft = Color(0xFFE9F8F2),
    warn = Color(0xFF996013),
    warnSoft = Color(0xFFFFF6E6),
    danger = Color(0xFFC63532),
    dangerSoft = Color(0xFFFFF0EC),
    dangerFill = Color(0xFFC33230),
    glass = Color(0xF0FFFFFF),
    glassLine = Color(0xFFE6E8ED),
    codeBg = Color(0xFFF5F6F8),
    scrim = Color(0x520A122D),
    primaryBtn = Color(0xFF1D4BFA),
    dangerBtn = Color(0xFFC33230),
    shade = Color(0x0D1A2536),
)

val DshDark = DshColors(
    isDark = true,
    bg = Color(0xFF13151B),
    s1 = Color(0xFF13151B),
    s2 = Color(0xFF1E212A),
    s3 = Color(0xFF2C303A),
    t1 = Color(0xFFF6F7FA),
    t2 = Color(0xFFC7CBD4),
    t3 = Color(0xFF9FA8B9),
    line = Color(0xFF2C303A),
    accent = Color(0xFF8FAAFF),
    accent2 = Color(0xFFA8BDFF),
    accentSoft = Color(0xFF202C4D),
    onAccent = Color(0xFF13151B),
    ok = Color(0xFF6BD3A5),
    okSoft = Color(0xFF13392D),
    warn = Color(0xFFEFBF72),
    warnSoft = Color(0xFF3A3125),
    danger = Color(0xFFFF9388),
    dangerSoft = Color(0xFF402326),
    dangerFill = Color(0xFFC33230),
    glass = Color(0xF013151B),
    glassLine = Color(0xFF2C303A),
    codeBg = Color(0xFF1E212A),
    scrim = Color(0x520A122D),
    primaryBtn = Color(0xFF1D4BFA),
    dangerBtn = Color(0xFFC33230),
    shade = Color(0x11000000),
)

val DshLightHighContrast = DshLight.copy(
    t1 = Color(0xFF000000),
    t2 = Color(0xFF1E222B),
    t3 = Color(0xFF3A3F4B),
    line = Color(0xFFB5BAC6),
    s3 = Color(0xFFC6CBD6),
    accent = Color(0xFF1237CC),
    ok = Color(0xFF04583C),
    danger = Color(0xFFA8211E),
)

val DshDarkHighContrast = DshDark.copy(
    bg = Color(0xFF0E1015),
    s1 = Color(0xFF0E1015),
    s2 = Color(0xFF1A1E28),
    t1 = Color(0xFFFFFFFF),
    t2 = Color(0xFFE4E7EE),
    t3 = Color(0xFFC2C8D6),
    line = Color(0xFF4C5366),
    s3 = Color(0xFF4C5366),
    accent = Color(0xFFADC2FF),
)

/** Временные алиасы совместимости для промежуточных волн (удаляются в Wave 7). */
val DshPorcelain: DshColors = DshLight
val DshGraphite: DshColors = DshDark

val LocalDshColors = staticCompositionLocalOf { DshLight }

/** Настройка доступности «Уменьшить движение» (`69-2`). */
val LocalReducedMotion = compositionLocalOf { false }

/** Настройка доступности «Высокий контраст» (`69-2`). */
val LocalHighContrast = compositionLocalOf { false }

/** Шрифты Дизайн-системы 2.0 (SIL OFL 1.1): Noto Sans + Liberation Serif + Noto Sans Mono. */
object DshFonts {
    val body = FontFamily(
        Font(R.font.noto_sans_regular, FontWeight.Normal),
        Font(R.font.noto_sans_medium, FontWeight.Medium),
        Font(R.font.noto_sans_semibold, FontWeight.SemiBold),
    )
    val display = FontFamily(
        Font(R.font.noto_sans_medium, FontWeight.Medium),
        Font(R.font.noto_sans_semibold, FontWeight.SemiBold),
    )
    val serif = FontFamily(
        Font(R.font.liberation_serif_regular, FontWeight.Normal, FontStyle.Normal),
        Font(R.font.liberation_serif_italic, FontWeight.Normal, FontStyle.Italic),
    )
    val mono = FontFamily(
        Font(R.font.noto_sans_mono_regular, FontWeight.Normal),
        Font(R.font.noto_sans_mono_medium, FontWeight.Medium),
    )
}

/**
 * Типографическая шкала 2.0 (`DSH2-Tokens.json` + `dsh2_styles.css`):
 * `display/hero 45sp`, `title h1 32sp`, `section h2 22sp` (sheet `24sp`), `item h3 17sp`,
 * `body 15sp` (lh 1.52), `secondary 13sp`, `label 11sp` Mono uppercase `+1px`, `code 13sp` Mono.
 */
@Immutable
data class DshType(
    val hero: TextStyle = TextStyle(
        fontFamily = DshFonts.serif,
        fontWeight = FontWeight.Normal,
        fontSize = 45.sp,
        lineHeight = 46.5.sp,
        letterSpacing = (-1.95).sp,
    ),
    val bigNumber: TextStyle = TextStyle(
        fontFamily = DshFonts.display,
        fontWeight = FontWeight.Medium,
        fontSize = 45.sp,
        lineHeight = 50.sp,
        letterSpacing = (-2.0).sp,
    ),
    val largeTitle: TextStyle = TextStyle(
        fontFamily = DshFonts.display,
        fontWeight = FontWeight.SemiBold,
        fontSize = 32.sp,
        lineHeight = 36.sp,
        letterSpacing = (-1.2).sp,
    ),
    val sheetTitle: TextStyle = TextStyle(
        fontFamily = DshFonts.display,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 29.sp,
        letterSpacing = (-0.8).sp,
    ),
    val title: TextStyle = TextStyle(
        fontFamily = DshFonts.display,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 27.5.sp,
        letterSpacing = (-0.8).sp,
    ),
    val itemTitle: TextStyle = TextStyle(
        fontFamily = DshFonts.display,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.45).sp,
    ),
    val rowTitle: TextStyle = TextStyle(
        fontFamily = DshFonts.body,
        fontWeight = FontWeight.Medium,
        fontSize = 15.5.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.2).sp,
    ),
    val body: TextStyle = TextStyle(
        fontFamily = DshFonts.body,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.8.sp,
        letterSpacing = (-0.2).sp,
    ),
    val bodyMedium: TextStyle = TextStyle(
        fontFamily = DshFonts.body,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.2).sp,
    ),
    val message: TextStyle = TextStyle(
        fontFamily = DshFonts.body,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.8.sp,
        letterSpacing = (-0.2).sp,
    ),
    val callout: TextStyle = TextStyle(
        fontFamily = DshFonts.body,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    val footnote: TextStyle = TextStyle(
        fontFamily = DshFonts.body,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.6.sp,
    ),
    val caption: TextStyle = TextStyle(
        fontFamily = DshFonts.body,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
    val sectionLabel: TextStyle = TextStyle(
        fontFamily = DshFonts.mono,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 1.sp,
    ),
    val code: TextStyle = TextStyle(
        fontFamily = DshFonts.mono,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.25).sp,
    ),
)

val LocalDshType = staticCompositionLocalOf { DshType() }

/** Сетка 4 dp, поля 22 dp, мин. касаемая зона 48 dp и радиусы `DSH2-Tokens.json`. */
object DshSpace {
    val screenMargin: Dp = 22.dp
    val composerMargin: Dp = 16.dp
    val gap: Dp = 16.dp
    val rowMin: Dp = 55.dp
    val denseRowMin: Dp = 48.dp
    val touch: Dp = 48.dp
    val buttonHeight: Dp = 52.dp
    val inputHeight: Dp = 51.dp
    val chipRadius: Dp = 10.dp
    val inputRadius: Dp = 13.dp
    val noteRadius: Dp = 14.dp
    val buttonRadius: Dp = 15.dp
    val cardRadius: Dp = 18.dp
    val boxRadius: Dp = 19.dp
    val panelRadius: Dp = 21.dp
    val composerRadius: Dp = 22.dp
    val sheetRadius: Dp = 28.dp
    val groupRadius: Dp = 18.dp
    val controlRadius: Dp = 15.dp
    val tileRadius: Dp = 10.dp
    val railWidth: Dp = 68.dp
    val treeWidth: Dp = 233.dp
    val breakpointRail: Dp = 600.dp
    val breakpointTwoPane: Dp = 840.dp
    val breakpointThreePane: Dp = 1200.dp
}

/**
 * Ритм движения 2.0 (`DSH2-Tokens.json`):
 * - `PRESS_MS = 90` (нажатие, opacity 0.75);
 * - `SWAP_MS = 180` (смена содержимого, сдвиг 4 dp);
 * - `SHEET_MS = 240` (открытие/закрытие листа);
 * - `REDUCE_MS = 0` (при включённом ограничении анимации).
 */
object DshMotion {
    const val PRESS_MS: Int = 90
    const val SWAP_MS: Int = 180
    const val SHEET_MS: Int = 240
    const val REDUCE_MS: Int = 0

    val EaseOut = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    fun <T> pressSpec(reduced: Boolean = false): FiniteAnimationSpec<T> =
        tween(durationMillis = if (reduced) REDUCE_MS else PRESS_MS, easing = EaseOut)

    fun <T> swapSpec(reduced: Boolean = false): FiniteAnimationSpec<T> =
        tween(durationMillis = if (reduced) REDUCE_MS else SWAP_MS, easing = EaseOut)

    fun <T> sheetSpec(reduced: Boolean = false): FiniteAnimationSpec<T> =
        tween(durationMillis = if (reduced) REDUCE_MS else SHEET_MS, easing = EaseOut)

    private fun stiffness(response: Double) = ((2 * PI / response) * (2 * PI / response)).toFloat()

    fun <T> smooth(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = stiffness(0.26))
    fun <T> snappy(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = stiffness(0.18))
    fun <T> lively(): SpringSpec<T> = spring(dampingRatio = 0.92f, stiffness = stiffness(0.22))
}

/**
 * Возвращает `true`, если анимации сокращены в настройках DSH («Доступность → Уменьшить движение»)
 * или в системных настройках Android (`ANIMATOR_DURATION_SCALE <= 0`).
 */
@Composable
fun rememberAnimationsReduced(): Boolean {
    if (LocalReducedMotion.current) return true
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f
        }.getOrDefault(false)
    }
}

/** Доступ к токенам: `Dsh.colors.accent`, `Dsh.type.body`. */
object Dsh {
    val colors: DshColors
        @Composable @ReadOnlyComposable get() = LocalDshColors.current
    val type: DshType
        @Composable @ReadOnlyComposable get() = LocalDshType.current
}
