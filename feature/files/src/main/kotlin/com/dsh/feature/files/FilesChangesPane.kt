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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.launch

/** Вкладка «Изменения»: сводка с веткой, «Проверить с агентом», мультифайловый Diff Review, ветки/worktrees. */
@Composable
internal fun ChangesView(
    info: GitInfo?,
    statusResult: GitStatusResult? = null,
    git: FilesGit?,
    version: Int,
    onReview: (String) -> Unit,
    onCommit: (GitInfo) -> Unit,
    onOpen: (String) -> Unit,
    pushing: Boolean = false,
    signedIn: Boolean = false,
    canPush: Boolean = false,
    onPush: () -> Unit = {},
    branchState: BranchState? = null,
    onNewBranch: (subject: String) -> Unit = {},
    onCreatePull: (BranchState) -> Unit = {},
    onOpenPull: (String) -> Unit = {},
    onCommitOpen: (CommitInfo) -> Unit = {},
    onLog: () -> Unit = {},
    onOpenDiffReview: () -> Unit = {},
    onOpenBranchesWorktrees: () -> Unit = {},
) {
    val c = Dsh.colors
    val gitReady = git != null
    val history by produceState<List<CommitInfo>?>(null, git, version, info) {
        value = runSuspendCatching { git?.log(0, HISTORY_SHOW + 1) }.getOrNull()
    }
    val files = info?.changes.orEmpty()
    var unpushed by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(git, version, info) {
        unpushed = runSuspendCatching { git?.unpushed() }.getOrNull()
        target = if (canPush) runSuspendCatching { git?.pushTarget() }.getOrNull() else null
    }
    Column(Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(ViewPadding)) {
        when {
            info == null -> when (statusResult) {
                GitStatusResult.UnsafeConfig -> Empty(stringResource(R.string.fs_git_unsafe))
                GitStatusResult.NotARepo -> Empty(stringResource(R.string.fs_git_not_repo))
                GitStatusResult.Unavailable -> Empty(stringResource(R.string.fs_no_git))
                null -> if (gitReady) Unit else Empty(stringResource(R.string.fs_no_git))
                else -> Empty(stringResource(R.string.fs_no_changes), icon = DshGlyphs.Check)
            }
            files.isEmpty() -> {
                Empty(stringResource(R.string.fs_no_changes), icon = DshGlyphs.Check)
                if (gitReady) {
                    DshButton(
                        stringResource(R.string.fs_branches_worktrees_btn),
                        onOpenBranchesWorktrees,
                        Modifier.padding(top = 10.dp).fillMaxWidth().height(46.dp),
                        kind = DshButtonKind.Ghost,
                        icon = DshGlyphs.Git,
                    )
                }
            }
            else -> {
                val plus = files.sumOf { it.added.coerceAtLeast(0) }
                val minus = files.sumOf { it.deleted.coerceAtLeast(0) }
                Column(Modifier.padding(top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(22.dp)).padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (info.branch.isNotEmpty()) {
                            Row(
                                Modifier.weight(1f, fill = false).heightIn(min = 26.dp).clip(RoundedCornerShape(8.dp)).background(c.s2).padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(DshGlyphs.xs("git"), null, tint = c.t1, modifier = Modifier.size(15.dp))
                                Text(info.branch, style = Mono.copy(fontSize = 12.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Text(stringResource(R.string.fs_uncommitted), style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp), color = c.t2, maxLines = 1)
                    }
                    Text(
                        buildAnnotatedString {
                            append(pluralStringResource(R.plurals.fs_files_n, files.size, files.size))
                            if (plus > 0 || minus > 0) {
                                append(" · ")
                                append(diffStat(plus, minus, c.ok, c.danger))
                            }
                        },
                        style = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 26.sp),
                        color = c.t1,
                        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                    )
                    Text(
                        stringResource(R.string.fs_changed_list, files.take(3).joinToString(", ") { it.path.substringAfterLast('/') } + if (files.size > 3) "…" else ""),
                        style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, lineHeight = 20.sp),
                        color = c.t2,
                    )
                    val review = stringResource(R.string.fs_review_prompt)
                    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DshButton(stringResource(R.string.fs_review), { onReview(review) }, Modifier.fillMaxWidth().height(48.dp), icon = DshGlyphs.Spark)
                        DshButton(stringResource(R.string.fs_diff_review_btn), onOpenDiffReview, Modifier.fillMaxWidth().height(46.dp), kind = DshButtonKind.Ghost, icon = DshGlyphs.Eye)
                        if (gitReady) {
                            DshButton(
                                stringResource(R.string.fs_cm_go), { onCommit(info) },
                                Modifier.fillMaxWidth().height(46.dp), kind = DshButtonKind.Ghost, icon = DshGlyphs.xs("git"),
                            )
                            DshButton(
                                stringResource(R.string.fs_branches_worktrees_btn), onOpenBranchesWorktrees,
                                Modifier.fillMaxWidth().height(46.dp), kind = DshButtonKind.Ghost, icon = DshGlyphs.Flow,
                            )
                        }
                    }
                }
                Section(stringResource(R.string.fs_files), "${files.size}")
                Group {
                    files.forEachIndexed { i, ch ->
                        FileRow(
                            name = ch.path.substringAfterLast('/'),
                            meta = ch.path,
                            dir = false,
                            first = i == 0,
                            change = ch,
                            onClick = { onOpen(ch.path) },
                            onMore = null,
                            trailing = {
                                Text(
                                    buildAnnotatedString {
                                        append(diffStat(ch.added.coerceAtLeast(0), ch.deleted, c.ok, c.danger))
                                    },
                                    style = Mono.copy(fontSize = 13.sp),
                                )
                            },
                        )
                    }
                }
            }
        }
        if (info != null) {
            val ahead = unpushed?.takeIf { it.first > 0 }
            val onBase = branchState != null && branchState.branch == branchState.base
            if (ahead != null) {
                UnpushedCard(ahead.first, ahead.second, target, pushing, signedIn, onPush, onNewBranch = if (onBase && target != null) ({ onNewBranch(ahead.second) }) else null)
            } else if (branchState != null && !onBase && branchState.onRemote) {
                PullCard(branchState, { onCreatePull(branchState) }, onOpenPull)
            }
        }
        val commits = history.orEmpty()
        if (info != null && commits.isNotEmpty()) {
            Section(stringResource(R.string.fs_history), info.branch.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.fs_history_branch, it) })
            Group {
                commits.take(HISTORY_SHOW).forEachIndexed { i, ci -> CommitRow(ci, i == 0) { onCommitOpen(ci) } }
                if (commits.size > HISTORY_SHOW) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onLog).padding(start = 16.dp, end = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.fs_history_all), style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.5.sp), color = c.accent, modifier = Modifier.weight(1f))
                        Icon(DshGlyphs.Right, null, tint = c.t3, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

/** `.hc`: коммит в истории — тема (до двух строк), «хэш · автор · когда», «не отправлен» или стрелка. */
@Composable
private fun CommitRow(ci: CommitInfo, first: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    Column {
        if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 58.dp).clickable(role = Role.Button, onClick = onClick).padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val fresh = ci.pushed == false
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(if (fresh) c.accentSoft else c.s2), contentAlignment = Alignment.Center) {
                Icon(DshGlyphs.xs("git"), null, tint = if (fresh) c.accent else c.t2, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(ci.subject, style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 19.5.sp), color = c.t1, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (ci.pushed == false) Box(Modifier.padding(top = 1.dp)) { UnpushedTag() }
                }
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontFamily = DshFonts.mono, fontSize = 12.sp)) { append(ci.short) }
                        append(" · ${ci.author} · ${relativeTime(ci.time)}")
                    },
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp, lineHeight = 16.sp),
                    color = c.t3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Icon(DshGlyphs.Right, null, tint = c.t3, modifier = Modifier.size(18.dp))
        }
    }
}

/** `.hc-tag`: «не отправлен». */
@Composable
private fun UnpushedTag() {
    val c = Dsh.colors
    Text(
        stringResource(R.string.fs_unpushed_tag),
        style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp),
        color = c.warn,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(c.warnSoft).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Вся история ветки страницами по [HISTORY_PAGE]; «Показать ещё», пока страница полная. */
@Composable
internal fun LogView(git: FilesGit?, version: Int, onOpen: (CommitInfo) -> Unit) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val items = remember(git, version) { mutableStateListOf<CommitInfo>() }
    var more by remember(git, version) { mutableStateOf(false) }
    var loaded by remember(git, version) { mutableStateOf(false) }
    var loading by remember(git, version) { mutableStateOf(false) }
    suspend fun page() {
        if (loading) return
        loading = true
        val next = try {
            runSuspendCatching { git?.log(items.size, HISTORY_PAGE) }.getOrNull().orEmpty()
        } finally {
            loading = false
        }
        items += next
        more = next.size == HISTORY_PAGE
        loaded = true
    }
    LaunchedEffect(git, version) { page() }
    Column(Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(ViewPadding)) {
        when {
            !loaded -> Unit
            items.isEmpty() -> Empty(stringResource(R.string.fs_history_none))
            else -> {
                Group { items.forEachIndexed { i, ci -> CommitRow(ci, i == 0) { onOpen(ci) } } }
                if (more) DshButton(
                    stringResource(R.string.fs_history_more),
                    { if (!loading) scope.launch { page() } },
                    Modifier.padding(top = 12.dp).fillMaxWidth().height(48.dp),
                    kind = DshButtonKind.Ghost,
                    enabled = !loading,
                )
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

private sealed interface CommitFilesState {
    data object Loading : CommitFilesState
    data object Failed : CommitFilesState
    data class Loaded(val files: List<CommitFile>) : CommitFilesState
}

/** Коммит (`.cv-head`): хэш и где он, тема, тело, автор и время, всего строк; «Спросить DSH»; файлы → разница. */
@Composable
internal fun CommitView(ci: CommitInfo, git: FilesGit?, branch: String, onFile: (CommitFile) -> Unit, onAsk: () -> Unit) {
    val c = Dsh.colors
    val filesState by produceState<CommitFilesState>(CommitFilesState.Loading, ci.hash, git) {
        val loaded = runSuspendCatching { git?.commitFiles(ci.hash) }.getOrNull()
        value = if (loaded == null) CommitFilesState.Failed else CommitFilesState.Loaded(loaded)
    }
    val loadedFiles = (filesState as? CommitFilesState.Loaded)?.files.orEmpty()
    Column(Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(ViewPadding)) {
        Column(Modifier.padding(top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(22.dp)).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.height(26.dp).clip(RoundedCornerShape(8.dp)).background(c.s2).padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(DshGlyphs.xs("git"), null, tint = c.t1, modifier = Modifier.size(15.dp))
                    Text(ci.short, style = Mono.copy(fontSize = 12.sp), color = c.t1, maxLines = 1)
                }
                when {
                    ci.pushed == false -> UnpushedTag()
                    ci.pushed == true && branch.isNotEmpty() -> Text(
                        stringResource(R.string.fs_commit_on_remote, branch),
                        style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                        color = c.t2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                ci.subject,
                style = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 25.sp),
                color = c.t1,
                modifier = Modifier.padding(top = 10.dp),
            )
            if (ci.body.isNotBlank()) Text(
                unwrapBody(ci.body),
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, lineHeight = 21.sp),
                color = c.t2,
                modifier = Modifier.padding(top = 8.dp),
            )
            val list = loadedFiles
            val plus = list.sumOf { it.added.coerceAtLeast(0) }
            val minus = list.sumOf { it.deleted.coerceAtLeast(0) }
            Text(
                buildAnnotatedString {
                    append("${ci.author} · ${relativeTime(ci.time)}")
                    if (list.isNotEmpty()) {
                        append(" · " + pluralStringResource(R.plurals.fs_files_n, list.size, list.size))
                        if (plus > 0 || minus > 0) {
                            append(" · ")
                            withStyle(SpanStyle(fontFamily = DshFonts.mono)) { append(diffStat(plus, minus, c.ok, c.danger, gap = "\u00A0")) }
                        }
                    }
                },
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.sp),
                color = c.t3,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        DshButton(stringResource(R.string.fs_commit_ask), onAsk, Modifier.padding(top = 14.dp).fillMaxWidth().height(48.dp), kind = DshButtonKind.Ghost, icon = DshGlyphs.Spark)
        when (val st = filesState) {
            CommitFilesState.Loading -> Unit
            CommitFilesState.Failed -> Empty(stringResource(R.string.fs_commit_failed))
            is CommitFilesState.Loaded -> if (st.files.isEmpty()) {
                Empty(stringResource(R.string.fs_commit_no_files))
            } else {
                Section(stringResource(R.string.fs_files), "${st.files.size}")
                Group {
                    st.files.forEachIndexed { i, f ->
                        FileRow(
                            name = f.path.substringAfterLast('/'),
                            meta = f.oldPath?.let { "$it → ${f.path}" } ?: f.path,
                            dir = false,
                            first = i == 0,
                            change = null,
                            onClick = { onFile(f) },
                            onMore = null,
                            trailing = {
                                when {
                                    f.kind == ChangeKind.ADDED -> Badge(stringResource(R.string.fs_badge_new), c.ok, c.okSoft)
                                    f.kind == ChangeKind.DELETED -> Badge(stringResource(R.string.fs_badge_del), c.danger, c.dangerSoft)
                                    f.added < 0 -> Badge(stringResource(R.string.fs_badge_bin), c.t2, c.s2)
                                    else -> Text(
                                        buildAnnotatedString { append(diffStat(f.added, f.deleted, c.ok, c.danger)) },
                                        style = Mono.copy(fontSize = 13.sp),
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

/** `.chg`: метка вида файла. */
@Composable
private fun Badge(text: String, ink: Color, bg: Color) {
    Text(
        text,
        style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp),
        color = ink,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
