package com.dsh.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshDark
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshLight
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.pressScale

// Части главного экрана чата в Дизайн-системе 2.0: `.top`, `.dock`, `.compose`.

/** Текст как в CSS: межстрочный интервал делится поровну сверху и снизу. */
private val CssLeading = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

fun ckBody(size: TextUnit, lh: TextUnit = size * 1.3f, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = DshFonts.body, fontWeight = weight, fontSize = size, lineHeight = lh, lineHeightStyle = CssLeading)

internal fun ckDisplay(size: TextUnit, lh: TextUnit = size * 1.25f, weight: FontWeight = FontWeight.SemiBold) =
    TextStyle(fontFamily = DshFonts.display, fontWeight = weight, fontSize = size, lineHeight = lh, lineHeightStyle = CssLeading)

internal fun ckMono(size: TextUnit, lh: TextUnit = size * 1.4f, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = DshFonts.mono, fontWeight = weight, fontSize = size, lineHeight = lh, lineHeightStyle = CssLeading)

/** Лёгкая нейтральная тень плавающих элементов DS 2.0 через `DshLight.shade` / `DshDark.shade`. */
internal fun Modifier.floatShadow(shape: Shape, dark: Boolean): Modifier {
    val shade = if (dark) DshDark.shade else DshLight.shade
    return shadow(
        elevation = if (dark) 6.dp else 4.dp,
        shape = shape,
        clip = false,
        ambientColor = shade,
        spotColor = shade,
    )
}

/** Круглая кнопка `.iconbtn` 44 dp. */
@Composable
fun ChatIconBtn(icon: ImageVector, description: String, tint: Color = Dsh.colors.ink, iconSize: Dp = 21.dp, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    Box(
        Modifier.size(44.dp).pressScale(ia, 0.9f).clip(CircleShape)
            .clickable(ia, ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint, modifier = Modifier.size(iconSize)) }
}

/**
 * Шапка чата `.top` 2.0: меню, название сессии с папкой проекта и индикатором контекста, новая сессия.
 */
@Composable
fun ChatTopBar(
    title: String,
    workspace: String?,
    live: Boolean,
    scrolled: Boolean,
    onMenu: () -> Unit,
    onNew: () -> Unit,
    modifier: Modifier = Modifier,
    context: ChatContextChip? = null,
    extra: @Composable RowScope.() -> Unit = {},
) {
    val c = Dsh.colors
    val bg by animateColorAsState(if (scrolled) c.glass.compositeOn(c.bg) else c.bg, tween(180), label = "tb")
    val line by animateColorAsState(if (scrolled) c.line else Color.Transparent, tween(180), label = "tbl")
    Row(
        modifier.fillMaxWidth().background(bg)
            .drawBehind { drawRect(line, topLeft = Offset(0f, size.height - 1.dp.toPx()), size = Size(size.width, 1.dp.toPx())) }
            .statusBarsPadding().padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ChatIconBtn(DshGlyphs.Menu, stringResource(R.string.ck_menu), onClick = onMenu)
        val shownTitle = title.ifBlank { stringResource(R.string.ck_new_session) }
        val headDescription = context?.let { stringResource(R.string.ctx_head, shownTitle, it.percent) }
        Column(
            Modifier.weight(1f).then(
                if (context == null) Modifier
                else Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = context.onClick)
                    .semantics(mergeDescendants = true) { contentDescription = headDescription.orEmpty() },
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                shownTitle,
                style = Dsh.type.topBarTitle,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (!workspace.isNullOrBlank() || context != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (!workspace.isNullOrBlank()) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(if (live) c.ok else c.muted))
                        Text(
                            workspace,
                            style = Dsh.type.caption,
                            color = c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (context != null) ContextMini(context.percent)
                }
            }
        }
        extra()
        ChatIconBtn(DshGlyphs.New, stringResource(R.string.ck_new_session), onClick = onNew)
    }
}

/** Полупрозрачный цвет поверх фона — непрозрачный результат. */
internal fun Color.compositeOn(bg: Color): Color {
    val a = alpha
    return Color(red * a + bg.red * (1 - a), green * a + bg.green * (1 - a), blue * a + bg.blue * (1 - a), 1f)
}

/**
 * Док `.dock` 2.0: «Файлы» с числом изменённых файлов и «Терминал»; при прокрутке вниз подписи прячутся.
 */
@Composable
fun ChatDock(
    filesBadge: Int,
    compact: Boolean,
    onFiles: () -> Unit,
    onTerminal: (() -> Unit)?,
    modifier: Modifier = Modifier,
    agents: Int = 0,
    onAgents: () -> Unit = {},
) {
    val c = Dsh.colors
    Row(
        modifier.floatShadow(CircleShape, c.isDark).clip(CircleShape).background(c.bg)
            .border(1.dp, c.line, CircleShape)
            .horizontalScroll(rememberScrollState())
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        DockBtn(DshGlyphs.Folder, stringResource(R.string.ck_files), compact, filesBadge.takeIf { it > 0 }, onFiles)
        if (onTerminal != null) DockBtn(DshGlyphs.Term, stringResource(R.string.ck_terminal), compact, null, onTerminal)
        if (agents > 0) DockBtn(DshGlyphs.Flow, stringResource(R.string.subagents_dock), compact, agents, onAgents)
    }
}

/** Вместо поля ввода: разговор только для просмотра (разовый субагент). */
@Composable
internal fun ReadOnlyComposer(text: String) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(DshSpace.composerRadius)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(c.low)
            .border(1.dp, c.line, shape).heightIn(min = 52.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(DshGlyphs.Eye, null, tint = c.muted, modifier = Modifier.size(18.dp))
        Text(text, style = Dsh.type.callout, color = c.soft)
    }
}

@Composable
private fun DockBtn(icon: ImageVector, label: String, compact: Boolean, badge: Int?, onClick: () -> Unit) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val show by animateFloatAsState(if (compact) 0f else 1f, DshMotion.snappy(), label = "lbl")
    Box {
        Row(
            Modifier.height(42.dp).clip(CircleShape).clickable(ia, ripple(), role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label }
                .padding(start = 11.dp, end = if (compact) 11.dp else 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((7 * show).dp),
        ) {
            Icon(icon, null, tint = c.soft, modifier = Modifier.size(18.dp))
            if (show > 0.01f) Text(
                label,
                style = Dsh.type.footnote.copy(fontWeight = FontWeight.Medium),
                color = c.soft,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .widthIn(max = if (show < 0.99f) (120 * show).dp else 140.dp)
                    .graphicsLayer { alpha = show },
            )
            if (badge != null && !compact) Badge(badge)
        }
        if (badge != null && compact) {
            Box(Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 2.dp).graphicsLayer { scaleX = 0.85f; scaleY = 0.85f }) {
                Badge(badge)
            }
        }
    }
}

/** `.badge`: 17 dp, акцент. */
@Composable
internal fun Badge(n: Int) {
    val c = Dsh.colors
    Box(
        Modifier.heightIn(min = 17.dp).widthIn(min = 17.dp).clip(RoundedCornerShape(9.dp))
            .background(c.primaryBtn).padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(n.toString(), style = ckBody(10.5.sp, 13.sp, FontWeight.SemiBold), color = Color.White, textAlign = TextAlign.Center)
    }
}

/** Чип над полем ввода `.chip` 2.0: 40 dp (касаемая зона), `low` / `blueSoft`. */
@Composable
fun ComposerChip(text: String, icon: ImageVector?, accent: Boolean = false, chevron: Boolean = false, onClick: () -> Unit) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val ink = if (accent) c.accent else c.soft
    val shape = RoundedCornerShape(DshSpace.chipRadius)
    Row(
        Modifier.heightIn(min = 40.dp).pressScale(ia, 0.95f).clip(shape)
            .background(if (accent) c.blueSoft else c.low)
            .clickable(ia, ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = ink, modifier = Modifier.size(14.dp))
        Text(text, style = Dsh.type.footnote.copy(fontWeight = if (accent) FontWeight.Medium else FontWeight.Normal), color = ink, modifier = Modifier.weight(1f, fill = false))
        if (chevron) Icon(DshGlyphs.Chev, null, tint = ink, modifier = Modifier.size(14.dp))
    }
}

/** Состояние круглой кнопки справа `.send`: микрофон, отправить, остановить. */
enum class SendMode { Mic, Send, Stop, Idle }

/**
 * Поле ввода `.compose` DS 2.0 (`22 dp`, обводка `1 dp line` / `accent` в фокусе,
 * кнопка «+» `low`, кнопка отправки `36 dp` кобальт `primaryBtn`).
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun ChatComposer(
    text: String,
    onText: (String) -> Unit,
    placeholder: String,
    mode: SendMode,
    onPlus: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    chipsOpen: Boolean = false,
    onFocus: (Boolean) -> Unit = {},
    chips: @Composable RowScope.() -> Unit = {},
    above: @Composable ColumnScope.() -> Unit = {},
    leading: @Composable () -> Unit = {},
    visualTransformation: VisualTransformation = VisualTransformation.None,
    focusRequest: Int = 0,
    textFieldValue: TextFieldValue? = null,
    onTextFieldValueChange: ((TextFieldValue) -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(focusRequest) {
        if (focusRequest > 0) {
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
    }
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(DshSpace.composerRadius)
    val borderColor by animateColorAsState(if (focused) c.accent else c.line, tween(160), label = "cmp-line")
    var internalField by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (textFieldValue == null && internalField.text != text) {
        internalField = TextFieldValue(text, TextRange(text.length))
    }
    val activeField = textFieldValue ?: internalField
    val latestText by rememberUpdatedState(text)
    val latestOnText by rememberUpdatedState(onText)
    val latestOnFieldChange by rememberUpdatedState(onTextFieldValueChange)
    val latestOnSend by rememberUpdatedState(onSend)

    Column(
        modifier.fillMaxWidth().floatShadow(shape, c.isDark).clip(shape).background(c.bg)
            .border(1.dp, borderColor, shape).padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        if (!chipsOpen) Spacer(Modifier.height(2.dp))
        AnimatedVisibility(
            chipsOpen,
            enter = expandVertically(DshMotion.snappy()) + fadeIn(),
            exit = shrinkVertically(DshMotion.snappy()) + fadeOut(),
        ) {
            FlowRow(
                Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 2.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                content = { chips() },
            )
        }
        above()
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val ia = remember { MutableInteractionSource() }
            val plusDesc = stringResource(R.string.ck_plus)
            Box(
                Modifier.size(40.dp).pressScale(ia, 0.9f).clip(CircleShape).background(c.low)
                    .clickable(ia, ripple(), role = Role.Button, onClick = onPlus).semantics { contentDescription = plusDesc },
                contentAlignment = Alignment.Center,
            ) { Icon(DshGlyphs.Plus, null, tint = c.ink, modifier = Modifier.size(20.dp)) }
            leading()
            val fieldDesc = stringResource(R.string.ck_field)
            BasicTextField(
                value = activeField,
                onValueChange = { next ->
                    val fieldCb = latestOnFieldChange
                    if (fieldCb != null) fieldCb(next) else {
                        internalField = next
                        if (next.text != latestText) latestOnText(next.text)
                    }
                },
                visualTransformation = visualTransformation,
                textStyle = Dsh.type.message.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                maxLines = 5,
                modifier = Modifier.weight(1f).heightIn(min = 40.dp, max = 120.dp)
                    .focusRequester(focus)
                    .onFocusChanged {
                        focused = it.isFocused
                        onFocus(it.isFocused)
                    }
                    .semantics { contentDescription = fieldDesc },
                decorationBox = { inner ->
                    Box(Modifier.padding(horizontal = 4.dp, vertical = 9.dp)) {
                        if (activeField.text.isEmpty()) {
                            Text(placeholder, style = Dsh.type.message, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        inner()
                    }
                },
            )
            SendButton(mode) { latestOnSend() }
        }
    }
}

/** `.send` DS 2.0: кобальт `#1D4BFA` при отправке, чернила/поверхность для микрофона/стопа. */
@Composable
private fun SendButton(mode: SendMode, onClick: () -> Unit) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val latestOnClick by rememberUpdatedState(onClick)
    val bg by animateColorAsState(
        when (mode) {
            SendMode.Send -> c.primaryBtn
            SendMode.Stop -> c.ink
            SendMode.Mic, SendMode.Idle -> c.low
        },
        DshMotion.smooth(),
        label = "send",
    )
    val fg = when (mode) {
        SendMode.Send -> Color.White
        SendMode.Stop -> c.bg
        SendMode.Mic -> c.ink
        SendMode.Idle -> c.muted
    }
    val desc = stringResource(
        when (mode) {
            SendMode.Mic -> R.string.ck_mic
            SendMode.Send, SendMode.Idle -> R.string.ck_send
            SendMode.Stop -> R.string.ck_stop
        },
    )
    Box(
        Modifier.size(40.dp).pressScale(ia, 0.9f).clip(CircleShape).background(bg)
            .clickable(ia, ripple(), enabled = mode != SendMode.Idle, role = Role.Button) { latestOnClick() }
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        GlyphSwap(DshGlyphs.Mic, mode == SendMode.Mic, fg)
        GlyphSwap(DshGlyphs.Up, mode == SendMode.Send || mode == SendMode.Idle, if (mode == SendMode.Idle) fg.copy(alpha = 0.55f) else fg)
        GlyphSwap(DshGlyphs.Stop, mode == SendMode.Stop, fg)
    }
}

/** Иконка, которая появляется пружиной из 0,4 с поворотом (−40°) и уходит в 0,4. */
@Composable
private fun GlyphSwap(icon: ImageVector, on: Boolean, tint: Color) {
    val p by animateFloatAsState(if (on) 1f else 0f, DshMotion.lively(), label = "glyph")
    if (p < 0.01f && !on) return
    Icon(
        icon, null, tint = tint,
        modifier = Modifier.size(20.dp).graphicsLayer {
            val s = 0.4f + 0.6f * p
            scaleX = s
            scaleY = s
            alpha = p.coerceIn(0f, 1f)
            rotationZ = if (on) -40f * (1f - p) else 0f
        },
    )
}

/** Мягкий градиент снизу ленты перед областью композера. */
@Composable
fun ChatFade(modifier: Modifier = Modifier) {
    val bg = Dsh.colors.bg
    Box(
        modifier.fillMaxWidth().height(20.dp).background(
            Brush.verticalGradient(0f to Color.Transparent, 1f to bg),
        ),
    )
}
