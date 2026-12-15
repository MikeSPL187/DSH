package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn

@Composable
internal fun CommentsSummaryCard(
    comments: List<DiffLineComment>,
    onRemove: (Int) -> Unit,
    onSend: () -> Unit,
    onOpenBatchSheet: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(DshSpace.cardRadius))
            .background(c.blueSoft)
            .border(1.dp, c.accent.copy(alpha = 0.25f), RoundedCornerShape(DshSpace.cardRadius))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.fs_review_comments_ready, comments.size),
                style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                color = c.accent,
                modifier = Modifier.weight(1f),
            )
            if (onOpenBatchSheet != null) {
                Text(
                    stringResource(R.string.fs_review_batch_edit),
                    style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                    color = c.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .clickable(role = Role.Button, onClick = onOpenBatchSheet)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        comments.forEachIndexed { idx, item ->
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "${item.path}:${item.lineNumber} — ${item.note}",
                    style = Dsh.type.footnote,
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .clickable(role = Role.Button) { onRemove(idx) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(DshGlyphs.X, stringResource(R.string.fs_cancel), tint = c.soft, modifier = Modifier.size(16.dp))
                }
            }
        }
        DshButton(
            text = stringResource(R.string.fs_review_send_comments),
            onClick = onOpenBatchSheet ?: onSend,
            modifier = Modifier.fillMaxWidth(),
            kind = DshButtonKind.Primary,
            icon = DshGlyphs.Spark,
        )
    }
}

/**
 * Лист пакетной отправки замечаний ревью (`76-4`):
 * редактирование и удаление отдельных комментариев, настройка инструкции агенту и отправка одним пакетом.
 */
@Composable
internal fun ColumnScope.ReviewCommentsBatchSheet(
    comments: List<DiffLineComment>,
    defaultInstruction: String,
    onUpdateComment: (index: Int, newNote: String) -> Unit,
    onRemoveComment: (index: Int) -> Unit,
    onClearAll: () -> Unit,
    onSendBatch: (instruction: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    var instruction by remember(defaultInstruction) { mutableStateOf(defaultInstruction) }
    var editingIndex by remember { mutableIntStateOf(-1) }
    var editingDraft by remember { mutableStateOf("") }

    DshSheetTitle(stringResource(R.string.fs_review_batch_title, comments.size), onClose = onDismiss)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        comments.forEachIndexed { idx, item ->
            DshBox(padding = 12.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${item.path} · ${item.lineNumber}",
                        style = Mono.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                        color = c.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconBtn(DshGlyphs.Pencil, stringResource(R.string.fs_review_batch_edit), size = 36.dp, tint = c.soft) {
                        editingIndex = idx
                        editingDraft = item.note
                    }
                    IconBtn(DshGlyphs.X, stringResource(R.string.fs_cancel), size = 36.dp, tint = c.muted) {
                        editingIndex = when {
                            editingIndex == idx -> -1
                            editingIndex > idx -> editingIndex - 1
                            else -> editingIndex
                        }
                        onRemoveComment(idx)
                    }
                }
                if (editingIndex == idx) {
                    DshTextInput(
                        value = editingDraft,
                        onValueChange = { editingDraft = it },
                        placeholder = stringResource(R.string.fs_review_comment_hint),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DshButton(
                            stringResource(R.string.fs_cancel),
                            { editingIndex = -1 },
                            Modifier.weight(1f),
                            kind = DshButtonKind.Ghost,
                        )
                        DshButton(
                            stringResource(R.string.fs_review_comment_save),
                            {
                                val clean = editingDraft.trim()
                                if (clean.isNotEmpty()) onUpdateComment(idx, clean)
                                editingIndex = -1
                            },
                            Modifier.weight(1f),
                            kind = DshButtonKind.Primary,
                            enabled = editingDraft.isNotBlank(),
                        )
                    }
                } else {
                    Text(item.note, style = Dsh.type.callout, color = c.ink)
                }
            }
        }

        DshSectionLabel(stringResource(R.string.fs_review_batch_instruction))
        DshTextInput(
            value = instruction,
            onValueChange = { instruction = it },
            placeholder = stringResource(R.string.fs_review_batch_default_msg),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DshButton(
                text = stringResource(R.string.fs_review_batch_clear),
                onClick = onClearAll,
                modifier = Modifier.weight(0.9f),
                kind = DshButtonKind.Ghost,
            )
            DshButton(
                text = stringResource(R.string.fs_review_batch_send, comments.size),
                onClick = { onSendBatch(instruction.trim().ifBlank { defaultInstruction }) },
                modifier = Modifier.weight(1.4f),
                kind = DshButtonKind.Primary,
                icon = DshGlyphs.Spark,
                enabled = comments.isNotEmpty(),
            )
        }
    }
}

@Composable
internal fun FileDiffHeaderCard(
    change: GitChange,
    stagedTab: Boolean,
    git: FilesGit?,
    busyPath: String?,
    confirmingRevert: Boolean,
    onToggleStage: () -> Unit,
    onRequestRevert: () -> Unit,
    onCancelRevert: () -> Unit,
    onConfirmRevert: () -> Unit,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(DshSpace.cardRadius)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.line, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                change.path,
                style = Mono.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "+${change.added.coerceAtLeast(0)} −${change.deleted.coerceAtLeast(0)}" +
                    if (change.staged) " · ${stringResource(R.string.fs_staged_badge)}" else "",
                style = Mono.copy(fontSize = 11.5.sp),
                color = if (change.staged) c.ok else c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (git != null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!change.conflicted) {
                    KBtn(
                        stringResource(if (stagedTab) R.string.fs_unstage else R.string.fs_stage),
                        onToggleStage,
                        Modifier.weight(1f),
                        kind = if (stagedTab) BtnKind.Ghost else BtnKind.Primary,
                        height = 44.dp,
                        radius = DshSpace.inputRadius,
                        fontSize = 13.5.sp,
                        horizontal = 12.dp,
                        enabled = busyPath == null,
                        busy = busyPath == change.path,
                    )
                }
                KBtn(
                    stringResource(R.string.fs_hunk_revert),
                    onRequestRevert,
                    Modifier.weight(1f),
                    kind = BtnKind.Ghost,
                    ink = c.danger,
                    height = 44.dp,
                    radius = DshSpace.inputRadius,
                    fontSize = 13.5.sp,
                    horizontal = 10.dp,
                    enabled = busyPath == null,
                )
            }
            if (confirmingRevert) {
                FileRevertConfirmBanner(
                    fileName = change.path.substringAfterLast('/'),
                    enabled = busyPath == null,
                    onCancel = onCancelRevert,
                    onConfirm = onConfirmRevert,
                )
            }
        }
    }
}

@Composable
internal fun FileRevertConfirmBanner(
    fileName: String,
    enabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DshNote(text = stringResource(R.string.fs_file_revert_confirm, fileName), kind = DshNoteKind.Danger)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DshButton(stringResource(R.string.fs_cancel), onCancel, Modifier.weight(1f), kind = DshButtonKind.Ghost, enabled = enabled)
            DshButton(stringResource(R.string.fs_file_revert_go), onConfirm, Modifier.weight(1.2f), kind = DshButtonKind.Danger, enabled = enabled)
        }
    }
}

@Composable
internal fun HunkRevertConfirmBanner(
    enabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DshNote(text = stringResource(R.string.fs_hunk_revert_confirm), kind = DshNoteKind.Danger)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DshButton(stringResource(R.string.fs_cancel), onCancel, Modifier.weight(1f), kind = DshButtonKind.Ghost, enabled = enabled)
            DshButton(stringResource(R.string.fs_hunk_revert_go), onConfirm, Modifier.weight(1.2f), kind = DshButtonKind.Danger, enabled = enabled)
        }
    }
}

/** Редактор построчного комментария (`76-3`) с тёмным превью строки кода. */
@Composable
internal fun InlineDiffCommentEditor(
    path: String,
    lineNumber: Int,
    draft: String,
    onDraftChange: (String) -> Unit,
    onCancel: () -> Unit,
    onAdd: () -> Unit,
    codeLine: String = "",
) {
    val c = Dsh.colors
    val ext = remember(path) { path.substringAfterLast('.', "").lowercase() }
    val shape = RoundedCornerShape(DshSpace.buttonRadius)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.accent.copy(alpha = 0.45f), shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.fs_review_comment_for, path, lineNumber),
            style = Mono.copy(fontWeight = FontWeight.Medium, fontSize = 12.5.sp),
            color = c.accent,
        )
        if (codeLine.isNotBlank()) {
            DshCodeBlock(code = codeLine.trim(), language = ext)
        }
        val hint = stringResource(R.string.fs_review_comment_hint)
        val inputShape = RoundedCornerShape(DshSpace.inputRadius)
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(inputShape)
                .background(c.low)
                .border(1.dp, c.line, inputShape)
                .padding(12.dp),
        ) {
            if (draft.isEmpty()) {
                Text(hint, style = Dsh.type.callout, color = c.muted)
            }
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                textStyle = Dsh.type.callout.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KBtn(stringResource(R.string.fs_cancel), onCancel, Modifier.weight(1f), kind = BtnKind.Ghost, height = 42.dp, radius = DshSpace.inputRadius)
            KBtn(
                stringResource(R.string.fs_review_comment_add),
                onAdd,
                Modifier.weight(1.2f),
                kind = BtnKind.Primary,
                height = 42.dp,
                radius = DshSpace.inputRadius,
                enabled = draft.isNotBlank(),
            )
        }
    }
}
