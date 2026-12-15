package com.dsh

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.res.stringResource
import com.dsh.core.data.DshRepository
import com.dsh.core.data.renameDirectSession
import com.dsh.core.model.ChatMode
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.chat.MarkdownMessageText
import com.dsh.feature.files.FilesGitHub
import com.dsh.feature.files.FilesScreen
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.WorkspaceCodeIntel
import com.dsh.runtime.host.WorkspaceGit
import com.dsh.runtime.host.WorkspaceSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun buildWorkspaceOps(
    activeWorkspace: File,
    ui: AppUiState,
    dshRepository: DshRepository,
    layout: RuntimeLayout,
): WorkspaceOps = WorkspaceOps(
    root = activeWorkspace,
    host = object : WorkspaceHost {
        override suspend fun create(path: String) = dshRepository.createWorkspace(ui.activeHostId, path)
        override suspend fun rename(workspaceId: String, title: String) = dshRepository.workspaceRename(ui.activeHostId, workspaceId, title).isSuccess
        override suspend fun delete(workspaceId: String) = dshRepository.deleteWorkspace(ui.activeHostId, workspaceId)
        override suspend fun renameSession(sessionId: String, title: String): Boolean =
            if (sessionId.startsWith("direct-")) {
                dshRepository.renameDirectSession(sessionId, title)
                true
            } else {
                dshRepository.renameSession(ui.activeHostId, sessionId, title)
            }
    },
    created = object : CreatedProjectsLog {
        override fun add(name: String) = com.dsh.runtime.host.CreatedProjects.add(layout, name)
        override fun rename(from: String, to: String) {
            com.dsh.runtime.host.CreatedProjects.rename(layout, from, to)
            com.dsh.runtime.host.ClonedProjects.rename(layout, from, to)
        }
        override fun remove(name: String) {
            com.dsh.runtime.host.CreatedProjects.remove(layout, name)
            com.dsh.runtime.host.ClonedProjects.trust(layout, name)
        }
    },
    hostIdOf = { path -> dshRepository.hostWorkspacesFlow.value.forFolder(path, activeWorkspace)?.id },
    onRenamed = { oldName, newName, oldPath, newPath ->
        // Переносим каталог контрольных точек (DSH-020) и факты памяти проекта (DSH-083) при переименовании.
        withContext(Dispatchers.IO) {
            runCatching { ProjectCheckpoints.onProjectRenamed(File(oldPath), File(newPath), layout) }
            runCatching { com.dsh.core.data.AgentMemory.onProjectRenamed(oldPath, newPath) }
        }
        runSuspendCatching { dshRepository.renameWorkspacePaths(ui.activeHostId, oldName, newName, oldPath, newPath) }
        runSuspendCatching { dshRepository.refreshSessions(ui.activeHostId) }
    },
)

private const val MAX_GIT_META_BYTES = 4096

private fun readBoundedSmallFile(file: File): String? {
    if (!file.isFile) return null
    val len = file.length()
    if (len <= 0L || len > MAX_GIT_META_BYTES) return null
    val buf = ByteArray(len.toInt())
    val read = file.inputStream().use { input ->
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n <= 0) break
            offset += n
        }
        offset
    }
    return if (read > 0) String(buf, 0, read, Charsets.UTF_8) else null
}

/**
 * Читает текущую ветку Git напрямую из `.git/HEAD` (поддерживает worktree `.git`-файл) без запуска proot.
 * Строго ограничивает размер метаданных (`<= 4 КБ`) и проверяет границы [workspaceRoot] через [WorkspacePathGuard].
 */
internal fun readGitBranch(projectDir: File, workspaceRoot: File = projectDir): String? = runCatching {
    val dotGit = File(projectDir, ".git")
    if (!WorkspacePathGuard.contains(workspaceRoot, dotGit, allowRoot = false)) return null
    val headFile = when {
        dotGit.isDirectory -> File(dotGit, "HEAD")
        dotGit.isFile -> {
            val raw = readBoundedSmallFile(dotGit)?.trim() ?: return null
            if (!raw.startsWith("gitdir:", ignoreCase = true)) return null
            val rel = raw.substringAfter(':').trim()
            if (rel.isEmpty()) return null
            val resolved = File(rel).let { if (it.isAbsolute) it else File(projectDir, rel) }
            File(resolved, "HEAD")
        }
        else -> return null
    }
    if (!WorkspacePathGuard.contains(workspaceRoot, headFile, allowRoot = false)) return null
    val line = readBoundedSmallFile(headFile)?.lineSequence()?.firstOrNull()?.trim().orEmpty()
    when {
        line.startsWith("ref: refs/heads/") -> line.removePrefix("ref: refs/heads/").trim().ifBlank { null }
        line.startsWith("ref:") -> line.substringAfterLast('/').trim().ifBlank { null }
        line.length >= 7 -> line.take(7)
        else -> null
    }
}.getOrNull()

/** Содержимое страницы «Файлы» (вынесено из [MainAppHostRoutes] для соблюдения лимита < 700 строк). */
@Composable
internal fun MainAppHostFilesContent(
    context: Context,
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    layout: RuntimeLayout,
    activeWorkspace: File,
    activeWorkspaceFolderPath: String,
    workspaceLabel: String,
    chatAttachments: SnapshotStateList<ChatAttachment>,
    scope: CoroutineScope,
    hasPrimaryNavChrome: Boolean = true,
) {
    WatchDirectory(
        activeWorkspaceFolderPath,
        enabled = ui.activePage == ActivePage.FILES || (ui.ideSplitActive && ui.ideRightTab == IdeRightTab.FILES),
    ) { runtimeUi.filesRevision += 1 }
    val projectDir = remember(activeWorkspaceFolderPath) { File(activeWorkspaceFolderPath) }
    var importTargetDir by remember(projectDir) { mutableStateOf(projectDir) }
    val filesImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    AttachmentImporter.importInto(context, importTargetDir, uris, activeWorkspace)
                }
                runtimeUi.filesRevision += 1
                runtimeUi.workspaceRevision += 1
                if (result.added.isNotEmpty()) {
                    Toast.makeText(context, context.getString(com.dsh.feature.files.R.string.files_imported, result.added.size), Toast.LENGTH_SHORT).show()
                }
                result.skipped.forEach { name ->
                    Toast.makeText(context, context.getString(R.string.attachment_copy_failed, name), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val resolvedFilesRoot by produceState(
        initialValue = Triple<File, File?, Boolean>(projectDir, null, true),
        ui.filesDir, activeWorkspace, projectDir,
    ) {
        value = withContext(Dispatchers.IO) {
            val candidate = ui.filesDir.takeIf {
                it.exists() && it.absolutePath != activeWorkspace.absolutePath && it.absolutePath != projectDir.absolutePath
            }
            val insideProject = candidate != null && runCatching {
                val rp = projectDir.canonicalPath
                val tp = candidate.canonicalPath
                tp == rp || tp.startsWith("$rp${File.separator}")
            }.getOrDefault(false)
            val effective = if (candidate != null && !insideProject && candidate.isDirectory) candidate else projectDir
            val insideWorkspace = effective == projectDir ||
                WorkspacePathGuard.contains(activeWorkspace, effective, allowRoot = true)
            Triple(effective, candidate?.takeIf { insideProject }, insideWorkspace)
        }
    }
    val (effectiveRoot, initialProjectDir, effectiveRootInsideWorkspace) = resolvedFilesRoot
    val effectiveLabel = if (effectiveRoot != projectDir) effectiveRoot.name else workspaceLabel
    val filesGit = remember(activeWorkspace, runtimeUi.activeWorkspaceName, activeWorkspaceFolderPath) {
        WorkspaceFilesGit(WorkspaceGit(layout, activeWorkspace), runtimeUi.activeWorkspaceName, File(activeWorkspaceFolderPath))
    }
    val filesSearch = remember(activeWorkspace, runtimeUi.activeWorkspaceName) {
        WorkspaceFilesSearch(WorkspaceSearch(layout, activeWorkspace), runtimeUi.activeWorkspaceName)
    }
    val workspaceCodeIntel = remember(activeWorkspace, runtimeUi.activeWorkspaceName) {
        WorkspaceCodeIntel(layout, activeWorkspace, runtimeUi.activeWorkspaceName)
    }
    DisposableEffect(workspaceCodeIntel) {
        onDispose { workspaceCodeIntel.close() }
    }
    val filesCodeIntel = remember(workspaceCodeIntel) { WorkspaceFilesCodeIntel(workspaceCodeIntel) }
    val filesGitHub = remember {
        object : FilesGitHub {
            override fun signedIn() = GitHubAccount.login(context) != null
            override suspend fun begin() = GitHubAccount.begin()
            override suspend fun await() = GitHubAccount.await(context)
            override fun errorOf(t: Throwable) = GitHubAccount.errorOf(t)
        }
    }
    fun attachToChat(file: File) {
        val rel = file.absolutePath.removePrefix(activeWorkspace.absolutePath).trimStart('/').replace('\\', '/')
        if (rel.isNotBlank() && chatAttachments.none { it.workspaceRelativePath == rel }) {
            chatAttachments.add(ChatAttachment(displayName = file.name, workspaceRelativePath = rel, sizeBytes = file.length(), localPath = file.absolutePath))
        }
    }
    val downloadWorkspaceFile = rememberWorkspaceFileDownload()
    val askTemplate = stringResource(com.dsh.feature.files.R.string.fs_ask_prompt)
    val showRootBack = effectiveRoot != projectDir || (!ui.ideSplitActive && !hasPrimaryNavChrome)
    FilesScreen(
        root = effectiveRoot,
        rootLabel = effectiveLabel,
        refreshKey = runtimeUi.filesRevision,
        git = if (effectiveRoot == projectDir) filesGit else null,
        onClose = {
            if (effectiveRoot != projectDir) ui.filesDir = activeWorkspace
            ui.activePage = ActivePage.CHAT
        },
        onAttach = { f -> attachToChat(f); ui.activePage = ActivePage.CHAT },
        onAsk = { f ->
            attachToChat(f)
            runtimeUi.voiceTranscriptTarget = null
            runtimeUi.voiceTranscript = askTemplate.format(f.name)
            ui.activePage = ActivePage.CHAT
        },
        onReview = { text ->
            ui.chatMode = ChatMode.AGENT
            ui.escalatedToAgent = true
            ui.selectedSessionId = null
            ui.pendingAutoSend = text
            ui.activePage = ActivePage.CHAT
        },
        commitMessage = { info ->
            com.dsh.ai.CommitMessageWriter.write(
                context = context,
                git = filesGit,
                info = info,
                preferredProviderId = DirectProfileResolver.currentActiveProviderId,
                preferredModelId = DirectProfileResolver.currentActiveModelId,
            )
        },
        gitHub = filesGitHub,
        pullText = { commits ->
            com.dsh.ai.PullTextWriter.write(
                context = context,
                commits = commits,
                preferredProviderId = DirectProfileResolver.currentActiveProviderId,
                preferredModelId = DirectProfileResolver.currentActiveModelId,
            )
        },
        onAskText = { text ->
            runtimeUi.voiceTranscriptTarget = null
            runtimeUi.voiceTranscript = text
            ui.activePage = ActivePage.CHAT
        },
        onShare = if (effectiveRootInsideWorkspace) ({ f ->
            if (!shareWorkspaceFile(context, f)) Toast.makeText(context, context.getString(R.string.share_failed), Toast.LENGTH_LONG).show()
        }) else null,
        onDownload = if (effectiveRootInsideWorkspace) downloadWorkspaceFile else null,
        search = filesSearch,
        codeIntel = filesCodeIntel,
        onImport = { dir ->
            importTargetDir = dir
            filesImportLauncher.launch(arrayOf("*/*"))
        },
        onToast = { text -> Toast.makeText(context, text, Toast.LENGTH_SHORT).show() },
        markdown = { text -> MarkdownMessageText(text) },
        onOpenInBrowser = { f ->
            BrowserUrls.workspaceUrl(effectiveRoot, f)?.let { url -> ui.browser = BrowserTarget(url, effectiveRoot) }
        },
        openDiffReviewTick = ui.filesOpenDiffReviewTick,
        onDiffReviewTickConsumed = { ui.filesOpenDiffReviewTick = 0 },
        openSearchTick = ui.filesOpenSearchTick,
        onSearchTickConsumed = { ui.filesOpenSearchTick = 0 },
        openCommitTick = ui.filesOpenCommitTick,
        onCommitTickConsumed = { ui.filesOpenCommitTick = 0 },
        openCloneTick = ui.filesOpenCloneTick,
        onCloneTickConsumed = { ui.filesOpenCloneTick = 0 },
        onFinishReview = { gi ->
            runtimeUi.lastReviewResult = buildReviewResultSummary(workspaceLabel, gi)
            ui.activePage = ActivePage.REVIEW_RESULT
        },
        initialDir = initialProjectDir,
        onInitialDirConsumed = { ui.filesDir = activeWorkspace },
        handleRootBack = ui.activePage == ActivePage.FILES && !ui.ideSplitActive,
        showRootBack = showRootBack,
    )
}
