package com.dsh.feature.sessions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.designsystem.kit.DshFilterChip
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
            DshFilterChip(
                label = folder.name,
                selected = !showBookmarks && selectedFolderId == folder.id,
                onClick = { onSelectFolder(folder.id) },
                onLongClick = { onFolderLongClick(folder) },
                icon = DshGlyphs.Folder,
            )
        }
        item(key = "add_folder") {
            DshFilterChip(
                label = stringResource(R.string.w6_dw_folder_add),
                selected = false,
                onClick = onCreateFolderClick,
                icon = DshGlyphs.Plus,
            )
        }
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
    var name by remember(existing) { mutableStateOf(existing?.name.orEmpty()) }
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
