package com.dsh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dsh.core.designsystem.DshHeadlessModal
import com.dsh.feature.sessions.BusyProjectSheetBody
import com.dsh.feature.sessions.CreateProjectSheetBody
import com.dsh.feature.sessions.DefaultProjectGuardSheetBody
import com.dsh.feature.sessions.DeleteProjectSheetBody
import com.dsh.feature.sessions.R as SessionsR
import com.dsh.feature.sessions.RenameProjectSheetBody
import com.dsh.feature.sessions.RenameSessionSheetBody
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

/**
 * Листы проектов и сессий Дизайн-системы 2.0 (`46-1`, `71-1`, `71-2`, `05-4`, `75-1`, `75-2`):
 * новый проект (с переключателем Git), переименование, защита системного/занятого проекта,
 * удаление с подтверждением по имени и переименование чата.
 */
@Composable
internal fun WorkspaceDialogs(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    ops: WorkspaceOps,
    scope: CoroutineScope,
    runningSessionIds: Set<String>,
    onOpenSession: ((String) -> Unit)? = null,
    sharedStorage: Boolean = false,
) {
    val context = LocalContext.current
    val defaultWorkspaceLabel = stringResource(R.string.workspace_default)
    fun report(error: Throwable) {
        val problem = (error as? WorkspaceOpException)?.problem
        android.widget.Toast.makeText(context, context.getString(workspaceProblemText(problem)), android.widget.Toast.LENGTH_LONG).show()
    }

    if (runtimeUi.showAddWorkspaceDialog) {
        val close = { runtimeUi.showAddWorkspaceDialog = false }
        val nameConflict = rememberWorkspaceNameConflict(ops, runtimeUi.newWorkspaceName)
        var initGit by rememberSaveable { mutableStateOf(true) }
        DshHeadlessModal(onDismiss = close) {
            CreateProjectSheetBody(
                name = runtimeUi.newWorkspaceName,
                onNameChange = { runtimeUi.newWorkspaceName = it },
                placeholder = stringResource(R.string.workspace_name_placeholder),
                nameConflict = nameConflict,
                conflictMessage = stringResource(R.string.workspace_conflict_inline),
                sharedStorage = sharedStorage,
                initGit = initGit,
                onInitGitChange = { initGit = it },
                onCreate = {
                    val name = runtimeUi.newWorkspaceName
                    val withGit = initGit
                    close()
                    scope.launch {
                        ops.create(name, initGit = withGit).onSuccess { created ->
                            runtimeUi.activeWorkspaceName = created
                        }.onFailure { report(it) }
                        runtimeUi.workspaceRevision += 1
                    }
                },
                onDismiss = close,
            )
        }
    }

    runtimeUi.renameWorkspaceFolder?.let { folder ->
        val close = { runtimeUi.renameWorkspaceFolder = null }
        val isDefault = folder.name == DEFAULT_WORKSPACE_DIR_NAME
        val trimmedName = runtimeUi.renameWorkspaceName.trim()
        val nameConflict = !isDefault && rememberWorkspaceNameConflict(ops, trimmedName, ignoreName = folder.name)
        DshHeadlessModal(onDismiss = close) {
            if (isDefault) {
                DefaultProjectGuardSheetBody(
                    title = stringResource(SessionsR.string.dw2_proj_rename_title),
                    projectLabel = defaultWorkspaceLabel,
                    onClose = close,
                )
            } else {
                RenameProjectSheetBody(
                    name = runtimeUi.renameWorkspaceName,
                    onNameChange = { runtimeUi.renameWorkspaceName = it },
                    placeholder = stringResource(R.string.workspace_name_placeholder),
                    nameConflict = nameConflict,
                    conflictMessage = stringResource(R.string.workspace_conflict_inline),
                    canSave = trimmedName.isNotEmpty() && trimmedName != folder.name && !nameConflict,
                    onCancel = close,
                    onSave = {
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
            }
        }
    }

    runtimeUi.deleteWorkspaceFolder?.let { folder ->
        val close = { runtimeUi.deleteWorkspaceFolder = null }
        val runningSession = folder.sessions.firstOrNull { it.sessionId in runningSessionIds }
        val busy = runningSession != null
        val isDefault = folder.name == DEFAULT_WORKSPACE_DIR_NAME
        DshHeadlessModal(onDismiss = close) {
            when {
                isDefault -> DefaultProjectGuardSheetBody(
                    title = stringResource(R.string.workspace_delete_title),
                    projectLabel = defaultWorkspaceLabel,
                    onClose = close,
                )
                busy -> BusyProjectSheetBody(
                    projectName = folder.name,
                    runningTaskTitle = runningSession.title.ifBlank { folder.name },
                    onGoToTask = {
                        val sid = runningSession.sessionId
                        runtimeUi.activeWorkspaceName = folder.name
                        close()
                        onOpenSession?.invoke(sid)
                    },
                    onClose = close,
                )
                else -> DeleteProjectSheetBody(
                    projectName = folder.name,
                    chatsCount = folder.sessions.size,
                    onCancel = close,
                    onConfirm = {
                        close()
                        scope.launch {
                            ops.delete(folder.name, folder.path, busy = false).onSuccess {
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
            }
        }
    }

    runtimeUi.renameSessionTarget?.let { target ->
        val close = { runtimeUi.renameSessionTarget = null }
        DshHeadlessModal(onDismiss = close) {
            RenameSessionSheetBody(
                title = runtimeUi.renameSessionTitle,
                onTitleChange = { runtimeUi.renameSessionTitle = it },
                placeholder = stringResource(R.string.row_rename),
                onCancel = close,
                onSave = {
                    val title = runtimeUi.renameSessionTitle
                    close()
                    scope.launch { ops.renameSession(target.sessionId, target.title, title).onFailure { report(it) } }
                },
            )
        }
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
