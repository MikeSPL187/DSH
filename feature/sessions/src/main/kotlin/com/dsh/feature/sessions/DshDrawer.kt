package com.dsh.feature.sessions

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeadlessModal
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.kit.DshStagePill
import com.dsh.core.designsystem.pressScale
import com.dsh.core.model.ChatFolderInfo
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private val CssLeading = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
private fun body(size: TextUnit, lh: TextUnit = size * 1.25f, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = DshFonts.body, fontWeight = weight, fontSize = size, lineHeight = lh, lineHeightStyle = CssLeading)
private fun display(size: TextUnit, lh: TextUnit = size * 1.25f) =
    TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = size, lineHeight = lh, lineHeightStyle = CssLeading)

/**
 * Содержимое меню `#drawer`: DSH и состояние Host, поиск и «Новая сессия» (+ Инкогнито),
 * папки чатов, закладки, оффлайн FTS4-результаты и сессии по дням; в режиме «Хамелеон»
 * (`!wave6.isCodingMode`) скрывает инженерные разделы (проект, плагины, автоматизацию).
 */
@Composable
fun DshDrawerContent(
    hostLive: Boolean,
    project: String,
    projectLetter: String,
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
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val c = Dsh.colors
    var folderDialogOpen by remember { mutableStateOf(false) }
    var editingFolder by remember { mutableStateOf<ChatFolderInfo?>(null) }
    var i = 0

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
        Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.rise(i++).padding(start = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(listOf(c.accent2, c.accent))),
                contentAlignment = Alignment.Center,
            ) { Icon(DshGlyphs.Dsh, null, tint = Color.White, modifier = Modifier.size(20.dp)) }
            Column(Modifier.weight(1f)) {
                Text("DSH", style = display(17.sp, 21.sp), color = c.t1)
                if (wave6.isCodingMode || hostLive) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(13.dp), contentAlignment = Alignment.Center) {
                            if (hostLive) Box(Modifier.size(13.dp).clip(CircleShape).background(c.okSoft))
                            Box(Modifier.size(7.dp).clip(CircleShape).background(if (hostLive) c.ok else c.t3))
                        }
                        Text(stringResource(if (hostLive) R.string.dw_host_on else R.string.dw_host_off), style = body(12.5.sp), color = c.t3)
                    }
                }
            }
        }
        // `.drow`: поиск, «Новая сессия» и опциональная кнопка Инкогнито
        Row(Modifier.rise(i++), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            var armed by remember { mutableStateOf(false) }
            val requester = remember { FocusRequester() }
            LaunchedEffect(armed) { if (armed) requester.requestFocus() }
            Row(
                Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(14.dp)).background(c.s2)
                    .clickable(remember { MutableInteractionSource() }, null) { armed = true }
                    .padding(start = 12.dp, end = if (query.isNotEmpty()) 1.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Search, null, tint = c.t3, modifier = Modifier.size(18.dp))
                val desc = stringResource(R.string.dw_search)
                Box(Modifier.weight(1f)) {
                    BasicTextField(
                        query, onQuery, singleLine = true, textStyle = body(15.sp).copy(color = c.t1), cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = desc }
                            .focusRequester(requester).focusProperties { canFocus = armed }
                            .onFocusChanged { if (!it.isFocused && armed && query.isEmpty()) armed = false },
                        decorationBox = { inner -> if (query.isEmpty()) Text(desc, style = body(15.sp), color = c.t3); inner() },
                    )
                    if (!armed) Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() }, null) { armed = true })
                }
                if (query.isNotEmpty()) Box(
                    Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button) { onQuery("") },
                    contentAlignment = Alignment.Center,
                ) { Icon(DshGlyphs.X, stringResource(R.string.dw_clear), tint = c.t3, modifier = Modifier.size(18.dp)) }
            }
            if (wave6.onNewIncognito != null) {
                val incDesc = stringResource(R.string.w6_dw_incognito_new)
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(14.dp))
                        .background(if (wave6.incognitoActive) c.accentSoft else c.s2)
                        .clickable(role = Role.Button, onClick = wave6.onNewIncognito)
                        .semantics { contentDescription = incDesc },
                    contentAlignment = Alignment.Center,
                ) { Icon(DshGlyphs.Lock, null, tint = if (wave6.incognitoActive) c.accent else c.t1, modifier = Modifier.size(20.dp)) }
            }
            val ia = remember { MutableInteractionSource() }
            val newDesc = stringResource(R.string.dw_new)
            Box(
                Modifier.size(42.dp).pressScale(ia, 0.92f).clip(RoundedCornerShape(14.dp)).background(c.t1)
                    .clickable(ia, ripple(), role = Role.Button, onClick = onNew).semantics { contentDescription = newDesc },
                contentAlignment = Alignment.Center,
            ) { Icon(DshGlyphs.New, null, tint = c.bg, modifier = Modifier.size(22.dp)) }
        }
        if (wave6.isCodingMode) {
            Row(
                Modifier.rise(i++).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(16.dp))
                    .clickable(role = Role.Button, onClick = onProject).padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.accentSoft), contentAlignment = Alignment.Center) {
                    Text(projectLetter, style = display(15.sp), color = c.accent)
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.dw_project), style = body(11.5.sp, 14.4.sp), color = c.t3)
                    Text(project, style = body(14.5.sp, 18.sp, FontWeight.Medium), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(DshGlyphs.Updown, null, tint = c.t3, modifier = Modifier.size(18.dp))
            }
            if (activeHost != null && onHostSwitch != null) HostSwitcherRow(activeHost, onHostSwitch, Modifier.rise(i++))
        }
        DrawerFoldersBar(
            folders = wave6.folders,
            selectedFolderId = wave6.selectedFolderId,
            showBookmarks = wave6.showBookmarks,
            bookmarksCount = wave6.bookmarks.size,
            onSelectFolder = wave6.onSelectFolder,
            onSelectBookmarks = wave6.onOpenBookmarks,
            onCreateFolderClick = { editingFolder = null; folderDialogOpen = true },
            onFolderLongClick = { editingFolder = it },
        )
        val filteredByFolder = remember(sessions, wave6.selectedFolderId) {
            filterDrawerSessionsByFolder(sessions, wave6.selectedFolderId)
        }
        val searchState = remember(query, filteredByFolder, searchHits, wave6.ftsHits) {
            if (query.isBlank()) null else {
                val q = query.trim().lowercase()
                val local = filteredByFolder.filter { it.title.lowercase().contains(q) }
                val hits = searchHits.filter { (id, _) -> local.none { it.id == id } }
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
        val baseRise = i
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            if (updateVersion != null) {
                item(key = "update") { DLink(DshGlyphs.Down, stringResource(R.string.dw_update, updateVersion), null, Modifier.rise(baseRise), accent = true, onClick = onUpdate) }
            }
            if (wave6.isCodingMode) {
                item(key = "plugins") {
                    DLink(
                        DshGlyphs.Puzzle, stringResource(R.string.dw_plugins), pluginsOn.takeIf { it > 0 }?.toString(), Modifier.rise(baseRise + 1),
                        attention = pluginsAwaitingTrust.takeIf { it > 0 }?.let { stringResource(R.string.dw_plugins_trust, it) }, onClick = onPlugins,
                    )
                }
                item(key = "automation") {
                    DLink(DshGlyphs.Clock, stringResource(R.string.dw_automation), automationsOn.takeIf { it > 0 }?.toString(), Modifier.rise(baseRise + 2), onClick = onAutomation)
                }
            }
            item(key = "extra") { Column(Modifier.fillMaxWidth()) { extra() } }
            when {
                searchState != null -> {
                    val (local, hits) = searchState
                    item(key = "found-hdr") { Group(stringResource(R.string.dw_found)) }
                    if (local.isEmpty() && hits.isEmpty() && wave6.ftsHits.isEmpty()) {
                        item(key = "found-empty") { Text(stringResource(R.string.dw_nothing), style = body(14.sp), color = c.t3, modifier = Modifier.padding(10.dp)) }
                    }
                    itemsIndexed(local, key = { _, s -> "search-local-${s.id}" }) { _, s -> SessRow(s, s.id == selectedId, s.preview, onSelect, onSessionMenu) }
                    if (wave6.ftsHits.isNotEmpty()) {
                        item(key = "fts-hdr") { Group(stringResource(R.string.w6_dw_fts_header)) }
                        itemsIndexed(wave6.ftsHits, key = { idx, h -> "fts-${h.sessionId}-${h.messageId}-$idx" }) { _, hit ->
                            FtsHitRow(hit = hit, onOpenHit = wave6.onOpenFtsHit)
                        }
                    }
                    itemsIndexed(hits, key = { idx, (id, _) -> "search-hit-$id-$idx" }) { _, (id, snippet) ->
                        SessRow(DrawerSession(id, snippet.substringBefore(" · "), "", 0), id == selectedId, snippet.substringAfter(" · ", ""), onSelect, {})
                    }
                }
                wave6.showBookmarks -> {
                    item(key = "bm-hdr") { Group(stringResource(R.string.w6_dw_bookmarks)) }
                    if (wave6.bookmarks.isEmpty()) {
                        item(key = "bm-empty") {
                            Text(stringResource(R.string.w6_dw_bookmarks_empty), style = body(14.sp, 20.sp), color = c.t3, textAlign = TextAlign.Start, modifier = Modifier.padding(10.dp))
                        }
                    } else {
                        itemsIndexed(wave6.bookmarks, key = { _, b -> "bm-${b.hostId}-${b.sessionId}-${b.messageId}" }) { _, b ->
                            BookmarkCard(b, onOpen = { wave6.onOpenBookmark(b) }, onRemove = { wave6.onRemoveBookmark(b) }, modifier = Modifier.padding(vertical = 3.dp))
                        }
                    }
                }
                else -> {
                    val (isEmpty, groups) = groupedState
                    if (isEmpty) {
                        item(key = "sessions-empty") {
                            Text(stringResource(if (showArchived) R.string.dw_no_archived else R.string.dw_empty), style = body(14.sp, 20.sp), color = c.t3, modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 14.dp))
                        }
                    }
                    var riseCursor = baseRise + 3
                    groups.forEach { (labelRes, list) ->
                        val hdrIdx = riseCursor++
                        item(key = "grp-$labelRes") { Group(stringResource(labelRes), Modifier.rise(hdrIdx)) }
                        val startIdx = riseCursor; riseCursor += list.size
                        itemsIndexed(list, key = { _, s -> "sess-${s.id}" }) { offset, s ->
                            SessRow(s, s.id == selectedId, s.preview, onSelect, onSessionMenu, Modifier.rise((startIdx + offset).coerceAtMost(12)))
                        }
                    }
                    if (archivedCount > 0 || showArchived) {
                        item(key = "archive-toggle") {
                            Box(Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(13.dp)).clickable(role = Role.Button, onClick = onToggleArchived).padding(10.dp)) {
                                Text(if (showArchived) stringResource(R.string.dw_back_to_sessions) else stringResource(R.string.dw_archive, archivedCount), style = body(13.5.sp, 17.sp), color = c.accent)
                            }
                        }
                    }
                }
            }
        }
        Row(
            Modifier.rise(i++).fillMaxWidth().drawBehind { drawRect(c.line, size = Size(size.width, 1.dp.toPx())) }
                .clickable(role = Role.Button, onClick = onSettings).padding(start = 6.dp, end = 6.dp, top = 12.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(0xFFB05A1A), Color(0xFFB4384C)), start = Offset.Zero, end = Offset(100f, 100f))),
                contentAlignment = Alignment.Center,
            ) { Text(userName.take(1).uppercase(), style = body(14.sp, weight = FontWeight.SemiBold), color = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(userName, style = body(14.sp, 17.5.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(footerSub, style = body(12.sp, 15.sp), color = c.t3, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(DshGlyphs.Gear, stringResource(R.string.dw_settings), tint = c.t3, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun Modifier.rise(index: Int): Modifier {
    val p = remember { Animatable(0f) }
    val clamped = index.coerceIn(0, 12)
    LaunchedEffect(Unit) { delay(30L + clamped * 18L); p.animateTo(1f, DshMotion.smooth()) }
    return graphicsLayer { alpha = p.value; translationX = -(1f - p.value) * 14.dp.toPx() }
}

@Composable
private fun DLink(icon: ImageVector, title: String, count: String?, modifier: Modifier = Modifier, accent: Boolean = false, attention: String? = null, onClick: () -> Unit) {
    val c = Dsh.colors
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).clickable(role = Role.Button, onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = if (accent) c.accent else c.t2, modifier = Modifier.size(22.dp))
        Text(title, style = body(14.5.sp, 18.sp, FontWeight.Medium), color = if (accent) c.accent else c.t1, modifier = Modifier.weight(1f))
        if (attention != null) Text(
            attention, style = body(12.sp, 16.sp, FontWeight.Medium), color = c.warn,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.warnSoft).padding(horizontal = 8.dp, vertical = 3.dp),
        ) else if (count != null) Text(count, style = body(12.5.sp, 16.sp), color = c.t3)
    }
}

@Composable
private fun Group(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), style = body(12.sp, 15.sp).copy(letterSpacing = 0.06.em), color = Dsh.colors.t3,
        modifier = modifier.padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 4.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SessRow(s: DrawerSession, on: Boolean, snippet: String?, onSelect: (String) -> Unit, onMenu: (DrawerSession) -> Unit, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(if (on) c.s2 else Color.Transparent)
            .combinedClickable(onClick = { onSelect(s.id) }, onLongClick = { onMenu(s) }, role = Role.Button)
            .padding(10.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(s.title, style = body(14.5.sp, 17.4.sp, FontWeight.Medium), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val (line, color) = when {
                s.waiting -> stringResource(R.string.dw_waiting) to c.warn
                s.running -> stringResource(R.string.dw_running) to c.accent
                !snippet.isNullOrBlank() -> snippet to c.t3
                else -> null to c.t3
            }
            if (line != null) Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.waiting || s.running) {
                    val pulse = if (on && s.running) {
                        val t = rememberInfiniteTransition(label = "sd")
                        t.animateFloat(1f, 0.55f, infiniteRepeatable(tween(550), RepeatMode.Reverse), label = "s").value
                    } else 1f
                    Box(Modifier.padding(end = 6.dp).size(6.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }.clip(CircleShape).background(color))
                }
                Text(line, style = body(12.5.sp, 15.sp), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (s.tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    s.tags.take(3).forEach { tag -> DshStagePill(text = "#$tag") }
                }
            }
        }
        if (s.time.isNotBlank()) Text(s.time, style = body(12.sp, 15.sp), color = c.t3, modifier = Modifier.padding(top = 2.dp))
    }
}

private val drawerTimeFormatters = ConcurrentHashMap<Pair<String, Locale>, DateTimeFormatter>()

private fun cachedDrawerFormatter(pattern: String, locale: Locale): DateTimeFormatter =
    drawerTimeFormatters.computeIfAbsent(pattern to locale) { (p, loc) ->
        DateTimeFormatter.ofPattern(p, loc)
    }

/** Время в строке сессии, как `.tm`: сегодня и вчера — «09:20», на этой неделе — «пн», раньше — «12 окт» (`OPT-23`). */
fun drawerTime(updatedAt: Long, now: Long = System.currentTimeMillis(), locale: Locale = Locale.getDefault()): String {
    if (updatedAt <= 0L) return ""
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    val pattern = when {
        updatedAt >= today - 24L * 60 * 60 * 1000 -> "HH:mm"
        updatedAt >= today - 6L * 24 * 60 * 60 * 1000 -> "EEE"
        else -> "d MMM"
    }
    val zoned = Instant.ofEpochMilli(updatedAt).atZone(zone)
    return cachedDrawerFormatter(pattern, locale).format(zoned).trimEnd('.').lowercase(locale)
}
