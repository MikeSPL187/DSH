package com.dsh.feature.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.kit.DshStagePill
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.small
import com.dsh.core.model.BookmarkInfo

/**
 * Лист «Избранное» со списком сохранённых сообщений ([BookmarkInfo]).
 */
@Composable
fun ColumnScope.BookmarksSheetBody(
    bookmarks: List<BookmarkInfo>,
    onOpenBookmark: (BookmarkInfo) -> Unit,
    onRemoveBookmark: (BookmarkInfo) -> Unit,
) {
    DshSheetTitle(stringResource(R.string.w6_dw_bookmarks))
    if (bookmarks.isEmpty()) {
        Text(
            text = stringResource(R.string.w6_dw_bookmarks_empty),
            style = body(14.sp, 20.sp),
            color = Dsh.colors.t3,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 20.dp),
        )
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        bookmarks.forEach { b ->
            BookmarkCard(
                bookmark = b,
                onOpen = { onOpenBookmark(b) },
                onRemove = { onRemoveBookmark(b) },
                surfaceColor = Dsh.colors.s2,
            )
        }
    }
}

/**
 * Карточка одной закладки (подходит как для листа, так и для встроенного списка в дровере).
 */
@Composable
internal fun BookmarkCard(
    bookmark: BookmarkInfo,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    surfaceColor: Color = Dsh.colors.s1,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(16.dp)
    val roleLabel = stringResource(
        if (bookmark.role.equals("USER", ignoreCase = true)) R.string.w6_dw_role_you else R.string.w6_dw_role_ai,
    )
    val timeText = drawerTime(bookmark.createdAt)
    val removeDesc = stringResource(R.string.w6_dw_bookmark_remove)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(surfaceColor)
            .border(1.dp, c.line, shape)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DshStagePill(text = roleLabel)
                Text(
                    text = bookmark.sessionTitle.ifBlank { "DSH" },
                    style = small(12.5.sp, 16.sp, FontWeight.SemiBold),
                    color = c.t2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (timeText.isNotBlank()) {
                    Text(timeText, style = small(11.5.sp, 14.sp), color = c.t3)
                }
            }
            Text(
                text = bookmark.excerpt,
                style = body(13.5.sp, 18.sp),
                color = c.t1,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onRemove)
                .semantics { contentDescription = removeDesc },
            contentAlignment = Alignment.Center,
        ) {
            Icon(DshGlyphs.X, contentDescription = null, tint = c.t3, modifier = Modifier.size(16.dp))
        }
    }
}
