package com.dsh.feature.files

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshDivider
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetScaffold
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.LocalCodeFontSize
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
fun formatDiffReviewCommentsPrompt(
    comments: List<DiffLineComment>,
    header: String = "Please address these diff review comments:",
): String = buildString {
    append(header.trimEnd())
    append('\n')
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
    val fileIndex: Int,
    val path: String,
    val hunkIndex: Int,
    val rowIndex: Int,
    val lineNumber: Int,
    val codeLine: String,
)

private sealed interface ReviewListItem {
    val key: String

    data class FileHeader(val fileIndex: Int, val change: GitChange) : ReviewListItem {
        override val key: String = "file:$fileIndex:${change.path}"
    }

    data class HunkHeader(val fileIndex: Int, val change: GitChange, val hunk: ProcessedHunk) : ReviewListItem {
        override val key: String = "hunk:$fileIndex:${change.path}:${hunk.index}"
    }

    data class CodeRow(
        val fileIndex: Int,
        val change: GitChange,
        val hunkIndex: Int,
        val rowIndex: Int,
        val row: DiffRow,
        val changedRanges: List<IntRange>,
        val firstInHunk: Boolean,
        val lastInHunk: Boolean,
    ) : ReviewListItem {
        override val key: String = "row:$fileIndex:${change.path}:$hunkIndex:$rowIndex"
    }
}

/**
 * Мультифайловый Diff Review (`19-3`, `58-1`, `58-2`, `76-3`, `76-4`) в Дизайн-системе 2.0:
 * виртуализированный `LazyColumn`, [LocalCodeFontSize], адаптивные поверхности `c.low`/`c.greenSoft`/`c.redSoft`,
 * selective Stage/Unstage, защищённый откат ханка, инлайн-комментарии и пакетная отправка (`76-4`).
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
    onFinishReview: ((GitInfo) -> Unit)? = null,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val codeSp = LocalCodeFontSize.current
    val comments = remember { mutableStateListOf<DiffLineComment>() }
    var activeComment by remember { mutableStateOf<ActiveCommentTarget?>(null) }
    var commentDraft by remember { mutableStateOf("") }
    var batchSheetOpen by remember { mutableStateOf(false) }
    var pendingRevertHunk by remember { mutableStateOf<Triple<Int, String, Int>?>(null) }
    var pendingRevertFile by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var processedState by remember { mutableStateOf<Pair<Boolean, Map<String, List<ProcessedHunk>>>>(false to emptyMap()) }
    var loadingScope by remember { mutableStateOf(true) }
    var busyPath by remember { mutableStateOf<String?>(null) }
    // Разделение диффа на `index -> worktree` (Unstaged) и `HEAD -> index` (Staged) для точного stage/unstage ханков (DSH-031).
    var showStagedDiff by remember { mutableStateOf(false) }

    val hunkRevertedMsg = stringResource(R.string.fs_hunk_done)
    val hunkStaleMsg = stringResource(R.string.fs_hunk_stale)
    val stagedMsg = stringResource(R.string.fs_staged_toast)
    val unstagedMsg = stringResource(R.string.fs_unstaged_toast)
    val stageFailedMsg = stringResource(R.string.fs_stage_failed)
    val unstageFailedMsg = stringResource(R.string.fs_unstage_failed)
    val revertedMsg = stringResource(R.string.fs_reverted)
    val revertFailedMsg = stringResource(R.string.fs_revert_failed)
    val reviewPromptHeader = stringResource(R.string.fs_review_comments_prompt_header)

    LaunchedEffect(info.changes, version, git, showStagedDiff) {
        activeComment = null
        commentDraft = ""
        pendingRevertHunk = null
        pendingRevertFile = null
        if (processedState.first != showStagedDiff) {
            processedState = showStagedDiff to emptyMap()
        }
        loadingScope = true
        val next = LinkedHashMap<String, List<ProcessedHunk>>()
        for (ch in info.changes) {
            if (ch.path in next) continue
            val rows = runSuspendCatching {
                if (showStagedDiff) git?.diffStaged(ch.path).orEmpty()
                else git?.diffUnstaged(ch.path).orEmpty()
            }.getOrDefault(emptyList())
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
            next[ch.path] = hunks
        }
        processedState = showStagedDiff to next
        loadingScope = false
    }

    val processedByPath = if (processedState.first == showStagedDiff) processedState.second else emptyMap()
    val flatItems = remember(info.changes, processedByPath, showStagedDiff) {
        buildList {
            info.changes.forEachIndexed { fileIndex, ch ->
                val hunks = processedByPath[ch.path].orEmpty()
                val matchesScope = if (showStagedDiff) {
                    ch.staged || hunks.isNotEmpty()
                } else {
                    !ch.staged || hunks.isNotEmpty()
                }
                if (!matchesScope) return@forEachIndexed
                add(ReviewListItem.FileHeader(fileIndex, ch))
                for (hunk in hunks) {
                    add(ReviewListItem.HunkHeader(fileIndex, ch, hunk))
                    hunk.bodyRows.forEachIndexed { rowIdx, row ->
                        add(
                            ReviewListItem.CodeRow(
                                fileIndex = fileIndex,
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

    val monoStyle = remember(codeSp) { TextStyle(fontFamily = DshFonts.mono, fontSize = codeSp.sp, lineHeight = (codeSp * 1.55f).sp) }
    val maxLineNumber = remember(flatItems) {
        var max = 99
        for (item in flatItems) {
            val ln = ((item as? ReviewListItem.CodeRow)?.row as? DiffRow.Line)?.number ?: continue
            if (ln > max) max = ln
        }
        max
    }
    val lineNumWidth = rememberLineNumberGutterWidth(
        maxLineNumber = maxLineNumber,
        style = monoStyle,
        endPadding = 10.dp,
        startPadding = 6.dp,
        minWidth = 42.dp,
    )

    DshSheetScaffold(
        sheet = if (batchSheetOpen && comments.isNotEmpty()) {
            {
                ReviewCommentsBatchSheet(
                    comments = comments.toList(),
                    defaultInstruction = reviewPromptHeader,
                    onUpdateComment = { idx, newNote ->
                        if (idx in comments.indices) {
                            comments[idx] = comments[idx].copy(note = newNote)
                        }
                    },
                    onRemoveComment = { idx ->
                        if (idx in comments.indices) {
                            comments.removeAt(idx)
                            if (comments.isEmpty()) batchSheetOpen = false
                        }
                    },
                    onClearAll = {
                        comments.clear()
                        batchSheetOpen = false
                    },
                    onSendBatch = { instruction ->
                        val prompt = formatDiffReviewCommentsPrompt(comments.toList(), instruction)
                        comments.clear()
                        batchSheetOpen = false
                        onSendComments(prompt)
                    },
                    onDismiss = { batchSheetOpen = false },
                )
            }
        } else null,
        onDismiss = { batchSheetOpen = false },
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxSize().background(c.bg).imePadding()) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().background(c.bg),
                contentPadding = PaddingValues(horizontal = DshSpace.screenMargin, vertical = 12.dp),
            ) {
                item(key = "diff-scope-toggle") {
                    DshTabs(
                        tabs = listOf(stringResource(R.string.fs_diff_unstaged), stringResource(R.string.fs_diff_staged)),
                        selectedIndex = if (showStagedDiff) 1 else 0,
                        onSelect = { idx -> showStagedDiff = idx == 1 },
                        scrollable = false,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                }
                if (onFinishReview != null && info.changes.isNotEmpty()) {
                    item(key = "finish-review-cta") {
                        Box(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                            DshButton(
                                text = stringResource(R.string.fs_finish_review),
                                onClick = { onFinishReview(info) },
                                modifier = Modifier.fillMaxWidth(),
                                kind = DshButtonKind.Primary,
                            )
                        }
                    }
                }
                if (comments.isNotEmpty()) {
                    item(key = "comments-summary") {
                        CommentsSummaryCard(
                            comments = comments,
                            onRemove = { idx -> comments.removeAt(idx) },
                            onSend = {
                                val prompt = formatDiffReviewCommentsPrompt(comments.toList(), reviewPromptHeader)
                                comments.clear()
                                onSendComments(prompt)
                            },
                            onOpenBatchSheet = { batchSheetOpen = true },
                        )
                    }
                }

                if (!loadingScope && flatItems.isEmpty()) {
                    item(key = "empty-scope") {
                        Empty(stringResource(if (showStagedDiff) R.string.fs_diff_staged_empty else R.string.fs_diff_unstaged_empty))
                    }
                }

                items(flatItems, key = { it.key }, contentType = { it::class }) { item ->
                    when (item) {
                        is ReviewListItem.FileHeader -> {
                            val ch = item.change
                            val fileId = item.fileIndex to ch.path
                            val confirmingFileRevert = pendingRevertFile == fileId
                            FileDiffHeaderCard(
                                change = ch,
                                stagedTab = showStagedDiff,
                                git = git,
                                busyPath = busyPath,
                                confirmingRevert = confirmingFileRevert,
                                onToggleStage = {
                                    if (git == null || busyPath != null || ch.conflicted) return@FileDiffHeaderCard
                                    val unstaging = showStagedDiff
                                    busyPath = ch.path
                                    scope.launch {
                                        val ok = try {
                                            runSuspendCatching {
                                                if (unstaging) git.unstage(ch.path, ch.oldPath) else git.stage(ch.path)
                                            }.getOrDefault(false)
                                        } finally {
                                            busyPath = null
                                        }
                                        if (ok) {
                                            onToast(if (unstaging) unstagedMsg else stagedMsg)
                                            onRefresh()
                                        } else {
                                            onToast(if (unstaging) unstageFailedMsg else stageFailedMsg)
                                        }
                                    }
                                },
                                onRequestRevert = {
                                    if (git == null || busyPath != null) return@FileDiffHeaderCard
                                    pendingRevertFile = if (confirmingFileRevert) null else fileId
                                },
                                onCancelRevert = { pendingRevertFile = null },
                                onConfirmRevert = {
                                    if (git == null || busyPath != null) return@FileDiffHeaderCard
                                    pendingRevertFile = null
                                    busyPath = ch.path
                                    scope.launch {
                                        val ok = try {
                                            runSuspendCatching { git.revert(ch) }.getOrDefault(false)
                                        } finally {
                                            busyPath = null
                                        }
                                        if (ok) {
                                            onToast(revertedMsg)
                                            onRefresh()
                                        } else {
                                            onToast(revertFailedMsg)
                                        }
                                    }
                                },
                            )
                        }

                        is ReviewListItem.HunkHeader -> {
                            val ch = item.change
                            val hunk = item.hunk
                            val hunkId = Triple(item.fileIndex, ch.path, hunk.index)
                            val confirming = pendingRevertHunk == hunkId
                            Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    hunk.header,
                                    style = monoStyle,
                                    color = c.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                )
                                if (git != null && ch.kind == ChangeKind.MODIFIED && !ch.conflicted) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        KBtn(
                                            stringResource(if (showStagedDiff) R.string.fs_unstage_hunk else R.string.fs_stage_hunk),
                                            {
                                                if (busyPath != null) return@KBtn
                                                val unstaging = showStagedDiff
                                                busyPath = ch.path
                                                scope.launch {
                                                    val ok = try {
                                                        runSuspendCatching {
                                                            if (unstaging) git.unstageHunk(ch.path, hunk.raw)
                                                            else git.stageHunk(ch.path, hunk.raw)
                                                        }.getOrDefault(false)
                                                    } finally {
                                                        busyPath = null
                                                    }
                                                    if (ok) {
                                                        onToast(if (unstaging) unstagedMsg else stagedMsg)
                                                        onRefresh()
                                                    } else {
                                                        onToast(if (unstaging) unstageFailedMsg else stageFailedMsg)
                                                    }
                                                }
                                            },
                                            Modifier.weight(1f),
                                            kind = BtnKind.Ghost,
                                            height = 40.dp,
                                            radius = DshSpace.chipRadius,
                                            fontSize = 12.5.sp,
                                            horizontal = 10.dp,
                                            enabled = busyPath == null,
                                        )
                                        if (!showStagedDiff) {
                                            KBtn(
                                                stringResource(R.string.fs_hunk_revert),
                                                { pendingRevertHunk = if (confirming) null else hunkId },
                                                Modifier.weight(1f),
                                                kind = BtnKind.Ghost,
                                                ink = c.danger,
                                                height = 40.dp,
                                                radius = DshSpace.chipRadius,
                                                fontSize = 12.5.sp,
                                                horizontal = 10.dp,
                                                enabled = busyPath == null,
                                            )
                                        }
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
                                                        saveEdit(targetFile, next, doc.crlf, doc.stamp, root = root, originalRaw = doc.originalRaw).getOrNull() is SaveResult.Saved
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
                                it.fileIndex == item.fileIndex && it.path == item.change.path && it.hunkIndex == item.hunkIndex && it.rowIndex == item.rowIndex
                            } == true
                            val shape = RoundedCornerShape(
                                topStart = if (item.firstInHunk) DshSpace.inputRadius else 0.dp,
                                topEnd = if (item.firstInHunk) DshSpace.inputRadius else 0.dp,
                                bottomStart = if (item.lastInHunk && !isCommented) DshSpace.inputRadius else 0.dp,
                                bottomEnd = if (item.lastInHunk && !isCommented) DshSpace.inputRadius else 0.dp,
                            )
                            Column(Modifier.fillMaxWidth()) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(shape)
                                        .background(c.low)
                                        .padding(
                                            top = if (item.firstInHunk) 6.dp else 0.dp,
                                            bottom = if (item.lastInHunk) 6.dp else 0.dp,
                                        ),
                                ) {
                                    when (val r = item.row) {
                                        is DiffRow.Line -> {
                                            val bg = when (r.sign) {
                                                '+' -> c.greenSoft
                                                '-' -> c.redSoft
                                                else -> Color.Transparent
                                            }
                                            val fg = when (r.sign) {
                                                '+' -> c.ok
                                                '-' -> c.danger
                                                else -> c.ink
                                            }
                                            val hlBg = when (r.sign) {
                                                '+' -> c.ok.copy(alpha = 0.22f)
                                                '-' -> c.danger.copy(alpha = 0.22f)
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
                                                            fileIndex = item.fileIndex,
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
                                                    color = c.muted,
                                                    softWrap = false,
                                                    maxLines = 1,
                                                    modifier = Modifier.width(lineNumWidth).padding(start = 6.dp, end = 10.dp),
                                                )
                                                Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                                                    Text(annotated, style = monoStyle, softWrap = false)
                                                }
                                            }
                                        }

                                        is DiffRow.NoNewline -> Text(
                                            "\\ No newline at end of file",
                                            style = monoStyle,
                                            color = c.muted,
                                            modifier = Modifier.padding(start = lineNumWidth, end = 12.dp),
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
                                        codeLine = target.codeLine,
                                    )
                                }
                            }
                        }
                    }
                }

                if (comments.isEmpty()) {
                    item(key = "nav-spacer") { Spacer(Modifier.navigationBarsPadding()) }
                }
            }

            if (comments.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().background(c.bg).navigationBarsPadding()) {
                    DshDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = DshSpace.screenMargin, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.fs_review_batch_title, comments.size),
                            style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        DshButton(
                            text = stringResource(R.string.fs_review_batch_send, comments.size),
                            onClick = { batchSheetOpen = true },
                            kind = DshButtonKind.Primary,
                            icon = DshGlyphs.Spark,
                        )
                    }
                }
            }
        }
    }
}
