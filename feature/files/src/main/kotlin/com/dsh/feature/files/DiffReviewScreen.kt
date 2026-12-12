package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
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

/**
 * Мультифайловый Diff Review: все изменённые файлы подряд, intra-line LCS подсветка,
 * selective `Stage` / `Unstage` файла или ханка, откат файла/ханка, и построчные комментарии -> агент.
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
    var activeCommentTarget by remember { mutableStateOf<Triple<String, Int, String>?>(null) }
    var commentDraft by remember { mutableStateOf("") }
    val diffsByPath = remember { mutableStateMapOf<String, List<DiffRow>>() }
    var busyPath by remember { mutableStateOf<String?>(null) }
    val hunkRevertedMsg = stringResource(R.string.fs_hunk_done)
    val hunkStaleMsg = stringResource(R.string.fs_hunk_stale)
    val stagedMsg = stringResource(R.string.fs_staged_toast)
    val unstagedMsg = stringResource(R.string.fs_unstaged_toast)

    LaunchedEffect(info.changes, version) {
        for (ch in info.changes) {
            val rows = runSuspendCatching { git?.diff(ch.path).orEmpty() }.getOrDefault(emptyList())
            diffsByPath[ch.path] = rows
        }
    }

    val monoStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 20.sp)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.bg)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (comments.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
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
                                .clickable(role = Role.Button) { comments.removeAt(idx) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(DshGlyphs.X, stringResource(R.string.fs_cancel), tint = c.t2, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                KBtn(
                    stringResource(R.string.fs_review_send_comments),
                    {
                        val prompt = formatDiffReviewCommentsPrompt(comments.toList())
                        comments.clear()
                        onSendComments(prompt)
                    },
                    Modifier.fillMaxWidth(),
                    kind = BtnKind.Primary,
                    icon = DshGlyphs.Spark,
                    height = 44.dp,
                    radius = 12.dp,
                )
            }
        }

        activeCommentTarget?.let { (targetPath, lineNo, codeLine) ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.s1)
                    .border(1.dp, c.accent.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.fs_review_comment_for, targetPath, lineNo),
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
                    if (commentDraft.isEmpty()) {
                        Text(stringResource(R.string.fs_review_comment_hint), style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp), color = c.t3)
                    }
                    BasicTextField(
                        value = commentDraft,
                        onValueChange = { commentDraft = it },
                        textStyle = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, color = c.t1),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KBtn(
                        stringResource(R.string.fs_cancel),
                        { activeCommentTarget = null; commentDraft = "" },
                        Modifier.weight(1f),
                        kind = BtnKind.Ghost,
                        height = 42.dp,
                        radius = 12.dp,
                    )
                    KBtn(
                        stringResource(R.string.fs_review_comment_add),
                        {
                            val clean = commentDraft.trim()
                            if (clean.isNotEmpty()) {
                                comments += DiffLineComment(targetPath, lineNo, codeLine, clean)
                            }
                            activeCommentTarget = null
                            commentDraft = ""
                        },
                        Modifier.weight(1.2f),
                        kind = BtnKind.Primary,
                        height = 42.dp,
                        radius = 12.dp,
                        enabled = commentDraft.isNotBlank(),
                    )
                }
            }
        }

        info.changes.forEach { ch ->
            val rows = diffsByPath[ch.path].orEmpty()
            val hunks = remember(rows) { hunksOf(rows).filter { h -> h.any { it is DiffRow.Line } } }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.s1)
                    .border(1.dp, c.line, RoundedCornerShape(18.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            ch.path,
                            style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                            color = c.t1,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "+${ch.added.coerceAtLeast(0)} −${ch.deleted.coerceAtLeast(0)}" +
                                if (ch.staged) " · ${stringResource(R.string.fs_staged_badge)}" else "",
                            style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp),
                            color = if (ch.staged) c.ok else c.t3,
                        )
                    }
                    if (git != null) {
                        KBtn(
                            stringResource(if (ch.staged) R.string.fs_unstage else R.string.fs_stage),
                            {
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
                            kind = if (ch.staged) BtnKind.Ghost else BtnKind.Primary,
                            height = 40.dp,
                            radius = 12.dp,
                            fontSize = 13.sp,
                            horizontal = 12.dp,
                            enabled = busyPath == null,
                            busy = busyPath == ch.path,
                        )
                        KBtn(
                            stringResource(R.string.fs_hunk_revert),
                            {
                                busyPath = ch.path
                                scope.launch {
                                    val ok = runSuspendCatching { git.revert(ch) }.getOrDefault(false)
                                    busyPath = null
                                    if (ok) onRefresh()
                                }
                            },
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

                hunks.forEach { hunk ->
                    val header = (hunk.firstOrNull() as? DiffRow.Hunk)?.text.orEmpty()
                    val bodyRows = hunk.drop(1)
                    val pairedRanges = remember(bodyRows) {
                        val linePairs = bodyRows.map { r ->
                            if (r is DiffRow.Line) r.sign to r.text else ' ' to ""
                        }
                        DiffHighlight.pairAdjacentLines(linePairs)
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 40.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(header, style = monoStyle, color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (git != null && ch.kind == ChangeKind.MODIFIED) {
                            KBtn(
                                stringResource(R.string.fs_stage_hunk),
                                {
                                    scope.launch {
                                        val ok = runSuspendCatching { git.stageHunk(ch.path, hunk) }.getOrDefault(false)
                                        if (ok) { onToast(stagedMsg); onRefresh() }
                                    }
                                },
                                kind = BtnKind.Ghost,
                                height = 40.dp,
                                radius = 10.dp,
                                fontSize = 12.sp,
                                horizontal = 10.dp,
                            )
                            KBtn(
                                stringResource(R.string.fs_hunk_revert),
                                {
                                    scope.launch {
                                        val targetFile = com.dsh.core.model.WorkspacePathGuard.resolveInside(root, ch.path, allowRoot = false)
                                        val ok = if (targetFile != null) {
                                            withContext(Dispatchers.IO) {
                                                val doc = openForEdit(targetFile, root).getOrNull() ?: return@withContext false
                                                val next = revertHunk(doc.text, hunk) ?: return@withContext false
                                                saveEdit(targetFile, next, doc.crlf, doc.stamp, root = root).getOrNull() is SaveResult.Saved
                                            }
                                        } else false
                                        onToast(if (ok) hunkRevertedMsg else hunkStaleMsg)
                                        if (ok) onRefresh()
                                    }
                                },
                                kind = BtnKind.Ghost,
                                height = 40.dp,
                                radius = 10.dp,
                                fontSize = 12.sp,
                                horizontal = 10.dp,
                            )
                        }
                    }

                    BoxWithConstraints(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.termBg)
                            .border(1.dp, c.line, RoundedCornerShape(12.dp)),
                    ) {
                        Column(
                            Modifier
                                .horizontalScroll(rememberScrollState())
                                .widthIn(min = maxWidth)
                                .width(IntrinsicSize.Max)
                                .padding(vertical = 6.dp),
                        ) {
                            bodyRows.forEachIndexed { idx, r ->
                                when (r) {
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
                                        val annotated = DiffHighlight.renderLine(
                                            line = r.text,
                                            changedRanges = pairedRanges[idx].orEmpty(),
                                            baseColor = fg,
                                            highlightBg = hlBg,
                                            prefix = prefix,
                                        )
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .background(bg)
                                                .clickable(role = Role.Button) {
                                                    activeCommentTarget = Triple(ch.path, r.number, r.text)
                                                    commentDraft = ""
                                                }
                                                .padding(end = 12.dp, top = 1.dp, bottom = 1.dp),
                                        ) {
                                            Text(
                                                "${r.number}",
                                                style = monoStyle.copy(textAlign = TextAlign.End),
                                                color = c.t3.copy(alpha = 0.8f),
                                                modifier = Modifier.width(36.dp).padding(end = 10.dp),
                                            )
                                            Text(annotated, style = monoStyle, softWrap = false)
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
                        }
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

/**
 * Лист «Ветки и Worktrees»: переключение локальных веток, создание ветки,
 * изолированный fast-forward `git pull` и управление Git Worktrees.
 */
@Composable
fun ColumnScope.BranchesAndWorktreesSheet(
    git: FilesGit,
    onChanged: () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var reloadTick by remember { mutableStateOf(0) }
    val branches by produceState<BranchesInfo?>(null, git, reloadTick) {
        value = runSuspendCatching { git.branches() }.getOrNull()
    }
    val worktrees by produceState<List<WorktreeRow>>(emptyList(), git, reloadTick) {
        value = runSuspendCatching { git.listWorktrees() }.getOrDefault(emptyList())
    }
    var newBranchName by remember { mutableStateOf("") }
    var newWorktreeName by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    val pulledMsg = stringResource(R.string.fs_pull_updated)
    val upToDateMsg = stringResource(R.string.fs_pull_uptodate)
    val pullFailedMsg = stringResource(R.string.fs_pull_failed)
    val switchedMsg = stringResource(R.string.fs_branch_switched)
    val wtCreatedMsg = stringResource(R.string.fs_wt_created)
    val wtRemovedMsg = stringResource(R.string.fs_wt_removed)

    Column(
        Modifier.fillMaxWidth().imePadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshSheetTitle(stringResource(R.string.fs_branches_worktrees_title))

        // Быстрый изолированный JGit pull (FF-only).
        KBtn(
            stringResource(R.string.fs_pull_btn),
            {
                busy = true
                scope.launch {
                    val res = runSuspendCatching { git.pull() }.getOrElse { Result.failure(it) }
                    busy = false
                    res.fold(
                        onSuccess = { updated ->
                            onToast(if (updated) pulledMsg else upToDateMsg)
                            reloadTick++
                            onChanged()
                        },
                        onFailure = { onToast(it.message?.ifBlank { null } ?: pullFailedMsg) },
                    )
                }
            },
            Modifier.fillMaxWidth(),
            kind = BtnKind.Primary,
            icon = DshGlyphs.Down,
            height = 46.dp,
            radius = 14.dp,
            enabled = !busy,
            busy = busy,
        )

        // Ветки.
        Text(
            stringResource(R.string.fs_branches_section),
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
            color = c.t2,
        )
        branches?.branches.orEmpty().forEach { br ->
            val current = br == branches?.current
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (current) c.accentSoft else c.s2)
                    .clickable(enabled = !current && !busy, role = Role.Button) {
                        busy = true
                        scope.launch {
                            val res = runSuspendCatching { git.checkout(br) }.getOrElse { Result.failure(it) }
                            busy = false
                            if (res.isSuccess) {
                                onToast(switchedMsg.format(br))
                                reloadTick++
                                onChanged()
                            } else {
                                onToast(res.exceptionOrNull()?.message ?: "checkout failed")
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Git, null, tint = if (current) c.accent else c.t2, modifier = Modifier.size(16.dp))
                Text(br, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.5.sp), color = if (current) c.accent else c.t1, modifier = Modifier.weight(1f))
                if (current) Icon(DshGlyphs.Check, null, tint = c.accent, modifier = Modifier.size(16.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.s2)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (newBranchName.isEmpty()) {
                    Text(stringResource(R.string.fs_branch_new_hint), style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp), color = c.t3)
                }
                BasicTextField(
                    value = newBranchName,
                    onValueChange = { newBranchName = it.trim().take(64) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, color = c.t1),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            KBtn(
                stringResource(R.string.fs_branch_create),
                {
                    val name = newBranchName.trim()
                    if (name.isEmpty()) return@KBtn
                    busy = true
                    scope.launch {
                        val res = runSuspendCatching { git.createBranch(name) }.getOrElse { Result.failure(it) }
                        busy = false
                        if (res.isSuccess) {
                            newBranchName = ""
                            onToast(switchedMsg.format(name))
                            reloadTick++
                            onChanged()
                        } else {
                            onToast(res.exceptionOrNull()?.message ?: "branch failed")
                        }
                    }
                },
                kind = BtnKind.Ghost,
                height = 44.dp,
                radius = 12.dp,
                enabled = newBranchName.isNotBlank() && !busy,
            )
        }

        // Worktrees.
        Text(
            stringResource(R.string.fs_wt_section),
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
            color = c.t2,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (worktrees.isEmpty()) {
            Text(stringResource(R.string.fs_wt_empty), style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp), color = c.t3)
        } else {
            worktrees.forEach { wt ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.s2)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            wt.branch.ifBlank { wt.head.take(7) } + if (wt.main) " (main)" else "",
                            style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp),
                            color = c.t1,
                        )
                        Text(wt.path, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!wt.main) {
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = !busy, role = Role.Button) {
                                    busy = true
                                    scope.launch {
                                        val res = runSuspendCatching { git.removeWorktree(wt.path) }.getOrElse { Result.failure(it) }
                                        busy = false
                                        if (res.isSuccess) {
                                            onToast(wtRemovedMsg)
                                            reloadTick++
                                            onChanged()
                                        } else {
                                            onToast(res.exceptionOrNull()?.message ?: "remove failed")
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(DshGlyphs.Trash, stringResource(R.string.fs_wt_remove), tint = c.danger, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.s2)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (newWorktreeName.isEmpty()) {
                    Text(stringResource(R.string.fs_wt_new_hint), style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp), color = c.t3)
                }
                BasicTextField(
                    value = newWorktreeName,
                    onValueChange = { newWorktreeName = it.trim().take(48) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, color = c.t1),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            KBtn(
                stringResource(R.string.fs_wt_create),
                {
                    val name = newWorktreeName.trim()
                    if (name.isEmpty()) return@KBtn
                    busy = true
                    scope.launch {
                        val res = runSuspendCatching { git.createWorktree(name) }.getOrElse { Result.failure(it) }
                        busy = false
                        if (res.isSuccess) {
                            newWorktreeName = ""
                            onToast(wtCreatedMsg)
                            reloadTick++
                            onChanged()
                        } else {
                            onToast(res.exceptionOrNull()?.message ?: "worktree failed")
                        }
                    }
                },
                kind = BtnKind.Ghost,
                height = 44.dp,
                radius = 12.dp,
                enabled = newWorktreeName.isNotBlank() && !busy,
            )
        }

        KBtn(
            stringResource(R.string.fs_cancel),
            onDismiss,
            Modifier.fillMaxWidth(),
            kind = BtnKind.Ghost,
            height = 44.dp,
            radius = 14.dp,
        )
    }
}
