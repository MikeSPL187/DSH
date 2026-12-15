package com.dsh.feature.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.model.ChatFolderInfo

@Composable
private fun SheetFieldLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = Dsh.type.sectionLabel,
        color = Dsh.colors.muted,
    )
    Spacer(Modifier.height(6.dp))
}

/**
 * Лист «Новый проект» (`46-1` Дизайн-системы 2.0):
 * название, индикатор хранилища, переключатель «Создать Git-репозиторий» и кнопка «Создать проект».
 */
@Composable
fun ColumnScope.CreateProjectSheetBody(
    name: String,
    onNameChange: (String) -> Unit,
    placeholder: String,
    nameConflict: Boolean,
    conflictMessage: String,
    sharedStorage: Boolean,
    initGit: Boolean,
    onInitGitChange: (Boolean) -> Unit,
    onCreate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.dw2_proj_create_title), onClose = onDismiss)

    SheetFieldLabel(stringResource(R.string.dw2_proj_name_label))
    DshTextInput(
        value = name,
        onValueChange = onNameChange,
        placeholder = placeholder,
        modifier = Modifier.fillMaxWidth(),
    )
    if (nameConflict) {
        Spacer(Modifier.height(10.dp))
        DshNote(text = conflictMessage, kind = DshNoteKind.Danger)
    }

    Spacer(Modifier.height(14.dp))
    SheetFieldLabel(stringResource(R.string.dw2_proj_storage_label))
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.inputHeight)
            .clip(shape)
            .background(c.low)
            .border(1.dp, c.line, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = if (sharedStorage) DshGlyphs.Phone else DshGlyphs.HardDrive,
            contentDescription = null,
            tint = c.muted,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(if (sharedStorage) R.string.dw2_proj_storage_shared else R.string.dw2_proj_storage_internal),
            style = Dsh.type.body,
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    Spacer(Modifier.height(10.dp))
    DshRow2(
        title = stringResource(R.string.dw2_proj_init_git),
        icon = DshGlyphs.Git,
        modifier = Modifier.toggleable(value = initGit, role = Role.Switch, onValueChange = onInitGitChange),
        trailing = {
            DshSwitch(
                checked = initGit,
                onCheckedChange = onInitGitChange,
                modifier = Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false },
            )
        },
    )

    Spacer(Modifier.height(14.dp))
    DshButton(
        text = stringResource(R.string.dw2_proj_create_btn),
        onClick = onCreate,
        kind = DshButtonKind.Primary,
        icon = DshGlyphs.FolderPlus,
        enabled = name.isNotBlank() && !nameConflict,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Лист «Параметры проекта» (`46-2` Дизайн-системы 2.0):
 * Открыть папку, Переименовать, Инструкции, Память проекта, Архивировать, Выше/Ниже, Удалить проект.
 */
@Composable
fun ColumnScope.ProjectSettingsSheetBody(
    projectTitle: String,
    onOpenFolder: () -> Unit,
    onRename: () -> Unit,
    onOpenInstructions: () -> Unit,
    onOpenMemory: () -> Unit,
    onArchiveChats: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    DshSheetTitle(projectTitle, onClose = onDismiss)
    DshFlatRows {
        row {
            DshRow2(
                title = stringResource(R.string.dw2_project_open_folder),
                icon = DshGlyphs.FolderOpen,
                chevron = true,
                onClick = onOpenFolder,
            )
        }
        row {
            DshRow2(
                title = stringResource(R.string.dw_rename),
                icon = DshGlyphs.Pencil,
                chevron = true,
                onClick = onRename,
            )
        }
        row {
            DshRow2(
                title = stringResource(R.string.dw2_project_instructions),
                icon = DshGlyphs.FileText,
                chevron = true,
                onClick = onOpenInstructions,
            )
        }
        row {
            DshRow2(
                title = stringResource(R.string.dw2_project_memory),
                icon = DshGlyphs.Mem,
                chevron = true,
                onClick = onOpenMemory,
            )
        }
        row {
            DshRow2(
                title = stringResource(R.string.dw2_project_archive),
                icon = DshGlyphs.Archive,
                chevron = true,
                onClick = onArchiveChats,
            )
        }
        if (onMoveUp != null) {
            row {
                DshRow2(
                    title = stringResource(R.string.dw_move_up),
                    icon = DshGlyphs.Up,
                    onClick = onMoveUp,
                )
            }
        }
        if (onMoveDown != null) {
            row {
                DshRow2(
                    title = stringResource(R.string.dw_move_down),
                    icon = DshGlyphs.Down,
                    onClick = onMoveDown,
                )
            }
        }
        row {
            DshRow2(
                title = stringResource(R.string.dw_delete_project),
                icon = DshGlyphs.Trash,
                danger = true,
                onClick = onDelete,
            )
        }
    }
}

/**
 * Лист «Переместить чат» (`46-3` Дизайн-системы 2.0):
 * сводка чата `.box`, выбор папки, «Без папки», «Новая папка» и Primary-кнопка «Переместить сюда».
 */
@Composable
fun ColumnScope.MoveChatToFolderSheetBody(
    session: DrawerSession,
    projectName: String,
    folders: List<ChatFolderInfo>,
    onCreateFolder: () -> Unit,
    onMove: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    var chosenFolderId by rememberSaveable(session.id, folders.size) { mutableStateOf(session.folderId) }

    DshSheetTitle(stringResource(R.string.dw2_move_chat_title), onClose = onDismiss)
    DshBox {
        Text(session.title, style = Dsh.type.itemTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val countText = session.messageCount.takeIf { it > 0 }?.let {
            pluralStringResource(R.plurals.dw2_messages_count, it, it)
        }
        val sub = listOfNotNull(projectName.takeIf { it.isNotBlank() }, countText).joinToString(" · ")
        if (sub.isNotEmpty()) {
            Text(sub, style = Dsh.type.footnote, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    Spacer(Modifier.height(10.dp))
    val noneLabel = stringResource(R.string.w6_dw_folder_none)
    val newFolderLabel = stringResource(R.string.w6_dw_folder_new_title)
    DshFlatRows {
        folders.forEach { folder ->
            val isSelected = chosenFolderId == folder.id
            row {
                DshRow2(
                    title = folder.name,
                    icon = DshGlyphs.Folder,
                    selected = isSelected,
                    trailing = if (isSelected) {
                        { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(19.dp)) }
                    } else null,
                    onClick = { chosenFolderId = folder.id },
                    modifier = Modifier.semantics { selected = isSelected },
                )
            }
        }
        row {
            val isSelected = chosenFolderId == null
            DshRow2(
                title = noneLabel,
                icon = DshGlyphs.X,
                selected = isSelected,
                trailing = if (isSelected) {
                    { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(19.dp)) }
                } else null,
                onClick = { chosenFolderId = null },
                modifier = Modifier.semantics { selected = isSelected },
            )
        }
        row {
            DshRow2(
                title = newFolderLabel,
                icon = DshGlyphs.FolderPlus,
                chevron = true,
                onClick = onCreateFolder,
            )
        }
    }

    Spacer(Modifier.height(16.dp))
    DshButton(
        text = stringResource(R.string.dw2_move_chat_btn),
        onClick = { onMove(chosenFolderId) },
        kind = DshButtonKind.Primary,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Лист «Прикрепить файл» (`46-4` Дизайн-системы 2.0):
 * мгновенный поиск по файлам проекта (поддерживает `@`), мультивыбор с `Check` и кнопка «Прикрепить».
 */
@Composable
fun ColumnScope.AttachFileToChatSheetBody(
    files: List<AttachableWorkspaceFile>,
    loading: Boolean,
    onAttach: (List<AttachableWorkspaceFile>) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    var query by rememberSaveable { mutableStateOf("") }
    val selectedPaths = remember { mutableStateListOf<String>() }
    val visible = remember(files, query) { filterAttachableFiles(files, query) }

    DshSheetTitle(stringResource(R.string.dw2_attach_file_title), onClose = onDismiss)
    DshTextInput(
        value = query,
        onValueChange = { query = it },
        placeholder = stringResource(R.string.dw2_attach_file_hint),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))

    when {
        loading -> Text(
            text = stringResource(R.string.dw_searching),
            style = Dsh.type.body,
            color = c.muted,
            modifier = Modifier.padding(vertical = 18.dp),
        )
        files.isEmpty() -> Text(
            text = stringResource(R.string.dw2_attach_file_empty),
            style = Dsh.type.body,
            color = c.muted,
            modifier = Modifier.padding(vertical = 18.dp),
        )
        visible.isEmpty() -> DshNoMatchesView(onClear = { query = "" })
        else -> {
            val capped = remember(visible) { visible.take(60) }
            DshFlatRows {
                capped.forEach { file ->
                    val isSelected = file.relativePath in selectedPaths
                    row {
                        DshRow2(
                            title = file.name,
                            subtitle = file.directoryDisplay.takeIf { it.isNotBlank() },
                            icon = if (file.isCode) DshGlyphs.FileCode else DshGlyphs.FileText,
                            selected = isSelected,
                            trailing = if (isSelected) {
                                { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(19.dp)) }
                            } else null,
                            onClick = {
                                if (isSelected) selectedPaths.remove(file.relativePath)
                                else selectedPaths.add(file.relativePath)
                            },
                            modifier = Modifier.semantics { selected = isSelected },
                        )
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(16.dp))
    val attachLabel = if (selectedPaths.size > 1) {
        stringResource(R.string.dw2_attach_file_btn_count, selectedPaths.size)
    } else {
        stringResource(R.string.dw2_attach_file_btn)
    }
    DshButton(
        text = attachLabel,
        onClick = {
            val chosen = files.filter { it.relativePath in selectedPaths }
            if (chosen.isNotEmpty()) onAttach(chosen)
        },
        kind = DshButtonKind.Primary,
        icon = DshGlyphs.Paperclip,
        enabled = selectedPaths.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Лист «Переименовать проект» (`71-1`). */
@Composable
fun ColumnScope.RenameProjectSheetBody(
    name: String,
    onNameChange: (String) -> Unit,
    placeholder: String,
    nameConflict: Boolean,
    conflictMessage: String,
    canSave: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    DshSheetTitle(stringResource(R.string.dw2_proj_rename_title), onClose = onCancel)
    SheetFieldLabel(stringResource(R.string.dw2_new_name_label))
    DshTextInput(
        value = name,
        onValueChange = onNameChange,
        placeholder = placeholder,
        modifier = Modifier.fillMaxWidth(),
    )
    if (nameConflict) {
        Spacer(Modifier.height(10.dp))
        DshNote(text = conflictMessage, kind = DshNoteKind.Danger)
    }
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DshButton(stringResource(R.string.w6_dw_cancel), onCancel, Modifier.weight(1f), DshButtonKind.Ghost)
        DshButton(stringResource(R.string.w6_dw_folder_save), onSave, Modifier.weight(1f), DshButtonKind.Primary, enabled = canSave)
    }
}

/** Лист «Переименовать чат» (`71-2`). */
@Composable
fun ColumnScope.RenameSessionSheetBody(
    title: String,
    onTitleChange: (String) -> Unit,
    placeholder: String,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    DshSheetTitle(stringResource(R.string.dw2_chat_rename_title), onClose = onCancel)
    SheetFieldLabel(stringResource(R.string.dw2_new_name_label))
    DshTextInput(
        value = title,
        onValueChange = onTitleChange,
        placeholder = placeholder,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DshButton(stringResource(R.string.w6_dw_cancel), onCancel, Modifier.weight(1f), DshButtonKind.Ghost)
        DshButton(stringResource(R.string.w6_dw_folder_save), onSave, Modifier.weight(1f), DshButtonKind.Primary, enabled = title.isNotBlank())
    }
}

/** Лист «Удалить проект?» (`05-4`): предупреждение `.note.w` + ввод имени проекта. */
@Composable
fun ColumnScope.DeleteProjectSheetBody(
    projectName: String,
    chatsCount: Int,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val c = Dsh.colors
    var typed by rememberSaveable(projectName) { mutableStateOf("") }
    val chatsPhrase = pluralStringResource(R.plurals.dw2_chats_count, chatsCount, chatsCount)

    DshSheetTitle(stringResource(R.string.dw2_proj_delete_title, projectName), onClose = onCancel)
    Text(
        text = stringResource(R.string.dw2_proj_delete_desc, chatsPhrase),
        style = Dsh.type.body,
        color = c.soft,
    )
    Spacer(Modifier.height(12.dp))
    DshNote(
        text = stringResource(R.string.dw2_proj_delete_warn),
        kind = DshNoteKind.Warn,
        icon = DshGlyphs.Alert,
    )
    Spacer(Modifier.height(14.dp))
    SheetFieldLabel(stringResource(R.string.dw2_proj_delete_type_label, projectName))
    DshTextInput(
        value = typed,
        onValueChange = { typed = it },
        placeholder = projectName,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DshButton(stringResource(R.string.w6_dw_cancel), onCancel, Modifier.weight(1f), DshButtonKind.Ghost)
        DshButton(
            text = stringResource(R.string.w6_dw_folder_delete),
            onClick = onConfirm,
            modifier = Modifier.weight(1f),
            kind = DshButtonKind.Danger,
            enabled = typed.trim() == projectName,
        )
    }
}

/** Лист «Проект по умолчанию» (`75-1`): защита системного проекта от переименования и удаления. */
@Composable
fun ColumnScope.DefaultProjectGuardSheetBody(
    title: String,
    projectLabel: String,
    onClose: () -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(title, onClose = onClose)
    DshBox {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                Icon(DshGlyphs.Lock, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(projectLabel, style = Dsh.type.itemTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.dw2_proj_default_sub), style = Dsh.type.footnote, color = c.muted)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    DshNote(
        text = stringResource(R.string.dw2_proj_default_note),
        kind = DshNoteKind.Info,
        icon = DshGlyphs.Info,
    )
    Spacer(Modifier.height(16.dp))
    DshButton(
        text = stringResource(R.string.dw2_close),
        onClick = onClose,
        kind = DshButtonKind.Primary,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Лист «Проект ещё используется» (`75-2`): блокировка удаления с переходом «К задаче». */
@Composable
fun ColumnScope.BusyProjectSheetBody(
    projectName: String,
    runningTaskTitle: String,
    onGoToTask: () -> Unit,
    onClose: () -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.dw2_proj_busy_title), onClose = onClose)
    DshBox {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                Icon(DshGlyphs.Bot, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(runningTaskTitle, style = Dsh.type.itemTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.dw2_proj_busy_sub), style = Dsh.type.footnote, color = c.muted)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.dw2_proj_busy_body, projectName),
        style = Dsh.type.body,
        color = c.soft,
    )
    Spacer(Modifier.height(16.dp))
    DshButton(
        text = stringResource(R.string.dw2_proj_busy_go),
        onClick = onGoToTask,
        kind = DshButtonKind.Primary,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    DshButton(
        text = stringResource(R.string.dw2_close),
        onClick = onClose,
        kind = DshButtonKind.Ghost,
        modifier = Modifier.fillMaxWidth(),
    )
}
