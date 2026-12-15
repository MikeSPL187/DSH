package com.dsh.feature.files

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSheetScaffold
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Экран «Файлы» в Дизайн-системе 2.0 (`01-3`, `15..21`, `40-3`, `43-4`, `48-1..4`, `58-1..4`, `64-4`, `76-1..4`):
 * 3 плоские вкладки (`Файлы | Изменения | История`), дерево с виртуализацией, просмотр и редактор
 * с [LocalCodeFontSize], дифф-ревью с пакетной отправкой замечаний, Git Worktrees и разрешение конфликтов (`58-3`).
 */
@Composable
fun FilesScreen(
    root: File,
    rootLabel: String,
    refreshKey: Int,
    git: FilesGit?,
    onClose: () -> Unit,
    onAttach: (File) -> Unit,
    onAsk: (File) -> Unit,
    onReview: (String) -> Unit,
    commitMessage: (suspend (GitInfo) -> Result<String>)?,
    onShare: ((File) -> Unit)?,
    onImport: (File) -> Unit,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
    initialTab: Int = 0,
    /** Оформленный Markdown (рендерер чата); null — файлы .md только кодом. */
    markdown: (@Composable (String) -> Unit)? = null,
    /** Открыть HTML-файл живой страницей во встроенном браузере; null — кнопки нет. */
    onOpenInBrowser: ((File) -> Unit)? = null,
    /** Вход в GitHub для «Отправить»; null — отправки нет. */
    gitHub: FilesGitHub? = null,
    /** Описание запроса на слияние по сообщениям коммитов (ИИ); null — недоступно. */
    pullText: (suspend (List<String>) -> Result<String>)? = null,
    onAskText: (String) -> Unit = {},
    /** Save a copy to a user-selected location on the phone. Null hides the action. */
    onDownload: ((File) -> Unit)? = null,
    /** Быстрый поиск по проекту (ripgrep с .gitignore/glob); null — локальный поиск Kotlin. */
    search: FilesSearch? = null,
    /** Code intelligence (LSP диагностики, Outline, Go-to-Definition); null — только локальный regex Outline. */
    codeIntel: FilesCodeIntel? = null,
    /** Монотонный счётчик открытия экранного ревью диффа по всем файлам. */
    openDiffReviewTick: Int = 0,
    onDiffReviewTickConsumed: () -> Unit = {},
    /** Монотонный счётчик открытия поиска по проекту. */
    openSearchTick: Int = 0,
    onSearchTickConsumed: () -> Unit = {},
    /** Монотонный счётчик открытия листа коммита (из экрана результата ревью `70-4`). */
    openCommitTick: Int = 0,
    onCommitTickConsumed: () -> Unit = {},
    /** Монотонный счётчик открытия листа клонирования репозитория (из `04-2`). */
    openCloneTick: Int = 0,
    onCloneTickConsumed: () -> Unit = {},
    /** Завершение ревью диффа с переходом на экран результата `70-4`. */
    onFinishReview: ((GitInfo) -> Unit)? = null,
    /** Необязательная начальная папка внутри [root], которую нужно открыть сразу. */
    initialDir: File? = null,
    onInitialDirConsumed: () -> Unit = {},
    /** Перехватывать системный Back в корне стека (для полноэкранного режима вне split-screen IDE). */
    handleRootBack: Boolean = false,
    /** Показывать кнопку «Назад» в корне стека (false внутри split-screen IDE). */
    showRootBack: Boolean = true,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val scope = rememberCoroutineScope()
    val res = LocalContext.current.resources
    val uri = LocalUriHandler.current
    val state = remember(root) { FilesStateHolder(initialTab, scope, root, onClose, onToast, res) }
    val version = refreshKey + state.tick

    LaunchedEffect(initialDir, root) {
        val target = initialDir ?: return@LaunchedEffect
        val resolved = withContext(Dispatchers.IO) {
            val rootPath = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
            val targetPath = runCatching { target.canonicalPath }.getOrDefault(target.absolutePath)
            val rel = when {
                targetPath == rootPath -> ""
                targetPath.startsWith("$rootPath${File.separator}") ->
                    targetPath.removePrefix("$rootPath${File.separator}").replace('\\', '/')
                else -> null
            } ?: return@withContext null
            when {
                rel.isEmpty() -> listOf<Entry>(Entry.Dir(""))
                target.isDirectory -> listOf(Entry.Dir(""), Entry.Dir(rel))
                target.isFile -> listOf(Entry.Dir(""), Entry.Doc(rel))
                else -> null
            }
        }
        if (resolved != null) {
            if (state.stack.lastOrNull() is Entry.Edit) {
                state.closeActiveDocument(codeIntel)
                state.editor.close()
            }
            state.tab = 0
            state.sheet = null
            state.stack = resolved
        }
        onInitialDirConsumed()
    }

    LaunchedEffect(openDiffReviewTick) {
        if (openDiffReviewTick > 0) {
            state.sheet = null
            state.openDiffReview(codeIntel)
            onDiffReviewTickConsumed()
        }
    }
    LaunchedEffect(openSearchTick) {
        if (openSearchTick > 0) {
            state.sheet = null
            state.openSearch(codeIntel)
            onSearchTickConsumed()
        }
    }

    DisposableEffect(codeIntel, state) {
        onDispose { state.closeActiveDocument(codeIntel, detached = true) }
    }

    val gitStatusResult by produceState<GitStatusResult?>(null, git, version) {
        value = if (git == null) GitStatusResult.Unavailable
        else runSuspendCatching {
            git.statusResult() ?: when (val info = git.status()) {
                null -> GitStatusResult.Unavailable
                else -> if (info.changes.isEmpty()) GitStatusResult.Clean(info) else GitStatusResult.Dirty(info)
            }
        }.getOrDefault(GitStatusResult.Unavailable)
    }
    val gitInfo: GitInfo? = when (val st = gitStatusResult) {
        is GitStatusResult.Clean -> st.info
        is GitStatusResult.Dirty -> st.info
        else -> null
    }
    LaunchedEffect(openCommitTick, gitInfo, gitStatusResult) {
        if (openCommitTick > 0) {
            if (gitInfo != null) {
                state.setTab(1, codeIntel)
                state.sheet = Sheet.Commit(gitInfo)
                onCommitTickConsumed()
            } else if (gitStatusResult != null) {
                state.setTab(1, codeIntel)
                onCommitTickConsumed()
            }
        }
    }
    LaunchedEffect(openCloneTick) {
        if (openCloneTick > 0) {
            state.setTab(0, codeIntel)
            state.sheet = Sheet.Clone
            onCloneTickConsumed()
        }
    }
    val changes = gitInfo?.changes.orEmpty()
    val changedPaths = remember(changes) { changes.associateBy { it.path } }

    val pushMsgs = PushMessages.load()
    val branchState by produceState<BranchState?>(null, git, version, state.loginTick, state.tab) {
        value = if (gitHub != null && state.tab == 1) runSuspendCatching { git?.branchState() }.getOrNull() else null
    }

    val defNotFoundMsg = stringResource(R.string.fe_def_not_found)
    val reloadedText = stringResource(R.string.fe_reloaded)
    val pullExists = stringResource(R.string.fs_pr_exists)
    val pullAuth = stringResource(R.string.fs_pr_auth)
    val revertedText = stringResource(R.string.fs_reverted)
    val revertFailedText = stringResource(R.string.fs_revert_failed)
    val hunkReverted = stringResource(R.string.fs_hunk_done)
    val hunkStale = stringResource(R.string.fs_hunk_stale)
    val stagedMsg = stringResource(R.string.fs_staged_toast)
    val unstagedMsg = stringResource(R.string.fs_unstaged_toast)
    val stageFailedMsg = stringResource(R.string.fs_stage_failed)
    val unstageFailedMsg = stringResource(R.string.fs_unstage_failed)
    val pullUpdatedMsg = stringResource(R.string.fs_pull_updated)
    val pullUpToDateMsg = stringResource(R.string.fs_pull_uptodate)
    val pullFailedMsg = stringResource(R.string.fs_pull_failed)
    val wtOutsideMsg = stringResource(R.string.fs_wt_outside_root)

    val top = state.stack.last()
    val searching = top == Entry.Search
    val currentDirPath = (top as? Entry.Dir)?.path
    val currentDirState by produceState<DirLoadState>(DirLoadState.Loading, root, currentDirPath, version) {
        if (currentDirPath == null) {
            value = DirLoadState.Loading
            return@produceState
        }
        value = DirLoadState.Loading
        value = withContext(Dispatchers.IO) {
            val target = WorkspacePathGuard.resolveInside(root, currentDirPath, allowRoot = currentDirPath.isEmpty())
            if (target == null || !target.isDirectory) DirLoadState.Error
            else DirLoadState.Loaded(directoryEntries(root, target))
        }
    }
    val currentDirCount = (currentDirState as? DirLoadState.Loaded)?.entries?.size
    BackHandler(enabled = state.sheet == null && (handleRootBack || state.stack.size > 1 || (top is Entry.Edit && state.editor.dirty))) {
        state.pop(codeIntel)
    }

    DshSheetScaffold(
        sheet = state.sheet?.let { s ->
            {
                SheetBody(
                    sheet = s,
                    root = root,
                    changed = changedPaths,
                    file = { p -> state.file(p) },
                    onDone = { state.sheet = null },
                    onSheet = { state.sheet = it },
                    git = git,
                    onAsk = onAsk,
                    onAttach = onAttach,
                    onShare = onShare,
                    onImport = onImport,
                    onToast = onToast,
                    refresh = { state.refresh() },
                    currentDir = (state.stack.lastOrNull { it is Entry.Dir } as? Entry.Dir)?.path ?: "",
                    commitMessage = commitMessage,
                    gitHub = gitHub,
                    afterLogin = {
                        state.loginTick++
                        val then = state.afterLogin ?: { state.doPush(git, gitHub, pushMsgs) }
                        state.afterLogin = null
                        then()
                    },
                    pullText = pullText,
                    onMoved = {
                        state.refresh()
                        state.doPush(git, gitHub, pushMsgs, thenPull = true)
                    },
                    onPullCreated = { p ->
                        state.pullDraft = null
                        state.sheet = null
                        state.refresh()
                        onToast(res.getString(R.string.fs_pr_done, p.number))
                    },
                    onPullLogin = { auth ->
                        if (auth) onToast(pullAuth)
                        val st = (state.sheet as? Sheet.Pull)?.state
                        state.needLogin { st?.let { state.sheet = Sheet.Pull(it) } }
                    },
                    onPullExists = {
                        state.pullDraft = null
                        state.sheet = null
                        state.refresh()
                        onToast(pullExists)
                    },
                    pullDraft = state.pullDraft,
                    onPullDraftChange = { state.pullDraft = it },
                    onEditDrop = {
                        state.sheet = null
                        state.resolvePendingAfterDiscardOrSave(codeIntel)
                    },
                    onEditKeep = {
                        state.sheet = null
                        state.saveEditor { state.resolvePendingAfterDiscardOrSave(codeIntel) }
                    },
                    onEditReload = {
                        state.sheet = null
                        state.editor.path?.let { p ->
                            state.file(p)?.let { target ->
                                state.editor.reset(p)
                                val gen = state.editor.docGeneration
                                scope.launch {
                                    val applied = state.editor.loadAsync(target, root, expectedPath = p, expectedGeneration = gen)
                                    val stillOpen = (state.stack.lastOrNull() as? Entry.Edit)?.path == p &&
                                        state.editor.docGeneration == gen
                                    if (applied && stillOpen) onToast(reloadedText)
                                }
                            }
                        }
                    },
                    onEditOverwrite = {
                        state.sheet = null
                        state.saveEditor(force = true)
                    },
                    onEdit = { p ->
                        state.sheet = null
                        state.edit(p, codeIntel)
                    },
                    onDownload = onDownload,
                    diagnostics = state.editor.diagnostics,
                    outlineSymbols = state.outlineSymbols,
                    outlineBusy = state.outlineBusy,
                    onJumpDiagnostic = { d -> state.sheet = null; state.editor.jumpTo(d.line, d.col) },
                    onJumpOutline = { sym -> state.sheet = null; state.editor.jumpTo(sym.line, sym.col) },
                    onJumpDefinition = { target -> state.sheet = null; state.jumpToTarget(target, codeIntel) },
                    onPathChanged = { oldPath, newPath -> state.applyPathChanged(oldPath, newPath, codeIntel) },
                    currentChanges = changes,
                    onReviewChanges = {
                        state.sheet = null
                        state.setTab(1, codeIntel)
                    },
                    onOpenWorktree = { wt ->
                        if (wt.main) {
                            state.sheet = null
                            state.setTab(0, codeIntel)
                            onToast(res.getString(R.string.fs_wt_opened, wt.branch.ifBlank { rootLabel }))
                        } else {
                            scope.launch {
                                val rel = withContext(Dispatchers.IO) { resolveWorktreeRelativePath(root, wt.path) }
                                if (rel != null) {
                                    state.sheet = null
                                    state.tab = 0
                                    state.stack = listOf(Entry.Dir(""), Entry.Dir(rel))
                                    onToast(res.getString(R.string.fs_wt_opened, wt.branch.ifBlank { rel }))
                                } else {
                                    onToast(wtOutsideMsg)
                                }
                            }
                        }
                    },
                    onAskDiagnostics = { prompt ->
                        state.sheet = null
                        onAskText(prompt)
                    },
                    activeEditorPath = state.editor.path.orEmpty(),
                    editorLineCount = state.editor.value.text.let { t -> if (t.isEmpty()) 0 else t.count { it == '\n' } + 1 },
                    rootLabel = rootLabel,
                )
            }
        },
        onDismiss = {
            if (state.sheet == Sheet.EditDiscard) state.clearPendingNavigation()
            state.sheet = null
        },
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxSize().background(c.bg).statusBarsPadding()) {
            val (title, sub) = titles(top, root, rootLabel, gitInfo, version, state.editor.dirty, dirCount = currentDirCount)
            FilesTopBar(
                top = top,
                title = title,
                sub = sub,
                showBack = showRootBack || state.stack.size > 1 || searching,
                editorProblem = state.editor.problem,
                editorDirty = state.editor.dirty,
                editorSaving = state.editor.saving,
                onBack = { if (searching && state.stack.size <= 1) state.setTab(state.tab, codeIntel) else state.pop(codeIntel) },
                onSave = { state.saveEditor() },
                onSearch = {
                    state.query = ""
                    state.push(Entry.Search)
                },
                onEdit = { path -> state.edit(path, codeIntel) },
                onAdd = { state.sheet = Sheet.Add },
            )
            Box(Modifier.padding(start = DshSpace.screenMargin, end = DshSpace.screenMargin, bottom = 6.dp)) {
                if (searching) {
                    SearchField(
                        state.query,
                        { state.query = it },
                        onClose = { if (state.stack.size > 1) state.pop(codeIntel) else state.setTab(state.tab, codeIntel) },
                    )
                } else {
                    Tabs(state.tab, changes.size) { nextTab -> state.setTab(nextTab, codeIntel) }
                }
            }
            AnimatedContent(
                targetState = state.stack,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = {
                    val sameRoot = initialState.first()::class == targetState.first()::class && initialState.size != targetState.size
                    val offsetSpec = DshMotion.swapSpec<IntOffset>(reduced)
                    val fadeSpec = DshMotion.swapSpec<Float>(reduced)
                    if (!sameRoot) {
                        (fadeIn(fadeSpec) + slideInVertically(offsetSpec) { it / 40 }) togetherWith fadeOut(fadeSpec)
                    } else if (state.forward) {
                        slideInHorizontally(offsetSpec) { it } togetherWith
                            (slideOutHorizontally(offsetSpec) { -it * 28 / 100 } + fadeOut(fadeSpec, targetAlpha = 0.6f))
                    } else {
                        (slideInHorizontally(offsetSpec) { -it * 28 / 100 } + fadeIn(fadeSpec, initialAlpha = 0.6f)) togetherWith
                            slideOutHorizontally(offsetSpec) { it }
                    }
                },
                label = "fs-view",
            ) { s ->
                when (val e = s.last()) {
                    is Entry.Dir -> DirView(
                        root = root,
                        rootLabel = rootLabel,
                        path = e.path,
                        version = version,
                        changed = changedPaths,
                        preloadedState = if (s == state.stack && e.path == currentDirPath) currentDirState else null,
                        onOpen = { f -> state.push(if (f.isDirectory) Entry.Dir(relPath(root, f)) else Entry.Doc(relPath(root, f))) },
                        onCrumb = { p ->
                            state.forward = false
                            state.stack = state.stack.takeWhile { it !is Entry.Dir || it.path != p } + Entry.Dir(p)
                        },
                        onMore = { rel ->
                            val knownDir = (currentDirState as? DirLoadState.Loaded)?.entries
                                ?.firstOrNull { it.relativePath == rel }?.directory
                            state.sheet = Sheet.Actions(rel, knownIsDirectory = knownDir)
                        },
                        gitInfo = gitInfo,
                        onOpenSearch = { state.openSearch(codeIntel) },
                        onOpenBranchesWorktrees = if (git != null) ({ state.sheet = Sheet.BranchesWorktrees }) else null,
                        onOpenChanges = { state.setTab(1, codeIntel) },
                        onRetry = { state.refresh() },
                    )
                    is Entry.Doc -> {
                        val docFile = state.file(e.path)
                        if (docFile != null) {
                            DocView(
                                f = docFile,
                                root = root,
                                path = e.path,
                                change = changedPaths[e.path],
                                onDiff = { state.push(Entry.Diff(e.path)) },
                                onAsk = { onAsk(docFile) },
                                onAttach = { onAttach(docFile) },
                                onMore = { state.sheet = Sheet.Actions(e.path, knownIsDirectory = false) },
                                markdown = markdown,
                                onOpenInBrowser = onOpenInBrowser,
                                version = version,
                                onResolveConflict = { state.push(Entry.MergeConflict(e.path)) },
                                onShare = onShare?.let { fn -> { fn(docFile) } },
                                onDownload = onDownload?.let { fn -> { fn(docFile) } },
                            )
                        } else {
                            Empty(stringResource(R.string.fe_unreadable))
                        }
                    }
                    is Entry.MergeConflict -> {
                        val conflictFile = state.file(e.path)
                        if (conflictFile != null) {
                            MergeConflictScreen(
                                file = conflictFile,
                                root = root,
                                path = e.path,
                                git = git,
                                version = version,
                                onClose = { state.pop(codeIntel) },
                                onOpenEditor = { state.edit(e.path, codeIntel) },
                                onResolved = {
                                    state.refresh()
                                    state.pop(codeIntel)
                                },
                                onToast = onToast,
                            )
                        } else {
                            Empty(stringResource(R.string.fe_unreadable))
                        }
                    }
                    is Entry.Edit -> {
                        val editFile = state.file(e.path)
                        if (editFile != null) {
                            EditView(
                                file = editFile,
                                root = root,
                                editor = state.editor,
                                relativePath = e.path,
                                isActiveEntry = (s == state.stack),
                                codeIntel = codeIntel,
                                onOpenDiagnostics = { state.sheet = Sheet.EditDiagnostics },
                                onOpenOutline = {
                                    val reqPath = e.path
                                    val reqGen = state.editor.docGeneration
                                    val textSnapshot = state.editor.value.text
                                    state.outlineSymbols = emptyList()
                                    state.outlineBusy = true
                                    state.sheet = Sheet.EditOutline
                                    state.trackOutlineJob(
                                        scope.launch {
                                            val resolved = runSuspendCatching {
                                                withContext(Dispatchers.IO) { codeIntel?.outline(reqPath, textSnapshot).orEmpty() }
                                            }.getOrElse { emptyList() }.ifEmpty {
                                                withContext(Dispatchers.Default) { FallbackOutline.parse(reqPath, textSnapshot) }
                                            }
                                            // Отбрасываем запоздалый ответ outline от уже закрытого документа (DSH-150).
                                            val stillSame = (state.stack.lastOrNull() as? Entry.Edit)?.path == reqPath &&
                                                state.editor.docGeneration == reqGen
                                            if (stillSame) {
                                                state.outlineSymbols = resolved
                                                state.outlineBusy = false
                                            }
                                        },
                                    )
                                },
                                onGoToDefinition = { ln, cl ->
                                    if (codeIntel != null && !state.defBusy) {
                                        val reqPath = e.path
                                        val reqGen = state.editor.docGeneration
                                        val textSnapshot = state.editor.value.text
                                        state.defBusy = true
                                        state.trackDefJob(
                                            scope.launch {
                                                val targets = runSuspendCatching {
                                                    withContext(Dispatchers.IO) { codeIntel.definition(reqPath, textSnapshot, ln, cl) }
                                                }.getOrElse { emptyList() }
                                                val stillSame = (state.stack.lastOrNull() as? Entry.Edit)?.path == reqPath &&
                                                    state.editor.docGeneration == reqGen
                                                if (!stillSame) return@launch
                                                state.defBusy = false
                                                if (state.sheet == Sheet.EditDiscard) return@launch
                                                when {
                                                    targets.isEmpty() -> onToast(defNotFoundMsg)
                                                    targets.size == 1 -> state.jumpToTarget(targets.first(), codeIntel)
                                                    else -> state.sheet = Sheet.EditDefinitions(targets)
                                                }
                                            },
                                        )
                                    }
                                },
                                definitionBusy = state.defBusy,
                            )
                        } else {
                            Empty(stringResource(R.string.fe_unreadable))
                        }
                    }
                    is Entry.Diff -> DiffView(
                        path = e.path,
                        change = changedPaths[e.path],
                        git = git,
                        version = version,
                        root = root,
                        file = state.file(e.path),
                        reverting = state.reverting || state.staging,
                        onHunk = { ok -> onToast(if (ok) hunkReverted else hunkStale); state.refresh() },
                        onEmpty = { state.pop(codeIntel) },
                        onRevert = { ch ->
                            if (state.reverting) return@DiffView
                            state.reverting = true
                            scope.launch {
                                val ok = try {
                                    runSuspendCatching { git?.revert(ch) ?: false }.getOrDefault(false)
                                } finally {
                                    state.reverting = false
                                }
                                if (ok) { onToast(revertedText); state.refresh(); state.pop(codeIntel) }
                                else onToast(revertFailedText)
                            }
                        },
                        onStageToggle = if (git != null) ({ ch ->
                            if (state.staging || state.reverting) return@DiffView
                            state.staging = true
                            scope.launch {
                                val ok = try {
                                    runSuspendCatching {
                                        if (ch.staged) git.unstage(ch.path, ch.oldPath) else git.stage(ch.path)
                                    }.getOrDefault(false)
                                } finally {
                                    state.staging = false
                                }
                                if (ok) {
                                    onToast(if (ch.staged) unstagedMsg else stagedMsg)
                                    state.refresh()
                                } else {
                                    onToast(if (ch.staged) unstageFailedMsg else stageFailedMsg)
                                }
                            }
                        }) else null,
                    )
                    Entry.Changes -> ChangesView(
                        info = gitInfo,
                        statusResult = gitStatusResult,
                        git = git,
                        version = version,
                        onReview = onReview,
                        onCommit = { state.sheet = Sheet.Commit(it) },
                        onOpen = { state.push(Entry.Diff(it)) },
                        pushing = state.pushing,
                        pulling = state.pulling,
                        signedIn = gitHub?.signedIn() == true,
                        canPush = gitHub != null,
                        onPush = { state.doPush(git, gitHub, pushMsgs) },
                        branchState = branchState,
                        onNewBranch = { subject -> branchState?.let { state.sheet = Sheet.Branch(branchSlug(subject), it.base) } },
                        onCreatePull = { st -> if (gitHub?.signedIn() == true) state.sheet = Sheet.Pull(st) else state.needLogin { state.openPull(git) } },
                        onOpenPull = { url -> runCatching { uri.openUri(url) } },
                        onCommitOpen = { state.push(Entry.Commit(it)) },
                        onLog = { state.push(Entry.Log) },
                        onOpenDiffReview = { state.push(Entry.DiffReview) },
                        onOpenBranchesWorktrees = { state.sheet = Sheet.BranchesWorktrees },
                        onOpenConflict = { path -> state.push(Entry.MergeConflict(path)) },
                        onPull = if (git != null) ({
                            if (state.pulling || state.pushing) return@ChangesView
                            state.pulling = true
                            scope.launch {
                                val resPull = try {
                                    runSuspendCatching { git.pull() }.getOrElse { Result.failure(it) }
                                } finally {
                                    state.pulling = false
                                }
                                resPull.fold(
                                    onSuccess = { updated ->
                                        onToast(if (updated) pullUpdatedMsg else pullUpToDateMsg)
                                        state.refresh()
                                    },
                                    onFailure = { onToast(it.message?.ifBlank { null } ?: pullFailedMsg) },
                                )
                            }
                        }) else null,
                    )
                    Entry.DiffReview -> gitInfo?.let { gi ->
                        MultiFileDiffReviewScreen(
                            info = gi,
                            root = root,
                            git = git,
                            version = version,
                            onRefresh = { state.refresh() },
                            onSendComments = onAskText,
                            onToast = onToast,
                            onFinishReview = onFinishReview,
                        )
                    } ?: when (gitStatusResult) {
                        GitStatusResult.UnsafeConfig -> Empty(stringResource(R.string.fs_git_unsafe))
                        GitStatusResult.NotARepo -> Empty(stringResource(R.string.fs_git_not_repo))
                        GitStatusResult.Unavailable -> Empty(stringResource(R.string.fs_no_git))
                        null -> Unit
                        else -> Empty(stringResource(R.string.fs_no_changes))
                    }
                    Entry.Log -> LogView(git, version, onOpen = { state.push(Entry.Commit(it)) })
                    is Entry.Commit -> {
                        val prompt = stringResource(R.string.fs_commit_ask_prompt, e.info.short, e.info.subject)
                        CommitView(e.info, git, gitInfo?.branch.orEmpty(), onFile = { state.push(Entry.CommitDiff(e.info, it)) }, onAsk = { onAskText(prompt) })
                    }
                    is Entry.CommitDiff -> DiffView(
                        e.file.path,
                        GitChange(e.file.path, e.file.kind, e.file.added, e.file.deleted),
                        git,
                        version,
                        root = root,
                        onRevert = {},
                        history = { git?.commitDiff(e.info.hash, e.file).orEmpty() },
                    )
                    Entry.Search -> SearchView(
                        root = root,
                        query = state.query,
                        version = version,
                        changed = changedPaths,
                        search = search,
                        onOpen = { f -> state.push(if (f.isDirectory) Entry.Dir(relPath(root, f)) else Entry.Doc(relPath(root, f))) },
                        onMore = { state.sheet = Sheet.Actions(it) },
                        onHit = { path, hit -> state.editAtHit(path, hit, state.query.trim(), codeIntel) },
                    )
                }
            }
        }
    }
}

/** Безопасно сопоставить путь Git Worktree с относительным путём внутри [root]. */
internal fun resolveWorktreeRelativePath(root: File, rawPath: String): String? {
    val clean = rawPath.replace('\\', '/').trimEnd('/')
    val projectPrefix = "/workspace/${root.name}/"
    val absPrefix = root.absolutePath.replace('\\', '/').trimEnd('/') + "/"
    val canonPrefix = runCatching { root.canonicalPath.replace('\\', '/').trimEnd('/') + "/" }.getOrNull()
    val relCandidate = when {
        clean.startsWith(projectPrefix) -> clean.removePrefix(projectPrefix)
        clean.startsWith(absPrefix) -> clean.removePrefix(absPrefix)
        canonPrefix != null && clean.startsWith(canonPrefix) -> clean.removePrefix(canonPrefix)
        else -> null
    }?.takeIf { it.isNotEmpty() } ?: return null
    val resolved = WorkspacePathGuard.resolveInside(root, relCandidate, allowRoot = false) ?: return null
    return if (resolved.isDirectory) relCandidate else null
}
