package com.dsh.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.launch

/** Ряд кнопок внизу листа: каждая [DshDialogButton] берёт равную долю ширины. */
private val LocalSheetFooter = staticCompositionLocalOf<RowScope?> { null }

/**
 * Признак активной блокировки экрана (биометрия / PIN).
 * Пока экран заблокирован, модальные окна `Dialog(...)` не монтируются.
 */
val LocalScreenLocked = compositionLocalOf { false }

/** Реактивное состояние блокировки экрана в пределах `core:designsystem` для подавления `Dialog(...)`. */
object ScreenLockState {
    var locked by mutableStateOf(false)
}

/**
 * Единый bottom-docked лист Дизайн-системы 2.0 (`.sheet`):
 * - верхний радиус `28dp`, без боковых зазоров на телефоне (`maxWidth 560dp` на планшете);
 * - затемнение `#0A122D52`, ручка `40×4dp`, открытие `240ms` (`0ms` при reduced motion);
 * - без сжатия экрана под листом;
 * - сохраняет `LocalScreenLocked || ScreenLockState.locked`.
 */
@Composable
private fun DshModalSheet(
    onDismiss: () -> Unit,
    paneTitle: String? = null,
    closeLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalScreenLocked.current || ScreenLockState.locked) return
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val progress = remember { Animatable(0f) }
    val drag = remember { Animatable(0f) }
    val scrollState = rememberScrollState()
    var height by remember { mutableIntStateOf(1) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { progress.animateTo(1f, DshMotion.sheetSpec(reduced)) }
    fun close() {
        if (leaving) return
        leaving = true
        scope.launch {
            try {
                progress.animateTo(0f, DshMotion.swapSpec(reduced))
                currentOnDismiss()
                withFrameNanos { }
                leaving = false
                launch { drag.animateTo(0f, DshMotion.swapSpec(reduced)) }
                progress.animateTo(1f, DshMotion.sheetSpec(reduced))
            } finally {
                leaving = false
            }
        }
    }
    val nested = rememberSheetDismissNestedScroll(scrollState, drag, { height }, { close() }, scope)
    val sheetShape = RoundedCornerShape(topStart = DshSpace.sheetRadius, topEnd = DshSpace.sheetRadius)
    Dialog(
        onDismissRequest = { close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        NoWindowDim()
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .then(if (paneTitle != null) Modifier.semantics { this.paneTitle = paneTitle } else Modifier)
                .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) },
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(c.scrim)
                    .clearAndSetSemantics { }
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = { close() }),
            )
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .statusBarsPadding()
                    .imePadding()
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight * 0.92f)
                    .onSizeChanged { height = it.height }
                    .graphicsLayer { translationY = (1f - progress.value) * height + drag.value }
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
                SheetGrabHandle(drag, { height }, { close() }, scope, Modifier.padding(bottom = 4.dp), closeLabel = closeLabel)
                CompositionLocalProvider(
                    LocalContentColor provides c.ink,
                    LocalSheetDismiss provides { close() },
                ) {
                    content()
                }
            }
        }
    }
}

/** Лист для панелей плагинов (surface) — единый лист 2.0. */
@Composable
fun DshSheetPanel(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) = DshModalSheet(onDismiss, content = content)

/** Лист без готовых заголовка и кнопок — для окон со своей раскладкой. */
@Composable
fun DshHeadlessModal(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) = DshModalSheet(onDismiss, content = content)

/**
 * Модальный лист приложения 2.0: заголовок `24sp` + кнопка закрытия `X` (`48×48dp`),
 * описание, содержимое и кнопки `52dp` (`15dp` радиус).
 */
@Composable
fun DshDialog(
    onDismiss: () -> Unit,
    title: String,
    closeLabel: String,
    description: String? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
    footer: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = Dsh.colors
    DshModalSheet(onDismiss, paneTitle = title, closeLabel = null) {
        DshSheetTitle(title, closeDescription = closeLabel)
        if (description != null) {
            Text(
                text = description,
                style = Dsh.type.body,
                color = c.soft,
                modifier = Modifier.padding(bottom = 14.dp),
            )
        }
        if (content != null) Column(Modifier.fillMaxWidth(), content = content)
        if (footer != null) {
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { CompositionLocalProvider(LocalSheetFooter provides this) { footer() } }
        }
    }
}

/**
 * Кнопка листа 2.0: высота `52dp`, радиус `15dp`, Primary `#1D4BFA` + белый, Danger `#C33230` + белый, Ghost `low` + `ink`.
 */
@Composable
fun DshDialogButton(
    text: String,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
) {
    val c = Dsh.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val row = LocalSheetFooter.current
    val share = if (row != null) with(row) { Modifier.weight(1f) } else Modifier
    val (fill, ink) = when {
        !enabled -> c.line to c.muted
        danger -> c.dangerBtn to Color.White
        primary -> c.primaryBtn to Color.White
        else -> c.low to c.ink
    }
    val shape = RoundedCornerShape(DshSpace.buttonRadius)
    val focusColor = if (fill == c.accent) c.ink else c.accent
    val focusRing = if (focused) Modifier.border(3.dp, focusColor, shape) else Modifier
    Box(
        modifier
            .then(share)
            .heightIn(min = DshSpace.buttonHeight)
            .pressScale(interaction)
            .then(focusRing)
            .clip(shape)
            .background(fill)
            .clickable(interaction, ripple(), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
            color = ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Поле ввода `.field` Дизайн-системы 2.0: высота `51dp`, радиус `13dp`, `low` + `1dp line` обводка (кобальт при фокусе).
 * Для ключей и токенов использовать [ProtectedTextField].
 */
@Composable
fun DshTextInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    val borderColor = if (focused) c.accent else c.line
    val borderWidth = if (focused) 1.5.dp else 1.dp
    Box(
        modifier
            .heightIn(min = DshSpace.inputHeight)
            .clip(shape)
            .background(c.low)
            .border(borderWidth, borderColor, shape)
            .padding(horizontal = 15.dp, vertical = 13.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                style = Dsh.type.body,
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            cursorBrush = SolidColor(c.accent),
            textStyle = Dsh.type.body.copy(color = c.ink),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = placeholder },
        )
    }
}

/** Убрать системное затемнение окна диалога: фон рисует сам лист. */
@Composable
fun NoWindowDim() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.post { (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0f) }
        onDispose { }
    }
}
