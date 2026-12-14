package com.dsh

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dsh.core.data.DshRepository
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole
import com.dsh.core.model.ModelItem
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.parseHostJson
import com.dsh.feature.chat.ChatAttachment
import com.dsh.runtime.host.HostProcessRunner
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.PluginBundleInstaller
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.RuntimePhase
import com.dsh.runtime.host.RuntimeStatus
import com.dsh.terminal.TerminalHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * Побочные эффекты корневого экрана [MainAppHost]: прогрев Host и рабочей папки на IO,
 * восстановление сессии, кэш моделей, уведомления, статистика, слежение за `job/follow`,
 * очистка PTY при удалении сессий и входящие `Share`-интенты.
 */
@Composable
internal fun MainAppHostPreGateEffects(
    context: Context,
    application: DshApplication,
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    dshRepository: DshRepository,
    runtimeManager: HostRuntimeManager,
    runner: HostProcessRunner,
    layout: RuntimeLayout,
    appPluginInstaller: PluginBundleInstaller,
    activeWorkspace: File,
    workspaceChoiceKey: Int,
    storageAccessTick: Int,
    status: RuntimeStatus,
    sessions: List<SessionInfo>,
    activeSession: SessionInfo?,
    liveSessionIds: Set<String>,
    runningSessionIds: Set<String>,
    messages: List<ChatMessage>,
    savedPrompts: List<SavedPrompt>,
    chatAttachments: SnapshotStateList<ChatAttachment>,
    catalogGroups: List<ModelProviderGroup>,
    hostModels: List<ModelItem>,
    cachedModels: ModelCatalogCacheState,
    claudeCodeModsEnabled: Boolean,
    agentTeamEnabled: Boolean,
) {
    LaunchedEffect(activeWorkspace, runtimeUi.activeWorkspaceName) {
        val currentProj = File(activeWorkspace, runtimeUi.activeWorkspaceName)
        com.dsh.runtime.host.HostRuntimeHolder.activeProjectDirProvider = {
            currentProj.takeIf { it.isDirectory } ?: activeWorkspace
        }
    }

    LaunchedEffect(workspaceChoiceKey) {
        if (workspaceChoiceKey > 0) {
            ui.filesDir = activeWorkspace
            withContext(Dispatchers.IO) {
                val phase = runner.statusFlow.value.phase
                if (phase == RuntimePhase.RUNNING || phase == RuntimePhase.STARTING) {
                    runSuspendCatching { runtimeManager.stop() }
                    runSuspendCatching { runtimeManager.start(activeWorkspace.absolutePath) }
                }
            }
        }
    }

    // Обновляем статус доступа к файлам по ON_RESUME и после legacy-запроса (без 1-секундного поллинга).
    val appLifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(appLifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ui.hasAllFilesAccess = StorageAccess.hasAccess(context)
            }
        }
        appLifecycle.addObserver(observer)
        onDispose { appLifecycle.removeObserver(observer) }
    }
    LaunchedEffect(storageAccessTick) {
        ui.hasAllFilesAccess = StorageAccess.hasAccess(context)
    }

    // Подготовка рабочей папки и прогрев Host выполняются на Dispatchers.IO.
    LaunchedEffect(activeWorkspace, ui.requiresLinuxRuntime) {
        withContext(Dispatchers.IO) {
            runCatching {
                activeWorkspace.mkdirs()
                migrateDefaultWorkspace(activeWorkspace, File(context.filesDir, HOST_SESSIONS_DIR))
                File(activeWorkspace, DEFAULT_WORKSPACE_DIR_NAME).mkdirs()
            }
            if (ui.requiresLinuxRuntime && File(context.filesDir, "rootfs/etc/os-release").exists()) {
                runSuspendCatching { runtimeManager.warmUp(activeWorkspace.absolutePath) }
            }
        }
    }

    LaunchedEffect(Unit) {
        val loaded = application.remoteHostRegistry.load()
        ui.activeHostId = loaded.activeHostId
    }

    // При смене хоста, сессии, нового чата, режима или проекта неотправленные вложения и цитаты очищаются (DSH-060).
    LaunchedEffect(ui.activeHostId, ui.selectedSessionId, ui.pendingChatId, ui.chatMode, runtimeUi.activeWorkspaceName) {
        chatAttachments.clear()
        ui.activeDirectQuote = null
        if (ui.selectedSessionId != null) ui.pendingPermissionPreset = null
    }

    // Новый чат в проекте с клонированным чужим кодом — «Только чтение» (G-50), пока пользователь не выберет другое.
    LaunchedEffect(ui.selectedSessionId, runtimeUi.activeWorkspaceName) {
        clonedProjectPreset(
            cloned = withContext(Dispatchers.IO) { com.dsh.runtime.host.ClonedProjects.contains(layout, runtimeUi.activeWorkspaceName) },
            sessionId = ui.selectedSessionId,
            pending = ui.pendingPermissionPreset,
        )?.let { ui.pendingPermissionPreset = it }
    }

    LaunchedEffect(ui.activeHostId, ui.selectedSessionId) {
        dshRepository.markSessionViewed(ui.activeHostId, ui.selectedSessionId)
    }

    // При удалении сессии освобождаем её PTY-вкладки в TerminalHub, чтобы не было утечек процессов.
    var previousSessionIds by remember(ui.activeHostId) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(ui.activeHostId, sessions) {
        val currentIds = sessions.mapTo(HashSet()) { it.sessionId }
        if (currentIds.isNotEmpty()) {
            runSuspendCatching {
                withContext(Dispatchers.IO) {
                    application.chatRunJournal.onLiveSessions(ui.activeHostId, currentIds)
                }
            }
        }
        if (previousSessionIds.isNotEmpty() && currentIds.isNotEmpty()) {
            (previousSessionIds - currentIds).forEach { removedSid ->
                TerminalHub.dropSession(ui.activeHostId, removedSid)
                dshRepository.unwatchSession(ui.activeHostId, removedSid)
            }
        }
        if (currentIds.isNotEmpty()) {
            previousSessionIds = currentIds
        }
    }

    // Если после гибели процесса или перезапуска в журнале остались незавершённые/прерванные
    // агентские запросы, сразу открываем их сессию, чтобы были видны частичный ответ и «Повторить».
    LaunchedEffect(ui.activeHostId, savedPrompts, ui.chatMode) {
        if (runtimeUi.didInitialResume || ui.selectedSessionId != null || ui.chatMode == com.dsh.core.model.ChatMode.INCOGNITO) {
            return@LaunchedEffect
        }
        val pending = savedPrompts.lastOrNull { it.hostId == ui.activeHostId } ?: return@LaunchedEffect
        ui.chatMode = com.dsh.core.model.ChatMode.AGENT
        ui.escalatedToAgent = true
        if (pending.sessionId != null) {
            ui.selectedSessionId = pending.sessionId
        } else {
            ui.pendingChatId = pending.conversationId
        }
        runtimeUi.didInitialResume = true
    }

    LaunchedEffect(sessions, liveSessionIds, ui.chatMode) {
        if (ui.chatMode != com.dsh.core.model.ChatMode.AGENT) return@LaunchedEffect
        val journal = application.chatRunJournal
        if (ui.resumePendingConversation(journal)) {
            runtimeUi.didInitialResume = true
            return@LaunchedEffect
        }
        if (!runtimeUi.didInitialResume) {
            if (ui.pendingAutoSend != null || ui.pendingComposerText != null || ui.pendingAgentPreset != null || ui.escalatedToAgent) {
                runtimeUi.didInitialResume = true
                return@LaunchedEffect
            }
            val draft = journal.records.value.lastOrNull { it.hostId == ui.activeHostId && it.sessionId == null }
            if (draft != null && draft.createdAt >= (sessions.maxOfOrNull { it.updatedAt } ?: 0L)) {
                ui.pendingChatId = draft.conversationId
                runtimeUi.didInitialResume = true
                return@LaunchedEffect
            }
        }
        if (!runtimeUi.didInitialResume && sessions.isNotEmpty()) {
            if (ui.selectedSessionId != null) { runtimeUi.didInitialResume = true; return@LaunchedEffect }
            runtimeUi.didInitialResume = true
            val candidates = sessions.filter { !it.archived }.ifEmpty { sessions }
            ui.selectedSessionId = (
                candidates.filter { it.sessionId in liveSessionIds }.ifEmpty { candidates }
                    .maxByOrNull { it.updatedAt }
                )?.sessionId
        }
    }

    // Синхронизируем activeWorkspaceName с workdir выбранной сессии (ProjectCheckpoints, AgentMemory и G-50).
    LaunchedEffect(activeSession?.sessionId, activeSession?.workspacePath, activeWorkspace) {
        val wp = activeSession?.workspacePath?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val wsRoot = activeWorkspace.absolutePath.trimEnd('/')
        val folderName = when {
            wp.startsWith("/workspace/") -> wp.removePrefix("/workspace/").substringBefore('/')
            wp.startsWith("$wsRoot/") -> wp.removePrefix("$wsRoot/").substringBefore('/')
            else -> null
        }?.takeIf { it.isNotBlank() && it != "." && it != ".." }
        if (folderName != null && folderName != runtimeUi.activeWorkspaceName) {
            runtimeUi.activeWorkspaceName = folderName
        }
    }

    LaunchedEffect(ui.activeHostId, ui.pendingChatId, savedPrompts) {
        if (ui.resumePendingConversation(application.chatRunJournal)) {
            runtimeUi.didInitialResume = true
        }
    }
    LaunchedEffect(ui.activeHostId, status.phase, savedPrompts.map { it.sessionId }.distinct(), runningSessionIds) {
        val hostAvailable = ui.activeHostId != com.dsh.core.model.HostDescriptor.Local().id ||
            runner.statusFlow.value.phase == RuntimePhase.RUNNING
        if (hostAvailable) {
            val toWatch = (savedPrompts.filter { it.hostId == ui.activeHostId }.mapNotNull { it.sessionId } + runningSessionIds).distinct()
            toWatch.forEach { dshRepository.watchSession(ui.activeHostId, it) }
            dshRepository.refreshSessions(ui.activeHostId)
        }
    }

    // Уведомление о завершении хода любой фоновой сессии по TurnCompleted/RunStatus строго при !UserActivity.isForeground (DSH-186, DSH-187, DSH-188).
    val activeSessionKey = ui.selectedSessionId?.let { com.dsh.core.model.SessionKey(ui.activeHostId, it) }
    val sessionRunningNow = ui.selectedSessionId != null && ui.selectedSessionId in runningSessionIds
    val latestSessions by rememberUpdatedState(sessions)
    val latestSettings by rememberUpdatedState(ui.currentAppSettings)
    LaunchedEffect(activeSessionKey, sessionRunningNow) {
        runtimeUi.wasSessionRunningKey = activeSessionKey
        runtimeUi.wasSessionRunning = sessionRunningNow
    }
    LaunchedEffect(dshRepository) {
        val lastNotifiedSeq = HashMap<com.dsh.core.model.SessionKey, Long>()
        val failedTurns = HashSet<com.dsh.core.model.SessionKey>()
        dshRepository.sessionEvents.collect { (eventHostId, event) ->
            if (event is com.dsh.core.protocol.RemoteEvent.SessionRunning && event.running) {
                failedTurns.remove(com.dsh.core.model.SessionKey(eventHostId, event.sessionId))
                return@collect
            }
            if (event !is com.dsh.core.protocol.RemoteEvent.TurnCompleted) return@collect
            // Исторический повтор из snapshot при переподключении не должен вызывать push-уведомления (C-28, DSH-186).
            if (event.fromSnapshot) return@collect
            if (AutomationRunner.ownsSession(eventHostId, event.sessionId)) return@collect
            val key = com.dsh.core.model.SessionKey(eventHostId, event.sessionId)
            val seq = event.state.seq
            if (seq > 0L && seq <= (lastNotifiedSeq[key] ?: 0L)) return@collect
            if (seq > 0L) lastNotifiedSeq[key] = seq
            val settings = latestSettings
            val title = latestSessions.find { it.sessionId == event.sessionId }?.title
                ?: context.getString(R.string.notify_session)
            when (event.state.status) {
                com.dsh.core.model.RunStatus.FAILED -> {
                    failedTurns += key
                    if (settings.notificationsEnabled && !UserActivity.isForeground && settings.notifyOnError) {
                        DshNotifications.notify(
                            context,
                            context.getString(R.string.notify_error_title),
                            context.getString(R.string.notify_error_body, title),
                        )
                    }
                }
                com.dsh.core.model.RunStatus.SUCCEEDED -> {
                    // Подавляем последующий turn/end SUCCEEDED после tool/result FAILED в том же ходе (DSH-187).
                    if (failedTurns.remove(key)) return@collect
                    if (settings.notificationsEnabled && !UserActivity.isForeground && settings.notifyOnTurnComplete) {
                        DshNotifications.notify(
                            context,
                            context.getString(R.string.notify_done_title),
                            context.getString(R.string.notify_done_body, title),
                        )
                    }
                }
                com.dsh.core.model.RunStatus.CANCELLED,
                com.dsh.core.model.RunStatus.INTERRUPTED,
                -> { failedTurns.remove(key) }
                com.dsh.core.model.RunStatus.QUEUED,
                com.dsh.core.model.RunStatus.RUNNING,
                -> Unit
            }
        }
    }

    // Кэш каталога моделей на Dispatchers.IO, изолированно по `ui.activeHostId` (DSH-086).
    val catalogHostId by dshRepository.hostSettings.modelCatalogHostIdFlow.collectAsState()
    LaunchedEffect(ui.activeHostId) {
        val hostId = ui.activeHostId
        cachedModels.replaceForHost(hostId, emptyCachedModelCatalog())
        val loaded = withContext(Dispatchers.IO) { readCachedModelCatalog(context, hostId) }
        if (ui.activeHostId == hostId) {
            cachedModels.replaceForHost(hostId, loaded)
        }
    }
    LaunchedEffect(ui.activeHostId, catalogHostId, catalogGroups, hostModels) {
        val hostId = ui.activeHostId
        if (catalogHostId != hostId) return@LaunchedEffect
        val names = hostModels.map { it.name }
        val ids = hostModels.map { it.id }
        cachedModels.replaceForHost(hostId, CachedModelCatalog(catalogGroups, names, ids))
        withContext(Dispatchers.IO) { writeCachedModelCatalog(context, hostId, catalogGroups, names, ids) }
    }

    val agentSid = ui.selectedSessionId?.takeUnless { it.startsWith("direct-") }
    LaunchedEffect(ui.activeHostId, agentSid, claudeCodeModsEnabled) {
        runtimeUi.bandSnapshot = null
        if (claudeCodeModsEnabled && agentSid != null) {
            dshRepository.claudeCodeBand(ui.activeHostId, agentSid).collect { snapshot -> runtimeUi.bandSnapshot = snapshot }
        }
    }
    LaunchedEffect(ui.sessionInspectorOpen, ui.activeHostId, agentSid) {
        while (ui.sessionInspectorOpen) {
            runtimeUi.rawSessionFrames = agentSid?.let { dshRepository.rawSessionFrames(ui.activeHostId, it) } ?: emptyList()
            delay(1_000)
        }
    }
    LaunchedEffect(agentSid, ui.activeHostId, agentTeamEnabled) {
        if (agentTeamEnabled) {
            runtimeUi.agentTeamLoading = true
            dshRepository.tasks.refreshAgentTeam(ui.activeHostId, agentSid)
            runtimeUi.agentTeamLoading = false
        }
    }
    LaunchedEffect(ui.activeHostId, agentSid, messages.size) {
        agentSid?.let { sid -> dshRepository.refreshSessionStats(ui.activeHostId, sid) }
    }
    LaunchedEffect(ui.activeHostId, agentSid, sessionRunningNow) {
        val sid = agentSid ?: return@LaunchedEffect
        if (sessionRunningNow) {
            while (true) {
                if (UserActivity.isForeground) dshRepository.refreshSessionStats(ui.activeHostId, sid)
                delay(5_000L)
            }
        } else {
            dshRepository.refreshSessionStats(ui.activeHostId, sid)
        }
    }
    LaunchedEffect(dshRepository, ui.activeHostId, agentSid) {
        val sid = agentSid ?: return@LaunchedEffect
        val hostId = ui.activeHostId
        dshRepository.sessionEvents.collect { (evHost, ev) ->
            if (evHost != hostId) return@collect
            val matches = when (ev) {
                is com.dsh.core.protocol.RemoteEvent.UsageReported -> ev.sessionId == sid
                is com.dsh.core.protocol.RemoteEvent.TurnCompleted -> ev.sessionId == sid && !ev.fromSnapshot
                else -> false
            }
            if (matches) {
                dshRepository.refreshSessionStats(hostId, sid)
            }
        }
    }
    LaunchedEffect(appPluginInstaller) {
        runtimeUi.managedPluginPackages = withContext(Dispatchers.IO) {
            runCatching { appPluginInstaller.managedPackages() }.getOrDefault(emptySet())
        }
    }
    LaunchedEffect(ui.currentAppSettings.keepAliveOnTask) {
        com.dsh.runtime.host.HostService.setKeepAliveOnTaskRemoved(context, ui.currentAppSettings.keepAliveOnTask)
    }
    LaunchedEffect(ui.activeHostId, status.phase) {
        if (status.phase == RuntimePhase.RUNNING) {
            ensureOfficialWorkflowEnabled(dshRepository, ui.activeHostId)
            withContext(Dispatchers.IO) { com.dsh.core.data.AgentMemory.sync() }
        }
    }
    LaunchedEffect(ui.pendingComposerText, ui.activePage) {
        val text = ui.pendingComposerText
        if (text != null && ui.activePage == ActivePage.CHAT) {
            runtimeUi.voiceTranscriptTarget = null
            val existing = runtimeUi.voiceTranscript
            runtimeUi.voiceTranscript = if (existing.isNullOrBlank()) text else "$existing\n\n$text"
            ui.pendingComposerText = null
        }
    }
}

/** Эффекты после прохождения [StartupGate]: прогрев чекпойнтов, память проекта, входящий Share, браузер, `job/follow`. */
@Composable
internal fun MainAppHostPostGateEffects(
    context: Context,
    application: DshApplication,
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    dshRepository: DshRepository,
    runtimeManager: HostRuntimeManager,
    layout: RuntimeLayout,
    status: RuntimeStatus,
    activeWorkspaceFolderPath: String,
    importAttachments: (List<Uri>, () -> Unit) -> Unit,
) {
    LaunchedEffect(activeWorkspaceFolderPath) {
        withContext(Dispatchers.IO) { ProjectCheckpoints.of(File(activeWorkspaceFolderPath), layout).warm() }
    }
    LaunchedEffect(activeWorkspaceFolderPath) {
        withContext(Dispatchers.IO) { com.dsh.core.data.AgentMemory.setProject(File(activeWorkspaceFolderPath)) }
    }

    LaunchedEffect(ui.browser) {
        val target = ui.browser ?: return@LaunchedEffect
        ui.browser = null
        if (ui.ideSplitActive && ui.effectiveCodingMode) {
            ui.ideBrowserTarget = target
            ui.ideRightTab = IdeRightTab.BROWSER
            ui.activePage = ActivePage.CHAT
            return@LaunchedEffect
        }
        val blockedPorts = setOf(
            application.localHostPort,
            status.port ?: 0,
            runtimeManager.bridgePort,
            runtimeManager.proxyPort,
        ).filter { it in 1..65535 }.toSet()
        val protectRecents = com.dsh.feature.settings.logic.DshUserPrefs.biometric ||
            ui.chatMode == com.dsh.core.model.ChatMode.INCOGNITO ||
            IncognitoStore.isActiveWithData()
        runCatching { BrowserActivity.launch(context, target, blockedPorts, protectRecents) }
    }

    LaunchedEffect(runtimeUi.jobOutputTarget?.id, ui.activeHostId) {
        val job = runtimeUi.jobOutputTarget ?: return@LaunchedEffect
        runtimeUi.jobOutputText = ""
        runtimeUi.jobOutputStatus = null
        runSuspendCatching {
            dshRepository.tasks.followJob(
                ui.activeHostId,
                job.owner ?: ui.selectedSessionId,
                job.id,
            ).collect { frameJson ->
                val frame = runCatching { Json.parseHostJson(frameJson) as? JsonObject }.getOrNull() ?: return@collect
                when ((frame["type"] as? JsonPrimitive)?.content) {
                    "output" -> {
                        val chunks = frame["chunks"] as? JsonArray
                        chunks?.forEach { chunk ->
                            val text = ((chunk as? JsonObject)?.get("text") as? JsonPrimitive)?.content
                            if (!text.isNullOrEmpty()) {
                                runtimeUi.jobOutputText = (runtimeUi.jobOutputText + text).takeLast(60000)
                            }
                        }
                    }
                    "status" -> {
                        val settled = frame["job"] as? JsonObject
                        val jobStatus = (settled?.get("status") as? JsonPrimitive)?.content.orEmpty()
                        val detail = (settled?.get("detail") as? JsonPrimitive)?.content
                        runtimeUi.jobOutputStatus = buildString {
                            append(jobStatus)
                            if (!detail.isNullOrBlank()) {
                                append(" · ")
                                append(detail)
                            }
                        }
                    }
                }
            }
        }
    }
}
