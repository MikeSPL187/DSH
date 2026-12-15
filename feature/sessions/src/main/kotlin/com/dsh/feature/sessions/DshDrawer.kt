package com.dsh.feature.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeadlessModal
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshLogoWordmark
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.model.ChatFolderInfo
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

/**
 * Меню чатов Дизайн-системы 2.0 (`04-1`, `04-3`, `42-1`, `75-4`):
 * `DshLogoWordmark` + статус Host, поле поиска `.field`, вкладки `Все / Избранное / Архив`,
 * папки, плоский список сессий `.rows` с `1dp line` разделителями и уважением режима «Хамелеон».
 */
@Composable
fun DshDrawerContent(
    hostLive: Boolean,
    project: String,
    @Suppress("UNUSED_PARAMETER") projectLetter: String,
    onProject: () -> Unit,
    sessions: List<DrawerSession>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onSessionMenu: (DrawerSession) -> Unit,
    onNew: () -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    searchHits: List<Pair<String, String>>,
    pluginsOn: Int,
    pluginsAwaitingTrust: Int = 0,
    automationsOn: Int,
    onPlugins: () -> Unit,
    onAutomation: () -> Unit,
    userName: String,
    footerSub: String,
    onSettings: () -> Unit,
    updateVersion: String? = null,
    onUpdate: () -> Unit = {},
    archivedCount: Int = 0,
    showArchived: Boolean = false,
    onToggleArchived: () -> Unit = {},
    activeHost: DrawerHostItem? = null,
    onHostSwitch: (() -> Unit)? = null,
    wave6: DrawerWave6Props = DrawerWave6Props(),
    remoteSearchHits: List<DrawerSearchHit>? = null,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val c = Dsh.colors
    var folderDialogOpen by remember { mutableStateOf(false) }
    var editingFolder by remember { mutableStateOf<ChatFolderInfo?>(null) }
    var searchTabIndex by rememberSaveable { mutableIntStateOf(0) }
    var bookmarkProjectFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var initialEntranceDone by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(260L)
        initialEntranceDone = true
    }
    var i = 0
    val isSearching = query.isNotBlank()
    LaunchedEffect(isSearching) {
        if (!isSearching) searchTabIndex = 0
    }

    if (folderDialogOpen || editingFolder != null) {
        DshHeadlessModal(onDismiss = { folderDialogOpen = false; editingFolder = null }) {
            FolderEditorSheetBody(
                existing = editingFolder,
                onSave = { name ->
                    val target = editingFolder
                    if (target == null) wave6.onCreateFolder(name) else wave6.onRenameFolder(target.id, name)
                },
                onDelete = editingFolder?.let { f -> { wave6.onDeleteFolder(f.id) } },
                onDismiss = { folderDialogOpen = false; editingFolder = null },
            )
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            .statusBarsPadding()
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Шапка дровера: логотип DSH 2.0 + статус Host + Инкогнито + Новый чат
        Row(
            Modifier.drawerRise(i++).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                DshLogoWordmark(markSize = 24.dp)
                if (wave6.isCodingMode || hostLive) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (hostLive) c.ok else c.muted))
                        Text(
                            text = stringResource(if (hostLive) R.string.dw_host_on else R.string.dw_host_off),
                            style = Dsh.type.caption,
                            color = c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (wave6.onNewIncognito != null) {
                DshIconButton(
                    icon = DshGlyphs.Incognito,
                    contentDescription = stringResource(R.string.w6_dw_incognito_new),
                    tint = if (wave6.incognitoActive) c.accent else c.soft,
                    onClick = wave6.onNewIncognito,
                )
            }
            DshIconButton(
                icon = DshGlyphs.New,
                contentDescription = stringResource(R.string.dw_new),
                tint = c.accent,
                onClick = onNew,
            )
        }

        DrawerSearchField(
            query = query,
            onQuery = onQuery,
            modifier = Modifier.drawerRise(i++),
        )

        // Вкладки 2.0: Все / Избранное / Архив («Избранное» встречается ровно ОДИН раз в дровере)
        val activeTab = when {
            wave6.showBookmarks -> 1
            showArchived -> 2
            else -> 0
        }
        val archiveTabLabel = if (archivedCount > 0) {
            "${stringResource(R.string.dw2_tab_archive)} · $archivedCount"
        } else {
            stringResource(R.string.dw2_tab_archive)
        }
        DshTabs(
            tabs = listOf(
                stringResource(R.string.w6_dw_folder_all),
                stringResource(R.string.w6_dw_bookmarks),
                archiveTabLabel,
            ),
            selectedIndex = activeTab,
            onSelect = { idx ->
                when (idx) {
                    0 -> {
                        if (isSearching) onQuery("")
                        if (wave6.showBookmarks) wave6.onOpenBookmarks()
                        if (showArchived) onToggleArchived()
                        if (wave6.selectedFolderId != null) wave6.onSelectFolder(null)
                    }
                    1 -> {
                        if (isSearching) onQuery("")
                        if (showArchived) onToggleArchived()
                        if (!wave6.showBookmarks) wave6.onOpenBookmarks()
                    }
                    2 -> {
                        if (isSearching) onQuery("")
                        if (wave6.showBookmarks) wave6.onOpenBookmarks()
                        if (!showArchived) onToggleArchived()
                    }
                }
            },
            scrollable = true,
        )

        // Строка проекта + переключатель Host (скрыты в режиме общения «Хамелеон»)
        if (wave6.isCodingMode && !isSearching) {
            Column(Modifier.drawerRise(i++).fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = DshSpace.denseRowMin)
                        .clickable(role = Role.Button, onClick = onProject)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(DshGlyphs.Layers, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.dw_project).uppercase(), style = Dsh.type.sectionLabel, color = c.muted)
                        Text(project, style = Dsh.type.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (wave6.onProjectSettings != null) {
                        DshIconButton(
                            icon = DshGlyphs.More,
                            contentDescription = stringResource(R.string.dw2_project_settings),
                            tint = c.muted,
                            onClick = wave6.onProjectSettings,
                        )
                    } else {
                        Icon(DshGlyphs.Updown, contentDescription = null, tint = c.muted, modifier = Modifier.size(18.dp))
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                if (activeHost != null && onHostSwitch != null) {
                    HostSwitcherRow(activeHost, onHostSwitch)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                }
            }
        }

        // Папки пользователя + «+ Папка» (без дублирования «Все» и «Избранное»)
        DrawerFoldersBar(
            folders = wave6.folders,
            selectedFolderId = wave6.selectedFolderId,
            showBookmarks = wave6.showBookmarks && !isSearching,
            bookmarksCount = wave6.bookmarks.size,
            onSelectFolder = wave6.onSelectFolder,
            onSelectBookmarks = {
                if (isSearching && !wave6.showBookmarks) onQuery("")
                wave6.onOpenBookmarks()
            },
            onCreateFolderClick = { editingFolder = null; folderDialogOpen = true },
            onFolderLongClick = { editingFolder = it },
            showAllChip = false,
            showBookmarksChip = false,
            onOpenFolderDetail = wave6.onOpenFolderDetail,
        )

        val sessionsById = remember(sessions) { sessions.associateBy { it.id } }
        val filteredByFolder = remember(sessions, wave6.selectedFolderId) {
            filterDrawerSessionsByFolder(sessions, wave6.selectedFolderId)
        }
        val effectiveRemoteHits = remember(remoteSearchHits, searchHits) {
            remoteSearchHits ?: searchHits.map { (id, raw) ->
                val sepIdx = raw.indexOf(" · ")
                if (sepIdx >= 0) DrawerSearchHit(id, raw.substring(0, sepIdx), raw.substring(sepIdx + 3))
                else DrawerSearchHit(id, "", raw)
            }
        }
        val searchState = remember(query, filteredByFolder, effectiveRemoteHits) {
            if (query.isBlank()) null else {
                val local = filteredByFolder.filter { matchesDrawerSearchQuery(it, query) }
                val hits = effectiveRemoteHits.filter { hit -> local.none { it.id == hit.sessionId } }
                local to hits
            }
        }
        val groupedState = remember(filteredByFolder, showArchived) {
            val zone = ZoneId.systemDefault()
            val todayDate = Instant.now().atZone(zone).toLocalDate()
            val todayStart = todayDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val yesterdayStart = todayDate.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val weekStart = todayDate.minusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
            val visible = filteredByFolder.filter { it.archived == showArchived }
            val pinned = visible.filter { it.pinned }
            val rest = visible.filterNot { it.pinned }.sortedByDescending { it.updatedAt }
            val groups = listOf(
                R.string.dw_pinned to pinned,
                R.string.dw_today to rest.filter { it.updatedAt >= todayStart },
                R.string.dw_yesterday to rest.filter { it.updatedAt in yesterdayStart until todayStart },
                R.string.dw_week to rest.filter { it.updatedAt in weekStart until yesterdayStart },
                R.string.dw_earlier to rest.filter { it.updatedAt < weekStart },
            ).filter { it.second.isNotEmpty() }
            visible.isEmpty() to groups
        }
        val projectBySession = remember(sessions, wave6.showBookmarks) {
            if (!wave6.showBookmarks) emptyMap()
            else sessions.associate { it.id to it.projectName }.filterValues { it.isNotBlank() }
        }
        val bookmarkProjects = remember(wave6.bookmarks, projectBySession, wave6.showBookmarks) {
            if (!wave6.showBookmarks) emptyList()
            else wave6.bookmarks.mapNotNull { projectBySession[it.sessionId] }.distinct()
        }
        LaunchedEffect(bookmarkProjects) {
            if (bookmarkProjectFilter != null && bookmarkProjectFilter !in bookmarkProjects) {
                bookmarkProjectFilter = null
            }
        }
        val filteredBookmarks = remember(wave6.bookmarks, query, bookmarkProjectFilter, projectBySession, wave6.showBookmarks) {
            if (!wave6.showBookmarks) emptyList()
            else filterBookmarks(wave6.bookmarks, query, bookmarkProjectFilter, projectBySession)
        }
        val groupedBookmarks = remember(filteredBookmarks, wave6.showBookmarks) {
            if (!wave6.showBookmarks) emptyList() else groupBookmarksByDay(filteredBookmarks)
        }

        val baseRise = i
        val animateRows = !initialEntranceDone
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (!isSearching && !wave6.showBookmarks) {
                if (updateVersion != null) {
                    item(key = "update") {
                        DLink(
                            DshGlyphs.Down,
                            stringResource(R.string.dw_update, updateVersion),
                            null,
                            Modifier.drawerRise(baseRise, animateRows),
                            accent = true,
                            onClick = onUpdate,
                        )
                    }
                }
                if (wave6.onContinueWork != null) {
                    item(key = "continue-work") {
                        DLink(
                            DshGlyphs.History,
                            stringResource(R.string.dw2_continue_work),
                            null,
                            Modifier.drawerRise(baseRise, animateRows),
                            onClick = wave6.onContinueWork,
                        )
                    }
                }
                if (wave6.isCodingMode || hostLive) {
                    item(key = "plugins") {
                        DLink(
                            DshGlyphs.Puzzle,
                            stringResource(R.string.dw_plugins),
                            pluginsOn.takeIf { it > 0 }?.toString(),
                            Modifier.drawerRise(baseRise + 1, animateRows),
                            attention = pluginsAwaitingTrust.takeIf { it > 0 }?.let { stringResource(R.string.dw_plugins_trust, it) },
                            onClick = onPlugins,
                        )
                    }
                    item(key = "automation") {
                        DLink(
                            DshGlyphs.Clock,
                            stringResource(R.string.dw_automation),
                            automationsOn.takeIf { it > 0 }?.toString(),
                            Modifier.drawerRise(baseRise + 2, animateRows),
                            onClick = onAutomation,
                        )
                    }
                }
                item(key = "extra") { Column(Modifier.fillMaxWidth()) { extra() } }
            }

            when {
                wave6.showBookmarks -> {
                    if (bookmarkProjects.size > 1) {
                        item(key = "bm-project-tabs") {
                            val allLabel = stringResource(R.string.w6_dw_folder_all)
                            val tabs = listOf(allLabel) + bookmarkProjects
                            val selIdx = bookmarkProjectFilter?.let { p -> bookmarkProjects.indexOf(p).takeIf { it >= 0 }?.plus(1) } ?: 0
                            DshTabs(
                                tabs = tabs,
                                selectedIndex = selIdx,
                                onSelect = { idx -> bookmarkProjectFilter = if (idx == 0) null else bookmarkProjects.getOrNull(idx - 1) },
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                    }
                    if (wave6.bookmarks.isEmpty()) {
                        item(key = "bm-empty") {
                            Text(
                                text = stringResource(R.string.w6_dw_bookmarks_empty),
                                style = Dsh.type.body,
                                color = c.muted,
                                modifier = Modifier.padding(vertical = 18.dp),
                            )
                        }
                    } else if (filteredBookmarks.isEmpty()) {
                        item(key = "bm-filtered-empty") {
                            DshNoMatchesView(onClear = {
                                bookmarkProjectFilter = null
                                if (query.isNotEmpty()) onQuery("")
                            })
                        }
                    } else {
                        groupedBookmarks.forEach { (labelRes, dayList) ->
                            item(key = "bm-grp-$labelRes") { Group(stringResource(labelRes)) }
                            itemsIndexed(dayList, key = { _, b -> "bm-${b.hostId}-${b.sessionId}-${b.messageId}" }) { _, b ->
                                BookmarkCard(
                                    bookmark = b,
                                    onOpen = { wave6.onOpenBookmark(b) },
                                    onRemove = { wave6.onRemoveBookmark(b) },
                                    modifier = Modifier.padding(vertical = 5.dp),
                                )
                            }
                        }
                    }
                }

                searchState != null -> {
                    val (local, hits) = searchState
                    val totalChats = local.size + hits.size
                    val totalMsgs = wave6.ftsHits.size
                    item(key = "search-scope-tabs") {
                        val scopeTabs = listOf(
                            stringResource(R.string.w6_dw_folder_all),
                            "${stringResource(R.string.dw2_tab_messages)} $totalMsgs",
                            "${stringResource(R.string.dw2_tab_chats)} $totalChats",
                        )
                        DshTabs(
                            tabs = scopeTabs,
                            selectedIndex = searchTabIndex.coerceIn(0, 2),
                            onSelect = { searchTabIndex = it },
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    val showChats = searchTabIndex == 0 || searchTabIndex == 2
                    val showMessages = searchTabIndex == 0 || searchTabIndex == 1
                    val nothingInScope = (!showChats || totalChats == 0) && (!showMessages || totalMsgs == 0)
                    if (nothingInScope) {
                        item(key = "found-empty") {
                            if (wave6.ftsLoading) {
                                Text(
                                    text = stringResource(R.string.dw_searching),
                                    style = Dsh.type.callout,
                                    color = c.muted,
                                    modifier = Modifier.padding(vertical = 14.dp),
                                )
                            } else {
                                DshNoMatchesView(onClear = { onQuery("") })
                            }
                        }
                    } else {
                        if (showChats && totalChats > 0) {
                            item(key = "found-hdr") { Group(stringResource(R.string.dw_found)) }
                            itemsIndexed(local, key = { _, s -> "search-local-${s.id}" }) { idx, s ->
                                if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                                SessRow(s, s.id == selectedId, s.preview, onSelect, onSessionMenu)
                            }
                            itemsIndexed(hits, key = { idx, hit -> "search-hit-${hit.sessionId}-$idx" }) { idx, hit ->
                                if (local.isNotEmpty() || idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                                val matched = sessionsById[hit.sessionId]
                                if (matched != null) {
                                    SessRow(matched, matched.id == selectedId, hit.snippet.ifBlank { matched.preview }, onSelect, onSessionMenu)
                                } else {
                                    val displayTitle = hit.title.ifBlank { hit.snippet }
                                    val displaySnippet = hit.snippet.takeIf { hit.title.isNotBlank() && it.isNotBlank() }
                                    SessRow(DrawerSession(hit.sessionId, displayTitle, "", 0), hit.sessionId == selectedId, displaySnippet, onSelect, null)
                                }
                            }
                        }
                        if (showMessages && wave6.ftsHits.isNotEmpty()) {
                            item(key = "fts-hdr") { Group(stringResource(R.string.w6_dw_fts_header)) }
                            itemsIndexed(wave6.ftsHits, key = { idx, h -> "fts-${h.sessionId}-${h.messageId}-$idx" }) { idx, hit ->
                                if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                                FtsHitRow(
                                    hit = hit,
                                    onOpenHit = wave6.onOpenFtsHit,
                                    sessionTitle = sessionsById[hit.sessionId]?.title,
                                )
                            }
                        }
                    }
                }

                else -> {
                    val (isEmpty, groups) = groupedState
                    if (isEmpty) {
                        item(key = "sessions-empty") {
                            if (showArchived) {
                                Text(
                                    text = stringResource(R.string.dw_no_archived),
                                    style = Dsh.type.body,
                                    color = c.muted,
                                    modifier = Modifier.padding(vertical = 18.dp),
                                )
                            } else {
                                EmptySessionsView(onNew = onNew)
                            }
                        }
                    }
                    var riseCursor = baseRise + 3
                    groups.forEach { (labelRes, list) ->
                        val hdrIdx = riseCursor++
                        item(key = "grp-$labelRes") { Group(stringResource(labelRes), Modifier.drawerRise(hdrIdx, animateRows)) }
                        val startIdx = riseCursor; riseCursor += list.size
                        itemsIndexed(list, key = { _, s -> "sess-${s.id}" }) { offset, s ->
                            if (offset > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                            SessRow(s, s.id == selectedId, s.preview, onSelect, onSessionMenu, Modifier.drawerRise((startIdx + offset).coerceAtMost(10), animateRows))
                        }
                    }
                }
            }
        }

        // Подвал: плоский круглый аватар `blueSoft`/`accent` + имя + иконка настроек `dw_settings`
        if (!isSearching) {
            Row(
                Modifier
                    .drawerRise(i++)
                    .fillMaxWidth()
                    .drawBehind { drawRect(c.line, size = Size(size.width, 1.dp.toPx())) }
                    .clickable(role = Role.Button, onClick = onSettings)
                    .padding(top = 12.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DshCircleBadge(size = 36.dp, bg = c.blueSoft, ink = c.accent) {
                    Text(
                        text = userName.trim().take(1).uppercase().ifEmpty { "D" },
                        style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                        color = c.accent,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(userName, style = Dsh.type.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(footerSub, style = Dsh.type.footnote, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(DshGlyphs.Gear, stringResource(R.string.dw_settings), tint = c.muted, modifier = Modifier.size(21.dp))
            }
        }
    }
}
