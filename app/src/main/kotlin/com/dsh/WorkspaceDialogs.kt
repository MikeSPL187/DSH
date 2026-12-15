package com.dsh

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshDialogButton
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshTextInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun rememberWorkspaceNameConflict(ops: WorkspaceOps, rawName: String, ignoreName: String? = null): Boolean {
    val trimmed = rawName.trim()
    val safeName = trimmed.isNotEmpty() &&
        trimmed != ignoreName &&
        trimmed != "." &&
        trimmed != ".." &&
        !trimmed.contains('/') &&
        !trimmed.contains('\\')
    val exists by produceState(initialValue = false, ops, trimmed, safeName) {
        value = if (!safeName) false else withContext(Dispatchers.IO) {
            runCatching { ops.folderOf(trimmed, "").exists() }.getOrDefault(false)
        }
    }
    return exists
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = Dsh.type.sectionLabel,
        color = Dsh.colors.muted,
    )
    Spacer(Modifier.height(6.dp))
}

/**
 * Окна проектов и сессий (`46-1`, `71-1`, `05-4`, `71-2`, `64-4`):
 * новый проект, переименовать проект, удалить проект, переименовать сессию.
 */
@Composable
internal fun WorkspaceDialogs(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    ops: WorkspaceOps,
    scope: CoroutineScope,
    runningSessionIds: Set<String>,
) {
    val context = LocalContext.current
    fun report(error: Throwable) {
        val problem = (error as? WorkspaceOpException)?.problem
        android.widget.Toast.makeText(context, context.getString(workspaceProblemText(problem)), android.widget.Toast.LENGTH_LONG).show()
    }
    if (runtimeUi.showAddWorkspaceDialog) {
        val close = { runtimeUi.showAddWorkspaceDialog = false }
        val nameConflict = rememberWorkspaceNameConflict(ops, runtimeUi.newWorkspaceName)
        DshDialog(
            onDismiss = close,
            title = stringResource(R.string.workspace_new_title),
            closeLabel = stringResource(R.string.action_close),
            content = {
                FieldLabel(stringResource(R.string.workspace_label_name))
                DshTextInput(runtimeUi.newWorkspaceName, { runtimeUi.newWorkspaceName = it }, stringResource(R.string.workspace_name_placeholder))
                if (nameConflict) {
                    Spacer(Modifier.height(10.dp))
                    DshNote(text = stringResource(R.string.workspace_conflict_inline), kind = DshNoteKind.Danger)
                }
            },
            footer = {
                DshDialogButton(stringResource(R.string.action_cancel), primary = false, enabled = true, onClick = close)
                DshDialogButton(
                    stringResource(R.string.action_create),
                    primary = true,
                    enabled = runtimeUi.newWorkspaceName.isNotBlank() && !nameConflict,
                    onClick = {
                        val name = runtimeUi.newWorkspaceName
                        close()
                        scope.launch {
                            ops.create(name).onSuccess { created ->
                                runtimeUi.activeWorkspaceName = created
                            }.onFailure { report(it) }
                            runtimeUi.workspaceRevision += 1
                        }
                    },
                )
            },
        )
    }

    runtimeUi.renameWorkspaceFolder?.let { folder ->
        val close = { runtimeUi.renameWorkspaceFolder = null }
        val isDefault = folder.name == DEFAULT_WORKSPACE_DIR_NAME
        val trimmedName = runtimeUi.renameWorkspaceName.trim()
        val nameConflict = !isDefault && rememberWorkspaceNameConflict(ops, trimmedName, ignoreName = folder.name)
        DshDialog(
            onDismiss = close,
            title = stringResource(R.string.workspace_rename_title),
            closeLabel = stringResource(R.string.action_close),
            description = if (isDefault) stringResource(R.string.workspace_err_default) else null,
            content = if (!isDefault) {
                {
                    FieldLabel(stringResource(R.string.workspace_label_new_name))
                    DshTextInput(runtimeUi.renameWorkspaceName, { runtimeUi.renameWorkspaceName = it }, stringResource(R.string.workspace_name_placeholder))
                    if (nameConflict) {
                        Spacer(Modifier.height(10.dp))
                        DshNote(text = stringResource(R.string.workspace_conflict_inline), kind = DshNoteKind.Danger)
                    }
                }
            } else null,
            footer = {
                DshDialogButton(stringResource(if (isDefault) R.string.action_close else R.string.action_cancel), primary = false, enabled = true, onClick = close)
                if (!isDefault) DshDialogButton(
                    stringResource(R.string.action_save),
                    primary = true,
                    enabled = trimmedName.isNotEmpty() && trimmedName != folder.name && !nameConflict,
                    onClick = {
                        val newName = runtimeUi.renameWorkspaceName
                        close()
                        scope.launch {
                            ops.rename(folder.name, folder.path, newName).onSuccess { renamed ->
                                if (folder.name == runtimeUi.activeWorkspaceName) runtimeUi.activeWorkspaceName = renamed
                            }.onFailure { err ->
                                val diskName = (err as? WorkspaceOpException)?.actualDiskName
                                if (!diskName.isNullOrBlank() && folder.name == runtimeUi.activeWorkspaceName) {
                                    runtimeUi.activeWorkspaceName = diskName
                                }
                                report(err)
                            }
                            runtimeUi.workspaceRevision += 1
                        }
                    },
                )
            },
        )
    }

    runtimeUi.deleteWorkspaceFolder?.let { folder ->
        val close = { runtimeUi.deleteWorkspaceFolder = null }
        // G-12: «Default» и проект, где работает агент, не удаляются; подтверждение — вводом имени проекта.
        val busy = folder.sessions.any { it.sessionId in runningSessionIds }
        val blocked = when {
            folder.name == DEFAULT_WORKSPACE_DIR_NAME -> R.string.workspace_delete_default
            busy -> R.string.workspace_delete_busy
            else -> null
        }
        var typed by remember(folder.name) { mutableStateOf("") }
        DshDialog(
            onDismiss = close,
            title = stringResource(R.string.workspace_delete_title),
            closeLabel = stringResource(R.string.action_close),
            description = if (blocked != null) stringResource(blocked, folder.name)
            else stringResource(R.string.workspace_delete_desc, folder.name),
            content = if (blocked == null) {
                {
                    DshNote(text = stringResource(R.string.workspace_delete_warn), kind = DshNoteKind.Warn)
                    Spacer(Modifier.height(12.dp))
                    FieldLabel(stringResource(R.string.workspace_delete_confirm_label, folder.name))
                    DshTextInput(typed, { typed = it }, folder.name)
                }
            } else null,
            footer = {
                DshDialogButton(stringResource(if (blocked == null) R.string.action_cancel else R.string.action_close), primary = false, enabled = true, onClick = close)
                if (blocked == null) DshDialogButton(
                    stringResource(R.string.action_delete),
                    primary = true,
                    enabled = typed.trim() == folder.name,
                    danger = true,
                    onClick = {
                        close()
                        scope.launch {
                            ops.delete(folder.name, folder.path, busy).onSuccess {
                                folder.sessions.forEach { session ->
                                    com.dsh.terminal.TerminalHub.dropSession(ui.activeHostId, session.sessionId)
                                }
                                if (folder.name == runtimeUi.activeWorkspaceName) runtimeUi.activeWorkspaceName = DEFAULT_WORKSPACE_DIR_NAME
                                if (folder.sessions.any { it.sessionId == ui.selectedSessionId }) ui.selectedSessionId = null
                            }.onFailure { report(it) }
                            runtimeUi.workspaceRevision += 1
                        }
                    },
                )
            },
        )
    }

    // Переименование сессии (`session/rename`, `71-2`).
    runtimeUi.renameSessionTarget?.let { target ->
        val close = { runtimeUi.renameSessionTarget = null }
        DshDialog(
            onDismiss = close,
            title = stringResource(R.string.row_rename),
            closeLabel = stringResource(R.string.action_close),
            content = {
                FieldLabel(stringResource(R.string.workspace_label_new_name))
                DshTextInput(runtimeUi.renameSessionTitle, { runtimeUi.renameSessionTitle = it }, stringResource(R.string.row_rename))
            },
            footer = {
                DshDialogButton(stringResource(R.string.action_cancel), primary = false, enabled = true, onClick = close)
                DshDialogButton(
                    stringResource(R.string.action_save),
                    primary = true,
                    enabled = runtimeUi.renameSessionTitle.isNotBlank(),
                    onClick = {
                        val title = runtimeUi.renameSessionTitle
                        close()
                        scope.launch { ops.renameSession(target.sessionId, target.title, title).onFailure { report(it) } }
                    },
                )
            },
        )
    }
}

/** Текст причины отказа операции с проектом. */
internal fun workspaceProblemText(problem: WorkspaceProblem?): Int = when (problem) {
    WorkspaceProblem.INVALID_NAME -> R.string.workspace_err_name
    WorkspaceProblem.NAME_TOO_LONG -> R.string.workspace_err_long
    WorkspaceProblem.NAME_TAKEN -> R.string.workspace_err_taken
    WorkspaceProblem.OUTSIDE_ROOT -> R.string.workspace_err_outside
    WorkspaceProblem.DEFAULT_PROTECTED -> R.string.workspace_err_default
    WorkspaceProblem.SESSION_RUNNING -> R.string.workspace_delete_busy_short
    WorkspaceProblem.HOST_REJECTED -> R.string.workspace_err_host
    WorkspaceProblem.HOST_REJECTED_ROLLBACK_FAILED -> R.string.workspace_err_host_rollback
    WorkspaceProblem.DISK, null -> R.string.workspace_err_disk
}
