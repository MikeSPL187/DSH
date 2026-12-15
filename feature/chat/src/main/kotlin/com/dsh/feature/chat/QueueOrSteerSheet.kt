package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetHint
import com.dsh.core.designsystem.DshSheetScaffold
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.model.PromptDeliveryMode

/**
 * Тело нижнего листа `67-4` («Следующий запрос»):
 * редактируемое многострочное сообщение + выбор «В конец очереди» (`QUEUE`, по умолчанию) или «Уточнить сейчас» (`STEER`).
 */
@Composable
internal fun ColumnScope.QueueOrSteerSheetBody(
    initialText: String,
    onConfirm: (editedText: String, mode: PromptDeliveryMode) -> Unit,
    onDismiss: () -> Unit,
) {
    if (LocalScreenLocked.current || ScreenLockState.locked) return
    val c = Dsh.colors
    var editedText by remember(initialText) { mutableStateOf(initialText) }
    var selectedMode by remember(initialText) { mutableStateOf(PromptDeliveryMode.QUEUE) }

    val queueTitle = stringResource(R.string.qs_queue_title)
    val queueSub = stringResource(R.string.qs_queue_sub)
    val steerTitle = stringResource(R.string.qs_steer_title)
    val steerSub = stringResource(R.string.qs_steer_sub)
    val messagePlaceholder = stringResource(R.string.qs_message_placeholder)
    val inputInteraction = remember { MutableInteractionSource() }
    val inputFocused by inputInteraction.collectIsFocusedAsState()
    val inputShape = RoundedCornerShape(DshSpace.inputRadius)

    DshSheetTitle(text = stringResource(R.string.qs_title), onClose = onDismiss)

    DshSectionLabel(
        text = stringResource(R.string.qs_message_label),
        modifier = Modifier.padding(bottom = 6.dp),
    )
    BasicTextField(
        value = editedText,
        onValueChange = { editedText = it },
        interactionSource = inputInteraction,
        textStyle = Dsh.type.body.copy(color = c.ink),
        cursorBrush = SolidColor(c.accent),
        minLines = 2,
        maxLines = 5,
        modifier = Modifier
            .fillMaxWidth()
            .clip(inputShape)
            .background(c.low)
            .border(if (inputFocused) 1.5.dp else 1.dp, if (inputFocused) c.accent else c.line, inputShape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics { contentDescription = messagePlaceholder },
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth()) {
                if (editedText.isEmpty()) {
                    Text(messagePlaceholder, style = Dsh.type.body, color = c.muted)
                }
                inner()
            }
        },
    )

    Spacer(Modifier.height(14.dp))

    DshFlatRows(topRule = true, bottomRule = true) {
        row {
            val selected = selectedMode == PromptDeliveryMode.QUEUE
            DshRow2(
                title = queueTitle,
                subtitle = queueSub,
                icon = DshGlyphs.ListEnd,
                selected = selected,
                trailing = if (selected) {
                    { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent) }
                } else null,
                onClick = { selectedMode = PromptDeliveryMode.QUEUE },
                modifier = Modifier.semantics {
                    toggleableState = if (selected) ToggleableState.On else ToggleableState.Off
                },
            )
        }
        row {
            val selected = selectedMode == PromptDeliveryMode.STEER
            DshRow2(
                title = steerTitle,
                subtitle = steerSub,
                icon = DshGlyphs.CornerDownLeft,
                selected = selected,
                trailing = if (selected) {
                    { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent) }
                } else null,
                onClick = { selectedMode = PromptDeliveryMode.STEER },
                modifier = Modifier.semantics {
                    toggleableState = if (selected) ToggleableState.On else ToggleableState.Off
                },
            )
        }
    }

    Spacer(Modifier.height(16.dp))

    DshButton(
        text = stringResource(R.string.qs_save),
        onClick = {
            val trimmed = editedText.trim()
            if (trimmed.isNotEmpty()) onConfirm(trimmed, selectedMode)
        },
        kind = DshButtonKind.Primary,
        enabled = editedText.trim().isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
    )

    DshSheetHint(stringResource(R.string.qs_hint))
}

/**
 * Автономная обёртка листа `67-4` поверх [DshSheetScaffold] (с жёстким screen-lock guard).
 */
@Composable
fun QueueOrSteerSheet(
    initialText: String?,
    onConfirm: (editedText: String, mode: PromptDeliveryMode) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (initialText == null || LocalScreenLocked.current || ScreenLockState.locked) return
    DshSheetScaffold(
        sheet = {
            QueueOrSteerSheetBody(
                initialText = initialText,
                onConfirm = onConfirm,
                onDismiss = onDismiss,
            )
        },
        onDismiss = onDismiss,
        modifier = modifier,
    ) {}
}
