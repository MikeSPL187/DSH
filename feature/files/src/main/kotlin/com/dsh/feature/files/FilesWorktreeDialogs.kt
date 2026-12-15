package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.DshTextInput

/** Шаг создания локальной ветки (`20-4`) внутри [BranchesAndWorktreesSheet]. */
@Composable
internal fun CreateLocalBranchStep(
    busy: Boolean,
    onBack: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    val trimmed = name.trim()
    val problem = when (branchNameProblem(trimmed, "")) {
        BranchNameProblem.CHARS -> stringResource(R.string.fs_br_chars)
        BranchNameProblem.FORM -> stringResource(R.string.fs_br_form)
        BranchNameProblem.IS_BASE, null -> null
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DshSheetTitle(stringResource(R.string.fs_br_title), onClose = onBack)
        DshTextInput(
            value = name,
            onValueChange = { name = it.replace(" ", "-").take(64) },
            placeholder = stringResource(R.string.fs_branch_new_hint),
            modifier = Modifier.fillMaxWidth(),
        )
        if (problem != null) {
            DshNote(text = problem, kind = DshNoteKind.Danger)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DshButton(stringResource(R.string.fs_cancel), onBack, Modifier.weight(1f), kind = DshButtonKind.Ghost, enabled = !busy)
            DshButton(
                stringResource(R.string.fs_branch_create),
                { if (trimmed.isNotEmpty() && problem == null) onCreate(trimmed) },
                Modifier.weight(1.25f),
                kind = DshButtonKind.Primary,
                enabled = trimmed.isNotEmpty() && problem == null && !busy,
                busy = busy,
            )
        }
    }
}

/** Шаг создания Git Worktree (`48-2`): выбор исходной ветки `from`, имя ветки и превью пути `.agents/worktrees/<name>`. */
@Composable
internal fun CreateWorktreeStep(
    localBranches: List<String>,
    currentBranch: String,
    busy: Boolean,
    onBack: () -> Unit,
    onCreate: (name: String, from: String) -> Unit,
) {
    val c = Dsh.colors
    val sources = remember(localBranches, currentBranch) {
        buildList {
            if (currentBranch.isNotBlank()) add(currentBranch)
            localBranches.forEach { if (it !in this) add(it) }
            if ("HEAD" !in this) add("HEAD")
        }
    }
    var from by remember(sources) { mutableStateOf(sources.firstOrNull() ?: "HEAD") }
    var name by remember { mutableStateOf("") }
    val trimmed = name.trim()
    val problem = when (branchNameProblem(trimmed, "")) {
        BranchNameProblem.CHARS -> stringResource(R.string.fs_br_chars)
        BranchNameProblem.FORM -> stringResource(R.string.fs_br_form)
        BranchNameProblem.IS_BASE, null -> null
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DshSheetTitle(stringResource(R.string.fs_wt_sheet_title), onClose = onBack)
        DshSectionLabel(stringResource(R.string.fs_wt_base_branch))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            sources.forEach { br ->
                val active = br == from
                val shape = RoundedCornerShape(DshSpace.chipRadius)
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(shape)
                        .background(if (active) c.blueSoft else c.low)
                        .border(1.dp, if (active) c.accent else c.line, shape)
                        .clickable(enabled = !busy, role = Role.RadioButton) { from = br }
                        .semantics { selected = active }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(br, style = Mono.copy(fontSize = 12.5.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal), color = if (active) c.accent else c.soft, maxLines = 1)
                }
            }
        }
        DshSectionLabel(stringResource(R.string.fs_wt_branch_label))
        DshTextInput(
            value = name,
            onValueChange = { name = it.replace(" ", "-").take(48) },
            placeholder = stringResource(R.string.fs_wt_new_hint),
            modifier = Modifier.fillMaxWidth(),
        )
        if (trimmed.isNotEmpty() && problem == null) {
            Text(
                "${stringResource(R.string.fs_wt_folder_label)}: .agents/worktrees/$trimmed",
                style = Mono.copy(fontSize = 12.sp),
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (problem != null) {
            DshNote(text = problem, kind = DshNoteKind.Danger)
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DshButton(stringResource(R.string.fs_cancel), onBack, Modifier.weight(1f), kind = DshButtonKind.Ghost, enabled = !busy)
            DshButton(
                stringResource(R.string.fs_wt_create),
                { if (trimmed.isNotEmpty() && problem == null) onCreate(trimmed, from) },
                Modifier.weight(1.25f),
                kind = DshButtonKind.Primary,
                enabled = trimmed.isNotEmpty() && problem == null && !busy,
                busy = busy,
            )
        }
    }
}

/** Защита от переключения ветки при наличии несохранённых изменений (`48-3`). */
@Composable
internal fun DirtySwitchGuardStep(
    currentBranch: String,
    targetBranch: String,
    changes: List<GitChange>,
    busy: Boolean,
    onReviewChanges: (() -> Unit)?,
    onSwitchAnyway: () -> Unit,
    onStay: () -> Unit,
) {
    val c = Dsh.colors
    val shown = remember(changes) { changes.take(5) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DshSheetTitle(stringResource(R.string.fs_switch_dirty_title, targetBranch), onClose = onStay)
        DshNote(text = stringResource(R.string.fs_switch_dirty_note), kind = DshNoteKind.Warn)
        if (shown.isNotEmpty()) {
            DshFlatRows(topRule = true, bottomRule = true) {
                shown.forEach { ch ->
                    val code = when {
                        ch.conflicted -> "U"
                        ch.kind == ChangeKind.ADDED -> "A"
                        ch.kind == ChangeKind.DELETED -> "D"
                        ch.kind == ChangeKind.RENAMED -> "R"
                        else -> "M"
                    }
                    val fileName = ch.path.substringAfterLast('/')
                    row {
                        DshRow2(
                            title = fileName,
                            subtitle = ch.path,
                            dense = true,
                            trailing = {
                                DshTag(
                                    text = code,
                                    bg = if (ch.conflicted) c.redSoft else c.amberSoft,
                                    ink = if (ch.conflicted) c.danger else c.warn,
                                )
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        if (onReviewChanges != null) {
            DshButton(
                stringResource(R.string.fs_switch_review_btn),
                onReviewChanges,
                Modifier.fillMaxWidth(),
                kind = DshButtonKind.Primary,
                enabled = !busy,
            )
        }
        DshButton(
            stringResource(R.string.fs_switch_anyway_btn),
            onSwitchAnyway,
            Modifier.fillMaxWidth(),
            kind = DshButtonKind.Ghost,
            enabled = !busy,
            busy = busy,
        )
        DshButton(
            stringResource(R.string.fs_switch_stay_btn, currentBranch.ifBlank { "HEAD" }),
            onStay,
            Modifier.fillMaxWidth(),
            kind = DshButtonKind.Text,
            enabled = !busy,
        )
    }
}

/** Подтверждение удаления рабочего дерева (`48-4`) с защитой несохранённых правок. */
@Composable
internal fun RemoveWorktreeStep(
    row: WorktreeRow,
    busy: Boolean,
    forceRequiredFromError: Boolean,
    onCancel: () -> Unit,
    onConfirm: (force: Boolean) -> Unit,
) {
    val folderName = remember(row.path) { row.path.trimEnd('/').substringAfterLast('/').ifBlank { row.branch } }
    val branchLabel = row.branch.ifBlank { row.head.take(7) }
    val knownDirty = row.dirtyCount > 0 || forceRequiredFromError
    var forceDelete by remember(row.path) { mutableStateOf(false) }
    val canDelete = !busy && (!knownDirty || forceDelete)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DshSheetTitle(stringResource(R.string.fs_wt_remove_title, folderName), onClose = onCancel)
        Text(stringResource(R.string.fs_wt_remove_body, branchLabel), style = Dsh.type.callout, color = Dsh.colors.soft)
        when {
            knownDirty -> {
                DshNote(text = stringResource(R.string.fs_wt_remove_dirty_warn), kind = DshNoteKind.Danger)
                val forceLabel = stringResource(R.string.fs_wt_remove_force)
                DshRow2(
                    title = forceLabel,
                    dense = true,
                    trailing = { DshSwitch(checked = forceDelete, onCheckedChange = { forceDelete = it }, contentDescription = forceLabel) },
                )
            }
            row.dirtyCount == 0 -> {
                DshNote(text = stringResource(R.string.fs_wt_clean), kind = DshNoteKind.Success)
            }
            else -> {
                DshNote(text = row.path, kind = DshNoteKind.Neutral)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DshButton(stringResource(R.string.fs_cancel), onCancel, Modifier.weight(1f), kind = DshButtonKind.Ghost, enabled = !busy)
            DshButton(
                stringResource(R.string.fs_delete),
                { onConfirm(forceDelete) },
                Modifier.weight(1.25f),
                kind = DshButtonKind.Danger,
                icon = DshGlyphs.Trash,
                enabled = canDelete,
                busy = busy,
            )
        }
    }
}
