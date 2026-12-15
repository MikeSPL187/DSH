package com.dsh

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.dsh.core.data.DshRepository
import com.dsh.core.data.HostWorkspaceInfo
import com.dsh.core.data.setSessionFolder
import com.dsh.core.data.upsertFolder
import com.dsh.core.designsystem.DshHeadlessModal
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.ChatMode
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.RunStatus
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.ForwardedWaterfall
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.sessions.AttachFileToChatSheetBody
import com.dsh.feature.sessions.AttachableWorkspaceFile
import com.dsh.feature.sessions.ContinueWorkCardKind
import com.dsh.feature.sessions.ContinueWorkScreen
import com.dsh.feature.sessions.DrawerSession
import com.dsh.feature.sessions.FolderDetailSheetBody
import com.dsh.feature.sessions.FolderEditorSheetBody
import com.dsh.feature.sessions.MoveChatToFolderSheetBody
import com.dsh.feature.sessions.ProjectSettingsSheetBody
import com.dsh.feature.sessions.R as SessionsR
import com.dsh.feature.sessions.ResumeSessionSheetBody
import com.dsh.feature.sessions.ResumeSessionState
import com.dsh.feature.sessions.ReviewResultFile
import com.dsh.feature.sessions.ReviewResultScreen
import com.dsh.feature.sessions.ReviewResultSummary
import com.dsh.feature.sessions.WorkspaceFolder
import com.dsh.feature.sessions.drawerTime
import com.dsh.feature.sessions.selectContinueWorkCard
import com.dsh.feature.settings.logic.InstructionScope
import com.dsh.feature.settings.ui.StPage
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.WorkspaceGit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private val IGNORED_ATTACH_DIRS = setOf(".git", "node_modules", "build", ".gradle", ".idea", "__pycache__")
private val CODE_EXTENSIONS = setOf(
    "kt", "kts", "java", "ts", "tsx", "js", "jsx", "py", "go", "rs", "c", "cc", "cpp", "h", "hpp",
    "sh", "bash", "zsh", "sql", "xml", "json", "yaml", "yml", "toml", "css", "scss", "html", "swift",
)
private const val MAX_ATTACH_SCAN_DEPTH = 6
private const val MAX_ATTACH_SCAN_FILES = 500

/**
 * Безопасное сканирование файлов проекта для листа `46-4`:
 * пропускает `.git`/`node_modules`/`build`/скрытые каталоги, проверяет [WorkspacePathGuard.contains]
 * по каноническим путям (блокирует симлинки наружу) и ограничивает глубину 6 / 500 файлов.
 */
internal fun scanAttachableProjectFiles(
    projectDir: File,
    workspaceRoot: File,
): List<AttachableWorkspaceFile> {
    if (!WorkspacePathGuard.contains(workspaceRoot, projectDir, allowRoot = true)) return emptyList()
    val canonicalRootFile = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: return emptyList()
    val canonicalProjectFile = runCatching { projectDir.canonicalFile }.getOrNull() ?: return emptyList()
    if (!canonicalProjectFile.isDirectory) return emptyList()
    val canonicalRootPath = canonicalRootFile.toPath()
    val canonicalProjectPath = canonicalProjectFile.toPath()
    val result = ArrayList<AttachableWorkspaceFile>(64)

    fun walk(dir: File, depth: Int) {
        if (depth > MAX_ATTACH_SCAN_DEPTH || result.size >= MAX_ATTACH_SCAN_FILES) return
        val children = WorkspacePathGuard.listSafeChildren(canonicalProjectFile, dir)
            .sortedWith(compareBy<com.dsh.core.model.SafeChildStat> { !it.isDirectory }.thenBy { it.lowerName })
        for (child in children) {
            if (result.size >= MAX_ATTACH_SCAN_FILES) return
            val name = child.file.name
            if (child.isHidden || name in IGNORED_ATTACH_DIRS) continue
            if (child.isDirectory) {
                walk(child.file, depth + 1)
            } else if (child.isRegularFile) {
                val childPath = child.file.toPath()
                val relFromRoot = runCatching { canonicalRootPath.relativize(childPath).toString().replace('\\', '/') }.getOrDefault("")
                val relFromProject = runCatching { canonicalProjectPath.relativize(childPath).toString().replace('\\', '/') }.getOrDefault(name)
                val parentRel = relFromProject.substringBeforeLast('/', "").replace("/", " / ")
                val ext = name.substringAfterLast('.', "").lowercase()
                result += AttachableWorkspaceFile(
                    name = name,
                    relativePath = relFromRoot.ifBlank { relFromProject },
                    directoryDisplay = parentRel,
                    sizeBytes = child.size,
                    localPath = child.file.absolutePath,
                    isCode = ext in CODE_EXTENSIONS,
                )
            }
        }
    }

    walk(canonicalProjectFile, 0)
    return result
}

/** Экран «С возвращением / Недавние проекты» (`70-1`). */
@Composable
internal fun AppContinueWorkRoute(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    application: DshApplication,
    layout: RuntimeLayout,
    activeWorkspace: File,
    workspaceFolders: List<WorkspaceFolder>,
    sessions: List<SessionInfo>,
    directSessions: List<SessionInfo>,
    pendingApprovalWaterfalls: List<ForwardedWaterfall>,
    workspaceLabelOf: (String) -> String,
    onOpenDrawer: () -> Unit,
    onStopDirect: () -> Unit,
) {
    val context = LocalContext.current
    val codingMode = ui.effectiveCodingMode
    val journalRecords by application.chatRunJournal.records.collectAsState()
    val gitStatus by produceState<WorkspaceGit.Status?>(null, codingMode, layout, activeWorkspace, runtimeUi.activeWorkspaceName, runtimeUi.filesRevision) {
        value = if (!codingMode) null else withContext(Dispatchers.IO) {
            runSuspendCatching { WorkspaceGit(layout, activeWorkspace).status(runtimeUi.activeWorkspaceName) }.getOrNull()
        }
    }
    val activeProjectLabel = workspaceLabelOf(runtimeUi.activeWorkspaceName)
    val dirtyCount = if (codingMode) (gitStatus?.changes?.size ?: 0) else 0
    val waitingSession = remember(pendingApprovalWaterfalls, sessions, ui.activeHostId, activeProjectLabel) {
        val waitingId = pendingApprovalWaterfalls
            .firstOrNull { it.hostId == ui.activeHostId && !it.agentId.isNullOrBlank() }
            ?.agentId ?: return@remember null
        val s = sessions.firstOrNull { it.sessionId == waitingId } ?: return@remember null
        DrawerSession(
            id = s.sessionId,
            title = s.title.ifBlank { context.getString(R.string.drawer_untitled_session) },
            time = drawerTime(s.updatedAt),
            updatedAt = s.updatedAt,
            waiting = true,
            projectName = activeProjectLabel,
        )
    }
    val interruptedTarget = remember(journalRecords, sessions, activeProjectLabel) {
        val rec = journalRecords
            .filter { it.status == RunStatus.INTERRUPTED && !it.sessionId.isNullOrBlank() && it.hostId != INCOGNITO_HOST_ID }
            .maxByOrNull { it.createdAt } ?: return@remember null
        val sid = rec.sessionId ?: return@remember null
        val match = sessions.firstOrNull { it.sessionId == sid }
        ResumeSessionState(
            hostId = rec.hostId,
            sessionId = sid,
            title = match?.title?.ifBlank { rec.text.take(48) } ?: rec.text.take(48).ifBlank { context.getString(R.string.drawer_untitled_session) },
            lastStep = rec.text.trim().take(60).ifBlank { rec.error.orEmpty() },
            projectName = rec.workspaceName.takeIf { it.isNotBlank() }?.let(workspaceLabelOf) ?: activeProjectLabel,
        )
    }
    val latestSession = remember(sessions, directSessions, activeProjectLabel) {
        val all = (sessions.map { it to false } + directSessions.map { it to true })
            .filterNot { it.first.archived }
            .maxByOrNull { it.first.updatedAt } ?: return@remember null
        val (s, isDirect) = all
        DrawerSession(
            id = s.sessionId,
            title = s.title.ifBlank { context.getString(R.string.drawer_untitled_session) },
            time = drawerTime(s.updatedAt),
            updatedAt = s.updatedAt,
            isDirectChat = isDirect,
            projectName = if (isDirect) context.getString(SessionsR.string.dw2_direct_chat) else activeProjectLabel,
        )
    }

    val reviewSub = pluralStringResource(SessionsR.plurals.dw2_waiting_files, dirtyCount.coerceAtLeast(1), dirtyCount.coerceAtLeast(1))
    val waitingSub = stringResource(SessionsR.string.dw2_cw_waiting_decision)
    val interruptedSub = stringResource(SessionsR.string.dw2_cw_interrupted_sub)
    val latestFallbackSub = stringResource(SessionsR.string.dw2_cw_sub)
    val featured = remember(
        activeProjectLabel, dirtyCount, waitingSession, interruptedTarget, latestSession,
        waitingSub, reviewSub, interruptedSub, latestFallbackSub,
    ) {
        selectContinueWorkCard(
            activeProjectName = activeProjectLabel,
            dirtyFileCount = dirtyCount,
            waitingSession = waitingSession,
            interruptedTarget = interruptedTarget,
            latestSession = latestSession,
            waitingSubtitle = waitingSub,
            reviewSubtitle = reviewSub,
            interruptedSubtitle = interruptedSub,
            latestFallbackSubtitle = latestFallbackSub,
        )
    }
    val recentProjects = remember(workspaceFolders, codingMode) {
        if (!codingMode) emptyList()
        else workspaceFolders.sortedByDescending { folder ->
            maxOf(folder.updatedAt, folder.sessions.maxOfOrNull { it.updatedAt } ?: 0L)
        }
    }

    fun clearIncognitoIfActive(resetToDirect: Boolean = false) {
        if (ui.chatMode == ChatMode.INCOGNITO) {
            IncognitoStore.clear()
            if (resetToDirect) {
                ui.chatMode = ChatMode.DIRECT
                ui.escalatedToAgent = false
            }
        }
    }

    ContinueWorkScreen(
        featured = featured,
        recentProjects = recentProjects,
        displayProjectName = workspaceLabelOf,
        projectTimeLabel = { folder ->
            val ts = maxOf(folder.updatedAt, folder.sessions.maxOfOrNull { it.updatedAt } ?: 0L)
            if (ts > 0L) drawerTime(ts) else ""
        },
        onFeaturedAction = { card ->
            when (card.kind) {
                ContinueWorkCardKind.REVIEW_CHANGES -> {
                    ui.filesOpenDiffReviewTick += 1
                    ui.activePage = ActivePage.FILES
                }
                ContinueWorkCardKind.WAITING_APPROVAL -> {
                    onStopDirect()
                    clearIncognitoIfActive()
                    ui.chatMode = ChatMode.AGENT
                    ui.escalatedToAgent = true
                    ui.selectedSessionId = card.sessionId
                    ui.activePage = ActivePage.CHAT
                }
                ContinueWorkCardKind.INTERRUPTED -> {
                    runtimeUi.resumeSessionTarget = interruptedTarget
                }
                ContinueWorkCardKind.LATEST_CHAT -> {
                    val sid = card.sessionId
                    val isDirect = sid != null && directSessions.any { it.sessionId == sid }
                    onStopDirect()
                    clearIncognitoIfActive()
                    ui.chatMode = if (isDirect) ChatMode.DIRECT else ChatMode.AGENT
                    ui.escalatedToAgent = !isDirect
                    ui.selectedSessionId = sid
                    ui.activePage = ActivePage.CHAT
                }
            }
        },
        onOpenProject = { folder ->
            onStopDirect()
            runtimeUi.activeWorkspaceName = folder.name
            val latest = folder.sessions.filterNot { it.archived }.maxByOrNull { it.updatedAt }
            if (latest != null) {
                clearIncognitoIfActive()
                ui.chatMode = ChatMode.AGENT
                ui.escalatedToAgent = true
                ui.selectedSessionId = latest.sessionId
            } else {
                clearIncognitoIfActive(resetToDirect = true)
                ui.selectedSessionId = null
            }
            ui.activePage = ActivePage.CHAT
        },
        onNewChat = {
            onStopDirect()
            clearIncognitoIfActive(resetToDirect = true)
            ui.selectedSessionId = null
            ui.activeDirectQuote = null
            ui.activePage = ActivePage.CHAT
        },
        onOpenSearch = onOpenDrawer,
        onOpenSettings = {
            ui.settingsInitialSection = null
            ui.activePage = ActivePage.SETTINGS
        },
    )
}

/** Экран «Правки приняты» (`70-4`) с защитой от потери транзиентного состояния при process death. */
@Composable
internal fun AppReviewResultRoute(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
) {
    val summary = runtimeUi.lastReviewResult
    if (summary == null) {
        LaunchedEffect(Unit) { ui.activePage = ActivePage.CHAT }
        return
    }
    ReviewResultScreen(
        summary = summary,
        onBack = { ui.activePage = ActivePage.CHAT },
        onOpenFile = {
            ui.filesOpenDiffReviewTick += 1
            ui.activePage = ActivePage.FILES
        },
        onCreateCommit = {
            ui.filesOpenCommitTick += 1
            ui.activePage = ActivePage.FILES
        },
        onBackToChat = { ui.activePage = ActivePage.CHAT },
    )
}

/** Модальные листы Wave 2: проверка прерванной сессии (`70-3`) и прикрепление файла проекта (`46-4`). */
@Composable
internal fun AppSessionsWave2Overlays(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    dshRepository: DshRepository,
    activeWorkspace: File,
    activeWorkspaceFolderPath: String,
    chatAttachments: SnapshotStateList<ChatAttachment>,
    scope: CoroutineScope,
    onStopDirect: () -> Unit,
    onSwitchHostThen: (String, () -> Unit) -> Unit = { _, after -> after() },
) {
    runtimeUi.resumeSessionTarget?.let { target ->
        DshHeadlessModal(onDismiss = { runtimeUi.resumeSessionTarget = null }) {
            ResumeSessionSheetBody(
                state = target,
                onLater = { runtimeUi.resumeSessionTarget = null },
                onCheck = {
                    runtimeUi.resumeSessionTarget = null
                    onStopDirect()
                    if (ui.chatMode == ChatMode.INCOGNITO) IncognitoStore.clear()
                    val openResumed = {
                        ui.chatMode = ChatMode.AGENT
                        ui.escalatedToAgent = true
                        ui.selectedSessionId = target.sessionId
                        ui.activePage = ActivePage.CHAT
                        scope.launch {
                            dshRepository.watchSession(target.hostId, target.sessionId)
                            dshRepository.refreshSessions(target.hostId)
                        }
                        Unit
                    }
                    if (target.hostId.isNotBlank() && target.hostId != ui.activeHostId) {
                        onSwitchHostThen(target.hostId, openResumed)
                    } else {
                        openResumed()
                    }
                },
            )
        }
    }

    if (runtimeUi.showAttachProjectFileSheet) {
        val projectDir = remember(activeWorkspaceFolderPath) { File(activeWorkspaceFolderPath) }
        val scanned by produceState<Pair<Boolean, List<AttachableWorkspaceFile>>>(true to emptyList(), projectDir, runtimeUi.filesRevision) {
            value = true to emptyList()
            val files = withContext(Dispatchers.IO) { scanAttachableProjectFiles(projectDir, activeWorkspace) }
            value = false to files
        }
        DshHeadlessModal(onDismiss = { runtimeUi.showAttachProjectFileSheet = false }) {
            AttachFileToChatSheetBody(
                files = scanned.second,
                loading = scanned.first,
                onAttach = { chosen ->
                    chosen.forEach { file ->
                        if (chatAttachments.none { it.workspaceRelativePath == file.relativePath }) {
                            chatAttachments.add(
                                ChatAttachment(
                                    displayName = file.name,
                                    workspaceRelativePath = file.relativePath,
                                    sizeBytes = file.sizeBytes,
                                    localPath = file.localPath,
                                ),
                            )
                        }
                    }
                    runtimeUi.showAttachProjectFileSheet = false
                },
                onDismiss = { runtimeUi.showAttachProjectFileSheet = false },
            )
        }
    }
}

/** Открыть лист параметров проекта (`46-2`) с реальной логикой всех пунктов. */
internal fun openProjectSettingsSheet(
    context: Context,
    state: AppDrawerState,
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    repository: DshRepository,
    scope: CoroutineScope,
    folder: WorkspaceFolder,
    displayTitle: String,
    hostWorkspaces: List<HostWorkspaceInfo>,
    workspaceRoot: File,
    hostLive: Boolean,
    onMoveWorkspace: (WorkspaceFolder, Int) -> Unit,
) {
    val hostIdx = hostWorkspaces.indexOf(hostWorkspaces.forFolder(folder.path, workspaceRoot))
    val canMoveUp = hostLive && hostIdx > 0
    val canMoveDown = hostLive && hostIdx in 0 until hostWorkspaces.lastIndex
    state.sheet = {
        ProjectSettingsSheetBody(
            projectTitle = displayTitle,
            onOpenFolder = {
                runtimeUi.activeWorkspaceName = folder.name
                ui.filesDir = File(folder.path)
                state.sheet = null
                state.drawer.close()
                ui.activePage = ActivePage.FILES
            },
            onRename = {
                state.sheet = null
                runtimeUi.renameWorkspaceFolder = folder
                runtimeUi.renameWorkspaceName = folder.name
            },
            onOpenInstructions = {
                runtimeUi.activeWorkspaceName = folder.name
                ui.settingsInitialSection = StPage.Instructions
                ui.settingsInitialInstructionScope = InstructionScope.PROJECT
                state.sheet = null
                state.drawer.close()
                ui.activePage = ActivePage.SETTINGS
            },
            onOpenMemory = {
                runtimeUi.activeWorkspaceName = folder.name
                ui.settingsInitialSection = StPage.Memory
                ui.settingsInitialInstructionScope = null
                state.sheet = null
                state.drawer.close()
                ui.activePage = ActivePage.SETTINGS
            },
            onArchiveChats = {
                state.sheet = null
                val activeChats = folder.sessions.filter { !it.archived }
                if (activeChats.isEmpty()) {
                    Toast.makeText(context, context.getString(SessionsR.string.dw2_project_archive_empty), Toast.LENGTH_SHORT).show()
                } else {
                    val targetHost = ui.activeHostId
                    scope.launch {
                        var archived = 0
                        for (s in activeChats) {
                            if (repository.setSessionArchived(targetHost, s.sessionId, true)) archived++
                        }
                        val msg = if (archived > 0) {
                            context.getString(SessionsR.string.dw2_project_archived_toast, archived)
                        } else {
                            context.getString(SessionsR.string.dw_session_action_failed)
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDelete = {
                state.sheet = null
                runtimeUi.deleteWorkspaceFolder = folder
            },
            onMoveUp = if (canMoveUp) ({ onMoveWorkspace(folder, -1) }) else null,
            onMoveDown = if (canMoveDown) ({ onMoveWorkspace(folder, 1) }) else null,
            onDismiss = { state.sheet = null },
        )
    }
}

/** Открыть лист перемещения чата в папку (`46-3`) с созданием новой папки на лету. */
internal fun openMoveChatToFolderSheet(
    state: AppDrawerState,
    repository: DshRepository,
    scope: CoroutineScope,
    targetHost: String,
    session: DrawerSession,
    projectName: String,
    folders: List<ChatFolderInfo>,
) {
    state.sheet = {
        MoveChatToFolderSheetBody(
            session = session,
            projectName = projectName,
            folders = folders,
            onCreateFolder = {
                state.sheet = {
                    FolderEditorSheetBody(
                        existing = null,
                        onSave = { newName ->
                            val newId = "fld_${UUID.randomUUID().toString().take(8)}"
                            scope.launch {
                                repository.upsertFolder(ChatFolderInfo(id = newId, name = newName, sortOrder = folders.size))
                                repository.setSessionFolder(targetHost, session.id, newId)
                            }
                        },
                        onDelete = null,
                        onDismiss = { state.sheet = null },
                    )
                }
            },
            onMove = { chosenFolderId ->
                state.sheet = null
                scope.launch { repository.setSessionFolder(targetHost, session.id, chosenFolderId) }
            },
            onDismiss = { state.sheet = null },
        )
    }
}

/** Открыть детальный просмотр папки (`05-2`) из дровера. */
internal fun openFolderDetailSheet(
    state: AppDrawerState,
    folder: ChatFolderInfo,
    sessions: List<DrawerSession>,
    onSelectSession: (String) -> Unit,
    onNewChatInFolder: () -> Unit,
    onRenameFolder: (id: String, name: String) -> Unit,
    onDeleteFolder: (id: String) -> Unit,
) {
    state.sheet = {
        FolderDetailSheetBody(
            folder = folder,
            sessions = sessions,
            onSelectSession = { sid ->
                state.sheet = null
                onSelectSession(sid)
            },
            onNewChatInFolder = {
                state.sheet = null
                onNewChatInFolder()
            },
            onEditFolder = {
                state.sheet = {
                    FolderEditorSheetBody(
                        existing = folder,
                        onSave = { name -> onRenameFolder(folder.id, name) },
                        onDelete = { onDeleteFolder(folder.id) },
                        onDismiss = { state.sheet = null },
                    )
                }
            },
            onDismiss = { state.sheet = null },
        )
    }
}

/** Построить [ReviewResultSummary] из [com.dsh.feature.files.GitInfo] после завершения ревью диффа (`70-4`). */
internal fun buildReviewResultSummary(
    projectName: String,
    gitInfo: com.dsh.feature.files.GitInfo,
): ReviewResultSummary {
    val files = gitInfo.changes.map { ch ->
        val clean = ch.path.replace('\\', '/')
        val name = clean.substringAfterLast('/')
        val dir = clean.substringBeforeLast('/', "").takeIf { it != clean }.orEmpty()
        ReviewResultFile(path = clean, name = name, dir = dir, added = ch.added, deleted = ch.deleted)
    }
    return ReviewResultSummary(
        projectName = projectName,
        branch = gitInfo.branch,
        files = files,
        totalAdded = files.sumOf { it.added },
        totalDeleted = files.sumOf { it.deleted },
    )
}
