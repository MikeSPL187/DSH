package com.dsh.feature.sessions

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.core.model.ChatFolderInfo

/**
 * Горизонтальная лента папок чатов Дизайн-системы 2.0 (пользовательские папки + `+ Папка`,
 * а при прямом вызове вне `DshTabs` — опционально чипы «Все» и «Избранное»).
 */
@Composable
fun DrawerFoldersBar(
    folders: List<ChatFolderInfo>,
    selectedFolderId: String?,
    showBookmarks: Boolean,
    bookmarksCount: Int,
    onSelectFolder: (String?) -> Unit,
    onSelectBookmarks: () -> Unit,
    onCreateFolderClick: () -> Unit,
    onFolderLongClick: (ChatFolderInfo) -> Unit,
    modifier: Modifier = Modifier,
    showAllChip: Boolean = true,
    showBookmarksChip: Boolean = true,
    onOpenFolderDetail: ((ChatFolderInfo) -> Unit)? = null,
) {
    val editFolderLabel = stringResource(R.string.w6_dw_folder_edit_title)
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showAllChip) {
            item(key = "all") {
                DrawerChip2(
                    label = stringResource(R.string.w6_dw_folder_all),
                    selected = selectedFolderId == null && !showBookmarks,
                    onClick = { onSelectFolder(null) },
                )
            }
        }
        if (showBookmarksChip) {
            item(key = "bookmarks") {
                val label = stringResource(R.string.w6_dw_bookmarks)
                DrawerChip2(
                    label = if (bookmarksCount > 0) "$label · $bookmarksCount" else label,
                    selected = showBookmarks,
                    icon = DshGlyphs.Bookmark,
                    onClick = onSelectBookmarks,
                )
            }
        }
        items(folders, key = { it.id }) { folder ->
            val isSelected = !showBookmarks && selectedFolderId == folder.id
            DrawerFolderChip(
                label = folder.name,
                selected = isSelected,
                onClick = {
                    if (isSelected && onOpenFolderDetail != null) {
                        onOpenFolderDetail(folder)
                    } else {
                        onSelectFolder(if (isSelected) null else folder.id)
                    }
                },
                onLongClick = { onFolderLongClick(folder) },
                onLongClickLabel = editFolderLabel,
                modifier = Modifier.widthIn(max = 188.dp),
            )
        }
        item(key = "add_folder") {
            DrawerChip2(
                label = stringResource(R.string.w6_dw_folder_add),
                selected = false,
                onClick = onCreateFolderClick,
            )
        }
    }
}

@Composable
private fun DrawerChip2(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val ia = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) c.blueSoft else c.low, DshMotion.swapSpec(reduced), label = "chipBg")
    val ink = if (selected) c.accent else c.soft
    val shape = RoundedCornerShape(DshSpace.chipRadius)
    Row(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .pressScale(ia)
            .clip(shape)
            .background(bg)
            .then(if (selected) Modifier.border(1.dp, c.accent.copy(alpha = 0.25f), shape) else Modifier)
            .clickable(interactionSource = ia, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(15.dp))
        }
        Text(
            text = label,
            style = Dsh.type.footnote.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerFolderChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onLongClickLabel: String,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val ia = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) c.blueSoft else c.low, DshMotion.swapSpec(reduced), label = "folderBg")
    val ink = if (selected) c.accent else c.soft
    val border = if (selected) c.accent.copy(alpha = 0.28f) else Color.Transparent
    val shape = RoundedCornerShape(DshSpace.chipRadius)
    Row(
        modifier = modifier
            .heightIn(min = 40.dp)
            .pressScale(ia)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .combinedClickable(
                interactionSource = ia,
                indication = ripple(),
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
            )
            .semantics { this.selected = selected }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(DshGlyphs.Folder, contentDescription = null, tint = ink, modifier = Modifier.size(15.dp))
        Text(
            text = label,
            style = Dsh.type.footnote.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Лист создания, переименования или удаления папки чатов (Дизайн-система 2.0).
 */
@Composable
fun ColumnScope.FolderEditorSheetBody(
    existing: ChatFolderInfo?,
    onSave: (String) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    DshSheetTitle(
        text = stringResource(if (existing == null) R.string.w6_dw_folder_new_title else R.string.w6_dw_folder_edit_title),
        onClose = onDismiss,
    )
    DshTextInput(
        value = name,
        onValueChange = { name = it },
        placeholder = stringResource(R.string.w6_dw_folder_name_hint),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(16.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (existing != null && onDelete != null) {
            DshButton(
                text = stringResource(R.string.w6_dw_folder_delete),
                onClick = { onDelete(); onDismiss() },
                kind = DshButtonKind.Danger,
                modifier = Modifier.weight(1f),
            )
        } else {
            DshButton(
                text = stringResource(R.string.w6_dw_cancel),
                onClick = onDismiss,
                kind = DshButtonKind.Ghost,
                modifier = Modifier.weight(1f),
            )
        }
        DshButton(
            text = stringResource(R.string.w6_dw_folder_save),
            onClick = {
                val clean = name.trim()
                if (clean.isNotEmpty()) {
                    onSave(clean)
                    onDismiss()
                }
            },
            kind = DshButtonKind.Primary,
            enabled = name.isNotBlank(),
            modifier = Modifier.weight(1.2f),
        )
    }
}

/**
 * Детальный просмотр папки чатов (`05-2`): заголовок папки, поиск чата,
 * Mono-счётчик диалогов, плоские строки `.rows` и кнопка «Новый чат».
 */
@Composable
fun ColumnScope.FolderDetailSheetBody(
    folder: ChatFolderInfo,
    sessions: List<DrawerSession>,
    onSelectSession: (String) -> Unit,
    onNewChatInFolder: () -> Unit,
    onEditFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    var query by rememberSaveable(folder.id) { mutableStateOf("") }
    val folderSessions = remember(sessions, folder.id) {
        sessions.filter { it.folderId == folder.id && !it.archived }
    }
    val visible = remember(folderSessions, query) {
        if (query.isBlank()) folderSessions else folderSessions.filter { matchesDrawerSearchQuery(it, query) }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = folder.name,
            style = Dsh.type.sheetTitle,
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        DshIconButton(
            icon = DshGlyphs.Pencil,
            contentDescription = stringResource(R.string.w6_dw_folder_edit_title),
            tint = c.soft,
            onClick = onEditFolder,
        )
        DshIconButton(
            icon = DshGlyphs.X,
            contentDescription = stringResource(R.string.dw2_close),
            tint = c.soft,
            onClick = onDismiss,
        )
    }

    DshTextInput(
        value = query,
        onValueChange = { query = it },
        placeholder = stringResource(R.string.dw2_folder_search_hint),
        modifier = Modifier.fillMaxWidth(),
    )

    DshSectionLabel(
        text = pluralStringResource(R.plurals.dw2_dialogs_count, visible.size, visible.size),
    )

    if (visible.isEmpty()) {
        if (query.isNotBlank()) {
            DshNoMatchesView(onClear = { query = "" })
        } else {
            Text(
                text = stringResource(R.string.dw_empty),
                style = Dsh.type.body,
                color = c.muted,
                modifier = Modifier.padding(vertical = 16.dp),
            )
        }
    } else {
        val rowData = visible.map { s ->
            val sub = when {
                s.messageCount > 0 -> pluralStringResource(R.plurals.dw2_messages_count, s.messageCount, s.messageCount)
                !s.preview.isNullOrBlank() -> s.preview
                s.isDirectChat -> stringResource(R.string.dw2_direct_chat)
                else -> null
            }
            Triple(s, sub, s.time.takeIf { it.isNotBlank() })
        }
        DshFlatRows {
            rowData.forEach { (session, sub, time) ->
                row {
                    DshRow2(
                        title = session.title,
                        subtitle = sub,
                        icon = DshGlyphs.MsgSquare,
                        trailingText = time,
                        onClick = { onSelectSession(session.id) },
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(16.dp))
    DshButton(
        text = stringResource(R.string.dw2_folder_new_chat),
        onClick = onNewChatInFolder,
        kind = DshButtonKind.Primary,
        icon = DshGlyphs.New,
        modifier = Modifier.fillMaxWidth(),
    )
}
