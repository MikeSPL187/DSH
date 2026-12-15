package com.dsh

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dsh.core.data.DefaultSettingsRepository
import com.dsh.core.data.DshRepository
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.ComposerStats
import com.dsh.core.model.MessageRole
import com.dsh.core.model.ModelCatalogInfo
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.visibleText
import com.dsh.feature.chat.ChatApproval
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.chat.ChatResume
import com.dsh.feature.chat.ChatTerminalContext
import com.dsh.feature.chat.ModernChatScreen
import com.dsh.feature.chat.PermissionPreset
import com.dsh.feature.chat.ReasoningLevel
import com.dsh.feature.chat.agentPresetLabel
import com.dsh.terminal.TerminalHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Всё, что странице чата нужно от [MainAppHost]; данные открытой сессии она читает из репозитория сама. */
internal class ChatDeps(
    val ui: AppUiState,
    val runtimeUi: AppRuntimeUiState,
    val repository: DshRepository,
    val settingsRepository: DefaultSettingsRepository,
    val topBar: @Composable (Boolean, com.dsh.feature.chat.ChatContextChip?) -> Unit,
    val userName: String?,
    val hasApiKey: Boolean,
    val sessions: List<SessionInfo>,
    val directSessions: List<SessionInfo> = emptyList(),
    val activeSession: SessionInfo?,
    val runningSessionIds: Set<String>,
    val messages: List<ChatMessage>,
    val approval: ChatApproval?,
    val catalog: ModelCatalogInfo,
    val cachedModelGroups: List<ModelProviderGroup>,
    val availableModels: List<String>,
    val modelIdByName: Map<String, String>,
    val workspace: File,
    val workspaceLabel: String,
    val workspaceNames: List<String>,
    val sender: ChatSender,
    val directCoordinator: DirectChatCoordinator,
    val arenaCoordinator: ArenaCoordinator,
    val runtimeManager: com.dsh.runtime.host.HostRuntimeManager,
    val voice: VoiceInput,
    val voiceEnabled: Boolean,
    val translateReasoning: Boolean,
    val attachments: MutableList<ChatAttachment>,
    val onPickAttachments: () -> Unit,
    val onPickProjectFile: (() -> Unit)? = null,
    val onPickPhotos: () -> Unit,
    val onTakePhoto: (() -> Unit)?,
    val onOpenTerminal: (() -> Unit)?,
    val onOpenDrawer: () -> Unit,
)

/** Страница чата: поле ввода, ход агента, выбор модели и доступа, план, изменения, голос. */
@Composable
internal fun ChatRoute(d: ChatDeps) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ui = d.ui
    val runtimeUi = d.runtimeUi
    val repository = d.repository
    val hostId = ui.activeHostId
    val sessionId = ui.selectedSessionId

    val todos by repository.todosFlow.collectAsState()
    val goal by repository.goalFlow.collectAsState()
    val deliverables by repository.deliverablesFlow.collectAsState()
    val changes by repository.changesFlow.collectAsState()
    val queued by repository.queuedMessagesFlow.collectAsState()
    val hostSessionModels by remember(repository, hostId) {
        repository.sessionModelsForHost(hostId)
    }.collectAsState(initial = emptyMap())
    val hostCommands by repository.commands.hostCommandsFlow.collectAsState()
    val pendingQuestions by repository.approvals.pendingQuestionsFlow.collectAsState()
    val hiddenPlan = pendingQuestions.firstOrNull {
        it.hostId == hostId && (it.agentId == null || it.agentId == sessionId) && it.eventId == ui.hiddenPlanReview
    }?.let { w ->
        (w.request["questions"] as? kotlinx.serialization.json.JsonArray)?.let { planReviewOf(w.eventId, it) }
    }
    val hostSkills by repository.commands.hostSkillsFlow.collectAsState()
    val stats by remember(hostId, sessionId) { repository.getStatsForSession(hostId, sessionId.orEmpty()) }
        .collectAsState(initial = ComposerStats())

    val defaultProvider = if (d.hasApiKey) "deepseek-official" else "deepseek-account"
    val directGroups = remember(
        ui.chatMode, ui.activePage, d.hasApiKey,
        com.dsh.feature.settings.logic.DshUserPrefs.ollamaEnabled,
        com.dsh.feature.settings.logic.DshUserPrefs.lmStudioEnabled,
        com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl,
    ) { DirectProfileResolver.availableDirectModelGroups() }
    val isAgentMode = ui.chatMode == ChatMode.AGENT
    val directCatalog = remember(directGroups) { ModelCatalogInfo(groups = directGroups) }
    val directAvailableNames = remember(directGroups) { directGroups.flatMap { grp -> grp.models.map { it.name } }.distinct() }
    val directIdByName = remember(directGroups) { directGroups.flatMap { grp -> grp.models }.associate { it.name to it.id } }
    val modelScopeKey = "${ui.effectiveChatHostId}|${sessionId ?: "new:${ui.pendingChatId}"}"
    val model = rememberChatModelSelection(
        catalog = if (isAgentMode) d.catalog else directCatalog,
        cachedGroups = if (isAgentMode) d.cachedModelGroups else emptyList(),
        available = if (isAgentMode) d.availableModels else directAvailableNames,
        idByName = if (isAgentMode) d.modelIdByName else directIdByName,
        sessionModel = d.activeSession?.model,
        hostSessionModel = if (isAgentMode) sessionId?.let { hostSessionModels[it] } else null,
        defaultModel = ui.currentAppSettings.defaultModel,
        hasActiveSession = sessionId != null,
        hostId = ui.effectiveChatHostId,
        chatScopeKey = modelScopeKey,
        extraGroups = emptyList(),
    )
    val effectiveModelGroups = model.groups
    val effectiveAvailableModels = if (isAgentMode) d.availableModels else directAvailableNames
    val activeSelectedModel = if (!isAgentMode && model.name.isBlank()) directGroups.firstOrNull()?.models?.firstOrNull()?.name.orEmpty() else model.name
    val activeSelectedModelId = if (!isAgentMode && model.id.isBlank()) directGroups.firstOrNull()?.models?.firstOrNull()?.id.orEmpty() else model.id
    val activeProviderId = if (!isAgentMode) (model.providerGroup?.id ?: directGroups.firstOrNull()?.id ?: defaultProvider) else (model.providerGroup?.id ?: defaultProvider)
    LaunchedEffect(activeProviderId, activeSelectedModelId) { DirectProfileResolver.setActiveSelection(activeProviderId, activeSelectedModelId) }
    val app = remember(context) { context.applicationContext as DshApplication }
    val workspaceDir = remember(d.workspace, runtimeUi.activeWorkspaceName) {
        File(d.workspace, runtimeUi.activeWorkspaceName).takeIf { it.isDirectory } ?: d.workspace
    }
    val activeSessionTitle = (if (ui.chatMode == ChatMode.DIRECT) d.directSessions else d.sessions).find { it.sessionId == sessionId }?.title
    val lastUserPrompt = remember(d.messages, ui.chatMode) {
        if (ui.chatMode == ChatMode.AGENT) d.messages.lastOrNull { it.role == MessageRole.USER }?.visibleText() else null
    }
    val agentRunningNow = sessionId != null && sessionId in d.runningSessionIds
    var capturedClipboardText by remember { mutableStateOf("") }
    var sendTrigger by remember { mutableStateOf<(String) -> Unit>({}) }
    val diagnostics = rememberChatDiagnosticsController(
        layout = app.runtimeLayout, workspaceRoot = d.workspace, projectName = runtimeUi.activeWorkspaceName,
        projectDir = workspaceDir, chatMode = ui.chatMode, sessionId = sessionId, agentRunning = agentRunningNow,
        changes = changes, onSendPrompt = { errPrompt -> sendTrigger(errPrompt) },
    )
    val wave6 = rememberWave6ChatPresentation(
        ui = ui, runtimeUi = runtimeUi, repository = repository, runtimeManager = d.runtimeManager,
        directCoordinator = d.directCoordinator, arenaCoordinator = d.arenaCoordinator, agentMessages = d.messages,
        agentRunning = agentRunningNow, workspaceRoot = d.workspace, workspaceDir = workspaceDir, attachments = d.attachments,
        currentProviderId = activeProviderId, currentModelId = activeSelectedModelId, currentModelLabel = activeSelectedModel,
        sessionTitle = activeSessionTitle, lastUserPrompt = lastUserPrompt, voice = d.voice,
        lspErrorCount = diagnostics.errorCount, onSendLspErrors = diagnostics.onSendErrorsToAgent,
        onCaptureClipboardMention = { clip -> capturedClipboardText = clip }, scope = scope,
    )
    var reasoningLevel by remember {
        mutableStateOf(
            runCatching { ReasoningLevel.valueOf(ui.currentAppSettings.defaultReasoningLevel) }
                .getOrDefault(ReasoningLevel.FAST),
        )
    }
    LaunchedEffect(ui.currentAppSettings.defaultReasoningLevel) {
        val parsed = runCatching { ReasoningLevel.valueOf(ui.currentAppSettings.defaultReasoningLevel) }.getOrNull()
        if (parsed != null) reasoningLevel = parsed
    }
    val pluginSnapshot by repository.plugins.pluginSnapshotFlow.collectAsState()
    val dynamicPresets = pluginSnapshot?.agentPresets.orEmpty()
    val agentPreset = ui.pendingAgentPreset ?: ui.currentAppSettings.transcriptView
    var btwState by remember { mutableStateOf<com.dsh.feature.chat.BtwState?>(null) }
    var btwJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { btwJob?.cancel() }
    }

    /** Действие над открытой сессией; без сессии ничего не делает. */
    fun withSession(action: suspend (String) -> Unit) {
        val sid = ui.selectedSessionId ?: return
        scope.launch { action(sid) }
    }

    fun toast(text: String, long: Boolean = false) =
        Toast.makeText(context, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    fun launchBtw(question: String) {
        btwJob?.cancel()
        btwJob = launchBtwSideThread(
            context = context,
            scope = scope,
            repository = repository,
            hostId = hostId,
            sessionId = if (ui.chatMode == ChatMode.AGENT) ui.selectedSessionId else null,
            question = question,
            preferredProviderId = activeProviderId,
            preferredModelId = activeSelectedModelId,
            onStateChanged = { btwState = it },
        )
    }

    val confirmedPermission = permissionPresetOf(d.activeSession?.permissionPreset ?: ui.pendingPermissionPreset.takeIf { sessionId == null })
    var optimisticPermission by remember(hostId, sessionId, confirmedPermission) { mutableStateOf<PermissionPreset?>(null) }
    var permissionRollbackTick by remember { mutableIntStateOf(0) }

    val subagents by repository.subagentsFlow.collectAsState()
    // Разговор субагента закрыт другим путём (меню, новая сессия) — плашка уходит вместе с ним.
    LaunchedEffect(ui.selectedSessionId) {
        val view = ui.subagentView
        if (view != null && ui.selectedSessionId != view.childSessionId) ui.subagentView = null
    }
    val sendWithOrigin: (String, Boolean, com.dsh.core.model.PromptDeliveryMode) -> Unit = { text, isManual, deliveryMode ->
        if (isManual) diagnostics.onManualUserSend()
        // Перехватываем `/btw` ДО прикрепления/очистки вложений основной сессии.
        val btwPrompt = extractBtwPrompt(text, d.attachments)
        if (btwPrompt != null) {
            launchBtw(btwPrompt)
        } else {
            val capturedMode = ui.chatMode
            val allowLocalMentions = ui.effectiveCodingMode
            val capturedSessionId = ui.selectedSessionId
            // Синхронно снапшотим цель, цитату и вложения до async expandOutgoingRichMentions для всех веток.
            val captured = CapturedChatSend(
                hostId = hostId,
                sessionId = capturedSessionId,
                pendingChatId = ui.pendingChatId,
                chatMode = capturedMode,
                subagentView = if (capturedMode == ChatMode.AGENT) ui.subagentView else null,
                providerId = activeProviderId,
                modelId = activeSelectedModelId,
                agentModel = ModelChoice(model.id, model.providerGroup?.id ?: defaultProvider, model.reasoningId),
                workspaceRoot = d.workspace.absolutePath,
                workspaceName = runtimeUi.activeWorkspaceName,
                workspaceDir = workspaceDir,
                planMode = runtimeUi.chatPlanMode,
                pendingPermission = ui.pendingPermissionPreset.takeIf { capturedSessionId == null },
                quote = ui.activeDirectQuote.also { ui.activeDirectQuote = null },
                attachments = d.attachments.toList().also { d.attachments.clear() },
                deliveryMode = deliveryMode,
            )
            val capturedChanges = changes
            val capturedErrorsText = diagnostics.formattedErrors
            val clipText = if (allowLocalMentions && containsClipboardMention(text)) {
                val snap = capturedClipboardText
                capturedClipboardText = ""
                snap.ifBlank { if (isManual) readClipboardOnceOnUserAction(context) else "" }
            } else {
                capturedClipboardText = ""
                ""
            }
            if (capturedMode == ChatMode.INCOGNITO || !containsRichMentions(text, allowLocalSources = allowLocalMentions)) {
                dispatchCapturedChatSend(text, captured, d, context, scope) { msg, long -> toast(msg, long) }
            } else {
                val blockedPorts = setOf(
                    app.localHostPort,
                    app.hostRunner.statusFlow.value.port ?: 0,
                    d.runtimeManager.bridgePort,
                    d.runtimeManager.proxyPort,
                ).filter { it in 1..65535 }.toSet()
                scope.launch {
                    val expanded = expandOutgoingRichMentions(
                        text = text,
                        layout = app.runtimeLayout,
                        workspaceRoot = File(captured.workspaceRoot),
                        projectName = captured.workspaceName,
                        projectDir = captured.workspaceDir,
                        hostId = captured.hostId,
                        sessionId = captured.sessionId,
                        changes = capturedChanges,
                        trackedErrorsText = capturedErrorsText,
                        capturedClipboardText = clipText,
                        blockedPorts = blockedPorts,
                        okHttpClient = app.okHttpClient,
                        allowLocalSources = allowLocalMentions,
                    )
                    dispatchCapturedChatSend(expanded, captured, d, context, scope) { msg, long -> toast(msg, long) }
                }
            }
        }
    }
    val send: (String) -> Unit = { text -> sendWithOrigin(text, true, com.dsh.core.model.PromptDeliveryMode.QUEUE) }
    val sendWithMode: (String, com.dsh.core.model.PromptDeliveryMode) -> Unit = { text, mode -> sendWithOrigin(text, true, mode) }
    sendTrigger = { autoPrompt -> sendWithOrigin(autoPrompt, false, com.dsh.core.model.PromptDeliveryMode.QUEUE) }

    ChatRouteDuplexVoiceEffect(
        runtimeUi = runtimeUi,
        voice = d.voice,
        messages = wave6.messages,
        isThinking = wave6.isThinking,
        onSendUtterance = send,
    )
    // «Проверить с агентом» и подобные действия отправляют запрос сразу, как в прототипе.
    LaunchedEffect(ui.pendingAutoSend) {
        val text = ui.pendingAutoSend ?: return@LaunchedEffect
        ui.pendingAutoSend = null
        send(text)
    }

    ModernChatScreen(
        topBar = d.topBar,
        userName = d.userName,
        resume = if (ui.chatMode == ChatMode.AGENT) {
            d.sessions
                .filter { it.sessionId in d.runningSessionIds && it.sessionId != sessionId }
                .maxByOrNull { it.updatedAt }
                ?.let { ChatResume(it.sessionId, it.title) }
        } else null,
        onResume = { r -> ui.selectedSessionId = r.sessionId },
        filesBadge = if (ui.effectiveCodingMode) (changes?.files?.size ?: 0) else 0,
        onOpenFiles = { ui.activePage = ActivePage.FILES },
        onOpenTerminal = if (ui.effectiveCodingMode) d.onOpenTerminal else null,
        approval = if (ui.chatMode == ChatMode.AGENT) d.approval else null,
        defaultModelId = if (isAgentMode) d.catalog.defaultModel.ifBlank { null } else directGroups.firstOrNull()?.models?.firstOrNull()?.id,
        sessionId = sessionId,
        sessionTitle = activeSessionTitle,
        messages = wave6.messages,
        streamingTextFlow = wave6.streamingTextFlow,
        streamingReasoningFlow = wave6.streamingReasoningFlow,
        hostCommands = if (ui.effectiveCodingMode) hostCommands else emptyList(),
        skills = if (ui.effectiveCodingMode) hostSkills else emptyList(),
        loadSkills = { ui.selectedSessionId?.let { repository.commands.listSkills(hostId, it) }.orEmpty() },
        onRefreshSkills = { withSession { com.dsh.core.model.runSuspendCatching { repository.commands.refreshHostSkills(hostId, it) } } },
        todos = todos,
        goal = goal,
        onGoalAction = { action, text ->
            val sid = ui.selectedSessionId
            val g = goal
            if (sid == null || g == null) Result.failure(IllegalStateException("goal"))
            else when (action) {
                com.dsh.feature.chat.GoalAction.PAUSE -> repository.context.pauseGoal(hostId, sid, g)
                com.dsh.feature.chat.GoalAction.RESUME -> repository.context.resumeGoal(hostId, sid, g)
                com.dsh.feature.chat.GoalAction.COMPLETE -> repository.context.completeGoal(hostId, sid, g)
                com.dsh.feature.chat.GoalAction.CLEAR -> repository.context.clearGoal(hostId, sid, g)
                com.dsh.feature.chat.GoalAction.EDIT -> repository.context.editGoal(hostId, sid, g, text.orEmpty())
            }
        },
        loadReferences = { query, filesOnly ->
            loadRichReferenceCandidates(
                repository = repository,
                layout = app.runtimeLayout,
                workspaceRoot = d.workspace,
                projectName = runtimeUi.activeWorkspaceName,
                projectDir = workspaceDir,
                hostId = hostId,
                sessionId = ui.selectedSessionId,
                chatMode = ui.chatMode,
                query = query,
                filesOnly = filesOnly,
                changes = changes,
                lspErrorCount = diagnostics.errorCount,
                resources = context.resources,
            )
        },
        subagents = subagents,
        runningSessionIds = d.runningSessionIds,
        onOpenSubagent = { s ->
            val parent = ui.selectedSessionId
            if (parent != null) {
                ui.subagentView = com.dsh.feature.chat.SubagentView(
                    parentSessionId = parent,
                    parentTitle = d.sessions.find { it.sessionId == parent }?.title.orEmpty(),
                    childSessionId = s.id,
                    label = s.label.ifBlank { s.id.take(8) },
                    mode = s.mode,
                )
                ui.selectedSessionId = s.id
            }
        },
        subagentView = ui.subagentView,
        onSubagentBack = { ui.subagentView?.let { v -> ui.subagentView = null; ui.selectedSessionId = v.parentSessionId } },
        pendingPlan = hiddenPlan,
        onOpenPlan = { ui.hiddenPlanReview = null },
        deliverables = deliverables,
        queuedMessages = queued,
        onQueueAction = { id, kind, text -> withSession { repository.updateQueue(hostId, it, id, kind, text) } },
        changes = changes,
        onLoadChangeDiff = { index -> ui.selectedSessionId?.let { repository.loadChangeDiff(hostId, it, index) } },
        onOpenDeliverable = { file ->
            // Путь Host /workspace/<x> — это <рабочая папка>/<x> на телефоне.
            val dir = workspaceFileOf(file.path, d.workspace)?.parentFile?.takeIf { it.exists() }
            if (dir != null) {
                ui.filesDir = dir
                ui.activePage = ActivePage.FILES
            } else {
                toast(file.path)
            }
        },
        onLoadOlder = { if (ui.chatMode == ChatMode.AGENT) withSession { repository.loadOlderMessages(hostId, it) } },
        onAnswerUserQuestion = { callId, questionId, selected ->
            withSession {
                // Сбой — сказать: агент ждёт ответа, а вопрос остаётся, чтобы ответить ещё раз.
                if (!repository.answerUserQuestion(hostId, it, callId, questionId, selected)) toast(context.getString(R.string.answer_failed), long = true)
            }
        },
        onSendMessage = send,
        onSendMessageWithMode = sendWithMode,
        onRetryMessage = { msgId ->
            if (ui.chatMode != ChatMode.AGENT) {
                val target = wave6.messages.firstOrNull { it.messageId == msgId }
                if (target != null) {
                    when (target.role) {
                        MessageRole.ASSISTANT -> scope.launch {
                            d.directCoordinator.regenerateAssistantReply(
                                assistantMessage = target,
                                preferredProviderId = activeProviderId,
                                preferredModelId = activeSelectedModelId,
                                workspaceDir = workspaceDir,
                            )
                        }
                        MessageRole.USER -> {
                            val retryText = target.visibleText().trim()
                            if (retryText.isNotEmpty()) {
                                d.directCoordinator.send(
                                    text = retryText,
                                    preferredProviderId = activeProviderId,
                                    preferredModelId = activeSelectedModelId,
                                    attachments = emptyList(),
                                    workspaceDir = workspaceDir,
                                    quote = target.quoteJson?.let { com.dsh.core.model.Wave6CardCodec.decodeQuote(it) },
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            } else {
                d.sender.retry(msgId)
            }
        },
        hostDenied = ui.chatMode == ChatMode.AGENT && runtimeUi.hostAuthFailed,
        onRestartHost = {
            scope.launch {
                runtimeUi.hostAuthFailed = false
                d.runtimeManager.stop()
                d.runtimeManager.start(d.workspace.absolutePath)
            }
        },
        isSending = if (ui.chatMode == ChatMode.AGENT) runtimeUi.isSending else wave6.isThinking,
        workspaceName = d.workspaceLabel,
        isThinking = wave6.isThinking,
        onStopClick = {
            if (ui.chatMode != ChatMode.AGENT) {
                d.directCoordinator.stopStreaming()
                return@ModernChatScreen
            }
            val view = ui.subagentView
            if (view != null) scope.launch {
                if (repository.context.stopSubagent(hostId, view.parentSessionId, view.childSessionId).isFailure) toast(context.getString(R.string.stop_failed), long = true)
            } else withSession {
                // Host не подтвердил остановку — агент продолжает работать: сказать, а не прятать индикатор.
                val since = (context.applicationContext as DshApplication).chatRunJournal.records.value
                    .filter { request -> request.hostId == hostId && request.sessionId == it && request.status in ChatRunJournal.ACTIVE }
                    .minOfOrNull { request -> request.createdAt }
                if (!repository.cancelSession(hostId, it, since)) toast(context.getString(R.string.stop_failed), long = true)
            }
        },
        selectedModel = activeSelectedModel,
        selectedModelId = activeSelectedModelId,
        selectedProviderId = activeProviderId,
        onNativeModelSelect = { provider, modelId, effort ->
            com.dsh.core.model.runSuspendCatching {
                val sid = ui.selectedSessionId ?: error(context.getString(R.string.no_active_session_fast))
                repository.selectModel(hostId, sid, modelId, provider, effort).getOrThrow()
            }
        },
        availableModels = effectiveAvailableModels,
        agentPresetLabel = agentPresetLabel(agentPreset, dynamicPresets),
        agentPresetSelectedId = agentPreset,
        agentPresets = dynamicPresets,
        btwState = btwState,
        onDismissBtw = {
            btwJob?.cancel()
            btwJob = null
            btwState = null
        },
        onBtwPrompt = { question -> launchBtw(question) },
        onAgentPresetSelected = { preset ->
            // Новый пресет — для новых сессий; если у пользовательского субагента задан `model`, применяем его тоже.
            ui.pendingAgentPreset = preset
            scope.launch {
                applyPresetConfiguredModel(
                    presetId = preset,
                    dynamicPresets = dynamicPresets,
                    dshHomeDir = app.runtimeLayout.dshHomeDir,
                    projectDir = workspaceDir,
                    effectiveModelGroups = effectiveModelGroups,
                    modelIdByName = if (isAgentMode) d.modelIdByName else directIdByName,
                    defaultProvider = defaultProvider,
                    modelSelection = model,
                    settingsRepository = d.settingsRepository,
                    repository = repository,
                    hostId = hostId,
                    chatMode = ui.chatMode,
                    sessionId = ui.selectedSessionId,
                )
            }
        },
        modelGroups = effectiveModelGroups,
        onModelSelected = { provider, modelId, name ->
            // Провайдер и id — из группы каталога Host (DSH-167); в новом чате явный выбор главнее defaultModel (DSH-168).
            val displayName = name.ifBlank { modelId }
            val resolvedId = modelId.ifBlank { (if (isAgentMode) d.modelIdByName[displayName] else directIdByName[displayName]) ?: displayName }
            val resolvedProvider = provider.ifBlank { defaultProvider }
            model.rememberChoice(resolvedProvider, resolvedId, displayName)
            if (ui.chatMode == ChatMode.AGENT) {
                withSession { sid ->
                    repository.selectModel(
                        hostId,
                        sid,
                        resolvedId,
                        resolvedProvider,
                        displayName = displayName,
                    ).onFailure { error ->
                        toast(context.getString(R.string.model_switch_failed, error.message.orEmpty()), long = true)
                    }
                }
            }
        },
        selectedPermission = optimisticPermission ?: confirmedPermission,
        permissionSyncTick = permissionRollbackTick,
        onPermissionSelected = { preset ->
            val targetHost = hostId
            val targetSid = ui.selectedSessionId
            // Сессии ещё нет — права применятся к новой сессии с первым сообщением (G-23).
            if (targetSid == null) ui.pendingPermissionPreset = preset.hostId()
            // Права шире «Только чтения» в проекте с клонированным кодом — пользователь доверяет проекту (G-50).
            if (preset != PermissionPreset.READ_ONLY) {
                (context.applicationContext as? DshApplication)?.runtimeLayout?.let { layout ->
                    scope.launch(Dispatchers.IO) { com.dsh.runtime.host.ClonedProjects.trust(layout, runtimeUi.activeWorkspaceName) }
                }
            }
            if (ui.chatMode == ChatMode.AGENT && targetSid != null) {
                optimisticPermission = preset
                scope.launch {
                    if (!repository.selectPermissionPreset(targetHost, targetSid, preset.hostId())) {
                        if (optimisticPermission == preset) optimisticPermission = null
                        permissionRollbackTick++
                        toast(context.getString(R.string.perm_switch_failed), long = true)
                    }
                }
            }
        },
        reasoningLevel = reasoningLevel,
        reasoningOptions = model.efforts,
        selectedReasoningId = model.reasoningId,
        effortLabelOverride = model.effortLabel,
        onReasoningSelected = { option ->
            // Захватываем (hostId, sid, modelId, providerId, previousEffort) синхронно при нажатии (DSH-170).
            val targetHost = hostId
            val targetSid = ui.selectedSessionId
            val targetModelId = model.id
            val targetProviderId = model.providerGroup?.id
            val previousEffort = model.reasoningId
            model.rememberEffort(option.id)
            if (ui.chatMode == ChatMode.AGENT && targetSid != null) {
                scope.launch {
                    repository.selectModel(targetHost, targetSid, targetModelId, targetProviderId, option.id).onFailure { error ->
                        model.rememberEffort(previousEffort)
                        toast(context.getString(R.string.model_switch_failed, error.message.orEmpty()), long = true)
                    }
                }
            }
        },
        stats = stats,
        // Provider usage is recorded from durable events, independently of opening Settings;
        // refresh on ledger updates, midnight/timezone change and ON_RESUME (DSH-153).
        spentToday = run {
            val usageRev by com.dsh.feature.settings.logic.UsageLedger.changes.collectAsState()
            val dayTick = rememberDayBoundaryTick()
            androidx.compose.runtime.produceState<String?>(null, sessionId, stats, usageRev, dayTick) {
                value = withContext(Dispatchers.IO) {
                    val usage = com.dsh.feature.settings.logic.UsageLedger.peek(context)
                    usage.todayCost.display()?.let { if (usage.todayCost.unknown > 0) "$it *" else it }
                        ?: context.getString(R.string.usage_tokens, usage.today)
                }
            }.value
        },
        onOpenSpending = {
            ui.settingsInitialSection = com.dsh.feature.settings.ui.StPage.Models
            ui.activePage = ActivePage.SETTINGS
        },
        onOpenMemory = {
            ui.settingsInitialSection = com.dsh.feature.settings.ui.StPage.Memory
            ui.activePage = ActivePage.SETTINGS
        },
        onCompactNow = { d.sender.compactNow() },
        voiceEnabled = d.voiceEnabled,
        voiceRecording = runtimeUi.voiceRecording,
        voiceSeconds = runtimeUi.voiceSeconds,
        voiceLevel = runtimeUi.voiceLevel,
        voiceBusy = runtimeUi.voiceBusy,
        voiceError = runtimeUi.voiceError,
        voiceTranscript = runtimeUi.voiceTranscript?.takeIf {
            val target = runtimeUi.voiceTranscriptTarget
            target == null || target == "${ui.effectiveChatHostId}|${sessionId ?: "new:${ui.pendingChatId}"}"
        },
        onVoiceStart = d.voice::start,
        onVoiceStop = d.voice::stop,
        onVoiceCancel = d.voice::cancel,
        onVoiceTranscriptConsumed = {
            runtimeUi.voiceTranscript = null
            runtimeUi.voiceTranscriptTarget = null
        },
        translateReasoning = if (d.translateReasoning) {
            { text -> repository.translation.cotTranslationTranslate(hostId, text, ui.selectedSessionId.orEmpty()) }
        } else null,
        bandSnapshot = runtimeUi.bandSnapshot,
        bandPressing = runtimeUi.bandPressing,
        onBandPress = { generation, actionId ->
            withSession { sid ->
                runtimeUi.bandPressing = true
                try {
                    repository.pressClaudeCodeBand(hostId, sid, generation, actionId)
                        .onSuccess { snapshot -> if (snapshot != null) runtimeUi.bandSnapshot = snapshot }
                } finally {
                    runtimeUi.bandPressing = false
                }
            }
        },
        attachments = d.attachments,
        hostId = ui.effectiveChatHostId,
        pendingChatId = ui.pendingChatId,
        onRemoveAttachment = { d.attachments.remove(it) },
        onPickAttachments = d.onPickAttachments,
        onPickProjectFile = if (ui.effectiveCodingMode) d.onPickProjectFile else null,
        onPickPhotos = d.onPickPhotos,
        onTakePhoto = d.onTakePhoto,
        terminalContext = sessionId?.let { sid ->
            TerminalHub.lastFailed(hostId, sid)?.let { b -> ChatTerminalContext(b.cmd, b.code, b.out.plain()) }
        },
        planMode = runtimeUi.chatPlanMode,
        onPlanModeChange = { enabled -> runtimeUi.chatPlanMode = enabled },
        wave6State = wave6.wave6State,
        wave6Actions = wave6.wave6Actions,
    )
}
