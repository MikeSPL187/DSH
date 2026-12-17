package com.dsh.feature.files

import androidx.compose.foundation.background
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
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshCobaltPanel
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshTag
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.launch

/** Вкладка «Изменения» (`19-1`, `19-4`, `76-1`) в Дизайн-системе 2.0. */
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
    pulling: Boolean = false,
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
    onOpenConflict: ((String) -> Unit)? = null,
    onPull: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val gitReady = git != null
    val history by produceState<List<CommitInfo>?>(null, git, version, info) {
        value = runSuspendCatching { git?.log(0, HISTORY_SHOW + 1) }.getOrNull()
    }
    val files = info?.changes.orEmpty()
    val conflicts = remember(files) { files.filter { it.conflicted } }
    var unpushed by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(git, version, info) {
        unpushed = runSuspendCatching { git?.unpushed() }.getOrNull()
        target = if (canPush) runSuspendCatching { git?.pushTarget() }.getOrNull() else null
    }
    Column(Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(ViewPadding)) {
        if (info != null && gitReady) {
            DshRow2(
                title = info.branch.ifEmpty { "HEAD" },
                subtitle = stringResource(R.string.fs_branches_worktrees_btn),
                icon = DshGlyphs.Git,
                iconTint = c.accent,
                chevron = true,
                dense = true,
                onClick = onOpenBranchesWorktrees,
            )
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            Spacer(Modifier.height(10.dp))
        }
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
            }
            else -> {
                val plus = files.sumOf { it.added.coerceAtLeast(0) }
                val minus = files.sumOf { it.deleted.coerceAtLeast(0) }
                if (conflicts.isNotEmpty()) {
                    DshNote(
                        text = stringResource(R.string.fs_mc_banner, conflicts.size),
                        kind = DshNoteKind.Danger,
                        icon = DshGlyphs.GitMerge,
                        trailing = { Icon(DshGlyphs.Right, null, tint = c.danger, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier
                            .padding(bottom = 12.dp)
                            .clickable(role = Role.Button) {
                                val first = conflicts.first().path
                                onOpenConflict?.invoke(first) ?: onOpen(first)
                            },
                    )
                }
                DshCobaltPanel {
                    Text(
                        stringResource(R.string.fs_worktree_hero_label).uppercase(),
                        style = Dsh.type.sectionLabel,
                        color = Color.White.copy(alpha = 0.78f),
                    )
                    Text(
                        pluralStringResource(R.plurals.fs_files_n, files.size, files.size),
                        style = Dsh.type.bigNumber.copy(fontSize = 34.sp, lineHeight = 38.sp),
                        color = Color.White,
                    )
                    if (plus > 0 || minus > 0) {
                        Text(
                            buildAnnotatedString {
                                if (plus > 0) append("+$plus")
                                if (plus > 0 && minus > 0) append("  ")
                                if (minus > 0) append("−$minus")
                            },
                            style = Mono.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                            color = Color.White.copy(alpha = 0.92f),
                        )
                    }
                    Text(
                        stringResource(R.string.fs_changed_list, files.take(3).joinToString(", ") { it.path.substringAfterLast('/') } + if (files.size > 3) "…" else ""),
                        style = Dsh.type.callout,
                        color = Color.White.copy(alpha = 0.84f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val review = stringResource(R.string.fs_review_prompt)
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DshButton(stringResource(R.string.fs_review), { onReview(review) }, Modifier.fillMaxWidth(), kind = DshButtonKind.Primary, icon = DshGlyphs.Spark)
                    if (gitReady) {
                        val diffLabel = stringResource(R.string.fs_diff_review_btn)
                        val commitLabel = stringResource(R.string.fs_cm_go)
                        com.dsh.core.designsystem.DshAdaptiveButtonPair(
                            firstLabel = diffLabel,
                            secondLabel = commitLabel,
                            firstHasIcon = true,
                            secondHasIcon = true,
                            spacing = 8.dp,
                            first = { mod -> DshButton(diffLabel, onOpenDiffReview, mod, kind = DshButtonKind.Ghost, icon = DshGlyphs.Eye) },
                            second = { mod -> DshButton(commitLabel, { onCommit(info) }, mod, kind = DshButtonKind.Ghost, icon = DshGlyphs.GitCommit) },
                        )
                    } else {
                        DshButton(stringResource(R.string.fs_diff_review_btn), onOpenDiffReview, Modifier.fillMaxWidth(), kind = DshButtonKind.Ghost, icon = DshGlyphs.Eye)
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
                            onClick = {
                                if (ch.conflicted && onOpenConflict != null) onOpenConflict(ch.path) else onOpen(ch.path)
                            },
                            onMore = null,
                            trailing = {
                                if (ch.conflicted) {
                                    Badge("U", c.danger, c.redSoft)
                                } else {
                                    Text(
                                        buildAnnotatedString {
                                            append(diffStat(ch.added.coerceAtLeast(0), ch.deleted, c.ok, c.danger))
                                        },
                                        style = Mono.copy(fontSize = 13.sp),
                                    )
                                }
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
                UnpushedCard(
                    ahead.first,
                    ahead.second,
                    target,
                    pushing,
                    signedIn,
                    onPush,
                    onNewBranch = if (onBase && target != null) ({ onNewBranch(ahead.second) }) else null,
                    onPull = onPull,
                    pulling = pulling,
                )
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
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onLog).padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.fs_history_all), style = Dsh.type.bodyMedium, color = c.accent, modifier = Modifier.weight(1f))
                        Icon(DshGlyphs.Right, null, tint = c.muted, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

/** Строка коммита в истории (`19-4`). */
@Composable
private fun CommitRow(ci: CommitInfo, first: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    Column {
        if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 58.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val fresh = ci.pushed == false
            DshCircleBadge(size = 34.dp, bg = if (fresh) c.blueSoft else c.low, ink = if (fresh) c.accent else c.soft) {
                Icon(DshGlyphs.GitCommit, null, modifier = Modifier.size(17.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(ci.subject, style = Dsh.type.rowTitle, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (ci.pushed == false) Box(Modifier.padding(top = 1.dp)) { UnpushedTag() }
                }
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontFamily = DshFonts.mono, fontSize = 12.sp)) { append(ci.short) }
                        append(" · ${ci.author} · ${relativeTime(ci.time)}")
                    },
                    style = Dsh.type.footnote,
                    color = c.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(DshGlyphs.Right, null, tint = c.muted, modifier = Modifier.size(18.dp))
        }
    }
}

/** Метка «не отправлен». */
@Composable
private fun UnpushedTag() {
    val c = Dsh.colors
    Text(
        stringResource(R.string.fs_unpushed_tag),
        style = Dsh.type.caption.copy(fontWeight = FontWeight.SemiBold),
        color = c.warn,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(c.amberSoft).padding(horizontal = 6.dp, vertical = 2.dp),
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
                    Modifier.padding(top = 12.dp).fillMaxWidth(),
                    kind = DshButtonKind.Ghost,
                    enabled = !loading,
                    busy = loading,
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

/** Экран коммита (`76-1`): карточка автора и хэша, тело, статистика, «Спросить DSH», файлы. */
@Composable
internal fun CommitView(ci: CommitInfo, git: FilesGit?, branch: String, onFile: (CommitFile) -> Unit, onAsk: () -> Unit) {
    val c = Dsh.colors
    val filesState by produceState<CommitFilesState>(CommitFilesState.Loading, ci.hash, git) {
        val loaded = runSuspendCatching { git?.commitFiles(ci.hash) }.getOrNull()
        value = if (loaded == null) CommitFilesState.Failed else CommitFilesState.Loaded(loaded)
    }
    val loadedFiles = (filesState as? CommitFilesState.Loaded)?.files.orEmpty()
    Column(Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(ViewPadding)) {
        DshBox(Modifier.padding(top = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshTag(text = ci.short, bg = c.blueSoft, ink = c.accent)
                when {
                    ci.pushed == false -> UnpushedTag()
                    ci.pushed == true && branch.isNotEmpty() -> Text(
                        stringResource(R.string.fs_commit_on_remote, branch),
                        style = Dsh.type.footnote,
                        color = c.soft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(ci.subject, style = Dsh.type.title, color = c.ink)
            if (ci.body.isNotBlank()) Text(unwrapBody(ci.body), style = Dsh.type.callout, color = c.soft)
            val list = loadedFiles
            val plus = list.sumOf { it.added.coerceAtLeast(0) }
            val minus = list.sumOf { it.deleted.coerceAtLeast(0) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DshCircleBadge(size = 28.dp, bg = c.blueSoft, ink = c.accent) {
                    Text(ci.author.take(1).uppercase().ifEmpty { "G" }, style = Dsh.type.caption.copy(fontWeight = FontWeight.SemiBold))
                }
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
                    style = Dsh.type.footnote,
                    color = c.muted,
                )
            }
        }
        DshButton(stringResource(R.string.fs_commit_ask), onAsk, Modifier.padding(top = 12.dp).fillMaxWidth(), kind = DshButtonKind.Primary, icon = DshGlyphs.Spark)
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
                                    f.kind == ChangeKind.ADDED -> Badge(stringResource(R.string.fs_badge_new), c.ok, c.greenSoft)
                                    f.kind == ChangeKind.DELETED -> Badge(stringResource(R.string.fs_badge_del), c.danger, c.redSoft)
                                    f.added < 0 -> Badge(stringResource(R.string.fs_badge_bin), c.soft, c.low)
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

/** Метка вида файла. */
@Composable
private fun Badge(text: String, ink: Color, bg: Color) {
    Text(
        text,
        style = Dsh.type.caption.copy(fontWeight = FontWeight.SemiBold),
        color = ink,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
