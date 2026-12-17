package com.dsh.core.designsystem

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Коллбэк закрытия активного листа для кнопки `X` в [DshSheetTitle]. */
val LocalSheetDismiss = compositionLocalOf<(() -> Unit)?> { null }

/**
 * Экран с листом снизу Дизайн-системы 2.0:
 * - без сжатия экрана до 0,94 и чёрной подложки;
 * - затемнение `#0A122D52`, верхний радиус листа `28dp`, открытие `240ms` (`0ms` при reduced motion);
 * - закрытие тапом по фону, смахиванием вниз, кнопкой `X` и системным «Назад».
 */
@Composable
fun DshSheetScaffold(
    sheet: (@Composable ColumnScope.() -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    var shown by remember { mutableStateOf(sheet) }
    if (sheet != null) shown = sheet
    val open = sheet != null
    val progress by animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = DshMotion.sheetSpec(reduced),
        label = "sheet",
        finishedListener = { if (it == 0f) shown = null },
    )
    val locked = LocalScreenLocked.current || ScreenLockState.locked
    BackHandler(enabled = open && !locked, onBack = onDismiss)

    Box(modifier.fillMaxSize().background(c.bg)) {
        Box(
            Modifier
                .fillMaxSize()
                .dshHideBehindOverlay(open)
                .background(c.bg),
            content = content,
        )
        val body = shown
        if (body != null && !locked) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = progress }
                    .background(c.scrim)
                    .clearAndSetSemantics { }
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
            )
            BoxWithConstraints(Modifier.fillMaxSize()) {
                SheetCard(progress, maxHeight * 0.92f, onDismiss, body)
            }
        }
    }
}

@Composable
private fun BoxScope.SheetCard(
    progress: Float,
    maxHeight: Dp,
    onDismiss: () -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    val c = Dsh.colors
    var height by remember { mutableIntStateOf(1) }
    val drag = remember { Animatable(0f) }
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val nested = rememberSheetDismissNestedScroll(scrollState, drag, { height }, onDismiss, scope)
    LaunchedEffect(progress == 1f) { if (progress == 1f) drag.snapTo(0f) }
    val sheetShape = RoundedCornerShape(topStart = DshSpace.sheetRadius, topEnd = DshSpace.sheetRadius)
    Column(
        Modifier
            .align(Alignment.BottomCenter)
            .statusBarsPadding()
            .imePadding()
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .onSizeChanged { height = it.height }
            .graphicsLayer { translationY = (1f - progress) * height + drag.value }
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
            body()
        }
    }
}

/** `.sheet h2`: заголовок листа `24sp` SemiBold + кнопка закрытия `X` (`48×48dp`). */
@Composable
fun DshSheetTitle(
    text: String,
    onClose: (() -> Unit)? = LocalSheetDismiss.current,
    closeDescription: String = stringResource(R.string.ds_close),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = text,
            style = Dsh.type.sheetTitle,
            color = Dsh.colors.ink,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (onClose != null) {
            DshIconButton(
                icon = DshGlyphs.X,
                contentDescription = closeDescription,
                tint = Dsh.colors.soft,
                onClick = onClose,
            )
        }
    }
}

/** Плоский список строк внутри листа 2.0 прямо на фоне `bg` без `s2`-карточки. */
@Composable
fun DshSheetList(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), content = content)
}

/**
 * Плоская строка внутри листа 2.0: `21dp` монохромная Lucide-иконка без плитки,
 * мин. высота `55dp`, разделитель `1dp line`.
 */
@Composable
fun DshSheetItem(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    first: Boolean = false,
    sub: String? = null,
    danger: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = Dsh.colors
    val ink = if (danger) c.danger else c.ink
    val iconTint = if (danger) c.danger else c.soft
    val interaction = remember { MutableInteractionSource() }
    Column {
        if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = DshSpace.rowMin)
                .pressScale(interaction)
                .clickable(interaction, ripple(color = c.ink), role = Role.Button, onClick = onClick)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(21.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text, style = Dsh.type.rowTitle, color = ink)
                if (sub != null) {
                    Text(sub, style = Dsh.type.footnote, color = c.muted)
                }
            }
            trailing?.invoke(this)
        }
    }
}

/** Ряд быстрых источников 2.0 (Камера / Фото / Файл — `low`, радиус `15dp`, иконка Lucide `21dp`). */
@Composable
fun DshSourceTiles(items: List<Pair<ImageVector, String>>, onClick: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEachIndexed { i, (icon, label) ->
            val interaction = remember { MutableInteractionSource() }
            Column(
                Modifier
                    .weight(1f)
                    .heightIn(min = 68.dp)
                    .pressScale(interaction)
                    .clip(RoundedCornerShape(DshSpace.buttonRadius))
                    .background(c.low)
                    .clickable(interaction, ripple(), role = Role.Button) { onClick(i) }
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            ) {
                Icon(icon, contentDescription = null, tint = c.ink, modifier = Modifier.size(21.dp))
                Text(label, style = Dsh.type.footnote, color = c.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Подсказка мелким текстом по центру листа. */
@Composable
fun DshSheetHint(text: String) {
    Text(
        text = text,
        style = Dsh.type.footnote,
        color = Dsh.colors.muted,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 2.dp),
    )
}
