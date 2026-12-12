package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.DiffHighlight
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Построчный комментарий ревью для отправки агенту в чат. */
data class DiffLineComment(
    val path: String,
    val lineNumber: Int,
    val codeLine: String,
    val note: String,
)

/** Собрать структурированный промпт для агента из построчных комментариев Diff Review. */
fun formatDiffReviewCommentsPrompt(comments: List<DiffLineComment>): String = buildString {
    append("Please address these diff review comments:\n")
    comments.forEachIndexed { idx, c ->
        append("${idx + 1}. `${c.path}:${c.lineNumber}`")
        if (c.codeLine.isNotBlank()) append(" (`${c.codeLine.trim().take(80)}`)")
        append(": ${c.note.trim()}\n")
    }
}.trimEnd()

private data class ProcessedHunk(
    val index: Int,
    val header: String,
    val raw: List<DiffRow>,
    val bodyRows: List<DiffRow>,
    val pairedRanges: Map<Int, List<IntRange>>,
)

private data class ActiveCommentTarget(
    val path: String,
    val hunkIndex: Int,
    val rowIndex: Int,
    val lineNumber: Int,
    val codeLine: String,
)

private sealed interface ReviewListItem {
    val key: String

    data class FileHeader(val change: GitChange) : ReviewListItem {
        override val key: String = "file:${change.path}"
    }

    data class HunkHeader(val change: GitChange, val hunk: ProcessedHunk) : ReviewListItem {
        override val key: String = "hunk:${change.path}:${hunk.index}"
    }

    data class CodeRow(
        val change: GitChange,
        val hunkIndex: Int,
        val rowIndex: Int,
        val row: DiffRow,
        val changedRanges: List<IntRange>,
        val firstInHunk: Boolean,
        val lastInHunk: Boolean,
    ) : ReviewListItem {
        override val key: String = "row:${change.path}:$hunkIndex:$rowIndex"
    }
}

/**
 * Мультифайловый Diff Review: виртуализированный `LazyColumn` без `IntrinsicSize.Max`,
 * фоновая intra-line LCS подсветка (`Dispatchers.Default`), selective `Stage` / `Unstage` файла или ханка,
 * защищённый откат ханка с подтверждением и инлайн-комментарии прямо под нажатой строкой.
 */
@Composable
fun MultiFileDiffReviewScreen(
    info: GitInfo,
    root: File,
    git: FilesGit?,
    version: Int,
    onRefresh: () -> Unit,
    onSendComments: (String) -> Unit,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val comments = remember { mutableStateListOf<DiffLineComment>() }
    var activeComment by remember { mutableStateOf<ActiveCommentTarget?>(null) }
    var commentDraft by remember { mutableStateOf("") }
    var pendingRevertHunk by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val processedByPath = remember { mutableStateMapOf<String, List<ProcessedHunk>>() }
    var busyPath by remember { mutableStateOf<String?>(null) }

    val hunkRevertedMsg = stringResource(R.string.fs_hunk_done)
    val hunkStaleMsg = stringResource(R.string.fs_hunk_stale)
    val stagedMsg = stringResource(R.string.fs_staged_toast)
    val unstagedMsg = stringResource(R.string.fs_unstaged_toast)

    LaunchedEffect(info.changes, version, git) {
        val currentPaths = info.changes.mapTo(HashSet()) { it.path }
        processedByPath.keys.retainAll(currentPaths)
        for (ch in info.changes) {
            val rows = runSuspendCatching { git?.diff(ch.path).orEmpty() }.getOrDefault(emptyList())
            val hunks = withContext(Dispatchers.Default) {
                hunksOf(rows)
                    .filter { h -> h.any { it is DiffRow.Line } }
                    .mapIndexed { idx, hunk ->
                        val header = (hunk.firstOrNull() as? DiffRow.Hunk)?.text.orEmpty()
                        val bodyRows = hunk.drop(1)
                        val linePairs = bodyRows.map { r -> if (r is DiffRow.Line) r.sign to r.text else ' ' to "" }
                        ProcessedHunk(
                            index = idx,
                            header = header,
                            raw = hunk,
                            bodyRows = bodyRows,
                            pairedRanges = DiffHighlight.pairAdjacentLines(linePairs),
                        )
                    }
            }
            processedByPath[ch.path] = hunks
        }
    }

    val flatItems = remember(info.changes, processedByPath.toMap()) {
        buildList {
            for (ch in info.changes) {
                add(ReviewListItem.FileHeader(ch))
                val hunks = processedByPath[ch.path].orEmpty()
                for (hunk in hunks) {
                    add(ReviewListItem.HunkHeader(ch, hunk))
                    hunk.bodyRows.forEachIndexed { rowIdx, row ->
                        add(
                            ReviewListItem.CodeRow(
                                change = ch,
                                hunkIndex = hunk.index,
                                rowIndex = rowIdx,
                                row = row,
                                changedRanges = hunk.pairedRanges[rowIdx].orEmpty(),
                                firstInHunk = rowIdx == 0,
                                lastInHunk = rowIdx == hunk.bodyRows.lastIndex,
                            ),
                        )
                    }
                }
            }
        }
    }

    val monoStyle = remember { TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 20.sp) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(c.bg)
            .imePadding(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (comments.isNotEmpty()) {
            item(key = "comments-summary") {
                CommentsSummaryCard(
                    comments = comments,
                    onRemove = { idx -> comments.removeAt(idx) },
                    onSend = {
                        val prompt = formatDiffReviewCommentsPrompt(comments.toList())
                        comments.clear()
                        onSendComments(prompt)
                    },
                )
            }
        }

        items(flatItems, key = { it.key }, contentType = { it::class }) { item ->
            when (item) {
                is ReviewListItem.FileHeader -> {
                    val ch = item.change
                    FileDiffHeaderCard(
                        change = ch,
                        git = git,
                        busyPath = busyPath,
                        onToggleStage = {
                            if (git == null || busyPath != null) return@FileDiffHeaderCard
                            busyPath = ch.path
                            scope.launch {
                                val ok = runSuspendCatching {
                                    if (ch.staged) git.unstage(ch.path) else git.stage(ch.path)
                                }.getOrDefault(false)
                                busyPath = null
                                if (ok) {
                                    onToast(if (ch.staged) unstagedMsg else stagedMsg)
                                    onRefresh()
                                }
                            }
                        },
                        onRevertFile = {
                            if (git == null || busyPath != null) return@FileDiffHeaderCard
                            busyPath = ch.path
                            scope.launch {
                                val ok = runSuspendCatching { git.revert(ch) }.getOrDefault(false)
                                busyPath = null
                                if (ok) onRefresh()
                            }
                        },
                    )
                }

                is ReviewListItem.HunkHeader -> {
                    val ch = item.change
                    val hunk = item.hunk
                    val hunkId = ch.path to hunk.index
                    val confirming = pendingRevertHunk == hunkId
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 40.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                hunk.header,
                                style = monoStyle,
                                color = c.t3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (git != null && ch.kind == ChangeKind.MODIFIED) {
                                KBtn(
                                    stringResource(R.string.fs_stage_hunk),
                                    {
                                        if (busyPath != null) return@KBtn
                                        busyPath = ch.path
                                        scope.launch {
                                            val ok = runSuspendCatching { git.stageHunk(ch.path, hunk.raw) }.getOrDefault(false)
                                            busyPath = null
                                            if (ok) {
                                                onToast(stagedMsg)
                                                onRefresh()
                                            }
                                        }
                                    },
                                    kind = BtnKind.Ghost,
                                    height = 40.dp,
                                    radius = 10.dp,
                                    fontSize = 12.sp,
                                    horizontal = 10.dp,
                                    enabled = busyPath == null,
                                )
                                KBtn(
                                    stringResource(R.string.fs_hunk_revert),
                                    { pendingRevertHunk = if (confirming) null else hunkId },
                                    kind = BtnKind.Ghost,
                                    ink = c.danger,
                                    height = 40.dp,
                                    radius = 10.dp,
                                    fontSize = 12.sp,
                                    horizontal = 10.dp,
                                    enabled = busyPath == null,
                                )
                            }
                        }
                        if (confirming) {
                            HunkRevertConfirmBanner(
                                enabled = busyPath == null,
                                onCancel = { pendingRevertHunk = null },
                                onConfirm = {
                                    if (busyPath != null) return@HunkRevertConfirmBanner
                                    pendingRevertHunk = null
                                    busyPath = ch.path
                                    scope.launch {
                                        val ok = runSuspendCatching {
                                            val targetFile = WorkspacePathGuard.resolveInside(root, ch.path, allowRoot = false)
                                                ?: return@runSuspendCatching false
                                            withContext(Dispatchers.IO) {
                                                val doc = openForEdit(targetFile, root).getOrNull() ?: return@withContext false
                                                val next = revertHunk(doc.text, hunk.raw) ?: return@withContext false
                                                saveEdit(targetFile, next, doc.crlf, doc.stamp, root = root).getOrNull() is SaveResult.Saved
                                            }
                                        }.getOrDefault(false)
                                        busyPath = null
                                        onToast(if (ok) hunkRevertedMsg else hunkStaleMsg)
                                        if (ok) onRefresh()
                                    }
                                },
                            )
                        }
                    }
                }

                is ReviewListItem.CodeRow -> {
                    val isCommented = activeComment?.let {
                        it.path == item.change.path && it.hunkIndex == item.hunkIndex && it.rowIndex == item.rowIndex
                    } == true
                    val shape = RoundedCornerShape(
                        topStart = if (item.firstInHunk) 12.dp else 0.dp,
                        topEnd = if (item.firstInHunk) 12.dp else 0.dp,
                        bottomStart = if (item.lastInHunk && !isCommented) 12.dp else 0.dp,
                        bottomEnd = if (item.lastInHunk && !isCommented) 12.dp else 0.dp,
                    )
                    Column(Modifier.fillMaxWidth()) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .background(c.termBg)
                                .padding(
                                    top = if (item.firstInHunk) 6.dp else 0.dp,
                                    bottom = if (item.lastInHunk) 6.dp else 0.dp,
                                ),
                        ) {
                            when (val r = item.row) {
                                is DiffRow.Line -> {
                                    val bg = when (r.sign) {
                                        '+' -> c.okSoft
                                        '-' -> c.dangerSoft
                                        else -> Color.Transparent
                                    }
                                    val fg = when (r.sign) {
                                        '+' -> c.ok
                                        '-' -> c.danger
                                        else -> c.termText
                                    }
                                    val hlBg = when (r.sign) {
                                        '+' -> c.ok.copy(alpha = 0.24f)
                                        '-' -> c.danger.copy(alpha = 0.24f)
                                        else -> Color.Transparent
                                    }
                                    val prefix = when (r.sign) {
                                        '+' -> "+ "
                                        '-' -> "− "
                                        else -> "  "
                                    }
                                    val annotated = remember(r.text, item.changedRanges, fg, hlBg, prefix) {
                                        DiffHighlight.renderLine(
                                            line = r.text,
                                            changedRanges = item.changedRanges,
                                            baseColor = fg,
                                            highlightBg = hlBg,
                                            prefix = prefix,
                                        )
                                    }
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .background(bg)
                                            .clickable(role = Role.Button) {
                                                activeComment = if (isCommented) null else ActiveCommentTarget(
                                                    path = item.change.path,
                                                    hunkIndex = item.hunkIndex,
                                                    rowIndex = item.rowIndex,
                                                    lineNumber = r.number,
                                                    codeLine = r.text,
                                                )
                                                commentDraft = ""
                                            }
                                            .padding(end = 12.dp, top = 1.dp, bottom = 1.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            "${r.number}",
                                            style = monoStyle.copy(textAlign = TextAlign.End),
                                            color = c.t3.copy(alpha = 0.8f),
                                            modifier = Modifier.width(38.dp).padding(end = 10.dp),
                                        )
                                        Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                                            Text(annotated, style = monoStyle, softWrap = false)
                                        }
                                    }
                                }

                                is DiffRow.NoNewline -> Text(
                                    "\\ No newline at end of file",
                                    style = monoStyle,
                                    color = c.t3,
                                    modifier = Modifier.padding(start = 46.dp, end = 12.dp),
                                )

                                is DiffRow.Hunk -> Unit
                            }
                        }

                        if (isCommented) {
                            val target = activeComment!!
                            InlineDiffCommentEditor(
                                path = target.path,
                                lineNumber = target.lineNumber,
                                draft = commentDraft,
                                onDraftChange = { commentDraft = it },
                                onCancel = {
                                    activeComment = null
                                    commentDraft = ""
                                },
                                onAdd = {
                                    val clean = commentDraft.trim()
                                    if (clean.isNotEmpty()) {
                                        comments += DiffLineComment(target.path, target.lineNumber, target.codeLine, clean)
                                    }
                                    activeComment = null
                                    commentDraft = ""
                                },
                            )
                        }
                    }
                }
            }
        }

        item(key = "nav-spacer") { Spacer(Modifier.navigationBarsPadding()) }
    }
}

@Composable
private fun CommentsSummaryCard(
    comments: List<DiffLineComment>,
    onRemove: (Int) -> Unit,
    onSend: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.accentSoft)
            .border(1.dp, c.accent.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.fs_review_comments_ready, comments.size),
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
            color = c.accent,
        )
        comments.forEachIndexed { idx, item ->
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "${item.path}:${item.lineNumber} — ${item.note}",
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                    color = c.t1,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { onRemove(idx) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(DshGlyphs.X, stringResource(R.string.fs_cancel), tint = c.t2, modifier = Modifier.size(16.dp))
                }
            }
        }
        KBtn(
            stringResource(R.string.fs_review_send_comments),
            onSend,
            Modifier.fillMaxWidth(),
            kind = BtnKind.Primary,
            icon = DshGlyphs.Spark,
            height = 44.dp,
            radius = 12.dp,
        )
    }
}

@Composable
private fun FileDiffHeaderCard(
    change: GitChange,
    git: FilesGit?,
    busyPath: String?,
    onToggleStage: () -> Unit,
    onRevertFile: () -> Unit,
) {
    val c = Dsh.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.s1)
            .border(1.dp, c.line, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                change.path,
                style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                color = c.t1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "+${change.added.coerceAtLeast(0)} −${change.deleted.coerceAtLeast(0)}" +
                    if (change.staged) " · ${stringResource(R.string.fs_staged_badge)}" else "",
                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp),
                color = if (change.staged) c.ok else c.t3,
            )
        }
        if (git != null) {
            KBtn(
                stringResource(if (change.staged) R.string.fs_unstage else R.string.fs_stage),
                onToggleStage,
                kind = if (change.staged) BtnKind.Ghost else BtnKind.Primary,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 12.dp,
                enabled = busyPath == null,
                busy = busyPath == change.path,
            )
            KBtn(
                stringResource(R.string.fs_hunk_revert),
                onRevertFile,
                kind = BtnKind.Ghost,
                ink = c.danger,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 10.dp,
                enabled = busyPath == null,
            )
        }
    }
}

@Composable
private fun HunkRevertConfirmBanner(
    enabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.dangerSoft)
            .border(1.dp, c.danger.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.fs_hunk_revert_confirm),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.sp),
            color = c.danger,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KBtn(
                stringResource(R.string.fs_cancel),
                onCancel,
                Modifier.weight(1f),
                kind = BtnKind.Ghost,
                height = 40.dp,
                radius = 10.dp,
                fontSize = 13.sp,
                enabled = enabled,
            )
            KBtn(
                stringResource(R.string.fs_hunk_revert_go),
                onConfirm,
                Modifier.weight(1.2f),
                kind = BtnKind.Danger,
                height = 40.dp,
                radius = 10.dp,
                fontSize = 13.sp,
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun InlineDiffCommentEditor(
    path: String,
    lineNumber: Int,
    draft: String,
    onDraftChange: (String) -> Unit,
    onCancel: () -> Unit,
    onAdd: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.s1)
            .border(1.dp, c.accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.fs_review_comment_for, path, lineNumber),
            style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 12.5.sp),
            color = c.accent,
        )
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(c.s2)
                .padding(12.dp),
        ) {
            if (draft.isEmpty()) {
                Text(
                    stringResource(R.string.fs_review_comment_hint),
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp),
                    color = c.t3,
                )
            }
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                textStyle = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, color = c.t1),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KBtn(
                stringResource(R.string.fs_cancel),
                onCancel,
                Modifier.weight(1f),
                kind = BtnKind.Ghost,
                height = 40.dp,
                radius = 12.dp,
            )
            KBtn(
                stringResource(R.string.fs_review_comment_add),
                onAdd,
                Modifier.weight(1.2f),
                kind = BtnKind.Primary,
                height = 40.dp,
                radius = 12.dp,
                enabled = draft.isNotBlank(),
            )
        }
    }
}
