package com.dsh.feature.sessions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCard
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.model.BookmarkInfo
import java.time.Instant
import java.time.ZoneId

/**
 * Лист «Закладки» (`05-3` Дизайн-системы 2.0):
 * поиск в закладках, вкладки по проектам, группировка по дням, карточки `.card` с авто-блоком `.code`,
 * кнопка снятия закладки (`48dp`) и ссылка «Перейти к сообщению ↗».
 */
@Composable
fun ColumnScope.BookmarksSheetBody(
    bookmarks: List<BookmarkInfo>,
    onOpenBookmark: (BookmarkInfo) -> Unit,
    onRemoveBookmark: (BookmarkInfo) -> Unit,
    projectBySessionId: Map<String, String> = emptyMap(),
) {
    val c = Dsh.colors
    var query by rememberSaveable { mutableStateOf("") }
    var selectedProject by rememberSaveable { mutableStateOf<String?>(null) }

    DshSheetTitle(stringResource(R.string.w6_dw_bookmarks))

    if (bookmarks.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                Icon(DshGlyphs.Bookmark, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
            }
            Text(
                text = stringResource(R.string.w6_dw_bookmarks_empty),
                style = Dsh.type.body,
                color = c.muted,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    DshTextInput(
        value = query,
        onValueChange = { query = it },
        placeholder = stringResource(R.string.dw2_bm_search_hint),
        modifier = Modifier.fillMaxWidth(),
    )

    val projects = remember(bookmarks, projectBySessionId) {
        bookmarks.mapNotNull { projectBySessionId[it.sessionId]?.takeIf { p -> p.isNotBlank() } }.distinct()
    }
    if (projects.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        val allLabel = stringResource(R.string.w6_dw_folder_all)
        val tabLabels = listOf(allLabel) + projects
        val selectedIdx = selectedProject?.let { p -> projects.indexOf(p).takeIf { it >= 0 }?.plus(1) } ?: 0
        DshTabs(
            tabs = tabLabels,
            selectedIndex = selectedIdx,
            onSelect = { idx -> selectedProject = if (idx == 0) null else projects.getOrNull(idx - 1) },
        )
    }

    val filtered = remember(bookmarks, query, selectedProject, projectBySessionId) {
        filterBookmarks(bookmarks, query, selectedProject, projectBySessionId)
    }
    if (filtered.isEmpty()) {
        DshNoMatchesView(onClear = {
            query = ""
            selectedProject = null
        })
        return
    }

    val grouped = remember(filtered) { groupBookmarksByDay(filtered) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        grouped.forEach { (labelRes, items) ->
            DshSectionLabel(text = stringResource(labelRes))
            items.forEach { bm ->
                BookmarkCard(
                    bookmark = bm,
                    onOpen = { onOpenBookmark(bm) },
                    onRemove = { onRemoveBookmark(bm) },
                )
            }
        }
    }
}

internal fun groupBookmarksByDay(bookmarks: List<BookmarkInfo>): List<Pair<Int, List<BookmarkInfo>>> {
    val zone = ZoneId.systemDefault()
    val todayDate = Instant.now().atZone(zone).toLocalDate()
    val todayStart = todayDate.atStartOfDay(zone).toInstant().toEpochMilli()
    val yesterdayStart = todayDate.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val weekStart = todayDate.minusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
    val sorted = bookmarks.sortedByDescending { it.createdAt }
    return listOf(
        R.string.dw_today to sorted.filter { it.createdAt >= todayStart },
        R.string.dw_yesterday to sorted.filter { it.createdAt in yesterdayStart until todayStart },
        R.string.dw_week to sorted.filter { it.createdAt in weekStart until yesterdayStart },
        R.string.dw_earlier to sorted.filter { it.createdAt < weekStart },
    ).filter { it.second.isNotEmpty() }
}

internal fun cleanBookmarkCode(excerpt: String): String {
    val trimmed = excerpt.trim()
    return if (trimmed.startsWith("```")) {
        val afterOpen = trimmed.removePrefix("```")
        val body = if ('\n' in afterOpen) afterOpen.substringAfter('\n') else afterOpen
        body.removeSuffix("```").trim()
    } else {
        trimmed
    }
}

/**
 * Карточка одной закладки Дизайн-системы 2.0 (`.card` + опциональный `.code` блок + «Перейти к сообщению ↗»).
 */
@Composable
internal fun BookmarkCard(
    bookmark: BookmarkInfo,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") surfaceColor: Color = Dsh.colors.bg,
) {
    val c = Dsh.colors
    val timeText = drawerTime(bookmark.createdAt)
    val removeDesc = stringResource(R.string.w6_dw_bookmark_remove)
    val jumpText = stringResource(R.string.dw2_bm_jump)
    val codeLike = remember(bookmark.excerpt) { isCodeLikeExcerpt(bookmark.excerpt) }
    val cleanCode = remember(bookmark.excerpt, codeLike) {
        if (!codeLike) bookmark.excerpt else cleanBookmarkCode(bookmark.excerpt)
    }

    DshCard(
        modifier = modifier.clickable(role = Role.Button, onClick = onOpen),
        padding = 14.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = bookmark.sessionTitle.ifBlank { "DSH" },
                style = Dsh.type.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            DshIconButton(
                icon = DshGlyphs.BookmarkCheck,
                contentDescription = removeDesc,
                tint = c.accent,
                onClick = onRemove,
            )
        }
        Spacer(Modifier.height(6.dp))
        if (codeLike) {
            DshCodeBlock(code = cleanCode)
        } else {
            Text(
                text = bookmark.excerpt,
                style = Dsh.type.body,
                color = c.soft,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(10.dp))
        val footerText = if (timeText.isNotBlank()) "$timeText · $jumpText" else jumpText
        Text(
            text = footerText,
            style = Dsh.type.footnote.copy(fontWeight = FontWeight.Medium),
            color = c.accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
