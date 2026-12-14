package com.dsh.feature.sessions

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.lerp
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
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.designsystem.kit.DshFilterChip
import com.dsh.core.designsystem.kit.small
import com.dsh.core.designsystem.pressScale
import com.dsh.core.model.ChatFolderInfo

/**
 * Горизонтальная лента папок чатов в меню («Все», «Избранное», пользовательские папки, `+ Папка`)
 * с касанием >= 40 dp и долгим нажатием для переименования/удаления.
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
) {
    val editFolderLabel = stringResource(R.string.w6_dw_folder_edit_title)
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item(key = "all") {
            DshFilterChip(
                label = stringResource(R.string.w6_dw_folder_all),
                selected = selectedFolderId == null && !showBookmarks,
                onClick = { onSelectFolder(null) },
            )
        }
        item(key = "bookmarks") {
            DshFilterChip(
                label = stringResource(R.string.w6_dw_bookmarks),
                selected = showBookmarks,
                onClick = onSelectBookmarks,
                icon = DshGlyphs.Pin,
                count = bookmarksCount.takeIf { it > 0 },
            )
        }
        items(folders, key = { it.id }) { folder ->
            DrawerFolderChip(
                label = folder.name,
                selected = !showBookmarks && selectedFolderId == folder.id,
                onClick = { onSelectFolder(folder.id) },
                onLongClick = { onFolderLongClick(folder) },
                onLongClickLabel = editFolderLabel,
                modifier = Modifier.widthIn(max = 180.dp),
            )
        }
        item(key = "add_folder") {
            DshFilterChip(
                label = stringResource(R.string.w6_dw_folder_add),
                selected = false,
                onClick = onCreateFolderClick,
            )
        }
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
    val ia = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) c.accentSoft else c.s2, DshMotion.snappy(), label = "folderBg")
    val ink = if (selected) lerp(c.t1, c.accent, 0.82f) else c.t2
    val border = if (selected) c.accent.copy(alpha = 0.35f) else Color.Transparent
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .heightIn(min = 40.dp)
            .pressScale(ia, 0.96f)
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
            style = small(13.sp, 16.sp, if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Лист создания, переименования или удаления папки чатов.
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
        stringResource(if (existing == null) R.string.w6_dw_folder_new_title else R.string.w6_dw_folder_edit_title),
    )
    DshTextInput(
        value = name,
        onValueChange = { name = it },
        placeholder = stringResource(R.string.w6_dw_folder_name_hint),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(14.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
