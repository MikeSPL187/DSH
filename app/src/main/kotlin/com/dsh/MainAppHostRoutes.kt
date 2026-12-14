package com.dsh

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.res.stringResource
import com.dsh.core.bridge.BridgePluginCatalogData
import com.dsh.core.bridge.BridgePluginCatalogSource
import com.dsh.core.data.DefaultSettingsRepository
import com.dsh.core.data.DshRepository
import com.dsh.core.data.renameDirectSession
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.AgentTeamSummary
import com.dsh.core.model.ModelCatalogInfo
import com.dsh.core.model.PluginSlotEntry
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.TeamTaskItem
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.DeepSeekOAuthManager
import com.dsh.core.protocol.HostJobInfo
import com.dsh.feature.chat.ChatApproval
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.chat.ChatContextChip
import com.dsh.feature.chat.MarkdownMessageText
import com.dsh.feature.files.FilesGitHub
import com.dsh.feature.files.FilesScreen
import com.dsh.feature.sessions.DrawerHostItem
import com.dsh.feature.sessions.WorkspaceFolder
import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
import com.dsh.feature.settings.logic.AutomationStore
import com.dsh.feature.settings.ui.AutoProject
import com.dsh.feature.settings.ui.StPage
import com.dsh.feature.settings.ui.TrustedPluginRow
import com.dsh.plugin.nativehost.OfficialSlot
import com.dsh.runtime.host.HostRuntimeHolder
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.PluginBundleInstaller
import com.dsh.runtime.host.RuntimeBackupAndDiagnostics
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.RuntimePhase
import com.dsh.runtime.host.RuntimeStatus
import com.dsh.runtime.host.WorkspaceCodeIntel
import com.dsh.runtime.host.WorkspaceGit
import com.dsh.runtime.host.WorkspaceSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun buildDrawerHosts(
    context: Context,
    hosts: List<RemoteHostRecord>,
    phase: RuntimePhase,
    activeHostId: String,
    hostAuthFailed: Boolean,
): List<DrawerHostItem> {
    val localId = HostDescriptor.Local().id
    val localItem = DrawerHostItem(
        id = localId,
        name = context.getString(com.dsh.feature.sessions.R.string.dw_host_phone),
        transport = null,
        subtitle = context.getString(com.dsh.feature.sessions.R.string.dw_host_phone_sub),
        online = phase == RuntimePhase.RUNNING,
        authRequired = activeHostId == localId && hostAuthFailed,
    )
    val remoteItems = hosts.map { rec ->
        val active = rec.id == activeHostId
        DrawerHostItem(
            id = rec.id,
            name = rec.name,
            transport = rec.transport,
            subtitle = when (rec.transport) {
                RemoteHostTransport.SSH -> "SSH · ${rec.sshHost}"
                else -> rec.baseUrl.removePrefix("https://")
            },
            online = active && !hostAuthFailed,
            authRequired = active && hostAuthFailed,
        )
    }
    return listOf(localItem) + remoteItems
}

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
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { ProjectCheckpoints.onProjectRenamed(File(oldPath), File(newPath), layout) }
            runCatching { com.dsh.core.data.AgentMemory.onProjectRenamed(oldPath, newPath) }
        }
        runSuspendCatching { dshRepository.renameWorkspacePaths(ui.activeHostId, oldName, newName, oldPath, newPath) }
        runSuspendCatching { dshRepository.refreshSessions(ui.activeHostId) }
    },
)

/** Верхняя шапка чата с `ModernTopAppBar`, поиском/оглавлением Wave 6 и политикой «Хамелеон». */
@Composable
internal fun MainAppHostChatTopBar(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    dshRepository: DshRepository,
    status: RuntimeStatus,
    messages: List<ChatMessage>,
    hasActiveMessages: Boolean,
    sessions: List<SessionInfo>,
    directSessions: List<SessionInfo>,
    teamTasks: List<TeamTaskItem>,
    hostJobs: List<HostJobInfo>,
    agentTeam: AgentTeamSummary?,
    agentTeamEnabled: Boolean,
    sessionInspectorEnabled: Boolean,
    hasRightPaneEntries: Boolean,
    workspaceLabel: String,
    scrolled: Boolean,
    contextChip: ChatContextChip?,
    onToggleRightPane: () -> Unit,
    onOpenDrawer: () -> Unit,
    onStopDirect: () -> Unit = {},
    hasApiKey: Boolean = false,
    scope: CoroutineScope,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val codingMode = ui.effectiveCodingMode
    val modelPrefs = remember(context) { context.getSharedPreferences("dsh_model_prefs", Context.MODE_PRIVATE) }
    var modelPrefsTick by remember { mutableIntStateOf(0) }
    DisposableEffect(modelPrefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "last_model_id" || key == "last_model_name" || key == "last_model_provider" || key == "last_model_host_id") {
                modelPrefsTick += 1
            }
        }
        modelPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { modelPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val activeDirectModelLabel = remember(
        modelPrefsTick,
        DirectProfileResolver.currentActiveModelId,
        ui.chatMode,
        ui.activePage,
        ui.selectedSessionId,
        ui.pendingChatId,
        ui.currentAppSettings.defaultModel,
        hasApiKey,
        com.dsh.feature.settings.logic.DshUserPrefs.ollamaEnabled,
        com.dsh.feature.settings.logic.DshUserPrefs.ollamaModels,
        com.dsh.feature.settings.logic.DshUserPrefs.lmStudioEnabled,
        com.dsh.feature.settings.logic.DshUserPrefs.lmStudioModels,
        com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl,
        com.dsh.feature.settings.logic.DshUserPrefs.customDirectModels,
    ) {
        val prefsHost = modelPrefs.getString("last_model_host_id", null).orEmpty()
        val prefsModelId = modelPrefs.getString("last_model_id", null)?.takeIf { it.isNotBlank() }
        val prefsModelName = modelPrefs.getString("last_model_name", null)?.takeIf { it.isNotBlank() }
        val mid = if (prefsHost == ui.effectiveChatHostId && prefsModelId != null) {
            prefsModelId
        } else {
            DirectProfileResolver.currentActiveModelId?.takeIf { it.isNotBlank() } ?: prefsModelId
        }
        val available = DirectProfileResolver.availableDirectModels()
        val matched = mid?.let { id -> available.firstOrNull { it.modelId.equals(id, ignoreCase = true) }?.displayName }
        matched
            ?: prefsModelName?.takeIf { prefsHost == ui.effectiveChatHostId && (mid == null || prefsModelId.equals(mid, ignoreCase = true)) }
            ?: mid
            ?: available.firstOrNull()?.displayName
    }
    val headerTitle = when {
        !hasActiveMessages -> ""
        ui.chatMode == com.dsh.core.model.ChatMode.INCOGNITO ->
            stringResource(com.dsh.feature.chat.R.string.w6_mode_incognito)
        ui.chatMode == com.dsh.core.model.ChatMode.DIRECT ->
            directSessions.find { it.sessionId == ui.selectedSessionId }?.title ?: stringResource(R.string.app_name)
        else ->
            sessions.find { it.sessionId == ui.selectedSessionId }?.title ?: stringResource(R.string.app_name)
    }
    val headerWorkspace = when {
        codingMode -> workspaceLabel
        ui.chatMode == com.dsh.core.model.ChatMode.INCOGNITO -> activeDirectModelLabel ?: ""
        else -> activeDirectModelLabel ?: stringResource(com.dsh.feature.chat.R.string.w6_mode_direct)
    }
    val isLocalOrSshHost = ui.activeHostId == HostDescriptor.Local().id || ui.activeHostId.startsWith("ssh_")
    val hostLiveNow = if (codingMode) {
        if (isLocalOrSshHost) {
            status.phase == RuntimePhase.RUNNING && runtimeUi.localHostBound && !runtimeUi.hostAuthFailed
        } else {
            !runtimeUi.hostAuthFailed
        }
    } else {
        activeDirectModelLabel != null
    }
    ModernTopAppBar(
        workspace = headerWorkspace,
        live = hostLiveNow,
        scrolled = scrolled,
        context = if (codingMode) contextChip else null,
        onNew = {
            onStopDirect()
            if (ui.chatMode == com.dsh.core.model.ChatMode.INCOGNITO) {
                IncognitoStore.clear()
                ui.chatMode = com.dsh.core.model.ChatMode.DIRECT
            }
            ui.selectedSessionId = null
            ui.activeDirectQuote = null
            ui.activePage = ActivePage.CHAT
        },
        title = headerTitle,
        onToggleRightPane = if (codingMode && hasRightPaneEntries) onToggleRightPane else null,
        onToggleIncognito = null,
        incognitoActive = ui.chatMode == com.dsh.core.model.ChatMode.INCOGNITO,
        onSearchChat = if (hasActiveMessages || ui.chatSearchOpen) ({
            val next = !ui.chatSearchOpen
            ui.chatSearchOpen = next
            if (!next) ui.chatSearchQuery = ""
        }) else null,
        searchActive = ui.chatSearchOpen,
        onOutlineChat = if (hasActiveMessages) ({ ui.chatOutlineOpenTick += 1 }) else null,
        teamTasks = if (codingMode) teamTasks else emptyList(),
        hostJobs = if (codingMode) hostJobs else emptyList(),
        onKillJob = { job ->
            val sid = job.owner?.takeIf { it.isNotBlank() } ?: ui.selectedSessionId.orEmpty()
            scope.launch {
                val result = dshRepository.tasks.killJobResult(ui.activeHostId, sid, job.id)
                if (result is com.dsh.core.protocol.RemoteResult.Failure) {
                    Toast.makeText(context, context.getString(R.string.job_stop_failed, result.message), Toast.LENGTH_LONG).show()
                }
            }
        },
        onOpenJobOutput = { job -> runtimeUi.jobOutputTarget = job },
        inspectorEnabled = codingMode && sessionInspectorEnabled,
        onOpenInspector = { ui.sessionInspectorOpen = true },
        agentTeam = agentTeam,
        agentTeamLoading = runtimeUi.agentTeamLoading,
        teamEnabled = codingMode && agentTeamEnabled,
        currentSessionId = ui.selectedSessionId,
        onOpenMember = { memberSessionId ->
            ui.chatMode = com.dsh.core.model.ChatMode.AGENT
            ui.escalatedToAgent = true
            ui.selectedSessionId = memberSessionId
            ui.activePage = ActivePage.CHAT
            scope.launch { dshRepository.tasks.refreshAgentTeam(ui.activeHostId, memberSessionId) }
        },
        trailingSlot = if (codingMode) ({
            OfficialSlot(slot = com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot.SESSION_HEADER_CORNER) {}
        }) else null,
        onMenuClick = onOpenDrawer,
    )
}

/** Содержимое страницы «Файлы» (вынесено из [MainAppHost]). */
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
                com.dsh.core.model.WorkspacePathGuard.contains(activeWorkspace, effective, allowRoot = true)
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
            ui.chatMode = com.dsh.core.model.ChatMode.AGENT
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
        initialDir = initialProjectDir,
        onInitialDirConsumed = { ui.filesDir = activeWorkspace },
        handleRootBack = ui.activePage == ActivePage.FILES && !ui.ideSplitActive,
        showRootBack = !(ui.ideSplitActive && effectiveRoot == projectDir),
    )
}

/** Переключатель основных страниц приложения: Чат, Файлы, Плагины, Автоматизация, Терминал, Настройки. */
@Composable
internal fun MainAppHostPageSwitch(
    context: Context,
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    dshRepository: DshRepository,
    settingsRepository: DefaultSettingsRepository,
    runtimeManager: HostRuntimeManager,
    layout: RuntimeLayout,
    backupAndDiag: RuntimeBackupAndDiagnostics,
    oauthManager: DeepSeekOAuthManager,
    modelProviders: ModelProviders,
    appPluginInstaller: PluginBundleInstaller,
    bundleToggle: BundleToggle,
    nativePlugins: NativePluginsController,
    chatTopBar: @Composable (Boolean, ChatContextChip?) -> Unit,
    userName: String?,
    hasApiKey: Boolean,
    sessions: List<SessionInfo>,
    directSessions: List<SessionInfo> = emptyList(),
    activeSession: SessionInfo?,
    runningSessionIds: Set<String>,
    messages: List<ChatMessage>,
    chatApproval: ChatApproval?,
    catalogInfo: ModelCatalogInfo,
    cachedModelGroups: List<com.dsh.core.model.ModelProviderGroup>,
    availableModelNames: List<String>,
    effectiveModelIdByName: Map<String, String>,
    activeWorkspace: File,
    activeWorkspaceFolderPath: String,
    workspaceLabelOf: (String) -> String,
    workspaceFolders: List<WorkspaceFolder>,
    chatSender: ChatSender,
    directCoordinator: DirectChatCoordinator,
    arenaCoordinator: ArenaCoordinator,
    voice: VoiceInput,
    voiceEnabled: Boolean,
    cotTranslationEnabled: Boolean,
    chatAttachments: SnapshotStateList<ChatAttachment>,
    onPickAttachments: () -> Unit,
    onPickPhotos: () -> Unit,
    onTakePhoto: (() -> Unit)?,
    terminalSupported: Boolean,
    terminalRoute: @Composable (Boolean) -> Unit,
    bridgePluginCatalog: BridgePluginCatalogData,
    pluginSlotEntries: List<PluginSlotEntry>,
    pluginSettingsPages: List<com.dsh.core.model.PluginSettingsPage>,
    officialModelNamespaces: Set<String>,
    availableHosts: List<HostDescriptor>,
    status: RuntimeStatus,
    openAllFilesSettings: () -> Unit,
    onWorkspaceChanged: () -> Unit,
    onOpenDrawer: () -> Unit,
    scope: CoroutineScope,
    ideBlockedPorts: Set<Int> = emptySet(),
    onIdeRightPaneFocusChanged: (Boolean) -> Unit = {},
) {
    when (ui.activePage) {
        ActivePage.CHAT, ActivePage.FILES, ActivePage.TERMINAL -> AdaptiveIdeWorkspaceHost(
            ui = ui,
            runtimeUi = runtimeUi,
            layout = layout,
            activeWorkspace = activeWorkspace,
            activeWorkspaceFolderPath = activeWorkspaceFolderPath,
            blockedPorts = ideBlockedPorts,
            terminalSupported = terminalSupported,
            onRightPaneFocusChanged = onIdeRightPaneFocusChanged,
            chatContent = {
                PageContentSlot {
                    ChatRoute(
                        ChatDeps(
                            ui = ui, runtimeUi = runtimeUi, repository = dshRepository, settingsRepository = settingsRepository,
                            topBar = chatTopBar, userName = userName, hasApiKey = hasApiKey, sessions = sessions,
                            directSessions = directSessions,
                            activeSession = activeSession, runningSessionIds = runningSessionIds, messages = messages,
                            approval = chatApproval, catalog = catalogInfo, cachedModelGroups = cachedModelGroups,
                            availableModels = availableModelNames, modelIdByName = effectiveModelIdByName,
                            workspace = activeWorkspace, workspaceLabel = workspaceLabelOf(runtimeUi.activeWorkspaceName),
                            workspaceNames = workspaceFolders.map { workspaceLabelOf(it.name) },
                            sender = chatSender,
                            directCoordinator = directCoordinator,
                            arenaCoordinator = arenaCoordinator,
                            runtimeManager = runtimeManager, voice = voice, voiceEnabled = voiceEnabled,
                            translateReasoning = cotTranslationEnabled, attachments = chatAttachments,
                            onPickAttachments = onPickAttachments, onPickPhotos = onPickPhotos, onTakePhoto = onTakePhoto,
                            onOpenTerminal = if (terminalSupported && ui.effectiveCodingMode) ({
                                if (ui.ideSplitActive) ui.ideRightTab = IdeRightTab.TERMINAL else ui.activePage = ActivePage.TERMINAL
                            }) else null,
                            onOpenDrawer = onOpenDrawer,
                        ),
                    )
                }
            },
            filesContent = {
                PageContentSlot {
                    MainAppHostFilesContent(
                        context = context, ui = ui, runtimeUi = runtimeUi, layout = layout,
                        activeWorkspace = activeWorkspace, activeWorkspaceFolderPath = activeWorkspaceFolderPath,
                        workspaceLabel = workspaceLabelOf(runtimeUi.activeWorkspaceName),
                        chatAttachments = chatAttachments, scope = scope,
                    )
                }
            },
            terminalContent = {
                if (terminalSupported) terminalRoute(!ui.ideSplitActive) else TerminalUnavailableScreen(
                    onBack = if (!ui.ideSplitActive) ({ ui.activePage = ActivePage.CHAT }) else null,
                    onEnable = { bundleToggle.toggle("@deepseek-ai/dsh-experimental-terminal-bundle", true) },
                )
            },
        )

        ActivePage.PLUGINS -> DshPluginsRoute(
            PluginDeps(
                bundles = bridgePluginCatalog.bundles,
                natives = runtimeUi.nativeDiscovered,
                slotEntries = pluginSlotEntries,
                settingsPages = pluginSettingsPages,
                rootfsDir = layout.rootfsDir,
                installCacheDir = layout.cacheDir,
                hostLive = !runtimeUi.hostAuthFailed && (
                    if (ui.activeHostId == HostDescriptor.Local().id || ui.activeHostId.startsWith("ssh_")) {
                        status.phase == RuntimePhase.RUNNING && runtimeUi.localHostBound
                    } else true
                ),
                pins = { nativePlugins.trustStore.pins() },
                loadSettings = { ns -> dshRepository.plugins.pluginSettingsDocument(ns) },
                saveSettings = { ns, patch, revision -> dshRepository.plugins.updatePluginSettings(ns, patch, revision) },
                marketIndexes = { dshRepository.plugins.marketIndexes(ui.activeHostId) },
                marketSearch = { url, query -> dshRepository.plugins.marketSearch(ui.activeHostId, url, query) },
                toggleBundle = bundleToggle::toggle,
                install = { spec ->
                    installPluginWithProgress(
                        context = context, repository = dshRepository, hostId = ui.activeHostId, pkgName = spec,
                        installer = appPluginInstaller, onProgress = { _, _ -> },
                        onManagedPackages = { runtimeUi.managedPluginPackages = it },
                        onNativeCompanion = { ui.nativeCompanionAvailable = it },
                    )
                },
                uninstallBundle = { name ->
                    // Сначала удаляем сам JS-пакет, и только при успехе ставим в очередь удаление компаньонов и перезапускаем Host (DSH-109, DSH-110, DSH-197).
                    val removed = if (name in runtimeUi.managedPluginPackages) {
                        val ok = appPluginInstaller.uninstall(name).isSuccess
                        if (ok) {
                            runtimeUi.managedPluginPackages = withContext(Dispatchers.IO) {
                                runSuspendCatching { appPluginInstaller.managedPackages() }.getOrDefault(runtimeUi.managedPluginPackages)
                            }
                            HostRuntimeHolder.restartHost?.invoke()
                        }
                        ok
                    } else {
                        val ok = dshRepository.plugins.uninstallPlugin(ui.activeHostId, name).getOrDefault(false)
                        if (ok) appPluginInstaller.stripRowMountName(name)
                        ok
                    }
                    if (removed) {
                        nativePlugins.uninstallCompanionsOf(name)
                        dshRepository.plugins.refreshPluginInventory(ui.activeHostId)
                        dshRepository.plugins.refreshBridgePluginCatalog()
                        dshRepository.plugins.refreshPluginSettingsPages()
                    }
                    removed
                },
                uninstallApk = { pkg -> nativePlugins.requestApkUninstall(pkg) },
                onNativeChanged = { nativePlugins.rescan() },
                trustCandidate = nativePlugins.pendingApprovals.firstOrNull(),
                onTrust = { nativePlugins.trust(it) },
                onDismissTrust = { nativePlugins.dismiss(it) },
                onAsk = { text ->
                    ui.chatMode = com.dsh.core.model.ChatMode.AGENT
                    ui.escalatedToAgent = true
                    ui.pendingComposerText = text
                    ui.selectedSessionId = null
                    ui.activePage = ActivePage.CHAT
                },
                onCreateWithAgent = {
                    ui.chatMode = com.dsh.core.model.ChatMode.AGENT
                    ui.escalatedToAgent = true
                    ui.pendingAgentPreset = "cordis"
                    ui.pendingComposerText = context.getString(R.string.plr_create_prefill)
                    ui.selectedSessionId = null
                    ui.activePage = ActivePage.CHAT
                },
                onOpenSource = { dir -> ui.filesDir = dir; ui.activePage = ActivePage.FILES },
                onOpenPluginUi = { id -> ui.pluginUiOpen = id },
                speech = SpeechHooks(
                    catalog = { dshRepository.speech.speechCatalog(ui.activeHostId) },
                    configure = { providerId, language -> dshRepository.speech.speechConfigure(ui.activeHostId, providerId, language) },
                    prepare = { providerId, source -> dshRepository.speech.speechPrepare(ui.activeHostId, providerId, source) },
                    cancelPrepare = { providerId -> dshRepository.speech.speechCancelPrepare(ui.activeHostId, providerId) },
                ),
                onClose = ui::closePlugins,
            ),
        )

        ActivePage.AUTOMATION -> DshAutomationRoute(
            projects = workspaceFolders.map { AutoProject(it.name, it.path) }
                .ifEmpty { listOf(AutoProject(activeWorkspace.name, activeWorkspace.absolutePath)) },
            models = availableModelNames,
            hostTasks = HostSchedules.flow?.collectAsState()?.value.orEmpty(),
            onOpenSession = { sid ->
                ui.chatMode = com.dsh.core.model.ChatMode.AGENT
                ui.escalatedToAgent = true
                ui.selectedSessionId = sid
                ui.activePage = ActivePage.CHAT
            },
            onClose = { ui.activePage = ActivePage.CHAT },
        )

        ActivePage.SETTINGS -> DshSettingsRoute(
            SettingsDeps(
                ui = ui, runtimeUi = runtimeUi, repository = dshRepository, settingsRepository = settingsRepository,
                runtimeManager = runtimeManager, layout = layout, backup = backupAndDiag, oauthManager = oauthManager,
                officialNamespaces = officialModelNamespaces, modelProviders = modelProviders, workspace = activeWorkspace,
                activeProjectDir = File(activeWorkspaceFolderPath), availableModels = availableModelNames, remotes = availableHosts,
                pluginsOn = if (bridgePluginCatalog.source == BridgePluginCatalogSource.NONE) null else bridgePluginCatalog.bundles.count { it.enabled } +
                    runtimeUi.nativePluginItems.count { it.statusLabel == context.getString(R.string.plugin_status_installed) },
                trustedNative = runtimeUi.nativePluginItems.filter { it.signatureFingerprint != null }.map { item ->
                    TrustedPluginRow(
                        id = item.pluginId, name = item.name, letter = item.name.take(1).uppercase(),
                        hue = (item.pluginId.hashCode().toLong() and 0xffff).toFloat() % 360f,
                        cert = item.signatureFingerprint.orEmpty().chunked(2).let { c -> if (c.size > 6) c.take(3).joinToString(":") + "…" + c.takeLast(2).joinToString(":") else c.joinToString(":") },
                        blocked = item.statusLabel == context.getString(R.string.plugin_status_identity_mismatch),
                    )
                },
                openAllFilesSettings = openAllFilesSettings,
                onWorkspaceChanged = onWorkspaceChanged,
                onOpenTerminal = { ui.activePage = ActivePage.TERMINAL },
                onOpenPlugins = { ui.activePage = ActivePage.PLUGINS },
                onOpenAutomation = { ui.activePage = ActivePage.AUTOMATION },
                automationsOn = AutomationStore.items.count { it.on },
                automationModel = AutomationStore.defaultModel,
                onAutomationModel = { m, r -> AutomationStore.setDefaultModel(m, r) },
                onClose = { ui.activePage = ActivePage.CHAT },
            ),
            status = status,
            initialPage = ui.settingsInitialSection,
        )
    }
}
