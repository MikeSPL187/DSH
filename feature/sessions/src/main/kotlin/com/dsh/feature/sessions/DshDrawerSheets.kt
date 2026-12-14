package com.dsh.feature.sessions

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSheetItem
import com.dsh.core.designsystem.DshSheetList
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.designsystem.kit.body
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.RemoteHostTransport

/**
 * Лист «Проект» (нажатие на `.proj`): папки DSH-Workspace — выбранная с галочкой,
 * ниже «Новый проект», для выбранной — «Переименовать», «Выше»/«Ниже» и «Удалить».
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
) {
    DshSheetTitle(stringResource(R.string.dw_project))
    if (projects.isNotEmpty()) DshSheetList {
        projects.forEachIndexed { idx, f ->
            SelectableSheetItem(
                icon = DshGlyphs.Folder,
                text = displayName(f.name),
                onClick = { onSelect(f) },
                selected = f.name == selectedName,
                first = idx == 0,
                sub = pluralStringResource(R.plurals.dw_sessions, f.sessions.size, f.sessions.size),
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    DshSheetList { DshSheetItem(DshGlyphs.Plus, stringResource(R.string.dw_new_project), onAdd, first = true) }
    val current = projects.firstOrNull { it.name == selectedName }
    if (current != null) {
        val index = projects.indexOf(current)
        val showMoveUp = canMoveUp ?: (index > 0)
        val showMoveDown = canMoveDown ?: (index < projects.lastIndex)
        if (canRename || showMoveUp || showMoveDown) {
            Spacer(Modifier.height(10.dp))
            DshSheetList {
                var isFirst = true
                if (canRename) {
                    DshSheetItem(DshGlyphs.Pencil, stringResource(R.string.dw_rename), { onRename(current) }, first = isFirst)
                    isFirst = false
                }
                if (showMoveUp) {
                    DshSheetItem(DshGlyphs.Up, stringResource(R.string.dw_move_up), { onMove(current, -1) }, first = isFirst)
                    isFirst = false
                }
                if (showMoveDown) {
                    DshSheetItem(DshGlyphs.Down, stringResource(R.string.dw_move_down), { onMove(current, 1) }, first = isFirst)
                }
            }
        }
        if (canDelete) {
            Spacer(Modifier.height(10.dp))
            DshSheetList { DshSheetItem(DshGlyphs.Trash, stringResource(R.string.dw_delete_project), { onDelete(current) }, first = true, danger = true) }
        }
    }
}

/** Лист действий с сессией (долгое нажатие на `.sess`), включая папки, теги и удаление Direct-чата. */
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
) {
    val c = Dsh.colors
    var folderExpanded by rememberSaveable(session.id) { mutableStateOf(false) }
    var tagsExpanded by rememberSaveable(session.id) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(session.id) { mutableStateOf(false) }
    var tagsDraft by rememberSaveable(session.id, session.tags) { mutableStateOf(session.tags.joinToString(", ")) }
    val folderChevRot by animateFloatAsState(if (folderExpanded) 180f else 0f, DshMotion.snappy(), label = "folderChev")
    val tagsChevRot by animateFloatAsState(if (tagsExpanded) 180f else 0f, DshMotion.snappy(), label = "tagsChev")

    Text(
        text = session.title,
        style = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 24.sp),
        color = c.t1,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 14.dp).semantics { heading() },
    )
    DshSheetList {
        DshSheetItem(DshGlyphs.Pencil, stringResource(R.string.dw_rename), onRename, first = true)
        DshSheetItem(DshGlyphs.Pin, stringResource(if (session.pinned) R.string.dw_unpin else R.string.dw_pin), onPin)
        if (onFork != null) DshSheetItem(DshGlyphs.Git, stringResource(R.string.dw_fork), onFork, sub = stringResource(R.string.dw_fork_sub))
        if (onShare != null) DshSheetItem(DshGlyphs.Share, stringResource(R.string.dw_share), onShare, sub = stringResource(R.string.dw_share_sub))
        if (onAssignFolder != null && folders.isNotEmpty()) {
            val folderName = folders.firstOrNull { it.id == session.folderId }?.name ?: stringResource(R.string.w6_dw_folder_none)
            DshSheetItem(
                icon = DshGlyphs.Folder,
                text = stringResource(R.string.w6_dw_folder_assign),
                onClick = {
                    val next = !folderExpanded
                    folderExpanded = next
                    if (next) {
                        tagsExpanded = false
                        confirmDelete = false
                    }
                },
                sub = folderName,
                trailing = {
                    Icon(
                        DshGlyphs.Chev,
                        contentDescription = null,
                        tint = c.t3,
                        modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = folderChevRot },
                    )
                },
            )
        }
        if (onEditTags != null) {
            DshSheetItem(
                icon = DshGlyphs.Code,
                text = stringResource(R.string.w6_dw_tags),
                onClick = {
                    val next = !tagsExpanded
                    tagsExpanded = next
                    if (next) {
                        folderExpanded = false
                        confirmDelete = false
                    }
                },
                sub = session.tags.takeIf { it.isNotEmpty() }?.joinToString(", "),
                trailing = {
                    Icon(
                        DshGlyphs.Chev,
                        contentDescription = null,
                        tint = c.t3,
                        modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = tagsChevRot },
                    )
                },
            )
        }
    }
    if (folderExpanded && onAssignFolder != null) {
        Spacer(Modifier.height(10.dp))
        DshSheetList {
            SelectableSheetItem(
                icon = DshGlyphs.X,
                text = stringResource(R.string.w6_dw_folder_none),
                onClick = { onAssignFolder(null); folderExpanded = false },
                selected = session.folderId == null,
                first = true,
                checkSize = 18.dp,
            )
            folders.forEach { f ->
                SelectableSheetItem(
                    icon = DshGlyphs.Folder,
                    text = f.name,
                    onClick = { onAssignFolder(f.id); folderExpanded = false },
                    selected = session.folderId == f.id,
                    checkSize = 18.dp,
                )
            }
        }
    }
    if (tagsExpanded && onEditTags != null) {
        Spacer(Modifier.height(10.dp))
        DshTextInput(
            value = tagsDraft,
            onValueChange = { tagsDraft = it },
            placeholder = stringResource(R.string.w6_dw_tags_hint),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        DshButton(
            text = stringResource(R.string.w6_dw_folder_save),
            onClick = {
                onEditTags(normalizeSessionTags(tagsDraft))
                tagsExpanded = false
            },
            kind = DshButtonKind.Primary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.height(10.dp))
    DshSheetList {
        DshSheetItem(DshGlyphs.Box, stringResource(if (session.archived) R.string.dw_unarchive else R.string.dw_to_archive), onArchive, first = true)
    }
    if (onDelete != null) {
        Spacer(Modifier.height(10.dp))
        if (!confirmDelete) {
            DshSheetList {
                DshSheetItem(
                    icon = DshGlyphs.Trash,
                    text = stringResource(R.string.dw_delete_session),
                    onClick = {
                        confirmDelete = true
                        folderExpanded = false
                        tagsExpanded = false
                    },
                    first = true,
                    danger = true,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.s2)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.dw_delete_session_confirm),
                    style = body(13.5.sp, 18.sp),
                    color = c.t1,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DshButton(
                        text = stringResource(R.string.w6_dw_cancel),
                        onClick = { confirmDelete = false },
                        kind = DshButtonKind.Ghost,
                        modifier = Modifier.weight(1f),
                    )
                    DshButton(
                        text = stringResource(R.string.w6_dw_folder_delete),
                        onClick = {
                            confirmDelete = false
                            onDelete()
                        },
                        kind = DshButtonKind.Danger,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectableSheetItem(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    selected: Boolean,
    first: Boolean = false,
    sub: String? = null,
    checkSize: Dp = 20.dp,
) {
    val c = Dsh.colors
    Column {
        if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { this.selected = selected }
                .padding(horizontal = 14.dp, vertical = 13.dp)
                .heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.s1), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = c.t1, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(text, style = TextStyle(fontFamily = DshFonts.body, fontSize = 15.sp, lineHeight = 20.sp), color = c.t1)
                if (sub != null) {
                    Text(sub, style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp, lineHeight = 17.sp), color = c.t3, modifier = Modifier.padding(top = 1.dp))
                }
            }
            if (selected) {
                Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(checkSize))
            }
        }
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
        else -> c.t3
    }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.s1)
            .border(1.dp, if (host.authRequired) c.danger.copy(alpha = 0.45f) else c.line, RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.s2),
            contentAlignment = Alignment.Center,
        ) {
            Icon(hostIcon(host.transport), null, tint = c.t1, modifier = Modifier.size(17.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                Text(
                    if (host.authRequired) stringResource(R.string.dw_host_auth_req) else stringResource(R.string.dw_host),
                    style = body(11.5.sp, 14.4.sp),
                    color = if (host.authRequired) c.danger else c.t3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(host.name, style = body(14.5.sp, 18.sp, FontWeight.Medium), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(DshGlyphs.Updown, null, tint = c.t3, modifier = Modifier.size(18.dp))
    }
}

/** Лист переключения хоста (`Телефон ⇄ Удалённый ПК / Облако / SSH`). */
@Composable
fun ColumnScope.HostSwitcherSheetBody(
    hosts: List<DrawerHostItem>,
    selectedId: String,
    onSelect: (DrawerHostItem) -> Unit,
    onManageHosts: () -> Unit,
) {
    DshSheetTitle(stringResource(R.string.dw_host_switch))
    if (hosts.isNotEmpty()) DshSheetList {
        hosts.forEachIndexed { idx, h ->
            val sub = if (h.authRequired) {
                listOfNotNull(stringResource(R.string.dw_host_auth_req), h.subtitle.takeIf { it.isNotBlank() }).joinToString(" · ")
            } else {
                h.subtitle.takeIf { it.isNotBlank() }
            }
            SelectableSheetItem(
                icon = hostIcon(h.transport),
                text = h.name,
                onClick = { onSelect(h) },
                selected = h.id == selectedId,
                first = idx == 0,
                sub = sub,
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    DshSheetList {
        DshSheetItem(DshGlyphs.Plus, stringResource(R.string.dw_host_add), onManageHosts, first = true)
    }
}
