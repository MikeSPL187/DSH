package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshProgressBar
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.ProtectedTextField
import com.dsh.core.designsystem.kit.KSheet
import com.dsh.core.designsystem.pressScale
import com.dsh.terminal.TermPaste
import kotlin.math.roundToInt

/**
 * Встроенный док скрытого ввода `59-2` («Скрытый ввод»): заменяет обычное поле ввода на месте
 * (строго 1 редактируемый узел `hasSetTextAction()`), использует [ProtectedTextField] с маской
 * пароля, запретом копирования и защищённым деревом TalkBack даже при визуальном подглядывании.
 */
@Composable
internal fun TerminalSecretInputDock(
    inputText: String,
    revealed: Boolean,
    canType: Boolean,
    busy: Boolean,
    canExitManual: Boolean,
    placeholderRes: Int,
    onSecretValueChange: (String) -> Unit,
    onToggleReveal: () -> Unit,
    onExitManual: () -> Unit,
    onSubmit: () -> Unit,
) {
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    val fieldShape = RoundedCornerShape(DshSpace.inputRadius)
    val borderColor = if (focused) c.accent else c.line
    val borderWidth = if (focused) 1.5.dp else 1.dp
    val inputDesc = stringResource(R.string.tm_input_secret)
    val stop = busy && inputText.isEmpty()
    val runLabel = stringResource(if (stop) R.string.tm_stop else if (busy) R.string.tm_send else R.string.tm_run)
    val sendBg = when {
        !canType -> c.line
        stop -> c.ink
        else -> c.primaryBtn
    }
    val sendFg = when {
        !canType -> c.muted
        stop -> c.bg
        else -> Color.White
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DshNote(
            text = stringResource(R.string.tm_secret_banner),
            kind = DshNoteKind.Info,
            icon = DshGlyphs.Lock,
            trailing = if (canExitManual) {
                {
                    DshIconButton(
                        icon = DshGlyphs.X,
                        contentDescription = stringResource(R.string.tm_secret_exit),
                        tint = c.accent,
                        onClick = onExitManual,
                    )
                }
            } else {
                null
            },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DshSpace.inputHeight)
                .clip(fieldShape)
                .background(c.low)
                .border(borderWidth, borderColor, fieldShape)
                .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp)
                .alpha(if (canType) 1f else 0.55f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(DshGlyphs.Lock, contentDescription = null, tint = c.muted, modifier = Modifier.size(18.dp))
            Box(
                modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (inputText.isEmpty()) {
                    Text(
                        text = stringResource(placeholderRes),
                        style = mono(14.5.sp, FontWeight.Normal),
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ProtectedTextField(
                    value = inputText,
                    onValueChange = { next -> if (canType) onSecretValueChange(next) },
                    secret = true,
                    revealed = revealed,
                    label = inputDesc,
                    textStyle = mono(14.5.sp, FontWeight.Normal).copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = { if (canType) onSubmit() },
                        onDone = { if (canType) onSubmit() },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            DshIconButton(
                icon = if (revealed) DshGlyphs.EyeOff else DshGlyphs.Eye,
                contentDescription = stringResource(if (revealed) R.string.tm_secret_hide else R.string.tm_secret_show),
                tint = c.soft,
                enabled = canType,
                onClick = onToggleReveal,
            )
            val sendInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .size(DshSpace.touch)
                    .pressScale(sendInteraction)
                    .clip(CircleShape)
                    .clickable(sendInteraction, ripple(bounded = true), enabled = canType, role = Role.Button) {
                        onSubmit()
                    }
                    .semantics { contentDescription = runLabel },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(40.dp).clip(CircleShape).background(sendBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (stop) DshGlyphs.Stop else DshGlyphs.Up,
                        contentDescription = null,
                        tint = sendFg,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** Лист подтверждения многострочной вставки `22-3` с маскированием секретного режима. */
@Composable
internal fun TerminalPasteConfirmSheet(
    visible: Boolean,
    pasteText: String?,
    secretInput: Boolean,
    activeTabLabel: String?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val c = Dsh.colors
    KSheet(visible = visible, onDismiss = onDismiss) {
        val lines = remember(pasteText) { pasteText?.let(TermPaste::lines).orEmpty() }
        DshSheetTitle(stringResource(R.string.tm_paste_title, lines.size))
        Text(
            text = stringResource(R.string.tm_paste_desc),
            style = Dsh.type.callout,
            color = c.soft,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        val shown = lines.take(PASTE_PREVIEW_LINES)
        val codeShape = RoundedCornerShape(DshSpace.buttonRadius)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(codeShape)
                .background(c.codeBlockBg)
                .border(1.dp, c.line, codeShape)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!activeTabLabel.isNullOrBlank()) {
                Text(
                    text = activeTabLabel.uppercase(),
                    style = Dsh.type.sectionLabel,
                    color = c.codeMuted,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            Column(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                shown.forEach { l ->
                    val linePreview = if (secretInput) {
                        "•".repeat(l.length.coerceIn(1, 16))
                    } else {
                        l.ifEmpty { " " }
                    }
                    Row {
                        Text("❯ ", style = mono(13.sp), color = c.termPrompt)
                        Text(linePreview, style = mono(13.sp), color = c.codeInk, softWrap = false)
                    }
                }
            }
            if (lines.size > shown.size) {
                Text(
                    text = stringResource(R.string.tm_paste_more, lines.size - shown.size),
                    style = Dsh.type.footnote,
                    color = c.codeMuted,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        val cancelLabel = stringResource(R.string.tm_paste_cancel)
        val runLabel = stringResource(R.string.tm_paste_run)
        com.dsh.core.designsystem.DshAdaptiveButtonPair(
            firstLabel = cancelLabel,
            secondLabel = runLabel,
            modifier = Modifier.padding(top = 16.dp),
            first = { mod ->
                DshButton(
                    text = cancelLabel,
                    onClick = onDismiss,
                    kind = DshButtonKind.Ghost,
                    modifier = mod,
                )
            },
            second = { mod ->
                DshButton(
                    text = runLabel,
                    onClick = onConfirm,
                    kind = DshButtonKind.Primary,
                    modifier = mod,
                )
            },
        )
    }
}

/** Лист настроек терминала `22-4`: кегль, перенос строк, ряд клавиш и история команд. */
@Composable
internal fun TerminalSettingsSheet(
    visible: Boolean,
    fontSize: Float,
    wordWrap: Boolean,
    showKeysRow: Boolean,
    history: List<String>,
    onFontChange: (Float) -> Unit,
    onWordWrapChange: (Boolean) -> Unit,
    onShowKeysRowChange: (Boolean) -> Unit,
    onSelectHistory: (String) -> Unit,
    onClearHistory: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    var historyExpanded by remember { mutableStateOf(false) }
    KSheet(visible = visible, onDismiss = onDismiss) {
        DshSheetTitle(stringResource(R.string.tm_settings_title))
        val previewShape = RoundedCornerShape(DshSpace.buttonRadius)
        val previewFs = fontSize.coerceIn(11f, 16f)
        val sampleModifier = if (wordWrap) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(previewShape)
                .background(c.codeBlockBg)
                .border(1.dp, c.line, previewShape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "❯ pnpm test --run --reporter=verbose src/terminal/pty.spec.ts",
                style = mono(previewFs.sp, FontWeight.Medium, (previewFs * 1.55f).sp),
                color = c.termPrompt,
                softWrap = wordWrap,
                modifier = sampleModifier,
            )
            Text(
                text = "✓ 42 passed (1.18s)",
                style = mono(previewFs.sp, FontWeight.Normal, (previewFs * 1.55f).sp),
                color = c.termOk,
                softWrap = wordWrap,
                modifier = sampleModifier,
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.tm_settings_font_size), style = Dsh.type.rowTitle, color = c.ink)
            Text(
                text = stringResource(R.string.tm_settings_font_px, previewFs.roundToInt()),
                style = Dsh.type.code,
                color = c.muted,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshIconButton(
                icon = DshGlyphs.Minus,
                contentDescription = stringResource(R.string.tm_settings_font_dec),
                tint = c.ink,
                enabled = previewFs > 11f,
                onClick = { onFontChange((previewFs - 1f).coerceIn(11f, 16f)) },
            )
            DshProgressBar(
                progress = ((previewFs - 11f) / 5f).coerceIn(0f, 1f),
                modifier = Modifier.weight(1f),
            )
            DshIconButton(
                icon = DshGlyphs.Plus,
                contentDescription = stringResource(R.string.tm_settings_font_inc),
                tint = c.ink,
                enabled = previewFs < 16f,
                onClick = { onFontChange((previewFs + 1f).coerceIn(11f, 16f)) },
            )
        }
        Spacer(Modifier.height(6.dp))
        DshFlatRows(topRule = true) {
            row {
                val wrapLabel = stringResource(R.string.tm_settings_word_wrap)
                DshRow2(
                    title = wrapLabel,
                    icon = DshGlyphs.Text,
                    trailing = {
                        DshSwitch(
                            checked = wordWrap,
                            onCheckedChange = onWordWrapChange,
                            contentDescription = wrapLabel,
                        )
                    },
                    onClick = { onWordWrapChange(!wordWrap) },
                )
            }
            row {
                val keysLabel = stringResource(R.string.tm_settings_keys_row)
                DshRow2(
                    title = keysLabel,
                    icon = DshGlyphs.Keyboard,
                    trailing = {
                        DshSwitch(
                            checked = showKeysRow,
                            onCheckedChange = onShowKeysRowChange,
                            contentDescription = keysLabel,
                        )
                    },
                    onClick = { onShowKeysRowChange(!showKeysRow) },
                )
            }
            row {
                DshRow2(
                    title = stringResource(R.string.tm_settings_history),
                    icon = DshGlyphs.History,
                    trailingText = history.size.toString(),
                    chevron = true,
                    onClick = { historyExpanded = !historyExpanded },
                )
            }
        }
        if (historyExpanded) {
            Spacer(Modifier.height(10.dp))
            DshBox(padding = 12.dp) {
                if (history.isEmpty()) {
                    Text(
                        text = stringResource(R.string.tm_settings_history_empty),
                        style = Dsh.type.footnote,
                        color = c.muted,
                    )
                } else {
                    history.asReversed().distinct().take(5).forEach { cmd ->
                        DshRow2(
                            title = cmd,
                            icon = DshGlyphs.Term,
                            dense = true,
                            onClick = {
                                onSelectHistory(cmd)
                                onDismiss()
                            },
                        )
                    }
                }
                if (onClearHistory != null && history.isNotEmpty()) {
                    DshButton(
                        text = stringResource(R.string.tm_settings_history_clear),
                        onClick = {
                            onClearHistory()
                            historyExpanded = false
                        },
                        kind = DshButtonKind.Ghost,
                        icon = DshGlyphs.Trash,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Лист подтверждения закрытия вкладки терминала `59-1`. */
@Composable
internal fun TerminalCloseTabSheet(
    visible: Boolean,
    tabTitle: String,
    subtitle: String?,
    onDismiss: () -> Unit,
    onConfirmClose: () -> Unit,
) {
    val c = Dsh.colors
    KSheet(visible = visible, onDismiss = onDismiss) {
        DshSheetTitle(stringResource(R.string.tm_close_tab_title))
        DshBox(padding = 14.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                    Icon(DshGlyphs.Term, contentDescription = null, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = tabTitle,
                        style = Dsh.type.itemTitle,
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = Dsh.type.footnote,
                            color = c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(R.string.tm_tab_close_sub),
            style = Dsh.type.body,
            color = c.soft,
            modifier = Modifier.padding(top = 12.dp, bottom = 16.dp),
        )
        val keepLabel = stringResource(R.string.tm_tab_keep)
        val closeLabel = stringResource(R.string.tm_tab_close)
        com.dsh.core.designsystem.DshAdaptiveButtonPair(
            firstLabel = keepLabel,
            secondLabel = closeLabel,
            first = { mod ->
                DshButton(
                    text = keepLabel,
                    onClick = onDismiss,
                    kind = DshButtonKind.Ghost,
                    modifier = mod,
                )
            },
            second = { mod ->
                DshButton(
                    text = closeLabel,
                    onClick = onConfirmClose,
                    kind = DshButtonKind.Danger,
                    modifier = mod,
                )
            },
        )
    }
}

internal const val PASTE_PREVIEW_LINES = 8
