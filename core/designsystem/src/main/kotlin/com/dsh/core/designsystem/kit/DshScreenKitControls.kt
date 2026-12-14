package com.dsh.core.designsystem.kit

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import com.dsh.core.designsystem.SheetGrabHandle
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberSheetDismissNestedScroll
import kotlinx.coroutines.delay

// ---------- Выбор ----------

/** Маленькие варианты `.opts`: фон s2, внутренний отступ 2, кнопки 40 dp. [wide] — на всю ширину поровну. */
@Composable
fun Opts(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, wide: Boolean = false) {
    Row(
        modifier.then(if (wide) Modifier.fillMaxWidth() else Modifier).clip(RoundedCornerShape(10.dp)).background(Dsh.colors.s2).padding(2.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { i, o ->
            val on = i == selected
            val bg by animateColorAsState(if (on) Dsh.colors.s1 else Color.Transparent, DshMotion.snappy(), label = "opt")
            Box(
                Modifier
                    .then(if (wide) Modifier.weight(1f) else Modifier.widthIn(min = 40.dp))
                    .height(40.dp)
                    .then(if (on) Modifier.shadow(1.5.dp, RoundedCornerShape(8.dp)) else Modifier)
                    .clip(RoundedCornerShape(8.dp))
                    .background(bg)
                    .actionSemantics(o, role = Role.RadioButton, selected = on) { onSelect(i) }
                    .selectable(on, role = Role.RadioButton) { onSelect(i) }
                    .padding(horizontal = if (wide) 2.dp else 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    o,
                    style = small(12.5.sp, 16.sp, if (on) FontWeight.Medium else FontWeight.Normal),
                    color = if (on) Dsh.colors.t1 else Dsh.colors.t2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Сегменты `.segm` с бегунком, который переезжает пружиной. */
@Composable
fun Segm(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, fontSize: TextUnit = 14.sp) {
    if (options.isEmpty()) return
    val count = options.size.coerceAtLeast(1)
    val clampedSelected = selected.coerceIn(0, count - 1)
    BoxWithConstraints(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Dsh.colors.s2).padding(3.dp)) {
        val w = maxWidth / count
        val x by animateDpAsState(w * clampedSelected, DshMotion.snappy(), label = "seg")
        var rowHeightPx by remember { mutableIntStateOf(0) }
        val indicatorHeight = if (rowHeightPx > 0) with(LocalDensity.current) { rowHeightPx.toDp() } else 40.dp
        Box(Modifier.offset(x = x).width(w).height(indicatorHeight).shadow(2.dp, RoundedCornerShape(11.dp)).clip(RoundedCornerShape(11.dp)).background(Dsh.colors.s1))
        Row(Modifier.fillMaxWidth().selectableGroup().onSizeChanged { rowHeightPx = it.height }) {
            options.forEachIndexed { i, label ->
                val on = i == clampedSelected
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .actionSemantics(label, role = Role.RadioButton, selected = on) { onSelect(i) }
                        .selectable(on, role = Role.RadioButton) { onSelect(i) }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = body(fontSize, 18.sp, if (on) FontWeight.Medium else FontWeight.Normal), color = if (on) Dsh.colors.t1 else Dsh.colors.t2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Варианты-«таблетки» `.st-chips`: поровну, фон s2, выбранный — s1 с тенью. */
@Composable
fun StChips(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Dsh.colors.s2).padding(3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEachIndexed { i, o ->
            val on = i == selected
            val bg by animateColorAsState(if (on) Dsh.colors.s1 else Color.Transparent, tween(250), label = "chip")
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .then(if (on) Modifier.shadow(2.dp, RoundedCornerShape(11.dp)) else Modifier)
                    .clip(RoundedCornerShape(11.dp))
                    .background(bg)
                    .actionSemantics(o, role = Role.RadioButton, selected = on) { onSelect(i) }
                    .selectable(on, role = Role.RadioButton) { onSelect(i) }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    o,
                    style = body(14.sp, 18.sp, if (on) FontWeight.Medium else FontWeight.Normal),
                    color = if (on) Dsh.colors.t1 else Dsh.colors.t2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Круг выбора `.ob-radio`: 22, линия 1,75; выбранный — акцент и точка 11. */
@Composable
fun RadioDot(on: Boolean) {
    val c = Dsh.colors
    val border by animateColorAsState(if (on) c.accent else c.t3, tween(200), label = "radio")
    val dot by animateDpAsState(if (on) 11.dp else 0.dp, DshMotion.lively(), label = "dot")
    Box(Modifier.padding(top = 1.dp).size(22.dp).border(1.75.dp, border, CircleShape), contentAlignment = Alignment.Center) {
        if (dot > 0.dp) Box(Modifier.size(dot).clip(CircleShape).background(c.accent))
    }
}

/** Строка выбора `.rad`: круг, заголовок 15 и подпись 12,5. */
@Composable
fun Rad(title: String, sub: String?, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().actionSemantics(title, description = sub, role = Role.RadioButton, selected = on, action = onClick).selectable(on, role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioDot(on)
        Column(Modifier.weight(1f)) {
            Text(title, style = body(15.sp, 20.sp), color = Dsh.colors.t1)
            if (sub != null) Text(sub, style = small(12.5.sp, 17.sp), color = Dsh.colors.t3, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Неотключаемое правило `.rad.never`: красный крестик вместо круга. */
@Composable
fun RadNever(title: String, sub: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(DshGlyphs.X, null, tint = Dsh.colors.danger, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = body(15.sp, 20.sp), color = Dsh.colors.t2)
            Text(sub, style = small(12.5.sp, 17.sp), color = Dsh.colors.t3, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

// ---------- Кнопки ----------

enum class BtnKind { Primary, Ghost, Surface }

/**
 * Кнопка `.btn` с настраиваемыми размерами: по умолчанию 44 dp, радиус 14, текст 15/500.
 * [Surface] — белая карточка с обводкой (`.pd-dev button`, `.au-act2 button`).
 */
@Composable
fun KBtn(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: BtnKind = BtnKind.Ghost,
    icon: ImageVector? = null,
    height: Dp = 44.dp,
    radius: Dp = 14.dp,
    fontSize: TextUnit = 15.sp,
    ink: Color? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    horizontal: Dp = 18.dp,
) {
    val c = Dsh.colors
    val (fill, defInk) = when {
        !enabled -> c.s3 to c.t3
        kind == BtnKind.Primary -> c.accent to c.onAccent
        kind == BtnKind.Ghost -> c.s2 to c.t1
        else -> c.s1 to c.t1
    }
    val color = if (!enabled) c.t3 else (ink ?: defInk)
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(radius)
    Row(
        modifier
            .height(height)
            .pressScale(interaction)
            .clip(shape)
            .background(fill)
            .then(if (kind == BtnKind.Surface) Modifier.border(1.dp, c.line, shape) else Modifier)
            .clickable(interaction, ripple(), enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontal),
        horizontalArrangement = Arrangement.spacedBy(if (kind == BtnKind.Surface) 8.dp else 6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) Spinner(color, 16.dp) else if (icon != null) Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
        if (text.isNotEmpty()) Text(text, style = body(fontSize, fontSize * 1.3f, FontWeight.Medium), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Вращающийся круг `.spin-w`. */
@Composable
fun Spinner(color: Color, size: Dp = 16.dp, stroke: Dp = 2.dp) { com.dsh.core.designsystem.DshSpinner(color, size, stroke) }

// ---------- Буквенная иконка плагина ----------

/** Иконка плагина `.pl-ic`: буква на фоне оттенка [hue]; выключенный — серый и бледный. */
@Composable
fun PlIc(letter: String, hue: Float, big: Boolean = false, off: Boolean = false, size: Dp = if (big) 56.dp else 40.dp, radius: Dp = if (big) 17.dp else 12.dp, fontSize: TextUnit = if (big) 24.sp else 17.sp) {
    val dark = Dsh.colors.isDark
    var bg = if (dark) Color.hsl(hue, 0.40f, 0.20f) else Color.hsl(hue, 0.70f, 0.92f)
    var fg = if (dark) Color.hsl(hue, 0.80f, 0.78f) else Color.hsl(hue, 0.60f, 0.26f)
    if (off) { bg = gray(bg); fg = gray(fg) }
    Box(
        Modifier.size(size).graphicsLayer { alpha = if (off) 0.6f else 1f }.clip(RoundedCornerShape(radius)).background(bg),
        contentAlignment = Alignment.Center,
    ) { Text(letter, style = display(fontSize, fontSize * 1.2f), color = fg) }
}

private fun gray(c: Color): Color {
    val l = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
    return Color(l, l, l, c.alpha)
}

/** Мягкий градиент «акцентной» карточки (`.pl-create`, `.au-next`). */
@Composable
fun accentCardBrush(mix: Float = 0.4f): Brush {
    val c = Dsh.colors
    val soft = c.accentSoft.compositeOver(c.s1)
    return Brush.linearGradient(listOf(soft, lerp(c.s1, soft, mix)), start = Offset.Zero, end = Offset.Infinite)
}

/** Смесь цветов, как `color-mix(in srgb, a p%, b)`. */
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

/** Тост `.toast`: тёмная «таблетка» над низом экрана (112 dp), 2,3 с. */
@Composable
fun ToastHost(state: ToastState, modifier: Modifier = Modifier) {
    val msg = state.message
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
            .padding(bottom = 112.dp, start = 16.dp, end = 16.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = shown != null,
            enter = fadeIn(DshMotion.lively()) + slideInVertically(DshMotion.lively()) { -it / 2 } + scaleIn(DshMotion.lively(), initialScale = 0.96f),
            exit = fadeOut(DshMotion.snappy()) + slideOutVertically(DshMotion.snappy()) { -it / 3 },
        ) {
            val text = shown ?: msg.orEmpty()
            Box(
                Modifier
                    .shadow(10.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Dsh.colors.t1)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 16.dp, vertical = 11.dp),
            ) {
                Text(
                    text,
                    style = body(14.sp, 18.sp),
                    color = Dsh.colors.bg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

// ---------- Лист ----------

/**
 * Лист `.sheet`: отступ 8 от краёв, радиус 34, «ручка» 38 × 5, затемнение под ним.
 * Открывается пружиной снизу; «Назад» и нажатие на затемнение закрывают.
 */
@Composable
fun KSheet(visible: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (visible) BackHandler(onBack = onDismiss)
    val drag = remember { Animatable(0f) }
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    var height by remember { mutableIntStateOf(1) }
    val nested = rememberSheetDismissNestedScroll(scrollState, drag, { height }, onDismiss, scope)
    LaunchedEffect(visible) { if (visible) drag.snapTo(0f) }
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible, enter = fadeIn(DshMotion.smooth()), exit = fadeOut(DshMotion.smooth())) {
            Box(
                Modifier.fillMaxSize().background(Dsh.colors.scrim)
                    .clearAndSetSemantics { }
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
            )
        }
        AnimatedVisibility(
            visible,
            modifier = Modifier.align(Alignment.BottomCenter).imePadding().statusBarsPadding(),
            enter = slideInVertically(DshMotion.smooth()) { it + it / 20 },
            exit = slideOutVertically(DshMotion.smooth()) { it + it / 20 },
        ) {
            Column(
                Modifier
                    .navigationBarsPadding()
                    .padding(8.dp)
                    .fillMaxWidth()
                    .onSizeChanged { height = it.height }
                    .graphicsLayer { translationY = drag.value }
                    .shadow(24.dp, RoundedCornerShape(34.dp))
                    .clip(RoundedCornerShape(34.dp))
                    .background(Dsh.colors.s1)
                    .semantics { isTraversalGroup = true }
                    .pointerInput(Unit) { detectTapGestures { } }
                    .nestedScroll(nested)
                    .verticalScroll(scrollState)
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 18.dp),
            ) {
                SheetGrabHandle(drag, { height }, onDismiss, scope, Modifier.padding(bottom = 4.dp))
                content()
            }
        }
    }
}

/** Заголовок листа `h3`: 19 / 600, отступы 2 / 4 / 14. */
@Composable
fun SheetTitle(text: String) {
    Text(text, style = display(19.sp, 24.sp), color = Dsh.colors.t1, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 14.dp).semantics { heading() })
}

/** Список листа `.list`: фон s2, радиус 18; строки `.li` с плиткой `.lic` 32. */
@Composable
fun SheetList(build: GlScope.() -> Unit) {
    val scope = GlScope().apply(build)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Dsh.colors.s2)) {
        scope.rows.forEachIndexed { i, r ->
            if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Dsh.colors.line))
            r()
        }
    }
}

@Composable
fun SheetItem(icon: ImageVector, title: String, sub: String?, iconTint: Color = Dsh.colors.t1, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().rowClick(onClick = onClick).padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(Dsh.colors.s1), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = body(15.sp, 19.sp), color = Dsh.colors.t1)
            if (sub != null) Text(sub, style = small(12.5.sp, 17.sp), color = Dsh.colors.t3, modifier = Modifier.padding(top = 1.dp))
        }
    }
}

/** Подсказка с иконкой (`.au-host`, `.tr-note`): 12,5 t3, иконка 15. */
@Composable
fun IconNote(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = Dsh.colors.t3, modifier = Modifier.padding(top = 1.dp).size(15.dp))
        Text(text, style = small(12.5.sp, 18.sp), color = Dsh.colors.t3, modifier = Modifier.weight(1f))
    }
}

/** Индикатор «живой» точки `.live-dot` 7 dp с ореолом. */
@Composable
fun LiveDot(on: Boolean) {
    val c = Dsh.colors
    Box(Modifier.size(13.dp), contentAlignment = Alignment.Center) {
        if (on) Box(Modifier.size(13.dp).clip(CircleShape).background(c.okSoft))
        Box(Modifier.size(7.dp).clip(CircleShape).background(if (on) c.ok else c.t3))
    }
}

/** Полоса заполнения `.st-m .bar`: 6 dp, трек s3, заливка акцентом. */
@Composable
fun MeterBar(fraction: Float, modifier: Modifier = Modifier, color: Color = Dsh.colors.accent) {
    val f by androidx.compose.animation.core.animateFloatAsState(fraction.coerceIn(0f, 1f), DshMotion.smooth(), label = "meter")
    Box(modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Dsh.colors.s3)) {
        Box(Modifier.fillMaxWidth(f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(color))
    }
}

/** Счётчик-«метр» `.st-m`: подпись слева, значение справа, полоса. */
@Composable
fun Meter(label: String, value: String, fraction: Float) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 5.dp)) {
            Text(label, style = small(), color = Dsh.colors.t2, modifier = Modifier.weight(1f))
            Text(value, style = small(weight = FontWeight.Medium), color = Dsh.colors.t1)
        }
        MeterBar(fraction)
    }
}

/** Карточка `.st-card` / `.st-hostcard`: радиус 22, отступ 16. */
@Composable
fun StCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(modifier.fillMaxWidth().clip(shape).background(Dsh.colors.s1).border(1.dp, Dsh.colors.line, shape).padding(17.dp), content = content)
}

/** Ряд из трёх чисел `.st-bal` / `.pd-stats` с разделителями. */
@Composable
fun StatRow(items: List<Triple<String, String, Boolean>>, modifier: Modifier = Modifier, valueSize: TextUnit = 17.sp, padV: Dp = 10.dp) {
    val shape = RoundedCornerShape(18.dp)
    val valueStyle = display(valueSize, valueSize * 1.25f)
    val labelStyle = small(11.5.sp, 14.5.sp)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth().clip(shape).background(Dsh.colors.s1).border(1.dp, Dsh.colors.line, shape).padding(1.dp)) {
        val density = LocalDensity.current
        val cellWidth = with(density) { ((maxWidth - (items.size - 1).coerceAtLeast(0).dp) / items.size.coerceAtLeast(1) - 24.dp).toPx() }
        val stacked = items.any { (value, label, _) ->
            measurer.measure(value, valueStyle, softWrap = false).size.width > cellWidth ||
                measurer.measure(label, labelStyle, softWrap = false).size.width > cellWidth
        }
        // Keep the compact card when it fits. Long amounts/ranges and larger fonts get
        // full-width rows; neither digits nor currency may disappear behind an ellipsis.
        if (stacked) {
            Column(Modifier.fillMaxWidth()) {
                items.forEachIndexed { i, (value, label, danger) ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Dsh.colors.line))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = padV),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = labelStyle, color = Dsh.colors.t3, modifier = Modifier.weight(1f))
                        Text(value, style = valueStyle, color = if (danger) Dsh.colors.danger else Dsh.colors.t1,
                            textAlign = TextAlign.End, modifier = Modifier.weight(2f))
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
                items.forEachIndexed { i, (value, label, danger) ->
                    if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(Dsh.colors.line))
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = padV)) {
                        Text(value, style = valueStyle, color = if (danger) Dsh.colors.danger else Dsh.colors.t1)
                        Text(label, style = labelStyle, color = Dsh.colors.t3)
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
 * Ползунок `input[type=range]` прототипа: дорожка 4 dp (заполнена акцентом слева),
 * круглый бегунок 16 dp, шаги [range] целыми. Тянуть и нажимать можно по всей высоте 40 dp.
 */
@Composable
fun KSlider(value: Int, range: IntRange, onChange: (Int) -> Unit, onDone: () -> Unit, description: String, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val steps = (range.last - range.first).coerceAtLeast(1)
    val frac = ((value - range.first).toFloat() / steps).coerceIn(0f, 1f)
    val animRaw by androidx.compose.animation.core.animateFloatAsState(frac, DshMotion.snappy(), label = "slider")
    val anim = animRaw.coerceIn(0f, 1f)
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnDone by rememberUpdatedState(onDone)
    BoxWithConstraints(
        modifier
            .height(40.dp)
            .semantics {
                contentDescription = description
                stateDescription = value.toString()
                setProgress { target ->
                    val v = if (target.isNaN()) value else target.roundToIntCompat().coerceIn(range)
                    currentOnChange(v); currentOnDone(); true
                }
                progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(value.toFloat(), range.first.toFloat()..range.last.toFloat(), steps - 1)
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
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.s3))
        Box(Modifier.width(w * anim).height(4.dp).clip(CircleShape).background(c.accent))
        Box(Modifier.offset(x = (w - 16.dp) * anim).size(16.dp).shadow(1.dp, CircleShape).clip(CircleShape).background(c.accent))
    }
}

private fun Float.roundToIntCompat(): Int = kotlin.math.round(this).toInt()
