package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.DiffHighlight
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.LocalCodeFontSize
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Экран диффа файла (`19-2`, `58-1`, `58-2`, `76-2`) в Дизайн-системе 2.0:
 * - поддерживает [LocalCodeFontSize] для строк и номеров;
 * - светлый/тёмный адаптивный фон `c.low` + `c.greenSoft`/`c.redSoft`;
 * - баннер режима чтения для истории коммита (`76-2`);
 * - переключение в индекс / из индекса, откат отдельного ханка и всего файла.
 */
@Composable
internal fun DiffView(
    path: String,
    change: GitChange?,
    git: FilesGit?,
    version: Int,
    root: File,
    onRevert: (GitChange) -> Unit,
    file: File? = null,
    reverting: Boolean = false,
    onHunk: (Boolean) -> Unit = {},
    onEmpty: () -> Unit = {},
    history: (suspend () -> List<DiffRow>)? = null,
    onStageToggle: ((GitChange) -> Unit)? = null,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val codeSp = LocalCodeFontSize.current
    val rows by produceState<List<DiffRow>?>(null, path, version) {
        value = runSuspendCatching { if (history != null) history() else git?.diff(path) }.getOrNull().orEmpty()
    }
    var reverted by remember(path) { mutableStateOf(false) }
    var busy by remember(path) { mutableStateOf(false) }
    var pendingRevertHunkIdx by remember(path, version) { mutableStateOf<Int?>(null) }
    var pendingRevertFile by remember(path, version) { mutableStateOf(false) }
    val actionsBusy = busy || reverting
    LaunchedEffect(rows) { if (reverted && rows?.isEmpty() == true) onEmpty() }
    val name = path.substringAfterLast('/')

    Column(Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(ViewPadding)) {
        if (history != null) {
            DshNote(
                text = stringResource(R.string.fs_commit_readonly_note),
                kind = DshNoteKind.Info,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
            )
        }
        Row(
            Modifier.padding(top = 4.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileTile(name, false)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = Mono.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    buildAnnotatedString {
                        append(path)
                        if (change != null && change.added >= 0 && (change.added > 0 || change.deleted > 0)) {
                            append(" · ")
                            append(diffStat(change.added, change.deleted, c.ok, c.danger))
                        }
                    },
                    style = Dsh.type.footnote,
                    color = c.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (history == null && change != null && !change.conflicted && onStageToggle != null) {
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .clickable(enabled = !actionsBusy, role = Role.Button) { onStageToggle(change) }
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    DshTag(
                        text = stringResource(if (change.staged) R.string.fs_unstage else R.string.fs_stage),
                        bg = if (change.staged) c.greenSoft else c.blueSoft,
                        ink = if (change.staged) c.ok else c.accent,
                    )
                }
            }
        }
        val list = rows
        val hunks = remember(list) { list?.let { hunksOf(it).filter { h -> h.any { r -> r is DiffRow.Line } } }.orEmpty() }
        if (list != null && hunks.isEmpty() && history == null && change != null && change.added == 0 && change.deleted == 0) {
            Empty(stringResource(R.string.fs_empty_file))
        }
        if (hunks.isNotEmpty()) {
            val style = Mono.copy(fontSize = codeSp.sp, lineHeight = (codeSp * 1.65f).sp)
            val maxLineNumber = remember(hunks) {
                var max = 99
                for (h in hunks) {
                    for (r in h) {
                        val ln = (r as? DiffRow.Line)?.number ?: continue
                        if (ln > max) max = ln
                    }
                }
                max
            }
            val gutterWidth = rememberLineNumberGutterWidth(maxLineNumber, style, endPadding = 12.dp, startPadding = 8.dp, minWidth = 38.dp)
            hunks.forEachIndexed { hi, hunk ->
                val header = (hunk.first() as DiffRow.Hunk).text
                val confirmingHunk = pendingRevertHunkIdx == hi
                Row(
                    Modifier.padding(top = if (hi > 0) 14.dp else 0.dp, bottom = 6.dp).fillMaxWidth().heightIn(min = 44.dp).padding(start = 2.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val range = hunkNewRange(header)
                    Text(
                        when {
                            range == null -> header
                            range.second == 0 -> stringResource(R.string.fs_hunk_del, range.first)
                            range.second == 1 -> stringResource(R.string.fs_hunk_line, range.first)
                            else -> stringResource(R.string.fs_hunk_lines, range.first, range.first + range.second - 1)
                        },
                        style = Dsh.type.footnote,
                        color = c.soft,
                        modifier = Modifier.weight(1f),
                    )
                    if (change?.kind == ChangeKind.MODIFIED && !change.staged && !change.conflicted && file != null) {
                        KBtn(
                            stringResource(R.string.fs_hunk_revert),
                            { pendingRevertHunkIdx = if (confirmingHunk) null else hi },
                            kind = BtnKind.Ghost,
                            icon = DshGlyphs.Undo,
                            height = 40.dp,
                            radius = 12.dp,
                            fontSize = 13.5.sp,
                            horizontal = 12.dp,
                            enabled = !actionsBusy,
                        )
                    }
                }
                if (confirmingHunk && change?.kind == ChangeKind.MODIFIED && !change.staged && !change.conflicted && file != null) {
                    HunkRevertConfirmBanner(
                        enabled = !actionsBusy,
                        onCancel = { pendingRevertHunkIdx = null },
                        onConfirm = {
                            if (actionsBusy) return@HunkRevertConfirmBanner
                            pendingRevertHunkIdx = null
                            busy = true
                            scope.launch {
                                val ok = try {
                                    runSuspendCatching {
                                        withContext(Dispatchers.IO) {
                                            val doc = openForEdit(file, root).getOrNull() ?: return@withContext false
                                            val next = revertHunk(doc.text, hunk) ?: return@withContext false
                                            saveEdit(file, next, doc.crlf, doc.stamp, root = root, originalRaw = doc.originalRaw).getOrNull() is SaveResult.Saved
                                        }
                                    }.getOrDefault(false)
                                } finally {
                                    busy = false
                                }
                                if (ok) reverted = true
                                onHunk(ok)
                            }
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                }
                val bodyRows = hunk.drop(1)
                val pairedRanges by produceState<Map<Int, List<IntRange>>>(emptyMap(), bodyRows) {
                    value = withContext(Dispatchers.Default) {
                        val pairs = bodyRows.map { r -> if (r is DiffRow.Line) r.sign to r.text else ' ' to "" }
                        DiffHighlight.pairAdjacentLines(pairs)
                    }
                }
                val diffShape = RoundedCornerShape(DshSpace.buttonRadius)
                BoxWithConstraints(
                    Modifier.fillMaxWidth().clip(diffShape).background(c.low).border(1.dp, c.line, diffShape),
                ) {
                    Column(Modifier.horizontalScroll(rememberScrollState()).widthIn(min = maxWidth).padding(vertical = 8.dp)) {
                        bodyRows.forEachIndexed { idx, r ->
                            when (r) {
                                is DiffRow.Line -> {
                                    val (bg, ink, hlBg, prefix) = when (r.sign) {
                                        '+' -> QuadColor(c.greenSoft, c.ok, c.ok.copy(alpha = 0.22f), "+ ")
                                        '-' -> QuadColor(c.redSoft, c.danger, c.danger.copy(alpha = 0.22f), "- ")
                                        else -> QuadColor(Color.Transparent, c.ink, Color.Transparent, "  ")
                                    }
                                    val annotated = remember(r.text, pairedRanges[idx], ink, hlBg, prefix) {
                                        DiffHighlight.renderLine(
                                            line = r.text,
                                            changedRanges = pairedRanges[idx].orEmpty(),
                                            baseColor = ink,
                                            highlightBg = hlBg,
                                            prefix = prefix,
                                        )
                                    }
                                    Row(Modifier.fillMaxWidth().background(bg).padding(end = 14.dp)) {
                                        Text("${r.number}", style = style.copy(textAlign = TextAlign.End), color = c.muted, softWrap = false, maxLines = 1, modifier = Modifier.width(gutterWidth).padding(start = 8.dp, end = 12.dp))
                                        Text(annotated, style = style, softWrap = false)
                                    }
                                }
                                is DiffRow.NoNewline -> Row(Modifier.fillMaxWidth().padding(end = 14.dp)) {
                                    Text("", style = style.copy(textAlign = TextAlign.End), color = c.muted, softWrap = false, maxLines = 1, modifier = Modifier.width(gutterWidth).padding(start = 8.dp, end = 12.dp))
                                    Text("\\ No newline at end of file", style = style, color = c.muted, softWrap = false)
                                }
                                is DiffRow.Hunk -> Row(Modifier.fillMaxWidth().padding(end = 14.dp)) {
                                    Text("", style = style.copy(textAlign = TextAlign.End), color = c.muted, softWrap = false, maxLines = 1, modifier = Modifier.width(gutterWidth).padding(start = 8.dp, end = 12.dp))
                                    Text(r.text, style = style, color = c.muted, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (history != null && list?.isEmpty() == true) {
            Empty(stringResource(R.string.fs_commit_nodiff))
        }
        if (change != null && history == null) {
            DshButton(
                stringResource(R.string.fs_revert),
                { pendingRevertFile = !pendingRevertFile },
                Modifier.padding(top = 14.dp).fillMaxWidth(),
                kind = DshButtonKind.Ghost,
                enabled = !actionsBusy,
                icon = DshGlyphs.Undo,
            )
            if (pendingRevertFile) {
                Spacer(Modifier.height(6.dp))
                FileRevertConfirmBanner(
                    fileName = name,
                    enabled = !actionsBusy,
                    onCancel = { pendingRevertFile = false },
                    onConfirm = {
                        if (actionsBusy) return@FileRevertConfirmBanner
                        pendingRevertFile = false
                        onRevert(change)
                    },
                )
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

private data class QuadColor(val bg: Color, val ink: Color, val hlBg: Color, val prefix: String)
