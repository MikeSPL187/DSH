package com.dsh.feature.sessions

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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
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
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.dw_project))
    if (projects.isNotEmpty()) DshSheetList {
        projects.forEachIndexed { idx, f ->
            DshSheetItem(
                DshGlyphs.Folder,
                displayName(f.name),
                { onSelect(f) },
                first = idx == 0,
                sub = pluralStringResource(R.plurals.dw_sessions, f.sessions.size, f.sessions.size),
                trailing = if (f.name == selectedName) ({ Icon(DshGlyphs.Check, null, tint = c.accent, modifier = Modifier.size(20.dp)) }) else null,
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    DshSheetList { DshSheetItem(DshGlyphs.Plus, stringResource(R.string.dw_new_project), onAdd, first = true) }
    val current = projects.firstOrNull { it.name == selectedName }
    if (current != null) {
        val index = projects.indexOf(current)
        Spacer(Modifier.height(10.dp))
        DshSheetList {
            DshSheetItem(DshGlyphs.Pencil, stringResource(R.string.dw_rename), { onRename(current) }, first = true)
            if (index > 0) DshSheetItem(DshGlyphs.Up, stringResource(R.string.dw_move_up), { onMove(current, -1) })
            if (index < projects.lastIndex) DshSheetItem(DshGlyphs.Down, stringResource(R.string.dw_move_down), { onMove(current, 1) })
        }
        Spacer(Modifier.height(10.dp))
        DshSheetList { DshSheetItem(DshGlyphs.Trash, stringResource(R.string.dw_delete_project), { onDelete(current) }, first = true, danger = true) }
    }
}

/** Лист действий с сессией (долгое нажатие на `.sess`), включая папки и теги Wave 6. */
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
) {
    val c = Dsh.colors
    var folderExpanded by remember { mutableStateOf(false) }
    var tagsExpanded by remember { mutableStateOf(false) }
    var tagsDraft by remember(session.tags) { mutableStateOf(session.tags.joinToString(", ")) }
    DshSheetTitle(session.title)
    DshSheetList {
        DshSheetItem(DshGlyphs.Pencil, stringResource(R.string.dw_rename), onRename, first = true)
        DshSheetItem(DshGlyphs.Pin, stringResource(if (session.pinned) R.string.dw_unpin else R.string.dw_pin), onPin)
        if (onFork != null) DshSheetItem(DshGlyphs.Git, stringResource(R.string.dw_fork), onFork, sub = stringResource(R.string.dw_fork_sub))
        if (onShare != null) DshSheetItem(DshGlyphs.Share, stringResource(R.string.dw_share), onShare, sub = stringResource(R.string.dw_share_sub))
        if (onAssignFolder != null && folders.isNotEmpty()) {
            val folderName = folders.firstOrNull { it.id == session.folderId }?.name ?: stringResource(R.string.w6_dw_folder_none)
            DshSheetItem(DshGlyphs.Folder, stringResource(R.string.w6_dw_folder_assign), { folderExpanded = !folderExpanded }, sub = folderName)
        }
        if (onEditTags != null) {
            DshSheetItem(
                DshGlyphs.Code,
                stringResource(R.string.w6_dw_tags),
                { tagsExpanded = !tagsExpanded },
                sub = session.tags.takeIf { it.isNotEmpty() }?.joinToString(", "),
            )
        }
    }
    if (folderExpanded && onAssignFolder != null) {
        Spacer(Modifier.height(10.dp))
        DshSheetList {
            DshSheetItem(
                icon = DshGlyphs.X,
                text = stringResource(R.string.w6_dw_folder_none),
                onClick = { onAssignFolder(null); folderExpanded = false },
                first = true,
                trailing = if (session.folderId == null) ({ Icon(DshGlyphs.Check, null, tint = c.accent, modifier = Modifier.size(18.dp)) }) else null,
            )
            folders.forEach { f ->
                DshSheetItem(
                    icon = DshGlyphs.Folder,
                    text = f.name,
                    onClick = { onAssignFolder(f.id); folderExpanded = false },
                    trailing = if (session.folderId == f.id) ({ Icon(DshGlyphs.Check, null, tint = c.accent, modifier = Modifier.size(18.dp)) }) else null,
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
                val parsed = tagsDraft.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                onEditTags(parsed)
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
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.dw_host_switch))
    if (hosts.isNotEmpty()) DshSheetList {
        hosts.forEachIndexed { idx, h ->
            val sub = if (h.authRequired) {
                listOfNotNull(stringResource(R.string.dw_host_auth_req), h.subtitle.takeIf { it.isNotBlank() }).joinToString(" · ")
            } else {
                h.subtitle.takeIf { it.isNotBlank() }
            }
            DshSheetItem(
                icon = hostIcon(h.transport),
                text = h.name,
                onClick = { onSelect(h) },
                first = idx == 0,
                sub = sub,
                trailing = if (h.id == selectedId) ({ Icon(DshGlyphs.Check, null, tint = c.accent, modifier = Modifier.size(20.dp)) }) else null,
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    DshSheetList {
        DshSheetItem(DshGlyphs.Plus, stringResource(R.string.dw_host_add), onManageHosts, first = true)
    }
}
