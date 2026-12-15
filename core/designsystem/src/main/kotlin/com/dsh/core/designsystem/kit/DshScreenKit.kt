package com.dsh.core.designsystem.kit

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.R
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced

/*
 * Каркас экранов Дизайн-системы DSH 2.0 (`docs/design/DSH2.html`):
 * стек страниц (`180ms` swap `4dp`, без 0,94 сжатия), шапка `.top`, плоские hairline-списки `.rows`,
 * монохромные Lucide-иконки `21dp`, поля поиска `51dp / 13dp` и Mono-метки `11sp`.
 */

// ---------- Стек страниц ----------

/** Стек вложенных страниц одного экрана: push — вперёд, pop — назад. */
@Stable
class PageStack<T : Any>(root: T) {
    private val items = mutableStateListOf(root)
    var forward by mutableStateOf(true)
        private set
    val top: T get() = items.last()
    val depth: Int get() = items.size
    val entries: List<T> get() = items

    fun push(page: T) { forward = true; items.add(page) }

    fun pop(): Boolean {
        if (items.size <= 1) return false
        forward = false
        items.removeAt(items.lastIndex)
        return true
    }

    fun replaceTop(page: T) { forward = true; items[items.lastIndex] = page }

    fun resetTo(root: T) { forward = false; items.clear(); items.add(root) }
}

/**
 * Экран со стеком страниц 2.0: без сжатия 0.94 под листом, переходы `180ms` (`0ms` при reduced motion).
 */
@Composable
fun <T : Any> DshStackScreen(
    stack: PageStack<T>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    bar: @Composable (page: T, onBack: () -> Unit) -> Unit,
    sheetOpen: Boolean = false,
    overlay: @Composable () -> Unit = {},
    page: @Composable (T) -> Unit,
) {
    val back: () -> Unit = { if (!stack.pop()) onClose() }
    val reduced = rememberAnimationsReduced()
    val shiftPx = with(LocalDensity.current) { 12.dp.roundToPx() }
    BackHandler(onBack = back)
    Box(modifier.fillMaxSize().background(Dsh.colors.bg)) {
        Column(
            Modifier
                .fillMaxSize()
                .dshHideBehindOverlay(sheetOpen)
                .background(Dsh.colors.bg),
        ) {
            bar(stack.top, back)
            AnimatedContent(
                targetState = stack.entries.size to stack.top,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = { pageTransition(stack.forward, reduced, shiftPx) },
                contentKey = { it.first to it.second },
                label = "pages",
            ) { (_, p) -> page(p) }
        }
        overlay()
    }
}

private fun pageTransition(forward: Boolean, reduced: Boolean, shiftPx: Int): ContentTransform {
    if (reduced) {
        return fadeIn(DshMotion.swapSpec(true)) togetherWith fadeOut(DshMotion.swapSpec(true))
    }
    val slide = DshMotion.swapSpec<IntOffset>(false)
    val fade = DshMotion.swapSpec<Float>(false)
    return if (forward) {
        (slideInHorizontally(slide) { shiftPx } + fadeIn(fade, initialAlpha = 0.55f)) togetherWith
            (slideOutHorizontally(slide) { -shiftPx / 2 } + fadeOut(fade))
    } else {
        (slideInHorizontally(slide) { -shiftPx } + fadeIn(fade, initialAlpha = 0.55f)) togetherWith
            (slideOutHorizontally(slide) { shiftPx / 2 } + fadeOut(fade))
    }
}

/** Плавное появление (2.0: сдвиг `4dp`, `180ms`, `0ms` при reduced motion). */
val LocalRise = compositionLocalOf { false }

@Composable
fun Modifier.rise(@Suppress("UNUSED_PARAMETER") index: Int, @Suppress("UNUSED_PARAMETER") step: Int = 35, @Suppress("UNUSED_PARAMETER") start: Int = 40): Modifier {
    if (!LocalRise.current || rememberAnimationsReduced()) return this
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) { a.animateTo(1f, DshMotion.swapSpec(false)) }
    val px = with(LocalDensity.current) { 4.dp.toPx() }
    return graphicsLayer { alpha = 0.55f + 0.45f * a.value; translationY = (1f - a.value) * px }
}

// ---------- Шапка ----------

/**
 * Шапка `.top` Дизайн-системы 2.0: кнопка «Назад» (`48×48dp`), заголовок `16sp SemiBold` с подписью `13sp`, действия справа.
 */
@Composable
fun SBar(
    title: String,
    subtitle: String?,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    backDescription: String = stringResource(R.string.ds_back),
    live: Boolean? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Dsh.colors.bg)
            .statusBarsPadding()
            .heightIn(min = 57.dp)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (onBack != null) IconBtn(DshGlyphs.Left, backDescription, onClick = onBack) else Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(start = 2.dp)) {
            Text(
                title,
                style = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 20.sp),
                color = Dsh.colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (!subtitle.isNullOrEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                if (live != null) Box(Modifier.padding(end = 5.dp).size(7.dp).clip(CircleShape).background(if (live) Dsh.colors.ok else Dsh.colors.muted))
                Text(subtitle, style = Dsh.type.footnote, color = Dsh.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        actions()
    }
}

/** Круглая кнопка `48×48dp` с иконкой Lucide `21dp`. */
@Composable
fun IconBtn(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    tint: Color = Dsh.colors.ink,
    size: Dp = DshSpace.touch,
    iconSize: Dp = 21.dp,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(size)
            .pressScale(interaction)
            .clip(CircleShape)
            .clickable(interaction, ripple(bounded = true), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint, modifier = Modifier.size(iconSize)) }
}

// ---------- Тело страницы ----------

/** Прокручиваемая страница `.body`: поля `22dp` по бокам, `28dp` снизу. */
@Composable
fun FsView(modifier: Modifier = Modifier, scroll: ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxSize()
            .background(Dsh.colors.bg)
            .verticalScroll(scroll)
            .navigationBarsPadding()
            .imePadding()
            .padding(start = DshSpace.screenMargin, end = DshSpace.screenMargin, top = 8.dp, bottom = 28.dp),
        content = content,
    )
}

fun small(size: TextUnit = 13.sp, lh: TextUnit = 18.sp, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = DshFonts.body, fontWeight = weight, fontSize = size, lineHeight = lh)

fun body(size: TextUnit = 15.sp, lh: TextUnit = 22.sp, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = DshFonts.body, fontWeight = weight, fontSize = size, lineHeight = lh)

fun display(size: TextUnit, lh: TextUnit = size * 1.2f, weight: FontWeight = FontWeight.SemiBold) =
    TextStyle(fontFamily = DshFonts.display, fontWeight = weight, fontSize = size, lineHeight = lh)

fun mono(size: TextUnit = 13.sp, weight: FontWeight = FontWeight.Medium) =
    TextStyle(fontFamily = DshFonts.mono, fontWeight = weight, fontSize = size, lineHeight = size * 1.4f)

/** Подпись раздела `.label`: `11sp` Mono uppercase `+1sp` tracking. */
@Composable
fun GLabel(text: String, modifier: Modifier = Modifier, top: Dp = 18.dp) {
    Text(
        text.uppercase(),
        style = Dsh.type.sectionLabel,
        color = Dsh.colors.muted,
        modifier = modifier.fillMaxWidth().padding(top = top, bottom = 8.dp).semantics { heading() },
    )
}

/** Касаемая зона [min] по высоте, не раздвигающая строку. */
fun Modifier.touchOverflow(min: Dp = DshSpace.touch): Modifier = this.then(
    Modifier.layout { m, c ->
        val naturalH = m.minIntrinsicHeight(c.maxWidth).coerceAtLeast(0)
        val h = maxOf(naturalH, min.roundToPx()).coerceIn(c.minHeight, c.maxHeight)
        val reportedH = naturalH.coerceIn(c.minHeight, c.maxHeight)
        val inner = m.measure(c.copy(minHeight = h, maxHeight = h))
        layout(inner.width, reportedH) { inner.place(0, (reportedH - inner.height) / 2) }
    },
)

/** Заголовок раздела `.label`: слева Mono-подпись, справа счётчик или действие. */
@Composable
fun FsSec(text: String, modifier: Modifier = Modifier, count: String? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text.uppercase(),
            style = Dsh.type.sectionLabel,
            color = Dsh.colors.muted,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (trailing != null) trailing() else if (count != null) Text(count, style = Dsh.type.sectionLabel, color = Dsh.colors.muted)
    }
}

/** Пустое состояние. */
@Composable
fun FsEmpty(text: String, hint: String? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text, style = Dsh.type.bodyMedium, color = Dsh.colors.soft, textAlign = TextAlign.Center)
        if (hint != null) Text(hint, style = Dsh.type.footnote, color = Dsh.colors.muted, textAlign = TextAlign.Center)
    }
}

/** Подсказка под группой. */
@Composable
fun SubNote(text: String, modifier: Modifier = Modifier, top: Dp = 8.dp) {
    Text(text, style = Dsh.type.footnote, color = Dsh.colors.muted, modifier = modifier.padding(top = top))
}

/** Строка поиска `.field` 2.0: высота `51dp`, радиус `13dp`, фон `low` + `1dp line` (кобальт при фокусе). */
@Composable
fun FsSearch(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    clearDescription: String = stringResource(R.string.ds_clear),
) {
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.inputHeight)
            .clip(shape)
            .background(c.low)
            .border(if (focused) 1.5.dp else 1.dp, if (focused) c.accent else c.line, shape)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(DshGlyphs.Search, null, tint = c.muted, modifier = Modifier.size(19.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, style = Dsh.type.body, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = Dsh.type.body.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = placeholder },
            )
        }
        if (value.isNotEmpty()) IconBtn(DshGlyphs.X, clearDescription, size = 44.dp, iconSize = 18.dp, tint = c.muted) { onValueChange("") }
    }
}

// ---------- Плоские списки и строки 2.0 ----------

/** Сборщик строк плоского списка: между строками рисуется тонкая `1dp line`. */
class GlScope {
    internal val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

/**
 * Плоский список `.rows` Дизайн-системы 2.0 прямо на холсте `bg` с `1dp line` разделителями (без карточной рамки).
 */
@Composable
fun Gl(modifier: Modifier = Modifier, @Suppress("UNUSED_PARAMETER") radius: Dp = DshSpace.cardRadius, build: GlScope.() -> Unit) {
    val scope = GlScope().apply(build)
    Column(modifier.fillMaxWidth().background(Dsh.colors.bg)) {
        scope.rows.forEachIndexed { i, r ->
            if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Dsh.colors.line))
            r()
        }
    }
}

enum class Tone { Plain, Ok, Warn, Red }

/** Монохромная контурная Lucide-иконка `21dp` с опциональным тоном состояния (без квадратной подложки). */
@Composable
fun Gic(icon: ImageVector, tone: Tone = Tone.Plain) {
    val c = Dsh.colors
    val fg = when (tone) {
        Tone.Plain -> c.soft
        Tone.Ok -> c.ok
        Tone.Warn -> c.warn
        Tone.Red -> c.danger
    }
    Icon(icon, null, tint = fg, modifier = Modifier.size(21.dp))
}

/** Временные константы совместимости (удаляются в Wave 7). */
object Si {
    val c1 = Color(0xFF1D4BFA)
    val c2 = Color(0xFF1D4BFA)
    val c3 = Color(0xFF06704D)
    val c4 = Color(0xFF996013)
    val c5 = Color(0xFFC63532)
    val c6 = Color(0xFF656B79)
    val c7 = Color(0xFF06704D)
    val c8 = Color(0xFF1D4BFA)
}

/** Временная обёртка совместимости (удаляется в Wave 7): монохромная Lucide-иконка `21dp` без цветной плитки. */
@Composable
fun SiTile(icon: ImageVector, @Suppress("UNUSED_PARAMETER") color: Color) {
    Icon(icon, null, tint = Dsh.colors.soft, modifier = Modifier.size(21.dp))
}

/** One labelled accessibility action for a composite control. Place before its touch modifier. */
fun Modifier.actionSemantics(
    label: String,
    description: String? = null,
    role: Role = Role.Button,
    selected: Boolean? = null,
    checked: Boolean? = null,
    action: () -> Unit,
): Modifier = clearAndSetSemantics {
    contentDescription = label
    text = AnnotatedString(label)
    this.role = role
    if (description != null) stateDescription = description
    if (selected != null) this.selected = selected
    if (checked != null) toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
    onClick { action(); true }
}

/** Нажимаемая область строки с `90ms` откликом 2.0. */
@Composable
fun Modifier.rowClick(enabled: Boolean = true, role: Role = Role.Button, onClick: (() -> Unit)?): Modifier {
    if (onClick == null) return this
    val interaction = remember { MutableInteractionSource() }
    return pressScale(interaction).clickable(
        enabled = enabled,
        role = role,
        interactionSource = interaction,
        indication = ripple(color = Dsh.colors.ink),
        onClick = onClick,
    )
}

/**
 * Плоская строка `.row` (`minHeight = 55dp`, промежуток `14dp`, монохромная иконка).
 */
@Composable
fun Gr(
    title: String? = null,
    modifier: Modifier = Modifier,
    sub: String? = null,
    subColor: Color = Dsh.colors.muted,
    leading: (@Composable () -> Unit)? = null,
    value: String? = null,
    valueColor: Color = Dsh.colors.muted,
    minHeight: Dp = DshSpace.rowMin,
    padding: PaddingValues = PaddingValues(vertical = 12.dp),
    chevron: Boolean = false,
    onClick: (() -> Unit)? = null,
    center: (@Composable ColumnScope.() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(modifier.fillMaxWidth().then(
        if (title != null && onClick != null && trailing == null) Modifier.actionSemantics(
            title,
            description = listOfNotNull(sub, value).joinToString(", ").takeIf { it.isNotBlank() },
            action = onClick,
        ) else Modifier,
    )) {
        val titleMax = maxWidth * 0.62f
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight)
                .semantics(mergeDescendants = true) { if (center != null && title != null) contentDescription = title }
                .rowClick(onClick = onClick)
                .padding(padding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            leading?.invoke()
            Column(if (value != null) Modifier.widthIn(max = titleMax) else Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (center != null) center() else {
                    if (title != null) Text(title, style = Dsh.type.rowTitle, color = Dsh.colors.ink)
                    if (!sub.isNullOrEmpty()) Text(sub, style = Dsh.type.footnote, color = subColor)
                }
            }
            if (value != null) Text(
                value,
                style = Dsh.type.footnote.copy(textAlign = TextAlign.End),
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke()
            if (chevron) Icon(DshGlyphs.Right, null, tint = Dsh.colors.muted, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * Плоская строка настроек `.row` 2.0: мин. высота `55dp`, чистая Lucide-иконка `21dp` без цветной плитки.
 */
@Composable
fun StRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    @Suppress("UNUSED_PARAMETER") tile: Color = Si.c6,
    sub: String? = null,
    subColor: Color = Dsh.colors.muted,
    value: String? = null,
    valueColor: Color = Dsh.colors.muted,
    titleColor: Color = Dsh.colors.ink,
    chevron: Boolean = false,
    badge: String? = null,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    valueBelow: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(modifier.fillMaxWidth().then(
        if (onClick != null && trailing == null) Modifier.actionSemantics(
            title,
            description = listOfNotNull(sub, value).joinToString(", ").takeIf { it.isNotBlank() },
            action = onClick,
        ) else Modifier,
    )) {
        val maxVal = maxWidth * 0.46f
        val iconColor = if (titleColor == Dsh.colors.danger) Dsh.colors.danger else Dsh.colors.soft
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = DshSpace.rowMin)
                .semantics(mergeDescendants = true) {}
                .rowClick(onClick = onClick)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (leading != null) leading() else if (icon != null) Icon(icon, null, tint = iconColor, modifier = Modifier.size(21.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (badge == null) Text(title, style = Dsh.type.rowTitle, color = titleColor) else TitleWithBadge(title, badge, titleColor)
                if (!sub.isNullOrEmpty()) Text(sub, style = Dsh.type.footnote, color = subColor)
                if (valueBelow && value != null) Text(value, style = Dsh.type.footnote, color = valueColor)
            }
            if (value != null && !valueBelow) {
                Text(
                    value,
                    style = Dsh.type.footnote,
                    color = valueColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = maxVal),
                )
            }
            trailing?.invoke()
            if (chevron) Icon(DshGlyphs.Right, null, tint = Dsh.colors.muted, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun TitleWithBadge(title: String, badge: String, color: Color) {
    val c = Dsh.colors
    val style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = LocalDensity.current
    val width = with(density) { (measurer.measure(badge, style).size.width + (8 + 14).dp.roundToPx()).toSp() }
    val text = androidx.compose.ui.text.buildAnnotatedString {
        append(title)
        appendInlineContent("badge", badge)
    }
    val inline = mapOf(
        "badge" to androidx.compose.foundation.text.InlineTextContent(
            androidx.compose.ui.text.Placeholder(width, 20.sp, androidx.compose.ui.text.PlaceholderVerticalAlign.Center),
        ) {
            Box(Modifier.fillMaxSize().padding(start = 6.dp), contentAlignment = Alignment.CenterStart) {
                Text(
                    badge,
                    style = style,
                    color = c.accent,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .background(c.blueSoft)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        },
    )
    Text(text, style = Dsh.type.rowTitle, color = color, inlineContent = inline)
}

/** Плоская строка с переключателем `.switch`. */
@Composable
fun StToggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit, icon: ImageVector, tile: Color = Si.c6, sub: String? = null) {
    StRow(
        title,
        modifier = Modifier.actionSemantics(title, description = sub, role = Role.Switch, checked = checked) { onChange(!checked) },
        icon = icon,
        tile = tile,
        sub = sub,
        onClick = { onChange(!checked) },
    ) {
        Box(Modifier.offset(x = 4.dp)) { DshSwitch(checked, onChange, contentDescription = title) }
    }
}

/** Переключатель в касаемой зоне `48×48dp`. */
@Composable
fun Tsw(checked: Boolean, onChange: (Boolean) -> Unit, description: String, enabled: Boolean = true) {
    Box(Modifier.size(DshSpace.touch), contentAlignment = Alignment.Center) {
        DshSwitch(checked, onChange, enabled = enabled, contentDescription = description)
    }
}
