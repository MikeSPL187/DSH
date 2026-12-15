package com.dsh

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.res.stringResource
import com.dsh.core.bridge.BridgePluginCatalogData
import com.dsh.core.bridge.BridgePluginCatalogSource
import com.dsh.core.data.DefaultSettingsRepository
import com.dsh.core.data.DshRepository
import com.dsh.core.model.AgentTeamSummary
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.ModelCatalogInfo
import com.dsh.core.model.PluginSlotEntry
import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.TeamTaskItem
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.DeepSeekOAuthManager
import com.dsh.core.protocol.HostJobInfo
import com.dsh.feature.chat.ChatApproval
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.chat.ChatContextChip
import com.dsh.feature.sessions.DrawerHostItem
import com.dsh.feature.sessions.WorkspaceFolder
import com.dsh.feature.settings.logic.AutomationStore
import com.dsh.feature.settings.ui.AutoProject
import com.dsh.feature.settings.ui.TrustedPluginRow
import com.dsh.plugin.nativehost.OfficialSlot
import com.dsh.runtime.host.HostRuntimeHolder
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.PluginBundleInstaller
import com.dsh.runtime.host.RuntimeBackupAndDiagnostics
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.RuntimePhase
import com.dsh.runtime.host.RuntimeStatus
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
    blockedPorts: Set<Int> = emptySet(),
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
        ui.chatMode == ChatMode.INCOGNITO ->
            stringResource(com.dsh.feature.chat.R.string.w6_mode_incognito)
        ui.chatMode == ChatMode.DIRECT ->
            directSessions.find { it.sessionId == ui.selectedSessionId }?.title ?: stringResource(R.string.app_name)
        else ->
            sessions.find { it.sessionId == ui.selectedSessionId }?.title ?: stringResource(R.string.app_name)
    }
    val headerWorkspace = when {
        codingMode -> workspaceLabel
        ui.chatMode == ChatMode.INCOGNITO -> activeDirectModelLabel ?: ""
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
            if (ui.chatMode == ChatMode.INCOGNITO) {
                IncognitoStore.clear()
                ui.chatMode = ChatMode.DIRECT
            }
            ui.selectedSessionId = null
            ui.activeDirectQuote = null
            ui.activePage = ActivePage.CHAT
        },
        title = headerTitle,
        onToggleRightPane = if (codingMode && hasRightPaneEntries) onToggleRightPane else null,
        onToggleIncognito = null,
        incognitoActive = ui.chatMode == ChatMode.INCOGNITO,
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
        onOpenJobUrl = { url -> ui.browser = BrowserTarget(url) },
        onOpenNewTerminalTab = if (codingMode) ({ ui.activePage = ActivePage.TERMINAL }) else null,
        blockedPorts = blockedPorts,
        inspectorEnabled = codingMode && sessionInspectorEnabled,
        onOpenInspector = { ui.sessionInspectorOpen = true },
        agentTeam = agentTeam,
        agentTeamLoading = runtimeUi.agentTeamLoading,
        teamEnabled = codingMode && agentTeamEnabled,
        currentSessionId = ui.selectedSessionId,
        onOpenMember = { memberSessionId ->
            ui.chatMode = ChatMode.AGENT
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

/** Переключатель страниц приложения с изолированными ключами `SaveableStateProvider("pane:...")` и [PageContentSlot]. */
@Composable
internal fun MainAppHostPageSwitch(
    context: Context,
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    pageState: SaveableStateHolder,
    windowClass: DshWindowClass,
    hasPrimaryNavChrome: Boolean,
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
    terminalRoute: @Composable (Boolean, Boolean) -> Unit,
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
    application: DshApplication? = null,
    pendingApprovalWaterfalls: List<com.dsh.core.protocol.ForwardedWaterfall> = emptyList(),
    hostJobs: List<HostJobInfo> = emptyList(),
    pendingQuestions: List<com.dsh.core.protocol.ForwardedWaterfall> = emptyList(),
    onStopDirect: () -> Unit = {},
) {
    when (ui.activePage) {
        ActivePage.CHAT, ActivePage.FILES, ActivePage.TERMINAL -> AdaptiveIdeWorkspaceHost(
            ui = ui,
            runtimeUi = runtimeUi,
            pageState = pageState,
            layout = layout,
            activeWorkspace = activeWorkspace,
            activeWorkspaceFolderPath = activeWorkspaceFolderPath,
            blockedPorts = ideBlockedPorts,
            terminalSupported = terminalSupported,
            windowClass = windowClass,
            onRightPaneFocusChanged = onIdeRightPaneFocusChanged,
            chatContent = {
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
                        onPickAttachments = onPickAttachments,
                        onPickProjectFile = { runtimeUi.showAttachProjectFileSheet = true },
                        onPickPhotos = onPickPhotos, onTakePhoto = onTakePhoto,
                        onOpenTerminal = if (terminalSupported && ui.effectiveCodingMode) ({
                            if (ui.ideSplitActive) ui.ideRightTab = IdeRightTab.TERMINAL else ui.activePage = ActivePage.TERMINAL
                        }) else null,
                        onOpenDrawer = onOpenDrawer,
                    ),
                )
            },
            filesContent = {
                MainAppHostFilesContent(
                    context = context, ui = ui, runtimeUi = runtimeUi, layout = layout,
                    activeWorkspace = activeWorkspace, activeWorkspaceFolderPath = activeWorkspaceFolderPath,
                    workspaceLabel = workspaceLabelOf(runtimeUi.activeWorkspaceName),
                    chatAttachments = chatAttachments, scope = scope,
                    hasPrimaryNavChrome = hasPrimaryNavChrome,
                )
            },
            terminalContent = {
                val showBack = !ui.ideSplitActive && !hasPrimaryNavChrome
                val padStatusBar = !ui.ideSplitActive
                if (terminalSupported) {
                    terminalRoute(showBack, padStatusBar)
                } else {
                    TerminalUnavailableScreen(
                        onBack = if (showBack) ({ ui.activePage = ActivePage.CHAT }) else null,
                        onEnable = { bundleToggle.toggle("@deepseek-ai/dsh-experimental-terminal-bundle", true) },
                        applyStatusBarPadding = padStatusBar,
                    )
                }
            },
        )

        ActivePage.MORE -> pageState.SaveableStateProvider(ActivePage.MORE.paneKey()) {
            PageContentSlot {
                MoreHubRoute(
                    ui = ui,
                    runtimeUi = runtimeUi,
                    dshRepository = dshRepository,
                    bridgePluginCatalog = bridgePluginCatalog,
                    status = status,
                    activeWorkspace = activeWorkspace,
                    activeWorkspaceFolderPath = activeWorkspaceFolderPath,
                    workspaceLabel = workspaceLabelOf(runtimeUi.activeWorkspaceName),
                    onOpenDrawer = onOpenDrawer,
                )
            }
        }

        ActivePage.PLUGINS -> pageState.SaveableStateProvider(ActivePage.PLUGINS.paneKey()) {
            PageContentSlot {
                DshPluginsRoute(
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
                        toggleBundle = { pkg, enabled -> bundleToggle.toggle(pkg, enabled) },
                        install = { spec ->
                            installPluginWithProgress(
                                context = context, repository = dshRepository, hostId = ui.activeHostId, pkgName = spec,
                                installer = appPluginInstaller, onProgress = { _, _ -> },
                                onManagedPackages = { runtimeUi.managedPluginPackages = it },
                                onNativeCompanion = { ui.nativeCompanionAvailable = it },
                            )
                        },
                        uninstallBundle = { name ->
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
                            ui.chatMode = ChatMode.AGENT
                            ui.escalatedToAgent = true
                            ui.pendingComposerText = text
                            ui.selectedSessionId = null
                            ui.activePage = ActivePage.CHAT
                        },
                        onCreateWithAgent = {
                            ui.chatMode = ChatMode.AGENT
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
                        onClose = { ui.closePlugins() },
                    ),
                )
            }
        }

        ActivePage.AUTOMATION -> pageState.SaveableStateProvider(ActivePage.AUTOMATION.paneKey()) {
            PageContentSlot {
                DshAutomationRoute(
                    projects = workspaceFolders.map { AutoProject(it.name, it.path) }
                        .ifEmpty { listOf(AutoProject(activeWorkspace.name, activeWorkspace.absolutePath)) },
                    models = availableModelNames,
                    hostTasks = HostSchedules.flow?.collectAsState()?.value.orEmpty(),
                    onOpenSession = { sid ->
                        ui.chatMode = ChatMode.AGENT
                        ui.escalatedToAgent = true
                        ui.selectedSessionId = sid
                        ui.activePage = ActivePage.CHAT
                    },
                    onClose = { ui.activePage = ActivePage.CHAT },
                    hostJobs = hostJobs,
                    runningSessions = sessions.filter { it.sessionId in runningSessionIds },
                    pendingApprovals = pendingApprovalWaterfalls,
                    pendingQuestions = pendingQuestions,
                    workspaceLabel = workspaceLabelOf(runtimeUi.activeWorkspaceName),
                    blockedPorts = ideBlockedPorts,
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
                    onOpenBrowserUrl = { url -> ui.browser = BrowserTarget(url) },
                    onOpenNotificationSettings = {
                        ui.settingsInitialSection = com.dsh.feature.settings.ui.StPage.Notif
                        ui.activePage = ActivePage.SETTINGS
                    },
                )
            }
        }

        ActivePage.SETTINGS -> pageState.SaveableStateProvider(ActivePage.SETTINGS.paneKey()) {
            PageContentSlot {
                DshSettingsRoute(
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
                        onClose = { ui.closeSettings() },
                    ),
                    status = status,
                    initialPage = ui.settingsInitialSection,
                    initialInstructionScope = ui.settingsInitialInstructionScope,
                )
            }
        }

        ActivePage.CONTINUE_WORK -> pageState.SaveableStateProvider(ActivePage.CONTINUE_WORK.paneKey()) {
            PageContentSlot {
                val app = application ?: (context.applicationContext as DshApplication)
                AppContinueWorkRoute(
                    ui = ui,
                    runtimeUi = runtimeUi,
                    application = app,
                    layout = layout,
                    activeWorkspace = activeWorkspace,
                    workspaceFolders = workspaceFolders,
                    sessions = sessions,
                    directSessions = directSessions,
                    pendingApprovalWaterfalls = pendingApprovalWaterfalls,
                    workspaceLabelOf = workspaceLabelOf,
                    onOpenDrawer = onOpenDrawer,
                    onStopDirect = onStopDirect,
                )
            }
        }

        ActivePage.REVIEW_RESULT -> pageState.SaveableStateProvider(ActivePage.REVIEW_RESULT.paneKey()) {
            PageContentSlot {
                AppReviewResultRoute(ui = ui, runtimeUi = runtimeUi)
            }
        }
    }
}
