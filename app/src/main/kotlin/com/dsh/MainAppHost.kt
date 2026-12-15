package com.dsh

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import com.dsh.core.data.getDirectSessions
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshSheetScaffold
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.core.model.ChatMode
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.DirectChatClient
import com.dsh.feature.chat.CanvasArtifact
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.chat.ChatContextChip
import com.dsh.feature.chat.LocalChatServices
import com.dsh.feature.chat.LocalOpenInCanvas
import com.dsh.feature.chat.LocalOpenWebUrl
import com.dsh.feature.chat.LocalRunInTerminal
import com.dsh.feature.files.WorkspaceManager
import com.dsh.feature.sessions.DshPushDrawer
import com.dsh.feature.settings.UpdateCenter
import com.dsh.feature.settings.ui.StPage
import com.dsh.plugin.nativehost.NativeHost
import com.dsh.plugin.nativehost.nativeGuideEntries
import com.dsh.plugin.nativehost.nativeRightPaneTabs
import com.dsh.plugin.surface.SurfaceCatalogStore
import com.dsh.runtime.host.HostProcessRunner
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.PluginBundleInstaller
import com.dsh.runtime.host.RuntimeBackupAndDiagnostics
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.RuntimePhase
import com.dsh.terminal.DshTerminalRoute
import com.dsh.terminal.TerminalHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File

@Composable
fun MainAppHost(
    context: Context,
    runtimeManager: HostRuntimeManager,
    runner: HostProcessRunner,
    surfaceStore: SurfaceCatalogStore,
    oauthManager: com.dsh.core.protocol.DeepSeekOAuthManager,
    workspaceManager: WorkspaceManager,
    layout: RuntimeLayout,
    dshRepository: com.dsh.core.data.DshRepository,
    settingsRepository: com.dsh.core.data.DefaultSettingsRepository,
    /** Сигнал пересканировать APK-компаньоны (растёт в onResume): после установки или удаления. */
    nativePluginRescanFlow: StateFlow<Int> = MutableStateFlow(0),
    onIncognitoModeChanged: (Boolean) -> Unit = {},
) {
    val onboardingPreferences = remember { com.dsh.feature.runtime.OnboardingPreferences(context) }
    val runtimeUi = rememberAppRuntimeUiState(
        initialOnboarding = !onboardingPreferences.isCompleted,
        initialRootfsProgress = 0f to context.getString(R.string.runtime_checking),
    )

    val drawerUi = remember { AppDrawerState() }
    val drawerState = drawerUi.drawer
    val scope = rememberCoroutineScope()

    val updateInfo by UpdateCenter.update.collectAsState()
    LaunchedEffect(Unit) { UpdateCenter.ensureChecked(context) }

    val persistedSettings by settingsRepository.settingsFlow.collectAsState()
    var workspaceChoiceKey by remember { mutableIntStateOf(0) }
    val activeWorkspace = remember(workspaceChoiceKey) { StorageAccess.workspaceRoot(context) }

    var storageAccessTick by remember { mutableIntStateOf(0) }
    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { storageAccessTick += 1 }
    val openAllFilesSettings: () -> Unit = {
        if (StorageAccess.usesAllFilesSettings) StorageAccess.openAllFilesSettings(context)
        else legacyStoragePermissionLauncher.launch(StorageAccess.legacyPermissions)
    }

    val ui = rememberAppUiState(
        initialSettings = persistedSettings,
        initialWorkspace = activeWorkspace,
        initialAllFilesAccess = StorageAccess.hasAccess(context),
    )
    LaunchedEffect(persistedSettings) { ui.currentAppSettings = persistedSettings }
    LaunchedEffect(ui.chatMode) { onIncognitoModeChanged(ui.chatMode == ChatMode.INCOGNITO) }

    val application = remember(context) { context.applicationContext as DshApplication }
    val status by remember(runner) { runner.uiStatusFlow }.collectAsState(initial = remember(runner) { initialRuntimeStatus(runner) })
    val hostRegistryState by application.remoteHostRegistry.state.collectAsState()
    val availableHosts = remember(hostRegistryState) {
        listOf<HostDescriptor>(HostDescriptor.Local()) + hostRegistryState.hosts.map { rec ->
            HostDescriptor.Remote(
                id = rec.id, name = rec.name, baseUrl = rec.baseUrl.ifBlank { "ssh://${rec.sshHost}" },
                deviceToken = "", tlsFingerprint = rec.tlsFingerprint,
            )
        }
    }
    val drawerHosts = remember(hostRegistryState, status.phase, ui.activeHostId, runtimeUi.hostAuthFailed) {
        buildDrawerHosts(context, hostRegistryState.hosts, status.phase, ui.activeHostId, runtimeUi.hostAuthFailed)
    }

    val slotPluginRpc: suspend (String, JsonObject) -> Result<String> = remember(ui.activeHostId) {
        { method, payload ->
            val first = dshRepository.plugins.pluginRpc(ui.activeHostId, method, payload.toString())
            val firstText = first.getOrNull() ?: first.exceptionOrNull()?.message
            if (ensureMissingPluginDir(context, firstText)) {
                dshRepository.plugins.pluginRpc(ui.activeHostId, method, payload.toString())
            } else {
                first
            }
        }
    }
    NativeHost.rpcHandler = slotPluginRpc

    val pageState = rememberSaveableStateHolder()
    val sessions by remember(dshRepository, ui.activeHostId) { dshRepository.getSessions(ui.activeHostId) }.collectAsState(initial = emptyList())
    val directSessions by remember(dshRepository) { dshRepository.getDirectSessions() }.collectAsState(initial = emptyList())
    val incognitoState by IncognitoStore.state.collectAsState()
    val chatAttachments = remember { mutableStateListOf<ChatAttachment>() }
    val liveSessionIds by remember(dshRepository, ui.activeHostId) {
        dshRepository.liveSessionIdsForHost(ui.activeHostId)
    }.collectAsState(initial = emptySet())
    val runningSessionIds by remember(dshRepository, ui.activeHostId) {
        dshRepository.runningSessionIdsForHost(ui.activeHostId)
    }.collectAsState(initial = emptySet())
    val unreadSessionIds by remember(dshRepository, ui.activeHostId) {
        dshRepository.unreadSessionIdsForHost(ui.activeHostId)
    }.collectAsState(initial = emptySet())
    val activeSession = sessions.find { it.sessionId == ui.selectedSessionId }
    val repoMessages by remember(dshRepository, ui.activeHostId, ui.selectedSessionId) {
        dshRepository.getMessages(ui.activeHostId, ui.selectedSessionId ?: "")
    }.collectAsState(initial = emptyList())
    val savedPrompts by application.chatRunJournal.messageRecords.collectAsState()
    val messages = remember(repoMessages, savedPrompts, ui.selectedSessionId, ui.activeHostId, ui.pendingChatId) {
        val requests = savedPrompts.filter {
            it.hostId == ui.activeHostId &&
                (it.sessionId ?: PENDING_SESSION) == (ui.selectedSessionId ?: PENDING_SESSION) &&
                (it.sessionId != null || it.conversationId == ui.pendingChatId)
        }
        mergeChatMessages(repoMessages, requests)
    }

    val catalogInfo by dshRepository.hostSettings.modelCatalogFlow.collectAsState()
    val catalogHostId by dshRepository.hostSettings.modelCatalogHostIdFlow.collectAsState()
    val effectiveCatalogInfo = remember(catalogInfo, catalogHostId, ui.activeHostId) {
        if (catalogHostId == ui.activeHostId) catalogInfo else com.dsh.core.model.ModelCatalogInfo(emptyList(), emptyList(), "")
    }
    val effectiveCatalogGroups = effectiveCatalogInfo.groups
    val hostModels = remember(effectiveCatalogGroups) { effectiveCatalogGroups.flatMap { it.models } }
    val hostModelNames = remember(hostModels) { hostModels.map { it.name } }
    val hostModelIdByName = remember(hostModels) { hostModels.associate { it.name to it.id } }
    val cachedModels = remember { ModelCatalogCacheState() }

    val bridgePluginCatalog by dshRepository.plugins.bridgePluginCatalogFlow.collectAsState()
    val directSpeechAvailable = remember(context) { DirectVoiceRecognizer.isAvailable(context) }
    val voiceEnabled = remember(bridgePluginCatalog, ui.chatMode, status.phase, directSpeechAvailable) {
        bridgePluginCatalog.bundles.any { it.name == VoiceInputPluginUi.bundle && it.enabled } ||
            (directSpeechAvailable && (ui.chatMode != com.dsh.core.model.ChatMode.AGENT || status.phase != RuntimePhase.RUNNING))
    }
    val cotTranslationEnabled = remember(bridgePluginCatalog) { bridgePluginCatalog.bundles.any { it.name == CotTranslationPluginUi.bundle && it.enabled } }
    val claudeCodeModsEnabled = remember(bridgePluginCatalog) { bridgePluginCatalog.bundles.any { it.name == com.dsh.feature.chat.ClaudeCodeModsPluginUi.BUNDLE && it.enabled } }
    val sessionInspectorEnabled = remember(bridgePluginCatalog) { bridgePluginCatalog.bundles.any { it.name == SessionInspectorPluginUi.BUNDLE && it.enabled } }
    val agentTeamEnabled = remember(bridgePluginCatalog) { bridgePluginCatalog.bundles.any { it.name == AgentTeamPluginUi.BUNDLE && it.enabled } }

    NotificationPermissionEffect(ui.currentAppSettings.notificationsEnabled)
    val latestStatus by rememberUpdatedState(status)
    val voice = rememberVoiceInput(
        runtimeUi = runtimeUi,
        repository = dshRepository,
        hostId = { ui.activeHostId },
        scope = scope,
        activeChatKey = { "${ui.effectiveChatHostId}|${ui.selectedSessionId ?: "new:${ui.pendingChatId}"}" },
    ) {
        ui.chatMode != com.dsh.core.model.ChatMode.AGENT || latestStatus.phase != RuntimePhase.RUNNING
    }
    val pluginSlotEntries by dshRepository.plugins.pluginSlotEntriesFlow.collectAsState()
    val pluginSettingsPages by dshRepository.plugins.pluginSettingsPagesFlow.collectAsState()
    val officialModelNamespaces = dshRepository.plugins.officialSettingsNamespaces()
    val modelProviders = remember(dshRepository) { ModelProviders(dshRepository) }
    val teamTasks by dshRepository.tasks.teamTasksFlow.collectAsState()
    val agentTeam by dshRepository.tasks.agentTeamFlow.collectAsState()

    val backupAndDiag = remember { RuntimeBackupAndDiagnostics(layout, KeystoreBackupSigner) }
    val appPluginInstaller = remember(layout) { PluginBundleInstaller(context, layout, workspaceDir = { activeWorkspace }) }
    val bundleSelection = remember { BundleSelection(context) }
    val bundleToggle = remember(dshRepository, runner) { BundleToggle(context, dshRepository, runner, ui, bundleSelection) }

    MainAppHostPreGateEffects(
        context = context, application = application, ui = ui, runtimeUi = runtimeUi,
        dshRepository = dshRepository, runtimeManager = runtimeManager, runner = runner,
        layout = layout, appPluginInstaller = appPluginInstaller, activeWorkspace = activeWorkspace,
        workspaceChoiceKey = workspaceChoiceKey, storageAccessTick = storageAccessTick,
        status = status, sessions = sessions, activeSession = activeSession,
        liveSessionIds = liveSessionIds, runningSessionIds = runningSessionIds,
        messages = messages, savedPrompts = savedPrompts, chatAttachments = chatAttachments,
        catalogGroups = effectiveCatalogGroups, hostModels = hostModels, cachedModels = cachedModels,
        claudeCodeModsEnabled = claudeCodeModsEnabled, agentTeamEnabled = agentTeamEnabled,
    )
    val activeTodos by dshRepository.todosFlow.collectAsState()
    val activeToolName = remember(messages) {
        messages.lastOrNull { it.role == com.dsh.core.model.MessageRole.TOOL }?.let { msg ->
            msg.blocks.firstNotNullOfOrNull { (it as? com.dsh.core.model.MessageBlock.ToolCall)?.name } ?: msg.content.substringBefore(':').trim()
        }?.take(40)?.takeIf { it.isNotBlank() }
    }
    AppWave6PreGateEffects(
        context = context, ui = ui, runtimeUi = runtimeUi, layout = layout,
        activeWorkspace = activeWorkspace, sessions = sessions, runningSessionIds = runningSessionIds,
        pendingApprovalWaterfalls = dshRepository.approvals.pendingWaterfallApprovalsFlow.collectAsState().value,
        pendingQuestions = dshRepository.approvals.pendingQuestionsFlow.collectAsState().value,
        todos = activeTodos,
        activeToolName = activeToolName,
    )

    PluginChangeNoticeDialog(ui, scope)
    if (ui.sessionInspectorOpen) {
        SessionInspectorOverlayDialog(
            frames = runtimeUi.rawSessionFrames,
            sessionId = ui.selectedSessionId,
            onDismiss = { ui.sessionInspectorOpen = false },
        )
    }

    ToolPolicyEffect(dshRepository)
    val nativePlugins = rememberNativePlugins(runtimeUi, layout, appPluginInstaller, nativePluginRescanFlow, scope)
    val accountState by oauthManager.accountFlow.collectAsState()
    val pendingApprovalWaterfalls by dshRepository.approvals.pendingWaterfallApprovalsFlow.collectAsState()
    val sessionPreviews by remember(ui.activeHostId) { dshRepository.sessionPreviews(ui.activeHostId) }.collectAsState(initial = emptyMap())
    val pendingQuestions by dshRepository.approvals.pendingQuestionsFlow.collectAsState()
    AgentWaitingNotificationsEffect(
        approvalIds = pendingApprovalWaterfalls.map { it.eventId },
        questionIds = pendingQuestions.map { it.eventId },
        notificationsEnabled = ui.currentAppSettings.notificationsEnabled,
        notifAskEnabled = com.dsh.feature.settings.logic.DshUserPrefs.notifAsk,
    )
    val hostJobs by dshRepository.tasks.jobsFlow.collectAsState()
    IdleHostStopEffect(
        runtimeManager, runner, persistedSettings.idleStopMinutes,
        busy = runningSessionIds.isNotEmpty() || pendingApprovalWaterfalls.isNotEmpty() || pendingQuestions.isNotEmpty() ||
            hostJobs.any { it.finishedAt == null } || TerminalHub.anyLive() ||
            AutomationRunner.hasActiveRuns() || savedPrompts.any { it.status in ChatRunJournal.ACTIVE },
        workspace = activeWorkspace,
        notificationsEnabled = ui.currentAppSettings.notificationsEnabled,
        isLocalHost = ui.activeHostId == HostDescriptor.Local().id,
    )
    AccountBonusHost(repository = dshRepository, hostId = ui.activeHostId, hostBound = runtimeUi.localHostBound)

    val hostWorkspaces by dshRepository.hostWorkspacesFlow.collectAsState()
    val activeCachedModels = if (cachedModels.hostId == ui.activeHostId) cachedModels else null
    val effectiveModelNames = remember(hostModelNames, catalogHostId, ui.activeHostId, activeCachedModels?.names) {
        when {
            catalogHostId == ui.activeHostId -> hostModelNames
            else -> activeCachedModels?.names.orEmpty()
        }
    }
    val effectiveModelIdByName = remember(hostModelNames, hostModelIdByName, catalogHostId, ui.activeHostId, activeCachedModels?.names, activeCachedModels?.ids) {
        when {
            catalogHostId == ui.activeHostId -> hostModelIdByName
            else -> activeCachedModels?.let { it.names.zip(it.ids).toMap() }.orEmpty()
        }
    }
    val availableModelNames = effectiveModelNames.distinct()

    val openUrl: (String) -> Unit = { url -> openWebLink(context, url) }
    val currentWorkspace = rememberUpdatedState(activeWorkspace)
    val hostAccount = rememberHostAccount(
        ui, dshRepository, oauthManager, runtimeManager, scope,
        workspace = { currentWorkspace.value },
        baseUrl = { application.defaultClient.currentBaseUrl() },
    )
    HostDataSync(ui, runtimeUi, dshRepository, modelProviders, oauthManager, application, status, scope)

    if (!StartupGate(runtimeUi, ui, runtimeManager, status, activeWorkspace, openAllFilesSettings, scope)) return
    if (runtimeUi.showOnboarding) {
        FirstRunOnboarding(
            runtimeUi = runtimeUi, ui = ui, scope = scope, dshRepository = dshRepository,
            runtimeManager = runtimeManager, activeWorkspace = activeWorkspace, modelProviders = modelProviders,
            onboardingPreferences = onboardingPreferences, settingsRepository = settingsRepository,
            oauthManager = oauthManager, openAllFilesSettings = openAllFilesSettings,
            onWorkspaceChosen = { workspaceChoiceKey++ }, backup = backupAndDiag,
        )
        return
    }

    val defaultWorkspaceLabel = stringResource(R.string.workspace_default)
    val latestDefaultWorkspaceLabel by rememberUpdatedState(defaultWorkspaceLabel)
    fun workspaceLabelOf(name: String) = if (name == DEFAULT_WORKSPACE_DIR_NAME) latestDefaultWorkspaceLabel else name
    val chatSender = remember(dshRepository, runtimeManager) {
        ChatSender(
            context, application.applicationScope, dshRepository, ui, runtimeUi, runtimeManager, chatAttachments,
            { currentWorkspace.value },
            checkpoints = { ProjectCheckpoints.of(File(currentWorkspace.value, runtimeUi.activeWorkspaceName), layout) },
            checkpointsForWorkspace = { wsRoot, wsName -> ProjectCheckpoints.of(File(wsRoot, wsName), layout) },
        )
    }
    val directCoordinator = remember(dshRepository, layout) {
        DirectChatCoordinator.create(context, dshRepository, layout, ui, application.applicationScope, application.okHttpClient)
    }
    val arenaCoordinator = remember(dshRepository) {
        ArenaCoordinator(context, dshRepository, ui, application.applicationScope, DirectChatClient(application.okHttpClient))
    }
    val activeWorkspaceFolderPath = File(activeWorkspace, runtimeUi.activeWorkspaceName).absolutePath

    fun importAttachments(uris: List<Uri>, afterImport: () -> Unit = {}) {
        if (uris.isEmpty()) return
        val isIncognito = ui.chatMode == ChatMode.INCOGNITO
        val targetContext = listOf(ui.activeHostId, ui.selectedSessionId, ui.pendingChatId, ui.chatMode, runtimeUi.activeWorkspaceName)
        val workspaceDir = File(currentWorkspace.value, runtimeUi.activeWorkspaceName)
        scope.launch {
            val isStillSame: () -> Boolean = {
                targetContext == listOf(ui.activeHostId, ui.selectedSessionId, ui.pendingChatId, ui.chatMode, runtimeUi.activeWorkspaceName)
            }
            val (added, skipped) = Wave6MediaExport.importAttachments(context, workspaceDir, uris, isIncognito, afterImport, isStillValid = isStillSame)
            if (isStillSame()) {
                added.forEach { item -> if (chatAttachments.none { it.workspaceRelativePath == item.workspaceRelativePath }) chatAttachments.add(item) }
            }
            if (!isIncognito) runtimeUi.workspaceRevision += 1
            skipped.forEach { name -> Toast.makeText(context, context.getString(R.string.attachment_copy_failed, name), Toast.LENGTH_SHORT).show() }
        }
    }
    val attachmentPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { importAttachments(it) }
    val photoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { importAttachments(it) }
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val cameraDir = remember { File(context.cacheDir, "camera") }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraUri
        cameraUri = null
        val cleanup = { cameraDir.listFiles()?.forEach { it.delete() }; Unit }
        if (ok && uri != null) importAttachments(listOf(uri), cleanup) else scope.launch(Dispatchers.IO) { cleanup() }
    }
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    val takePhotoAction: (() -> Unit)? = if (hasCamera) ({
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                cameraDir.mkdirs()
                val file = File(cameraDir, "photo-" + System.currentTimeMillis() + ".jpg")
                FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            }
            cameraUri = uri
            runCatching { cameraLauncher.launch(uri) }.onFailure {
                cameraUri = null
                Toast.makeText(context, context.getString(R.string.camera_unavailable), Toast.LENGTH_LONG).show()
            }
        }
    }) else null

    MainAppHostPostGateEffects(
        context = context, application = application, ui = ui, runtimeUi = runtimeUi,
        dshRepository = dshRepository, runtimeManager = runtimeManager, layout = layout,
        status = status, activeWorkspaceFolderPath = activeWorkspaceFolderPath, importAttachments = { uris, after -> importAttachments(uris, after) },
    )
    AppWave6PostGateEffects(
        context = context, ui = ui, voice = voice, voiceEnabled = voiceEnabled,
        importAttachments = { uris, after -> importAttachments(uris, after) },
        onLaunchCamera = takePhotoAction,
    )
    HostRestartBridgeEffect(ui.activeHostId, dshRepository, runtimeManager, activeWorkspace)
    PluginPollingEffect(ui, dshRepository, runner, bundleSelection)

    val workspaceOps = remember(activeWorkspace, ui.activeHostId) {
        buildWorkspaceOps(activeWorkspace, ui, dshRepository, layout)
    }
    WorkspaceDialogs(ui, runtimeUi, workspaceOps, scope, runningSessionIds)

    val resolvedApprovals = rememberResolvedApprovals(
        ui = ui, runtimeUi = runtimeUi, dshRepository = dshRepository, layout = layout,
        activeWorkspace = activeWorkspace, sessions = sessions, messages = messages,
        pendingApprovalWaterfalls = pendingApprovalWaterfalls, scope = scope,
    )
    runtimeUi.jobOutputTarget?.let { job ->
        JobOutputDialog(
            job = job, output = runtimeUi.jobOutputText, statusLine = runtimeUi.jobOutputStatus,
            onDismiss = { runtimeUi.jobOutputTarget = null },
        )
    }

    // Чтение `etc/os-release` вынесено из композиции на `Dispatchers.IO`.
    val terminalDistro by produceState<String?>(null, ui.activeHostId, layout.rootfsDir) {
        value = if (ui.activeHostId != HostDescriptor.Local().id) null
        else withContext(Dispatchers.IO) {
            runCatching {
                File(layout.rootfsDir, "etc/os-release").readLines().firstOrNull { it.startsWith("PRETTY_NAME=") }
                    ?.substringAfter('=')?.trim('"')?.substringBefore(" GNU/Linux")?.substringBefore(" (")
            }.getOrNull()
        }
    }
    var terminalPrefill by remember { mutableStateOf<String?>(null) }
    val terminalRoute: @Composable (Boolean) -> Unit = { page ->
        val openTermUrl = remember(ui) { { url: String -> ui.browser = BrowserTarget(url) } }
        CompositionLocalProvider(LocalOpenUrl provides openTermUrl) {
            DshTerminalRoute(
                repository = dshRepository, hostId = ui.activeHostId,
                sessionId = ui.selectedSessionId?.takeUnless { it.startsWith("direct-") },
                workspacePath = "/workspace/${runtimeUi.activeWorkspaceName}", distro = terminalDistro,
                onBack = if (page) ({ ui.activePage = ActivePage.CHAT }) else null,
                prefill = terminalPrefill, onPrefilled = { terminalPrefill = null },
            )
        }
    }

    val rightPanePluginTabs = nativeRightPaneTabs()
    val rightPaneGuideEntries = nativeGuideEntries()
    var pluginPanesOpen by remember { mutableStateOf(false) }

    // Сканирование каталогов рабочей папки вынесено из композиции на `Dispatchers.IO`.
    val workspaceDirs by produceState<List<File>>(emptyList(), activeWorkspace, runtimeUi.workspaceRevision) {
        value = withContext(Dispatchers.IO) {
            workspaceManager.listWorkspaceDirectories(activeWorkspace)
                .filter { it.absolutePath != activeWorkspace.absolutePath }
        }
    }
    val workspaceFolders = remember(
        workspaceDirs, sessions, ui.selectedSessionId, activeWorkspace, hostWorkspaces, runningSessionIds, unreadSessionIds,
    ) {
        buildWorkspaceFolders(
            dirs = workspaceDirs, root = activeWorkspace, sessions = sessions, hostWorkspaces = hostWorkspaces,
            selectedSessionId = ui.selectedSessionId, runningIds = runningSessionIds, unreadIds = unreadSessionIds,
            timeAgo = { updatedAt -> timeAgoLabel(context, updatedAt) },
        )
    }

    val terminalSupported = remember(bridgePluginCatalog) {
        bridgePluginCatalog.bundles.any { it.name == "@deepseek-ai/dsh-experimental-terminal-bundle" && it.enabled }
    }
    val chatServices = remember(dshRepository) {
        AppChatServices(
            context, dshRepository, ui, scope,
            checkpoints = { ProjectCheckpoints.of(File(currentWorkspace.value, runtimeUi.activeWorkspaceName), layout) },
            currentWorkspaceName = { runtimeUi.activeWorkspaceName },
            onDraft = { text -> runtimeUi.voiceTranscriptTarget = null; runtimeUi.voiceTranscript = text },
        )
    }
    LaunchedEffect(currentWorkspace.value, runtimeUi.activeWorkspaceName, ui.chatMode) { chatServices.syncCheckpoints() }
    val runInTerminal: ((String) -> Unit)? = if (terminalSupported) ({ code ->
        terminalPrefill = code
        if (ui.ideSplitActive && ui.effectiveCodingMode) ui.ideRightTab = IdeRightTab.TERMINAL else ui.activePage = ActivePage.TERMINAL
    }) else null
    val isDarkTheme = Dsh.colors.isDark
    val openInCanvas: (CanvasArtifact) -> Unit = remember(context, ui, scope, isDarkTheme) {
        { artifact ->
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    CanvasStage.stageResult(context.cacheDir, artifact.kind, artifact.code, artifact.title, isDarkTheme)
                }
                when (result) {
                    is CanvasStage.StageResult.Success -> ui.browser = BrowserTarget(
                        url = BrowserUrls.canvasUrl(result.artifact.id),
                        canvasId = result.artifact.id,
                        canvasKind = result.artifact.kind,
                    )
                    CanvasStage.StageResult.TooLarge -> Toast.makeText(context, context.getString(R.string.br_canvas_too_large), Toast.LENGTH_SHORT).show()
                    is CanvasStage.StageResult.IoError -> Toast.makeText(context, context.getString(R.string.br_canvas_save_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    CompositionLocalProvider(
        LocalChatServices provides chatServices,
        LocalRunInTerminal provides runInTerminal,
        LocalOpenInCanvas provides openInCanvas,
        LocalOpenWebUrl provides { url -> ui.browser = BrowserTarget(url) },
    ) {
        val activePlanOverlay = pendingQuestions.firstOrNull { w ->
            w.hostId == ui.activeHostId && (w.agentId == null || w.agentId == ui.selectedSessionId) && !AutomationRunner.ownsSession(w.hostId, w.agentId)
        }?.let { wf ->
            val qs = wf.request["questions"] as? JsonArray ?: JsonArray(emptyList())
            planReviewOf(wf.eventId, qs)?.takeIf { ui.hiddenPlanReview != it.eventId } != null
        } == true

        var ideRightPaneFocused by remember { mutableStateOf(false) }
        val ideBlockedPorts = remember(application.localHostPort, status.port, runtimeManager.bridgePort, runtimeManager.proxyPort) {
            setOf(application.localHostPort, status.port ?: 0, runtimeManager.bridgePort, runtimeManager.proxyPort)
                .filter { it in 1..65535 }.toSet()
        }
        if (ui.commandPaletteOpen) {
            IdeCommandPaletteDialog(
                ui = ui, sessions = sessions, directSessions = directSessions, terminalSupported = terminalSupported,
                onDismiss = { ui.commandPaletteOpen = false },
                onStopDirect = { directCoordinator.stopStreaming(); arenaCoordinator.cancel() },
            )
        }
        val switchHost: (String, (() -> Unit)?) -> Unit = { targetHostId, after ->
            scope.launch {
                val res = application.switchToHost(targetHostId, activeWorkspace.absolutePath)
                if (res.isSuccess) {
                    ui.activeHostId = targetHostId
                    ui.selectedSessionId = null
                    runtimeUi.hostAuthFailed = false
                    after?.invoke()
                } else {
                    val msg = res.exceptionOrNull()?.message.orEmpty()
                    Toast.makeText(context, msg.ifBlank { context.getString(R.string.host_switch_failed) }, Toast.LENGTH_LONG).show()
                }
            }
        }
        IdeHardwareShortcutsBox(ui = ui, rightPaneFocused = ideRightPaneFocused, terminalSupported = terminalSupported) {
            DshSheetScaffold(
                sheet = drawerUi.sheet, onDismiss = { drawerUi.sheet = null },
                modifier = Modifier.dshHideBehindOverlay(activePlanOverlay || ui.sessionInspectorOpen || ui.pluginUiOpen != null),
            ) {
                DshPushDrawer(
                    state = drawerState,
                    drawer = {
                        val drawerHostLive = !runtimeUi.hostAuthFailed && (
                            if (ui.activeHostId == HostDescriptor.Local().id || ui.activeHostId.startsWith("ssh_")) {
                                status.phase == RuntimePhase.RUNNING && runtimeUi.localHostBound
                            } else true
                        )
                        AppDrawer(
                            state = drawerUi, ui = ui, runtimeUi = runtimeUi, repository = dshRepository, scope = scope,
                            folders = workspaceFolders, hostWorkspaces = hostWorkspaces, workspaceRoot = activeWorkspace,
                            sessions = sessions, runningIds = runningSessionIds, waitingIds = pendingApprovalWaterfalls.mapNotNull { it.agentId }.toSet(),
                            previews = sessionPreviews, hostLive = drawerHostLive, defaultWorkspaceLabel = defaultWorkspaceLabel,
                            pluginsOn = bridgePluginCatalog.bundles.count { it.enabled } +
                                runtimeUi.nativePluginItems.count { it.statusLabel == context.getString(R.string.plugin_status_installed) },
                            pluginsAwaitingTrust = nativePlugins.pendingApprovals.size, userName = accountState.profile?.name,
                            updateVersion = updateInfo?.tag?.takeIf { UpdateCenter.hasUpdate(context) }, hosts = drawerHosts,
                            onSwitchHost = { id -> switchHost(id, null) },
                            onSwitchHostThen = { id, after -> switchHost(id, after) },
                            onManageHosts = { ui.settingsInitialSection = StPage.HostAdd; ui.activePage = ActivePage.SETTINGS },
                            onStopDirect = { directCoordinator.stopStreaming(); arenaCoordinator.cancel() },
                            accountSignedIn = accountState.isSignedIn,
                            accountHasApiKey = accountState.hasApiKey,
                        )
                    },
                ) {
                    BackHandler(enabled = ui.activePage != ActivePage.CHAT) {
                        if (ui.activePage == ActivePage.FILES) ui.filesDir = activeWorkspace
                        if (ui.activePage == ActivePage.PLUGINS) ui.closePlugins() else ui.activePage = ActivePage.CHAT
                    }
                    LaunchedEffect(Unit) {
                        if (AppLanguage.consumeReturnToLook(context)) {
                            ui.settingsInitialSection = StPage.Look
                            ui.activePage = ActivePage.SETTINGS
                        }
                    }
                    val pageFocus = LocalFocusManager.current
                    val pageKeyboard = LocalSoftwareKeyboardController.current
                    LaunchedEffect(ui.activePage) {
                        if (ui.activePage == ActivePage.CHAT) return@LaunchedEffect
                        pageFocus.clearFocus(force = true)
                        pageKeyboard?.hide()
                    }
                    val hasActiveMessages = when (ui.chatMode) {
                        ChatMode.INCOGNITO -> incognitoState.messages.isNotEmpty()
                        ChatMode.DIRECT -> !ui.selectedSessionId.isNullOrBlank()
                        ChatMode.AGENT -> messages.isNotEmpty()
                    }
                    val chatTopBar: @Composable (Boolean, ChatContextChip?) -> Unit = { scrolled, contextChip ->
                        MainAppHostChatTopBar(
                            ui = ui, runtimeUi = runtimeUi, dshRepository = dshRepository, status = status,
                            messages = messages, hasActiveMessages = hasActiveMessages, sessions = sessions, directSessions = directSessions,
                            teamTasks = teamTasks, hostJobs = hostJobs, agentTeam = agentTeam, agentTeamEnabled = agentTeamEnabled,
                            sessionInspectorEnabled = sessionInspectorEnabled, hasRightPaneEntries = rightPanePluginTabs.isNotEmpty() || rightPaneGuideEntries.isNotEmpty(),
                            workspaceLabel = workspaceLabelOf(runtimeUi.activeWorkspaceName), scrolled = scrolled, contextChip = contextChip,
                            onToggleRightPane = { pluginPanesOpen = true }, onOpenDrawer = { scope.launch { drawerState.open() } },
                            onStopDirect = { directCoordinator.stopStreaming(); arenaCoordinator.cancel() },
                            hasApiKey = accountState.hasApiKey, scope = scope,
                        )
                    }
                    val chatPage = ui.activePage == ActivePage.CHAT
                    val pageHasOwnHeader = chatPage || ui.activePage == ActivePage.SETTINGS || ui.activePage == ActivePage.FILES ||
                        ui.activePage == ActivePage.PLUGINS || ui.activePage == ActivePage.AUTOMATION || ui.activePage == ActivePage.TERMINAL
                    val showRootfsBanner = runtimeUi.rootfsUpdateAvailable && !runtimeUi.rootfsUpdateBannerDismissed &&
                        !runtimeUi.forceRootfsInstall && runtimeUi.rootfsReady == true
                    Scaffold(
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        topBar = {
                            Box(modifier = Modifier.fillMaxWidth()) {
                                Column {
                                    when {
                                        chatPage -> Unit
                                        !pageHasOwnHeader -> PageBackBar(title = pageTitleOf(ui.activePage), onBack = { ui.activePage = ActivePage.CHAT })
                                    }
                                }
                            }
                        },
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier.fillMaxSize().padding(innerPadding)
                                .then(if (chatPage) Modifier else Modifier.navigationBarsPadding()),
                        ) {
                            Column(modifier = Modifier.fillMaxSize()) {
                                if (showRootfsBanner) {
                                    RootfsUpdateBanner(
                                        installed = runtimeUi.installedRootfsVersion.orEmpty(),
                                        available = runtimeUi.availableRootfsVersion.orEmpty(),
                                        onUpdate = { runtimeUi.showRootfsUpdatePrompt = true },
                                        onDismiss = { runtimeUi.rootfsUpdateBannerDismissed = true },
                                        modifier = Modifier.background(Dsh.colors.bg)
                                            .then(if (pageHasOwnHeader) Modifier.statusBarsPadding() else Modifier),
                                    )
                                }
                                Box(
                                    modifier = Modifier.weight(1f).then(
                                        if (showRootfsBanner && pageHasOwnHeader) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier,
                                    ),
                                ) {
                                    pageState.SaveableStateProvider(ui.activePage.name) {
                                            MainAppHostPageSwitch(
                                            context = context, ui = ui, runtimeUi = runtimeUi, dshRepository = dshRepository,
                                            settingsRepository = settingsRepository, runtimeManager = runtimeManager,
                                            layout = layout, backupAndDiag = backupAndDiag, oauthManager = oauthManager,
                                            modelProviders = modelProviders, appPluginInstaller = appPluginInstaller,
                                            bundleToggle = bundleToggle, nativePlugins = nativePlugins,
                                            chatTopBar = chatTopBar, userName = accountState.profile?.name,
                                            hasApiKey = accountState.hasApiKey, sessions = sessions,
                                            directSessions = directSessions, activeSession = activeSession,
                                            runningSessionIds = runningSessionIds, messages = messages,
                                            chatApproval = resolvedApprovals.chatApproval, catalogInfo = effectiveCatalogInfo,
                                            cachedModelGroups = activeCachedModels?.groups.orEmpty(), availableModelNames = availableModelNames,
                                            effectiveModelIdByName = effectiveModelIdByName, activeWorkspace = activeWorkspace,
                                            activeWorkspaceFolderPath = activeWorkspaceFolderPath,
                                            workspaceLabelOf = { workspaceLabelOf(it) }, workspaceFolders = workspaceFolders,
                                            chatSender = chatSender, directCoordinator = directCoordinator, arenaCoordinator = arenaCoordinator,
                                            voice = voice, voiceEnabled = voiceEnabled, cotTranslationEnabled = cotTranslationEnabled, chatAttachments = chatAttachments,
                                            onPickAttachments = { attachmentPickerLauncher.launch(arrayOf("*/*")) },
                                            onPickPhotos = { photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                            onTakePhoto = takePhotoAction, terminalSupported = terminalSupported, terminalRoute = terminalRoute,
                                            bridgePluginCatalog = bridgePluginCatalog, pluginSlotEntries = pluginSlotEntries,
                                            pluginSettingsPages = pluginSettingsPages, officialModelNamespaces = officialModelNamespaces,
                                            availableHosts = availableHosts, status = status, openAllFilesSettings = openAllFilesSettings,
                                            onWorkspaceChanged = { workspaceChoiceKey++ }, onOpenDrawer = { scope.launch { drawerState.open() } },
                                            scope = scope, ideBlockedPorts = ideBlockedPorts, onIdeRightPaneFocusChanged = { ideRightPaneFocused = it },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            MainAppHostOverlays(
                ui = ui, runtimeUi = runtimeUi, dshRepository = dshRepository, dshApplication = application,
                hostAccount = hostAccount, status = status, bridgePluginCatalog = bridgePluginCatalog,
                pluginSlotEntries = pluginSlotEntries, slotPluginRpc = slotPluginRpc,
                rightPanePluginTabs = rightPanePluginTabs, rightPaneGuideEntries = rightPaneGuideEntries,
                pluginPanesOpen = pluginPanesOpen, onDismissPluginPanes = { pluginPanesOpen = false }, openUrl = openUrl,
            )
            MainAppHostApprovalOverlays(
                context = context, ui = ui, dshRepository = dshRepository, sessions = sessions,
                bannerWaterfall = resolvedApprovals.bannerWaterfall, pendingQuestions = pendingQuestions,
                scope = scope, onSwitchHost = switchHost,
            )
        }
    }
}

private fun initialRuntimeStatus(runner: HostProcessRunner): com.dsh.runtime.host.RuntimeStatus = runner.statusFlow.value
