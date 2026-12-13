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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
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
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/** Пауза после ввода перед поиском по тексту: не читать проект на каждую букву. */
private const val GREP_DELAY_MS = 250L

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
    val q = query.trim()
    var glob by rememberSaveable { mutableStateOf("") }
    val globTrimmed = glob.trim()
    val walk by produceState(WalkFilesResult(emptyList(), capped = false), root, version) {
        value = withContext(Dispatchers.IO) { walkFilesTracked(root) }
    }
    val all = walk.files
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
        if (q.length < 2 || fastAttempt == null || fastAttempt?.first == true) return@produceState
        value = if (all.isEmpty()) TextSearch(emptyList(), 0, capped = walk.capped)
        else withContext(Dispatchers.IO) {
            searchText(root, all, q, glob = globTrimmed, walkCapped = walk.capped, active = { isActive })
        }
    }
    val text: TextSearch? = if (fastAttempt?.first == true) fastAttempt?.second else fallbackText
    val searching = q.length >= 2 && text == null
    Column(Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(ViewPadding)) {
        val globLabel = stringResource(R.string.fs_search_glob_label)
        val globPh = stringResource(R.string.fs_search_glob_ph)
        val globClear = stringResource(R.string.fs_search_glob_clear)
        Row(
            Modifier.fillMaxWidth().padding(bottom = 10.dp).heightIn(min = 40.dp)
                .clip(RoundedCornerShape(10.dp)).background(c.s2)
                .border(1.dp, c.line, RoundedCornerShape(10.dp))
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BasicTextField(
                value = glob,
                onValueChange = { glob = it.replace("\r", "").replace("\n", "") },
                singleLine = true,
                textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, lineHeight = 18.sp, color = c.t1),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.weight(1f).padding(vertical = 8.dp).semantics { contentDescription = globLabel },
                decorationBox = { inner ->
                    if (glob.isEmpty()) {
                        Text(
                            globPh,
                            style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, lineHeight = 18.sp),
                            color = c.t3,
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
                    Icon(DshGlyphs.X, contentDescription = null, tint = c.t3, modifier = Modifier.size(16.dp))
                }
            }
        }
        val found = text?.files.orEmpty()
        when {
            q.isEmpty() -> Empty(stringResource(R.string.fs_search_start))
            hits.isEmpty() && found.isEmpty() && !searching -> Empty(
                stringResource(R.string.fs_nothing, q),
                stringResource(if (walk.capped || text?.capped == true) R.string.fs_walk_capped else R.string.fs_nothing_hint),
            )
            else -> {
                if (walk.capped || hitsCapped) {
                    Text(
                        stringResource(R.string.fs_walk_capped),
                        style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp, lineHeight = 17.sp),
                        color = c.warn,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        textAlign = TextAlign.Center,
                    )
                }
                if (hits.isNotEmpty()) {
                    Section(stringResource(R.string.fs_found), "${hits.size}")
                    Group {
                        hits.forEachIndexed { i, f ->
                            val rel = relPath(root, f)
                            FileRow(f.name, rel, false, i == 0, changed[rel], onClick = { onOpen(f) }, onMore = { onMore(rel) })
                        }
                    }
                }
                val t = text
                if (searching) {
                    Text(
                        stringResource(R.string.fs_text_searching),
                        style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                        color = c.t3,
                        modifier = Modifier.fillMaxWidth().padding(top = 18.dp),
                        textAlign = TextAlign.Center,
                    )
                } else if (t != null && t.files.isNotEmpty()) {
                    Section(
                        stringResource(R.string.fs_in_text),
                        stringResource(
                            R.string.fs_in_text_count,
                            pluralStringResource(R.plurals.fs_lines_n, t.lines, t.lines),
                            pluralStringResource(R.plurals.fs_files_n, t.files.size, t.files.size),
                        ),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        t.files.forEach { fh -> TextHitsGroup(fh, onHit) }
                    }
                    if (t.lines >= GREP_MAX_LINES || (t.capped && !walk.capped)) Text(
                        stringResource(R.string.fs_text_capped, GREP_MAX_LINES),
                        style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp, lineHeight = 17.sp),
                        color = c.t3,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

/** `.fg`: файл (иконка, имя, путь, сколько строк) и строки с совпадением; найденное подсвечено, как в правке. */
@Composable
private fun TextHitsGroup(fh: FileHits, onHit: (String, TextHit) -> Unit) {
    val c = Dsh.colors
    val name = fh.path.substringAfterLast('/')
    Group {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .clickable(role = Role.Button) { fh.hits.firstOrNull()?.let { onHit(fh.path, it) } }
                .padding(start = 12.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileTile(name, false)
            Column(Modifier.weight(1f)) {
                Text(
                    name,
                    style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 14.5.sp, lineHeight = 19.sp),
                    color = c.t1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    fh.path,
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.sp, lineHeight = 15.5.sp),
                    color = c.t3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text("${fh.total}", style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp), color = c.t3)
        }
        val code = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.5.sp, lineHeight = 18.sp)
        fh.hits.take(GREP_SHOW).forEach { h ->
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            val label = stringResource(R.string.fs_text_line, h.line)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 40.dp)
                    .clickable(role = Role.Button) { onHit(fh.path, h) }
                    .semantics { contentDescription = label }
                    .padding(end = 14.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${h.line}",
                    style = code.copy(textAlign = TextAlign.End),
                    color = c.t3,
                    maxLines = 1,
                    modifier = Modifier.width(52.dp).padding(end = 12.dp),
                )
                val shown = remember(h, c) {
                    buildAnnotatedString {
                        append(h.snippet)
                        val safeStart = h.start.coerceIn(0, h.snippet.length)
                        val safeEnd = h.end.coerceIn(safeStart, h.snippet.length)
                        addStyle(SpanStyle(background = c.accentSoft, color = c.t1), safeStart, safeEnd)
                    }
                }
                Text(shown, style = code, color = c.t2, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
        if (fh.total > GREP_SHOW && fh.hits.size > GREP_SHOW) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            Text(
                stringResource(R.string.fs_text_more, fh.total - GREP_SHOW),
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                color = c.accent,
                modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
                    .clickable(role = Role.Button) { onHit(fh.path, fh.hits[GREP_SHOW]) }
                    .padding(start = 52.dp, end = 14.dp)
                    .wrapContentHeight(Alignment.CenterVertically),
            )
        }
    }
}
