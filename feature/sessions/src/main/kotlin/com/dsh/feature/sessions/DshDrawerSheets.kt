package com.dsh.feature.sessions

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetItem
import com.dsh.core.designsystem.DshSheetList
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.RemoteHostTransport

/**
 * Лист «Проекты» (`04-2` Дизайн-системы 2.0):
 * поиск проекта, плоские строки `.rows` с `Layers`, числом чатов и веткой Git,
 * кнопкой «Параметры проекта» (`46-2`), «Новый проект» (`46-1`) и «Клонировать репозиторий».
 */
@Composable
fun ColumnScope.ProjectSheetBody(
    projects: List<WorkspaceFolder>,
    selectedName: String,
    displayName: (String) -> String,
    onSelect: (WorkspaceFolder) -> Unit,
    onAdd: () -> Unit,
    onRename: (WorkspaceFolder) -> Unit,
    onMove: (WorkspaceFolder, Int) -> Unit,
    onDelete: (WorkspaceFolder) -> Unit,
    canRename: Boolean = true,
    canDelete: Boolean = true,
    canMoveUp: Boolean? = null,
    canMoveDown: Boolean? = null,
    onCloneRepo: (() -> Unit)? = null,
    onProjectSettings: ((WorkspaceFolder) -> Unit)? = null,
) {
    val c = Dsh.colors
    var query by rememberSaveable { mutableStateOf("") }
    DshSheetTitle(stringResource(R.string.dw2_projects_title))

    if (projects.isNotEmpty()) {
        DshTextInput(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.dw2_projects_search_hint),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
    }

    val filtered = remember(projects, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) projects else projects.filter {
            it.name.lowercase().contains(q) || displayName(it.name).lowercase().contains(q)
        }
    }

    if (projects.isNotEmpty() && filtered.isEmpty()) {
        DshNoMatchesView(onClear = { query = "" })
        return
    }

    val settingsDesc = stringResource(R.string.dw2_project_settings)
    val projectRows = filtered.map { folder ->
        val countLabel = pluralStringResource(R.plurals.dw2_chats_count, folder.sessions.size, folder.sessions.size)
        val sub = if (!folder.branch.isNullOrBlank()) "$countLabel · ${folder.branch}" else countLabel
        Triple(folder, displayName(folder.name), sub)
    }

    DshFlatRows {
        projectRows.forEach { (folder, label, sub) ->
            val isSelected = folder.name == selectedName
            row {
                DshRow2(
                    title = label,
                    subtitle = sub,
                    icon = DshGlyphs.Layers,
                    selected = isSelected,
                    trailing = {
                        if (isSelected) {
                            Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(19.dp))
                        }
                        if (onProjectSettings != null) {
                            DshIconButton(
                                icon = DshGlyphs.More,
                                contentDescription = settingsDesc,
                                tint = c.muted,
                                onClick = { onProjectSettings(folder) },
                            )
                        }
                    },
                    chevron = !isSelected && onProjectSettings == null,
                    onClick = { onSelect(folder) },
                    modifier = Modifier.semantics { selected = isSelected },
                )
            }
        }
        row {
            DshRow2(
                title = stringResource(R.string.dw_new_project),
                icon = DshGlyphs.FolderPlus,
                chevron = true,
                onClick = onAdd,
            )
        }
        if (onCloneRepo != null) {
            row {
                DshRow2(
                    title = stringResource(R.string.dw2_project_clone),
                    icon = DshGlyphs.GitFork,
                    chevron = true,
                    onClick = onCloneRepo,
                )
            }
        }
    }

    // Запасные действия для вызовов без отдельного листа `46-2` (превью/тесты)
    val current = projects.firstOrNull { it.name == selectedName }
    if (onProjectSettings == null && current != null) {
        val index = projects.indexOf(current)
        val showMoveUp = canMoveUp ?: (index > 0)
        val showMoveDown = canMoveDown ?: (index < projects.lastIndex)
        if (canRename || showMoveUp || showMoveDown || canDelete) {
            Spacer(Modifier.height(10.dp))
            DshFlatRows(topRule = true) {
                if (canRename) {
                    row {
                        DshRow2(
                            title = stringResource(R.string.dw_rename),
                            icon = DshGlyphs.Pencil,
                            chevron = true,
                            onClick = { onRename(current) },
                        )
                    }
                }
                if (showMoveUp) {
                    row {
                        DshRow2(
                            title = stringResource(R.string.dw_move_up),
                            icon = DshGlyphs.Up,
                            onClick = { onMove(current, -1) },
                        )
                    }
                }
                if (showMoveDown) {
                    row {
                        DshRow2(
                            title = stringResource(R.string.dw_move_down),
                            icon = DshGlyphs.Down,
                            onClick = { onMove(current, 1) },
                        )
                    }
                }
                if (canDelete) {
                    row {
                        DshRow2(
                            title = stringResource(R.string.dw_delete_project),
                            icon = DshGlyphs.Trash,
                            danger = true,
                            onClick = { onDelete(current) },
                        )
                    }
                }
            }
        }
    }
}

private enum class SessionSheetMode { ACTIONS, ORGANIZE, DELETE }

/**
 * Лист действий с чатом (`05-1`) с встроенными подэкранами «Организация чата» (`71-3`)
 * и «Удаление чата» (`71-4`).
 */
@Composable
fun ColumnScope.SessionSheetBody(
    session: DrawerSession,
    onRename: () -> Unit,
    onPin: () -> Unit,
    onFork: (() -> Unit)? = null,
    onArchive: () -> Unit,
    onShare: (() -> Unit)? = null,
    folders: List<ChatFolderInfo> = emptyList(),
    onAssignFolder: ((String?) -> Unit)? = null,
    onEditTags: ((List<String>) -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onMoveToFolder: (() -> Unit)? = null,
) {
    var mode by rememberSaveable(session.id) { mutableStateOf(SessionSheetMode.ACTIONS) }

    when (mode) {
        SessionSheetMode.ORGANIZE -> OrganizeChatSheetBody(
            session = session,
            folders = folders,
            onSave = { folderId, tags ->
                if (onAssignFolder != null && folderId != session.folderId) onAssignFolder(folderId)
                if (onEditTags != null && tags != session.tags) onEditTags(tags)
                mode = SessionSheetMode.ACTIONS
            },
            onBack = { mode = SessionSheetMode.ACTIONS },
        )

        SessionSheetMode.DELETE -> DeleteChatSheetBody(
            session = session,
            folderName = folders.firstOrNull { it.id == session.folderId }?.name,
            onCancel = { mode = SessionSheetMode.ACTIONS },
            onConfirm = {
                mode = SessionSheetMode.ACTIONS
                onDelete?.invoke()
            },
        )

        SessionSheetMode.ACTIONS -> {
            DshSheetTitle(session.title)
            DshSheetList {
                DshSheetItem(DshGlyphs.Pencil, stringResource(R.string.dw_rename), onRename, first = true)
                if (onMoveToFolder != null) {
                    val folderSub = folders.firstOrNull { it.id == session.folderId }?.name
                    DshSheetItem(
                        icon = DshGlyphs.Folder,
                        text = stringResource(R.string.w6_dw_folder_assign),
                        onClick = onMoveToFolder,
                        sub = folderSub,
                    )
                }
                if (onAssignFolder != null || onEditTags != null) {
                    val organizeSub = listOfNotNull(
                        folders.firstOrNull { it.id == session.folderId }?.name,
                        session.tags.takeIf { it.isNotEmpty() }?.joinToString(", ") { "#$it" },
                    ).joinToString(" · ").takeIf { it.isNotBlank() }
                    DshSheetItem(
                        icon = DshGlyphs.Tag,
                        text = stringResource(R.string.dw2_organize_chat_title),
                        onClick = { mode = SessionSheetMode.ORGANIZE },
                        sub = organizeSub,
                    )
                }
                DshSheetItem(DshGlyphs.Pin, stringResource(if (session.pinned) R.string.dw_unpin else R.string.dw_pin), onPin)
                if (onFork != null) {
                    DshSheetItem(DshGlyphs.GitFork, stringResource(R.string.dw_fork), onFork, sub = stringResource(R.string.dw_fork_sub))
                }
                if (onShare != null) {
                    DshSheetItem(DshGlyphs.Share, stringResource(R.string.dw_share), onShare, sub = stringResource(R.string.dw_share_sub))
                }
                DshSheetItem(
                    icon = DshGlyphs.Archive,
                    text = stringResource(if (session.archived) R.string.dw_unarchive else R.string.dw_to_archive),
                    onClick = onArchive,
                )
                if (onDelete != null) {
                    DshSheetItem(
                        icon = DshGlyphs.Trash,
                        text = stringResource(R.string.dw_delete_session),
                        onClick = { mode = SessionSheetMode.DELETE },
                        danger = true,
                    )
                }
            }
        }
    }
}

/** Подэкран «Организация чата» (`71-3`): выбор папки + теги через запятую. */
@Composable
fun ColumnScope.OrganizeChatSheetBody(
    session: DrawerSession,
    folders: List<ChatFolderInfo>,
    onSave: (folderId: String?, tags: List<String>) -> Unit,
    onBack: () -> Unit,
) {
    val c = Dsh.colors
    var chosenFolderId by rememberSaveable(session.id) { mutableStateOf(session.folderId) }
    var tagsDraft by rememberSaveable(session.id, session.tags) { mutableStateOf(session.tags.joinToString(", ")) }

    DshSheetTitle(stringResource(R.string.dw2_organize_chat_title), onClose = onBack)
    DshSectionLabel(stringResource(R.string.dw2_organize_folder_lbl))

    val noneLabel = stringResource(R.string.w6_dw_folder_none)
    DshFlatRows {
        folders.forEach { folder ->
            val selected = chosenFolderId == folder.id
            row {
                DshRow2(
                    title = folder.name,
                    icon = DshGlyphs.Folder,
                    selected = selected,
                    dense = true,
                    trailing = if (selected) {
                        { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = { chosenFolderId = folder.id },
                )
            }
        }
        row {
            val selected = chosenFolderId == null
            DshRow2(
                title = noneLabel,
                icon = DshGlyphs.X,
                selected = selected,
                dense = true,
                trailing = if (selected) {
                    { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp)) }
                } else null,
                onClick = { chosenFolderId = null },
            )
        }
    }

    Spacer(Modifier.height(14.dp))
    Text(
        text = stringResource(R.string.w6_dw_tags_hint).uppercase(),
        style = Dsh.type.sectionLabel,
        color = c.muted,
    )
    Spacer(Modifier.height(6.dp))
    DshTextInput(
        value = tagsDraft,
        onValueChange = { tagsDraft = it },
        placeholder = stringResource(R.string.w6_dw_tags_hint),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(16.dp))
    DshButton(
        text = stringResource(R.string.w6_dw_folder_save),
        onClick = { onSave(chosenFolderId, normalizeSessionTags(tagsDraft)) },
        kind = DshButtonKind.Primary,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Подэкран «Удалить чат?» (`71-4`): сводка `.box` + предупреждение + split Отмена/Удалить. */
@Composable
fun ColumnScope.DeleteChatSheetBody(
    session: DrawerSession,
    folderName: String?,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.dw2_delete_chat_title), onClose = onCancel)
    DshBox {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                Icon(DshGlyphs.MsgSquare, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(session.title, style = Dsh.type.itemTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(
                    session.projectName.takeIf { it.isNotBlank() },
                    folderName?.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(meta, style = Dsh.type.footnote, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.dw2_delete_chat_body),
        style = Dsh.type.body,
        color = c.soft,
    )
    Spacer(Modifier.height(16.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshButton(
            text = stringResource(R.string.w6_dw_cancel),
            onClick = onCancel,
            kind = DshButtonKind.Ghost,
            modifier = Modifier.weight(1f),
        )
        DshButton(
            text = stringResource(R.string.w6_dw_folder_delete),
            onClick = onConfirm,
            kind = DshButtonKind.Danger,
            modifier = Modifier.weight(1f),
        )
    }
}

internal fun hostIcon(transport: RemoteHostTransport?) = when (transport) {
    null -> DshGlyphs.Phone
    RemoteHostTransport.GATEWAY_HTTPS -> DshGlyphs.Server
    RemoteHostTransport.CLOUD -> DshGlyphs.Globe
    RemoteHostTransport.SSH -> DshGlyphs.Term
}

@Composable
internal fun HostSwitcherRow(
    host: DrawerHostItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val dotColor = when {
        host.authRequired -> c.danger
        host.online -> c.ok
        else -> c.muted
    }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.denseRowMin)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(hostIcon(host.transport), null, tint = if (host.authRequired) c.danger else c.soft, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                Text(
                    text = if (host.authRequired) stringResource(R.string.dw_host_auth_req) else stringResource(R.string.dw_host),
                    style = Dsh.type.sectionLabel,
                    color = if (host.authRequired) c.danger else c.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(host.name, style = Dsh.type.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(DshGlyphs.Updown, null, tint = c.muted, modifier = Modifier.size(18.dp))
    }
}

/**
 * Лист «Выбор Host» (`60-1` и `75-3` Дизайн-системы 2.0):
 * плоские строки хостов с монохромными Lucide-иконками; если у какого-либо хоста
 * `authRequired == true` (`75-3`), показывает `.note` с замком и кнопку «К настройкам Host».
 */
@Composable
fun ColumnScope.HostSwitcherSheetBody(
    hosts: List<DrawerHostItem>,
    selectedId: String,
    onSelect: (DrawerHostItem) -> Unit,
    onManageHosts: () -> Unit,
    onOpenHostSettings: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val authHost = hosts.firstOrNull { it.authRequired }
    val authLabel = stringResource(R.string.dw_host_auth_req)
    val offlineLabel = stringResource(R.string.dw2_host_offline)

    DshSheetTitle(stringResource(R.string.dw2_host_title))
    if (hosts.isNotEmpty()) {
        val hostRows = hosts.map { h ->
            val sub = when {
                h.authRequired -> listOfNotNull(authLabel, h.subtitle.takeIf { it.isNotBlank() }).joinToString(" · ")
                h.subtitle.isNotBlank() -> h.subtitle
                !h.online -> offlineLabel
                else -> null
            }
            h to sub
        }
        DshFlatRows {
            hostRows.forEach { (h, sub) ->
                val isSelected = h.id == selectedId
                row {
                    DshRow2(
                        title = h.name,
                        subtitle = sub,
                        icon = hostIcon(h.transport),
                        selected = isSelected,
                        trailing = if (isSelected) {
                            { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(19.dp)) }
                        } else null,
                        chevron = !isSelected,
                        onClick = { onSelect(h) },
                        modifier = Modifier.semantics { selected = isSelected },
                    )
                }
            }
        }
    }

    if (authHost != null) {
        Spacer(Modifier.height(14.dp))
        DshNote(
            text = stringResource(R.string.dw2_host_auth_note, authHost.name),
            kind = DshNoteKind.Info,
            icon = DshGlyphs.Lock,
        )
        Spacer(Modifier.height(14.dp))
        DshButton(
            text = stringResource(R.string.dw2_host_settings_btn),
            onClick = onOpenHostSettings ?: onManageHosts,
            kind = DshButtonKind.Primary,
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        Spacer(Modifier.height(14.dp))
        DshButton(
            text = stringResource(R.string.dw2_host_add_btn),
            onClick = onManageHosts,
            kind = DshButtonKind.Primary,
            icon = DshGlyphs.Plus,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
