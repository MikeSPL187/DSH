package com.dsh.core.designsystem.kit

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.LocalSheetDismiss
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.designsystem.SheetGrabHandle
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.core.designsystem.rememberSheetDismissNestedScroll
import kotlinx.coroutines.delay

// ---------- Выбор ----------

/** Компактный переключатель вариантов 2.0: `low` трек, активная пилюля `bg` + `1dp line`. */
@Composable
fun Opts(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, wide: Boolean = false) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    Row(
        modifier.then(if (wide) Modifier.fillMaxWidth() else Modifier).clip(RoundedCornerShape(DshSpace.inputRadius)).background(c.low).padding(3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { i, o ->
            val on = i == selected
            val bg by animateColorAsState(if (on) c.bg else Color.Transparent, DshMotion.swapSpec(reduced), label = "opt")
            val pillShape = RoundedCornerShape(DshSpace.chipRadius)
            Box(
                Modifier
                    .then(if (wide) Modifier.weight(1f) else Modifier.widthIn(min = 44.dp))
                    .height(42.dp)
                    .clip(pillShape)
                    .background(bg)
                    .then(if (on) Modifier.border(1.dp, c.line, pillShape) else Modifier)
                    .actionSemantics(o, role = Role.RadioButton, selected = on) { onSelect(i) }
                    .selectable(on, role = Role.RadioButton) { onSelect(i) }
                    .padding(horizontal = if (wide) 4.dp else 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    o,
                    style = small(13.sp, 16.sp, if (on) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (on) c.ink else c.soft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Сегменты 2.0: `low` трек `13dp`, скользящая пилюля `bg` с `1dp line`. */
@Composable
fun Segm(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, fontSize: TextUnit = 14.sp) {
    if (options.isEmpty()) return
    val count = options.size.coerceAtLeast(1)
    val clampedSelected = selected.coerceIn(0, count - 1)
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    BoxWithConstraints(modifier.fillMaxWidth().clip(RoundedCornerShape(DshSpace.inputRadius)).background(c.low).padding(3.dp)) {
        val w = maxWidth / count
        val x by animateDpAsState(w * clampedSelected, DshMotion.swapSpec(reduced), label = "seg")
        var rowHeightPx by remember { mutableIntStateOf(0) }
        val indicatorHeight = if (rowHeightPx > 0) with(LocalDensity.current) { rowHeightPx.toDp() } else 42.dp
        val pillShape = RoundedCornerShape(DshSpace.chipRadius)
        Box(Modifier.offset(x = x).width(w).height(indicatorHeight).clip(pillShape).background(c.bg).border(1.dp, c.line, pillShape))
        Row(Modifier.fillMaxWidth().selectableGroup().onSizeChanged { rowHeightPx = it.height }) {
            options.forEachIndexed { i, label ->
                val on = i == clampedSelected
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                        .clip(pillShape)
                        .actionSemantics(label, role = Role.RadioButton, selected = on) { onSelect(i) }
                        .selectable(on, role = Role.RadioButton) { onSelect(i) }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = body(fontSize, 18.sp, if (on) FontWeight.SemiBold else FontWeight.Medium), color = if (on) c.ink else c.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Варианты-пилюли 2.0. */
@Composable
fun StChips(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(DshSpace.inputRadius)).background(c.low).padding(3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEachIndexed { i, o ->
            val on = i == selected
            val bg by animateColorAsState(if (on) c.bg else Color.Transparent, DshMotion.swapSpec(reduced), label = "chip")
            val pillShape = RoundedCornerShape(DshSpace.chipRadius)
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(pillShape)
                    .background(bg)
                    .then(if (on) Modifier.border(1.dp, c.line, pillShape) else Modifier)
                    .actionSemantics(o, role = Role.RadioButton, selected = on) { onSelect(i) }
                    .selectable(on, role = Role.RadioButton) { onSelect(i) }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    o,
                    style = body(14.sp, 18.sp, if (on) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (on) c.ink else c.soft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Радио-круг 2.0 (`22dp`, кобальт `accent`). */
@Composable
fun RadioDot(on: Boolean) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val border by animateColorAsState(if (on) c.accent else c.muted, DshMotion.swapSpec(reduced), label = "radio")
    val dot by animateDpAsState(if (on) 11.dp else 0.dp, DshMotion.swapSpec(reduced), label = "dot")
    Box(Modifier.padding(top = 1.dp).size(22.dp).border(1.75.dp, border, CircleShape), contentAlignment = Alignment.Center) {
        if (dot > 0.dp) Box(Modifier.size(dot).clip(CircleShape).background(c.accent))
    }
}

/** Плоская радио-строка 2.0 (мин. `55dp`). */
@Composable
fun Rad(title: String, sub: String?, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.rowMin)
            .actionSemantics(title, description = sub, role = Role.RadioButton, selected = on, action = onClick)
            .selectable(on, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioDot(on)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Dsh.type.rowTitle, color = Dsh.colors.ink)
            if (sub != null) Text(sub, style = Dsh.type.footnote, color = Dsh.colors.muted)
        }
    }
}

/** Неотключаемое правило: красный крестик вместо круга. */
@Composable
fun RadNever(title: String, sub: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = DshSpace.rowMin).padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(DshGlyphs.X, null, tint = Dsh.colors.danger, modifier = Modifier.size(21.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Dsh.type.rowTitle, color = Dsh.colors.soft)
            Text(sub, style = Dsh.type.footnote, color = Dsh.colors.muted)
        }
    }
}

// ---------- Кнопки ----------

enum class BtnKind { Primary, Ghost, Surface }

/**
 * Кнопка `.btn` Дизайн-системы 2.0: по умолчанию `52dp`, радиус `15dp`, Primary `#1D4BFA` + белый.
 */
@Composable
fun KBtn(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: BtnKind = BtnKind.Ghost,
    icon: ImageVector? = null,
    height: Dp = DshSpace.buttonHeight,
    radius: Dp = DshSpace.buttonRadius,
    fontSize: TextUnit = 15.sp,
    ink: Color? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    horizontal: Dp = 16.dp,
) {
    val c = Dsh.colors
    val (fill, defInk) = when {
        !enabled -> c.line to c.muted
        kind == BtnKind.Primary -> c.primaryBtn to Color.White
        kind == BtnKind.Ghost -> c.low to c.ink
        else -> c.bg to c.ink
    }
    val color = if (!enabled) c.muted else (ink ?: defInk)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(radius)
    val focusColor = if (fill == c.accent) c.ink else c.accent
    val focusRing = if (focused) Modifier.border(3.dp, focusColor, shape) else Modifier
    Box(
        modifier
            .heightIn(min = height)
            .pressScale(interaction)
            .then(focusRing)
            .clip(shape)
            .background(fill)
            .then(if (kind == BtnKind.Surface) Modifier.border(1.dp, c.line, shape) else Modifier)
            .clickable(interaction, ripple(), enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontal),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.graphicsLayer { alpha = if (busy) 0f else 1f },
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, null, tint = color, modifier = Modifier.size(19.dp))
            if (text.isNotEmpty()) Text(text, style = body(fontSize, fontSize * 1.3f, FontWeight.SemiBold), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (busy) Spinner(color, 18.dp)
    }
}

/** Вращающийся индикатор. */
@Composable
fun Spinner(color: Color, size: Dp = 16.dp, stroke: Dp = 2.dp) { DshSpinner(color, size, stroke) }

// ---------- Контурная иконка / круглый бейдж плагина (`26-1`, `26-4` DSH2.html) ----------

@Composable
fun PlIc(
    @Suppress("UNUSED_PARAMETER") letter: String,
    @Suppress("UNUSED_PARAMETER") hue: Float,
    big: Boolean = false,
    off: Boolean = false,
    size: Dp = if (big) 42.dp else 21.dp,
    @Suppress("UNUSED_PARAMETER") radius: Dp = 21.dp,
    @Suppress("UNUSED_PARAMETER") fontSize: TextUnit = 16.sp,
    icon: ImageVector = DshGlyphs.Puzzle,
) {
    val c = Dsh.colors
    if (big) {
        val bg = if (off) c.low else c.blueSoft
        val fg = if (off) c.muted else c.accent
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer { alpha = if (off) 0.65f else 1f }
                .clip(CircleShape)
                .background(bg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(21.dp))
        }
    } else {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (off) c.muted else c.soft,
            modifier = Modifier
                .size(21.dp)
                .graphicsLayer { alpha = if (off) 0.65f else 1f },
        )
    }
}

/** Мягкий фон акцентной карточки 2.0 (`blueSoft` -> `bg`). */
@Composable
fun accentCardBrush(mix: Float = 0.4f): Brush {
    val c = Dsh.colors
    val soft = c.blueSoft.compositeOver(c.bg)
    return Brush.linearGradient(listOf(soft, lerp(c.bg, soft, mix)), start = Offset.Zero, end = Offset.Infinite)
}

fun mix(a: Color, p: Float, b: Color): Color = lerp(b, a, p)

// ---------- Тост ----------

@Stable
class ToastState {
    var message by mutableStateOf<String?>(null)
        private set
    var serial by mutableIntStateOf(0)
        private set

    fun show(text: String) { message = text; serial++ }
    internal fun clear() { message = null }
}

@Composable
fun rememberToast(): ToastState = remember { ToastState() }

/** Тост 2.0: контрастная пилюля `ink`/`bg`, `bottomPadding` настраивается под нижнюю панель. */
@Composable
fun ToastHost(state: ToastState, modifier: Modifier = Modifier, bottomPadding: Dp = 96.dp) {
    val msg = state.message
    val reduced = rememberAnimationsReduced()
    var shown by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.serial) {
        if (msg == null) return@LaunchedEffect
        shown = msg
        delay(2_300)
        shown = null
        state.clear()
    }
    Box(
        modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .padding(bottom = bottomPadding, start = DshSpace.screenMargin, end = DshSpace.screenMargin),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = shown != null,
            enter = fadeIn(DshMotion.swapSpec(reduced)) + slideInVertically(DshMotion.swapSpec(reduced)) { 12 },
            exit = fadeOut(DshMotion.swapSpec(reduced)),
        ) {
            val text = shown ?: msg.orEmpty()
            Box(
                Modifier
                    .shadow(8.dp, RoundedCornerShape(DshSpace.noteRadius))
                    .clip(RoundedCornerShape(DshSpace.noteRadius))
                    .background(Dsh.colors.ink)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    text,
                    style = body(14.sp, 18.sp, FontWeight.Medium),
                    color = Dsh.colors.bg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

// ---------- Единый лист 2.0 ----------

/**
 * Единый bottom-docked лист `.sheet` 2.0 (`topStart = 28dp`, `scrim #0A122D52`, `240ms`, защита `LocalScreenLocked`).
 */
@Composable
fun KSheet(visible: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (LocalScreenLocked.current || ScreenLockState.locked) return
    if (visible) BackHandler(onBack = onDismiss)
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val drag = remember { Animatable(0f) }
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    var height by remember { mutableIntStateOf(1) }
    val nested = rememberSheetDismissNestedScroll(scrollState, drag, { height }, onDismiss, scope)
    LaunchedEffect(visible) { if (visible) drag.snapTo(0f) }
    val sheetShape = RoundedCornerShape(topStart = DshSpace.sheetRadius, topEnd = DshSpace.sheetRadius)
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible, enter = fadeIn(DshMotion.sheetSpec(reduced)), exit = fadeOut(DshMotion.swapSpec(reduced))) {
            Box(
                Modifier.fillMaxSize().background(c.scrim)
                    .clearAndSetSemantics { }
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
            )
        }
        AnimatedVisibility(
            visible,
            modifier = Modifier.align(Alignment.BottomCenter).imePadding().statusBarsPadding(),
            enter = slideInVertically(DshMotion.sheetSpec(reduced)) { it },
            exit = slideOutVertically(DshMotion.swapSpec(reduced)) { it },
        ) {
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .onSizeChanged { height = it.height }
                    .graphicsLayer { translationY = drag.value }
                    .shadow(16.dp, sheetShape, ambientColor = Color.Black.copy(alpha = 0.12f), spotColor = Color.Black.copy(alpha = 0.12f))
                    .clip(sheetShape)
                    .background(c.bg)
                    .windowInsetsPadding(WindowInsets.navigationBars.exclude(WindowInsets.ime))
                    .semantics { isTraversalGroup = true }
                    .pointerInput(Unit) { detectTapGestures { } }
                    .nestedScroll(nested)
                    .verticalScroll(scrollState)
                    .padding(start = DshSpace.screenMargin, end = DshSpace.screenMargin, top = 8.dp, bottom = 20.dp),
            ) {
                SheetGrabHandle(drag, { height }, onDismiss, scope, Modifier.padding(bottom = 4.dp))
                CompositionLocalProvider(
                    LocalContentColor provides c.ink,
                    LocalSheetDismiss provides onDismiss,
                ) {
                    content()
                }
            }
        }
    }
}

/** Заголовок листа `24sp` SemiBold + кнопка закрытия `X` (`48×48dp`). */
@Composable
fun SheetTitle(text: String) {
    DshSheetTitle(text)
}

/** Плоский список строк внутри листа 2.0 (без `s2`-карточки). */
@Composable
fun SheetList(build: GlScope.() -> Unit) {
    val scope = GlScope().apply(build)
    Column(Modifier.fillMaxWidth()) {
        scope.rows.forEachIndexed { i, r ->
            if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Dsh.colors.line))
            r()
        }
    }
}

@Composable
fun SheetItem(icon: ImageVector, title: String, sub: String?, iconTint: Color = Dsh.colors.soft, onClick: () -> Unit) {
    val titleColor = if (iconTint == Dsh.colors.danger) Dsh.colors.danger else Dsh.colors.ink
    Row(
        Modifier.fillMaxWidth().heightIn(min = DshSpace.rowMin).rowClick(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, tint = iconTint, modifier = Modifier.size(21.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Dsh.type.rowTitle, color = titleColor)
            if (sub != null) Text(sub, style = Dsh.type.footnote, color = Dsh.colors.muted)
        }
    }
}

/** Подсказка с иконкой. */
@Composable
fun IconNote(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = Dsh.colors.muted, modifier = Modifier.padding(top = 2.dp).size(16.dp))
        Text(text, style = Dsh.type.footnote, color = Dsh.colors.muted, modifier = Modifier.weight(1f))
    }
}

/** Индикатор статуса `.dot` `7dp`. */
@Composable
fun LiveDot(on: Boolean) {
    val c = Dsh.colors
    Box(Modifier.size(13.dp), contentAlignment = Alignment.Center) {
        if (on) Box(Modifier.size(13.dp).clip(CircleShape).background(c.greenSoft))
        Box(Modifier.size(7.dp).clip(CircleShape).background(if (on) c.ok else c.muted))
    }
}

/** Полоса заполнения `.bar`: `6dp`, трек `line`, заливка `accent`. */
@Composable
fun MeterBar(fraction: Float, modifier: Modifier = Modifier, color: Color = Dsh.colors.accent) {
    val reduced = rememberAnimationsReduced()
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), DshMotion.swapSpec(reduced), label = "meter")
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Dsh.colors.line)) {
        Box(Modifier.fillMaxWidth(f).height(6.dp).clip(CircleShape).background(color))
    }
}

/** Счётчик-метр: подпись, значение, полоса. */
@Composable
fun Meter(label: String, value: String, fraction: Float) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, style = Dsh.type.footnote, color = Dsh.colors.soft, modifier = Modifier.weight(1f))
            Text(value, style = Dsh.type.footnote.copy(fontWeight = FontWeight.Medium), color = Dsh.colors.ink)
        }
        MeterBar(fraction)
    }
}

/** Карточка `.card` 2.0: фон `bg`, обводка `1dp line`, радиус `18dp`, padding `16dp`. */
@Composable
fun StCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(DshSpace.cardRadius)
    Column(modifier.fillMaxWidth().clip(shape).background(Dsh.colors.bg).border(1.dp, Dsh.colors.line, shape).padding(16.dp), content = content)
}

/** Ряд из чисел `.card` с `1dp line` разделителями. */
@Composable
fun StatRow(items: List<Triple<String, String, Boolean>>, modifier: Modifier = Modifier, valueSize: TextUnit = 17.sp, padV: Dp = 12.dp) {
    val shape = RoundedCornerShape(DshSpace.cardRadius)
    val valueStyle = display(valueSize, valueSize * 1.25f)
    val labelStyle = Dsh.type.footnote
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth().clip(shape).background(Dsh.colors.bg).border(1.dp, Dsh.colors.line, shape).padding(1.dp)) {
        val density = LocalDensity.current
        val cellWidth = with(density) { ((maxWidth - (items.size - 1).coerceAtLeast(0).dp) / items.size.coerceAtLeast(1) - 24.dp).toPx() }
        val stacked = items.any { (value, label, _) ->
            measurer.measure(value, valueStyle, softWrap = false).size.width > cellWidth ||
                measurer.measure(label, labelStyle, softWrap = false).size.width > cellWidth
        }
        if (stacked) {
            Column(Modifier.fillMaxWidth()) {
                items.forEachIndexed { i, (value, label, danger) ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Dsh.colors.line))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = padV),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label, style = labelStyle, color = Dsh.colors.muted, modifier = Modifier.weight(1f))
                        Text(value, style = valueStyle, color = if (danger) Dsh.colors.danger else Dsh.colors.ink, textAlign = TextAlign.End, modifier = Modifier.weight(2f))
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                items.forEachIndexed { i, (value, label, danger) ->
                    if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(Dsh.colors.line))
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = padV)) {
                        Text(value, style = valueStyle, color = if (danger) Dsh.colors.danger else Dsh.colors.ink)
                        Text(label, style = labelStyle, color = Dsh.colors.muted)
                    }
                }
            }
        }
    }
}

/** Двухфазное удаление: первое нажатие «взводит» на 3 с, второе — подтверждает. */
@Stable
class ArmState {
    var armed by mutableStateOf(false)
        private set
    private var serial by mutableIntStateOf(0)

    fun tap(onConfirm: () -> Unit) {
        if (armed) { armed = false; onConfirm() } else { armed = true; serial++ }
    }

    @Composable
    fun AutoDisarm() {
        LaunchedEffect(serial) {
            if (!armed) return@LaunchedEffect
            delay(3_000)
            armed = false
        }
    }
}

@Composable
fun rememberArm(): ArmState = remember { ArmState() }.also { it.AutoDisarm() }

/**
 * Ползунок 2.0: касаемая зона `48dp`, дорожка `4dp` (`line` / `accent`), бегунок `18dp`.
 */
@Composable
fun KSlider(value: Int, range: IntRange, onChange: (Int) -> Unit, onDone: () -> Unit, description: String, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val steps = (range.last - range.first).coerceAtLeast(1)
    val frac = ((value - range.first).toFloat() / steps).coerceIn(0f, 1f)
    val animRaw by animateFloatAsState(frac, DshMotion.swapSpec(reduced), label = "slider")
    val anim = animRaw.coerceIn(0f, 1f)
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnDone by rememberUpdatedState(onDone)
    BoxWithConstraints(
        modifier
            .height(DshSpace.touch)
            .semantics {
                contentDescription = description
                stateDescription = value.toString()
                setProgress { target ->
                    val v = if (target.isNaN()) value else target.roundToIntCompat().coerceIn(range)
                    currentOnChange(v); currentOnDone(); true
                }
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), range.first.toFloat()..range.last.toFloat(), steps - 1)
            }
            .pointerInput(range) {
                fun at(x: Float): Int {
                    val width = size.width.coerceAtLeast(1)
                    return (range.first + ((x / width).coerceIn(0f, 1f) * steps).roundToIntCompat()).coerceIn(range)
                }
                detectTapGestures { currentOnChange(at(it.x)); currentOnDone() }
            }
            .pointerInput(range) {
                fun at(x: Float): Int {
                    val width = size.width.coerceAtLeast(1)
                    return (range.first + ((x / width).coerceIn(0f, 1f) * steps).roundToIntCompat()).coerceIn(range)
                }
                detectHorizontalDragGestures(
                    onDragEnd = { currentOnDone() },
                    onDragCancel = { currentOnDone() },
                ) { change, _ -> currentOnChange(at(change.position.x)) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val w = maxWidth
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.line))
        Box(Modifier.width(w * anim).height(4.dp).clip(CircleShape).background(c.accent))
        Box(Modifier.offset(x = (w - 18.dp) * anim).size(18.dp).shadow(1.5.dp, CircleShape).clip(CircleShape).background(c.accent))
    }
}

private fun Float.roundToIntCompat(): Int = kotlin.math.round(this).toInt()
