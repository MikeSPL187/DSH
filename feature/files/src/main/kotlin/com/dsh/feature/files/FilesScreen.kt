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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSheetScaffold
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Экран «Файлы» — точная копия `#screen-files` прототипа.
 *
 * Вкладки «Файлы» и «Изменения», недавние файлы, папки с крошками, просмотр файла
 * с подсветкой, дифф с отменой изменения, поиск по проекту, листы действий и «Добавить в папку».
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
            if (target == null || !target.isDirectory) {
                DirLoadState.Error
            } else {
                DirLoadState.Loaded(directoryEntries(root, target))
            }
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
                    file = state::file,
                    onDone = { state.sheet = null },
                    onSheet = { state.sheet = it },
                    git = git,
                    onAsk = onAsk,
                    onAttach = onAttach,
                    onShare = onShare,
                    onImport = onImport,
                    onToast = onToast,
                    refresh = state::refresh,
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
                    onPathChanged = { oldPath, newPath ->
                        state.applyPathChanged(oldPath, newPath, codeIntel)
                    },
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
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val showBack = showRootBack || state.stack.size > 1 || searching
                if (showBack) {
                    IconBtn(DshGlyphs.Left, stringResource(R.string.fs_back)) {
                        if (searching && state.stack.size <= 1) state.setTab(state.tab, codeIntel) else state.pop(codeIntel)
                    }
                } else {
                    Spacer(Modifier.width(8.dp))
                }
                Column(Modifier.weight(1f).padding(start = 2.dp)) {
                    Text(title, style = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 19.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (sub.isNotEmpty()) Text(sub, style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.sp, lineHeight = 15.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (top is Entry.Edit) {
                    if (state.editor.problem == null) {
                        KBtn(
                            stringResource(R.string.fe_save),
                            { state.saveEditor() },
                            Modifier.padding(end = 4.dp),
                            kind = BtnKind.Primary,
                            height = 40.dp,
                            radius = 12.dp,
                            fontSize = 14.5.sp,
                            horizontal = 14.dp,
                            enabled = state.editor.dirty && !state.editor.saving,
                            busy = state.editor.saving,
                        )
                    }
                } else {
                    val canFind = top is Entry.Dir || top == Entry.Changes
                    IconBtn(DshGlyphs.Search, stringResource(R.string.fs_find), visible = canFind) {
                        state.query = ""
                        state.push(Entry.Search)
                    }
                    if (top is Entry.Doc && editable(top.path)) IconBtn(DshGlyphs.Pencil, stringResource(R.string.fe_edit)) {
                        state.edit(top.path, codeIntel)
                    } else IconBtn(DshGlyphs.Plus, stringResource(R.string.fs_add), visible = top is Entry.Dir) {
                        state.sheet = Sheet.Add
                    }
                }
            }
            Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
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
                    if (!sameRoot) {
                        (fadeIn(DshMotion.smooth()) + slideInVertically(DshMotion.smooth()) { it / 40 }) togetherWith fadeOut(DshMotion.snappy())
                    } else if (state.forward) {
                        slideInHorizontally(DshMotion.smooth()) { it } togetherWith
                            (slideOutHorizontally(DshMotion.smooth()) { -it * 28 / 100 } + fadeOut(DshMotion.smooth(), targetAlpha = 0.6f))
                    } else {
                        (slideInHorizontally(DshMotion.smooth()) { -it * 28 / 100 } + fadeIn(DshMotion.smooth(), initialAlpha = 0.6f)) togetherWith
                            slideOutHorizontally(DshMotion.smooth()) { it }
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
                    )
                    is Entry.Doc -> {
                        val docFile = state.file(e.path)
                        if (docFile != null) {
                            DocView(docFile, root, e.path, changedPaths[e.path], onDiff = { state.push(Entry.Diff(e.path)) }, onAsk = { onAsk(docFile) }, onAttach = { onAttach(docFile) }, onMore = { state.sheet = Sheet.Actions(e.path, knownIsDirectory = false) }, markdown = markdown, onOpenInBrowser = onOpenInBrowser, version = version)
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
                                        }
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
                                            }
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
                        reverting = state.reverting,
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
                    )
                    Entry.DiffReview -> gitInfo?.let { gi ->
                        MultiFileDiffReviewScreen(
                            info = gi,
                            root = root,
                            git = git,
                            version = version,
                            onRefresh = state::refresh,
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

private data class DocTitleStats(val size: Long, val modified: Long)

@Composable
private fun titles(
    top: Entry,
    root: File,
    rootName: String,
    git: GitInfo?,
    version: Int,
    dirty: Boolean = false,
    dirCount: Int? = null,
): Pair<String, String> {
    val docStats by produceState<DocTitleStats?>(null, top, root, version) {
        value = if (top is Entry.Doc) {
            withContext(Dispatchers.IO) {
                val target = WorkspacePathGuard.resolveInside(root, top.path, allowRoot = false)
                if (target != null && target.isFile) {
                    DocTitleStats(target.length(), target.lastModified())
                } else {
                    null
                }
            }
        } else {
            null
        }
    }
    return when (top) {
        is Entry.Dir -> {
            val countLabel = dirCount?.let { objects(it) }
            if (top.path.isEmpty()) {
                stringResource(R.string.fs_title) to if (countLabel != null) "$rootName · $countLabel" else rootName
            } else {
                File(top.path).name to countLabel.orEmpty()
            }
        }
        is Entry.Doc -> {
            val dir = if (top.path.contains('/')) top.path.substringBeforeLast('/') + "/" else rootName
            File(top.path).name to if (docStats != null) "$dir · ${formatFileMeta(docStats!!.size, docStats!!.modified)}" else dir
        }
        is Entry.Diff -> stringResource(R.string.fs_diff_title) to top.path
        is Entry.Edit -> File(top.path).name to stringResource(if (dirty) R.string.fe_sub_dirty else R.string.fe_sub)
        Entry.Changes -> stringResource(R.string.fs_changes_title) to (git?.branch?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.fs_changes_sub, rootName, it) } ?: rootName)
        Entry.DiffReview -> stringResource(R.string.fs_diff_review_title) to (git?.branch?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.fs_changes_sub, rootName, it) } ?: rootName)
        Entry.Search -> stringResource(R.string.fs_search_title) to stringResource(R.string.fs_search_sub)
        Entry.Log -> stringResource(R.string.fs_history) to (git?.branch?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.fs_history_branch, it) } ?: rootName)
        is Entry.Commit -> stringResource(R.string.fs_commit_title) to top.info.short
        is Entry.CommitDiff -> top.file.path.substringAfterLast('/') to stringResource(R.string.fs_commit_in, top.info.short)
    }
}
