package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.LocalCodeFontSize
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/** Пауза после ввода перед поиском по тексту: не читать проект на каждую букву. */
private const val GREP_DELAY_MS = 250L

private sealed interface SearchTextItem {
    val key: String

    data class FileHeader(val fileIndex: Int, val fh: FileHits, val hasRows: Boolean) : SearchTextItem {
        override val key: String = "th:$fileIndex:${fh.path}"
    }

    data class MatchRow(val fileIndex: Int, val fh: FileHits, val hitIndex: Int, val hit: TextHit, val lastInGroup: Boolean) : SearchTextItem {
        override val key: String = "tl:$fileIndex:${fh.path}:$hitIndex:${hit.line}:${hit.offset}"
    }

    data class MoreRow(val fileIndex: Int, val fh: FileHits) : SearchTextItem {
        override val key: String = "tm:$fileIndex:${fh.path}"
    }
}

/**
 * Поиск во всём проекте: «Файлы» — по имени и пути, «В тексте» — строки с запросом (от двух знаков, с паузой
 * [GREP_DELAY_MS] после ввода). Строка открывает правку файла на точном `(line, colStart)` совпадения.
 */
@Composable
internal fun SearchView(
    root: File,
    query: String,
    version: Int,
    changed: Map<String, GitChange>,
    search: FilesSearch?,
    onOpen: (File) -> Unit,
    onMore: (String) -> Unit,
    onHit: (path: String, hit: TextHit) -> Unit,
) {
    val c = Dsh.colors
    val focusManager = LocalFocusManager.current
    val q = query.trim()
    var glob by rememberSaveable { mutableStateOf("") }
    val globTrimmed = glob.trim()
    val walk by produceState<WalkFilesResult?>(null, root, version) {
        value = null
        value = withContext(Dispatchers.IO) { walkFilesTracked(root) }
    }
    val walking = walk == null
    val all = walk?.files.orEmpty()
    val walkCapped = walk?.capped == true
    val matchedFiles = remember(all, q, globTrimmed) {
        if (q.isEmpty()) emptyList()
        else all.filter { f ->
            val rel = relPath(root, f)
            rel.contains(q, ignoreCase = true) && (globTrimmed.isEmpty() || globMatches(rel, globTrimmed))
        }
    }
    val hits = remember(matchedFiles) { matchedFiles.take(200) }
    val hitsCapped = matchedFiles.size > 200
    // Быстрый поиск `rg` не зависит от завершения `walk`, чтобы не перезапускать подпроцесс (OPT-10).
    val fastAttempt by produceState<Pair<Boolean, TextSearch?>?>(null, q, globTrimmed, search, version) {
        value = null
        if (q.length < 2) return@produceState
        kotlinx.coroutines.delay(GREP_DELAY_MS)
        val fast = if (search != null) {
            runSuspendCatching {
                withContext(Dispatchers.IO) {
                    if (search.available()) search.search(q, globTrimmed, GREP_MAX_LINES) else null
                }
            }.getOrNull()
        } else null
        value = (fast != null) to fast
    }
    val fallbackText by produceState<TextSearch?>(null, fastAttempt, walk, q, globTrimmed) {
        value = null
        val loadedWalk = walk ?: return@produceState
        if (q.length < 2 || fastAttempt == null || fastAttempt?.first == true) return@produceState
        value = if (loadedWalk.files.isEmpty()) TextSearch(emptyList(), 0, capped = loadedWalk.capped)
        else withContext(Dispatchers.IO) {
            searchText(root, loadedWalk.files, q, glob = globTrimmed, walkCapped = loadedWalk.capped, active = { isActive })
        }
    }
    val text: TextSearch? = if (fastAttempt?.first == true) fastAttempt?.second else fallbackText
    val textSearching = q.length >= 2 && text == null
    val pendingResults = walking || textSearching
    val found = text?.files.orEmpty()
    val textRows = remember(found) {
        buildList {
            found.forEachIndexed { fileIdx, fh ->
                val shownHits = fh.hits.take(GREP_SHOW)
                val hasMore = fh.total > GREP_SHOW && fh.hits.size > GREP_SHOW
                add(SearchTextItem.FileHeader(fileIdx, fh, hasRows = shownHits.isNotEmpty() || hasMore))
                shownHits.forEachIndexed { hitIdx, h ->
                    val isLast = !hasMore && hitIdx == shownHits.lastIndex
                    add(SearchTextItem.MatchRow(fileIdx, fh, hitIdx, h, lastInGroup = isLast))
                }
                if (hasMore) {
                    add(SearchTextItem.MoreRow(fileIdx, fh))
                }
            }
        }
    }
    val globLabel = stringResource(R.string.fs_search_glob_label)
    val globPh = stringResource(R.string.fs_search_glob_ph)
    val globClear = stringResource(R.string.fs_search_glob_clear)
    val codeSp = LocalCodeFontSize.current
    val codeStyle = remember(codeSp) { TextStyle(fontFamily = DshFonts.mono, fontSize = codeSp.sp, lineHeight = (codeSp * 1.45f).sp) }
    var scopeTab by rememberSaveable { mutableIntStateOf(0) }
    val showFiles = scopeTab == 0 || scopeTab == 2
    val showText = scopeTab == 0 || scopeTab == 1

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(c.bg).imePadding(),
        contentPadding = ViewPadding,
    ) {
        item(key = "scope-tabs") {
            DshTabs(
                tabs = listOf(
                    stringResource(R.string.fs_search_tab_all),
                    stringResource(R.string.fs_search_tab_text),
                    stringResource(R.string.fs_search_tab_name),
                ),
                selectedIndex = scopeTab,
                onSelect = { scopeTab = it },
                scrollable = false,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }
        item(key = "glob-filter") {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp).heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(DshSpace.inputRadius)).background(c.low)
                    .border(1.dp, c.line, RoundedCornerShape(DshSpace.inputRadius))
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BasicTextField(
                    value = glob,
                    onValueChange = { glob = it.replace("\r", "").replace("\n", "") },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, lineHeight = 18.sp, color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp).semantics { contentDescription = globLabel },
                    decorationBox = { inner ->
                        if (glob.isEmpty()) {
                            Text(
                                globPh,
                                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, lineHeight = 18.sp),
                                color = c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    },
                )
                if (glob.isNotEmpty()) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape)
                            .clickable(role = Role.Button) { glob = "" }
                            .semantics { contentDescription = globClear },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(DshGlyphs.X, contentDescription = null, tint = c.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
        when {
            q.isEmpty() -> item(key = "empty-start") { Empty(stringResource(R.string.fs_search_start)) }
            ((!showFiles || hits.isEmpty()) && (!showText || found.isEmpty())) && !pendingResults -> item(key = "empty-nothing") {
                Empty(
                    stringResource(R.string.fs_nothing, q),
                    stringResource(if (walkCapped || text?.capped == true) R.string.fs_walk_capped else R.string.fs_nothing_hint),
                )
            }
            else -> {
                if (walkCapped || hitsCapped) {
                    item(key = "walk-capped") {
                        Text(
                            stringResource(R.string.fs_walk_capped),
                            style = Dsh.type.footnote,
                            color = c.warn,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                if (showFiles && hits.isNotEmpty()) {
                    item(key = "files-section") { Section(stringResource(R.string.fs_found), "${hits.size}") }
                    itemsIndexed(hits, key = { _, f -> "file:${f.absolutePath}" }, contentType = { _, _ -> "file-hit" }) { i, f ->
                        val rel = relPath(root, f)
                        DirectoryRowFrame(first = i == 0, last = i == hits.lastIndex) {
                            FileRow(f.name, rel, false, i == 0, changed[rel], onClick = { onOpen(f) }, onMore = { onMore(rel) })
                        }
                    }
                }
                val t = text
                if (showText && (textSearching || (walking && hits.isEmpty() && found.isEmpty()))) {
                    item(key = "text-searching") {
                        Text(
                            stringResource(R.string.fs_text_searching),
                            style = Dsh.type.footnote,
                            color = c.muted,
                            modifier = Modifier.fillMaxWidth().padding(top = 18.dp),
                            textAlign = TextAlign.Center,
                        )
                    }
                } else if (showText && t != null && t.files.isNotEmpty()) {
                    item(key = "text-section") {
                        Section(
                            stringResource(R.string.fs_in_text),
                            stringResource(
                                R.string.fs_in_text_count,
                                pluralStringResource(R.plurals.fs_lines_n, t.lines, t.lines),
                                pluralStringResource(R.plurals.fs_files_n, t.files.size, t.files.size),
                            ),
                        )
                    }
                    items(textRows, key = { it.key }, contentType = { it::class }) { row ->
                        when (row) {
                            is SearchTextItem.FileHeader -> {
                                val fh = row.fh
                                val name = fh.path.substringAfterLast('/')
                                Box(Modifier.padding(top = if (row.fileIndex > 0) 10.dp else 0.dp)) {
                                    DirectoryRowFrame(first = true, last = !row.hasRows) {
                                        Row(
                                            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                                .clickable(role = Role.Button) { fh.hits.firstOrNull()?.let { onHit(fh.path, it) } }
                                                .padding(start = 2.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            FileTile(name, false)
                                            Column(Modifier.weight(1f)) {
                                                Text(name, style = Dsh.type.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(fh.path, style = Dsh.type.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            Text("${fh.total}", style = Dsh.type.footnote, color = c.muted)
                                        }
                                    }
                                }
                            }
                            is SearchTextItem.MatchRow -> {
                                val h = row.hit
                                val label = stringResource(R.string.fs_text_line, h.line)
                                DirectoryRowFrame(first = false, last = row.lastInGroup) {
                                    Column {
                                        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                                        Row(
                                            Modifier.fillMaxWidth().heightIn(min = 40.dp)
                                                .clickable(role = Role.Button) { onHit(row.fh.path, h) }
                                                .semantics { contentDescription = label }
                                                .padding(end = 6.dp, top = 4.dp, bottom = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                "${h.line}",
                                                style = codeStyle.copy(textAlign = TextAlign.End),
                                                color = c.muted,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.width(48.dp).padding(end = 10.dp),
                                            )
                                            val shown = remember(h, c) {
                                                buildAnnotatedString {
                                                    append(h.snippet)
                                                    val safeStart = h.start.coerceIn(0, h.snippet.length)
                                                    val safeEnd = h.end.coerceIn(safeStart, h.snippet.length)
                                                    addStyle(SpanStyle(background = c.blueSoft, color = c.accent, fontWeight = FontWeight.Medium), safeStart, safeEnd)
                                                }
                                            }
                                            Text(shown, style = codeStyle, color = c.soft, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                            is SearchTextItem.MoreRow -> {
                                val fh = row.fh
                                DirectoryRowFrame(first = false, last = true) {
                                    Column {
                                        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                                        Text(
                                            stringResource(R.string.fs_text_more, fh.total - GREP_SHOW),
                                            style = Dsh.type.footnote,
                                            color = c.accent,
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
                                                .clickable(role = Role.Button) { onHit(fh.path, fh.hits[GREP_SHOW]) }
                                                .padding(start = 48.dp, end = 6.dp)
                                                .wrapContentHeight(Alignment.CenterVertically),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (t.lines >= GREP_MAX_LINES || (t.capped && !walkCapped)) {
                        item(key = "text-capped") {
                            Text(
                                stringResource(R.string.fs_text_capped, GREP_MAX_LINES),
                                style = Dsh.type.footnote,
                                color = c.muted,
                                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
        item(key = "nav-spacer") { Spacer(Modifier.navigationBarsPadding()) }
    }
}
