package com.dsh

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.widthIn
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.terminal.TermBlock
import kotlinx.coroutines.delay

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TerminalTabsBar(
    tabs: List<TermTab>,
    activeId: String?,
    status: TermStatus,
    onSelectTab: (String) -> Unit,
    onAddTab: () -> Unit,
    onRequestCloseTab: (TermTab, Int) -> Unit,
) {
    val c = Dsh.colors
    val closeTabLabel = stringResource(R.string.tm_tab_close)
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            tabs.forEachIndexed { idx, t ->
                val on = t.id == activeId
                Column(
                    modifier = Modifier
                        .width(IntrinsicSize.Max)
                        .heightIn(min = DshSpace.touch)
                        .semantics { selected = on }
                        .combinedClickable(
                            role = Role.Tab,
                            onLongClickLabel = closeTabLabel,
                            onLongClick = { onRequestCloseTab(t, idx) },
                            onClick = { onSelectTab(t.id) },
                        ),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (t.live) {
                            DshSpinner(if (on) c.accent else c.soft, 11.dp, 1.75.dp)
                        } else if (on) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(c.ok))
                        }
                        Text(
                            text = "${t.title} ${idx + 1}",
                            style = mono(13.sp, if (on) FontWeight.Medium else FontWeight.Normal),
                            color = if (on) c.ink else c.muted,
                            maxLines = 1,
                        )
                        if (on) {
                            Box(
                                modifier = Modifier
                                    .size(DshSpace.touch)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { onRequestCloseTab(t, idx) }
                                    .semantics { contentDescription = closeTabLabel },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(DshGlyphs.X, contentDescription = null, tint = c.muted, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(if (on) c.accent else Color.Transparent),
                    )
                }
            }
            if (status != TermStatus.NoSession) {
                val canAddTab = status != TermStatus.Unavailable && status != TermStatus.Connecting
                DshIconButton(
                    icon = DshGlyphs.Plus,
                    contentDescription = stringResource(R.string.tm_add),
                    tint = c.soft,
                    enabled = canAddTab,
                    onClick = onAddTab,
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@Composable
internal fun TerminalCommandInputDock(
    input: TextFieldValue,
    canType: Boolean,
    busy: Boolean,
    placeholderRes: Int,
    onValueChange: (TextFieldValue) -> Unit,
    onSubmit: () -> Unit,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    val borderColor = if (focused) c.accent else c.line
    val borderWidth = if (focused) 1.5.dp else 1.dp
    val inputDesc = stringResource(R.string.tm_input)
    val stop = busy && input.text.isEmpty()
    val runBg by animateColorAsState(if (stop) c.ink else c.primaryBtn, DshMotion.swapSpec(reduced), label = "run")
    val runFg = if (stop) c.bg else Color.White
    val label = stringResource(if (stop) R.string.tm_stop else if (busy) R.string.tm_send else R.string.tm_run)
    Row(
        modifier = Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .heightIn(min = DshSpace.inputHeight)
            .clip(shape)
            .background(c.low)
            .border(borderWidth, borderColor, shape)
            .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("❯", style = mono(14.sp, FontWeight.Medium), color = c.termPrompt)
        Box(Modifier.weight(1f).heightIn(min = 42.dp), contentAlignment = Alignment.CenterStart) {
            BasicTextField(
                value = input,
                onValueChange = onValueChange,
                enabled = canType,
                singleLine = true,
                textStyle = mono(14.5.sp, FontWeight.Normal).copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(onSend = { onSubmit() }, onDone = { onSubmit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = inputDesc },
                decorationBox = { inner ->
                    if (input.text.isEmpty()) {
                        Text(
                            text = stringResource(placeholderRes),
                            style = mono(14.5.sp, FontWeight.Normal),
                            color = c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                },
            )
        }
        val ia = remember { MutableInteractionSource() }
        Box(
            Modifier
                .size(DshSpace.touch)
                .pressScale(ia)
                .clip(CircleShape)
                .clickable(ia, ripple(bounded = true), enabled = canType, role = Role.Button) { onSubmit() }
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (canType) runBg else c.line),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (stop) DshGlyphs.Stop else DshGlyphs.Up,
                    contentDescription = null,
                    tint = if (canType) runFg else c.muted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
internal fun TerminalKeysRow(
    ctrl: Boolean,
    alt: Boolean,
    canType: Boolean,
    busy: Boolean,
    secretInput: Boolean,
    onEsc: () -> Unit,
    onCtrl: () -> Unit,
    onAlt: () -> Unit,
    onTab: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onEnter: () -> Unit,
    onInsertChar: (String) -> Unit,
) {
    Row(
        Modifier.padding(top = 8.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        KeyCap("esc", enabled = canType, onClick = onEsc)
        KeyCap("ctrl", on = ctrl, enabled = canType, toggleable = true, onClick = onCtrl)
        KeyCap("alt", on = alt, enabled = canType, toggleable = true, onClick = onAlt)
        KeyCap("tab", enabled = canType, onClick = onTab)
        KeyCap("↑", enabled = canType, onClick = onUp)
        KeyCap("↓", enabled = canType, onClick = onDown)
        KeyCap("↵", enabled = canType, description = stringResource(R.string.tm_key_enter), onClick = onEnter)
        if (!secretInput || busy) {
            listOf("|", "~", "/", "-").forEach { k ->
                KeyCap(k, enabled = canType) { onInsertChar(k) }
            }
        }
    }
}

/** Панель выполняющейся команды `22-1`: спиннер, команда, счётчик секунд и красная кнопка «Остановить». */
@Composable
internal fun TermRunningBar(block: TermBlock, onStop: () -> Unit) {
    val c = Dsh.colors
    var now by remember(block.id) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(block.id) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val elapsedSec = ((now - block.startedAt) / 1000L).coerceAtLeast(0L)
    val cmdLabel = block.cmd.ifBlank { "…" }
    DshBox(
        modifier = Modifier.padding(top = 4.dp),
        padding = 12.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DshSpinner(c.accent, 15.dp, 2.dp)
            Text(
                text = "$cmdLabel · ${stringResource(R.string.tm_sec, elapsedSec.toString())}",
                style = mono(12.5.sp, FontWeight.Medium),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .heightIn(min = DshSpace.touch)
                    .clip(RoundedCornerShape(DshSpace.chipRadius))
                    .clickable(role = Role.Button, onClick = onStop)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.tm_running_stop),
                    style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                    color = c.danger,
                )
            }
        }
    }
}

/** Нижняя строка статуса широкой IDE-панели терминала `53-1`. */
@Composable
internal fun TermWideIdeFooter(
    connected: Boolean,
    activeTitle: String,
    cwd: String?,
    cols: Int,
    rows: Int,
) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (connected) c.ok else c.warn))
                Text(
                    text = stringResource(if (connected) R.string.tm_ide_host_connected else R.string.tm_ide_host_offline),
                    style = Dsh.type.caption,
                    color = c.soft,
                )
            }
            Text(
                text = "${activeTitle.ifBlank { "bash" }} / ${cwd ?: "~"} / $cols × $rows",
                style = mono(11.sp, FontWeight.Normal),
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Клавиша `.chip` ряда спецклавиш (`10dp` радиус, `low` / активный `blueSoft` + `accent`). */
@Composable
internal fun KeyCap(
    label: String,
    on: Boolean = false,
    enabled: Boolean = true,
    toggleable: Boolean = false,
    description: String? = null,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val ia = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (on) c.blueSoft else c.low, DshMotion.swapSpec(reduced), label = "key")
    val fg = if (on) c.accent else c.soft
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .pressScale(ia)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(bg)
            .semantics {
                if (description != null) contentDescription = description
                if (toggleable) {
                    toggleableState = if (on) ToggleableState.On else ToggleableState.Off
                    selected = on
                }
            }
            .clickable(ia, ripple(), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp)
            .alpha(if (enabled) 1f else 0.5f),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = mono(13.sp, FontWeight.Medium), color = fg) }
}
