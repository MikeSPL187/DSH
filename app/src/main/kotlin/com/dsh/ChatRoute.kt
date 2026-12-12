package com.dsh

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.dsh.feature.chat.asMessageReference
import com.dsh.feature.chat.isImageAttachment
import com.dsh.feature.chat.parseBtwCommand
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
    val hostSessionModels by repository.sessionModelFlow.collectAsState()
    val hostCommands by repository.commands.hostCommandsFlow.collectAsState()
    val pendingQuestions by repository.approvals.pendingQuestionsFlow.collectAsState()
    val hiddenPlan = pendingQuestions.firstOrNull {
        it.hostId == hostId && (it.agentId == null || it.agentId == sessionId) && it.eventId == ui.hiddenPlanReview
    }?.let { w ->
        (w.request["questions"] as? kotlinx.serialization.json.JsonArray)?.let { planReviewOf(w.eventId, it) }
    }
    val hostSkills by repository.commands.hostSkillsFlow.collectAsState()
    val stats by remember(sessionId) { repository.getStatsForSession(sessionId.orEmpty()) }
        .collectAsState(initial = ComposerStats())

    val model = rememberChatModelSelection(
        catalog = d.catalog,
        cachedGroups = d.cachedModelGroups,
        available = d.availableModels,
        idByName = d.modelIdByName,
        sessionModel = d.activeSession?.model ?: ui.currentAppSettings.defaultModel,
        hostSessionModel = sessionId?.let { hostSessionModels[it] },
    )
    val defaultProvider = if (d.hasApiKey) "deepseek-official" else "deepseek-account"
    val directGroups = remember(ui.chatMode, ui.activePage) { DirectProfileResolver.availableDirectModelGroups() }
    val effectiveModelGroups = remember(ui.chatMode, directGroups, model.groups) {
        if (ui.chatMode != ChatMode.AGENT && directGroups.isNotEmpty()) {
            (directGroups + model.groups).distinctBy { it.id }
        } else {
            model.groups
        }
    }
    val effectiveAvailableModels = remember(ui.chatMode, directGroups, d.availableModels) {
        if (ui.chatMode != ChatMode.AGENT && directGroups.isNotEmpty()) {
            (directGroups.flatMap { grp -> grp.models.map { it.name } } + d.availableModels).distinct()
        } else {
            d.availableModels
        }
    }
    val activeSelectedModel = if (ui.chatMode != ChatMode.AGENT && model.name.isBlank()) {
        directGroups.firstOrNull()?.models?.firstOrNull()?.name.orEmpty()
    } else {
        model.name
    }
    val activeSelectedModelId = if (ui.chatMode != ChatMode.AGENT && model.id.isBlank()) {
        directGroups.firstOrNull()?.models?.firstOrNull()?.id.orEmpty()
    } else {
        model.id
    }
    val activeProviderId = if (ui.chatMode != ChatMode.AGENT) {
        model.providerGroup?.id ?: directGroups.firstOrNull()?.id ?: defaultProvider
    } else {
        model.providerGroup?.id ?: defaultProvider
    }
    val workspaceDir = remember(d.workspace, runtimeUi.activeWorkspaceName) {
        File(d.workspace, runtimeUi.activeWorkspaceName).takeIf { it.isDirectory } ?: d.workspace
    }
    val activeSessionTitle = d.sessions.find { it.sessionId == sessionId }?.title
    val lastUserPrompt = remember(d.messages, ui.chatMode) {
        if (ui.chatMode == ChatMode.AGENT) d.messages.lastOrNull { it.role == MessageRole.USER }?.visibleText() else null
    }
    val wave6 = rememberWave6ChatPresentation(
        ui = ui,
        runtimeUi = runtimeUi,
        repository = repository,
        runtimeManager = d.runtimeManager,
        directCoordinator = d.directCoordinator,
        arenaCoordinator = d.arenaCoordinator,
        agentMessages = d.messages,
        agentRunning = sessionId != null && sessionId in d.runningSessionIds,
        workspaceDir = workspaceDir,
        attachments = d.attachments,
        currentProviderId = activeProviderId,
        currentModelId = activeSelectedModelId,
        currentModelLabel = activeSelectedModel,
        sessionTitle = activeSessionTitle,
        lastUserPrompt = lastUserPrompt,
        scope = scope,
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
        btwState = com.dsh.feature.chat.BtwState(prompt = question, streaming = true)
        btwJob = scope.launch {
            val sid = if (ui.chatMode == ChatMode.AGENT) ui.selectedSessionId else null
            val acc = StringBuilder()
            var rpcSucceeded = false
            if (!sid.isNullOrBlank()) {
                com.dsh.core.model.runSuspendCatching {
                    repository.streamBtw(hostId, sid, question).collect { chunk ->
                        when (chunk) {
                            is com.dsh.core.protocol.SessionBtwChunk.Delta -> {
                                acc.append(chunk.text)
                                btwState = com.dsh.feature.chat.BtwState(prompt = question, answer = acc.toString(), streaming = true, source = "session/btw")
                            }
                            is com.dsh.core.protocol.SessionBtwChunk.Done -> {
                                rpcSucceeded = acc.isNotEmpty()
                            }
                            is com.dsh.core.protocol.SessionBtwChunk.Error -> Unit
                            is com.dsh.core.protocol.SessionBtwChunk.Reasoning -> Unit
                        }
                    }
                }
            }
            if (rpcSucceeded || acc.isNotEmpty()) {
                btwState = com.dsh.feature.chat.BtwState(prompt = question, answer = acc.toString(), streaming = false, source = "session/btw")
                return@launch
            }
            // Fallback на модельно-независимый QuickLlm (0 записей в Session).
            val fallback = com.dsh.ai.QuickLlm.ask(
                system = "Answer concisely in the user's language. Ephemeral side question (/btw).",
                user = question,
                maxTokens = 1024,
            ) { partial ->
                btwState = com.dsh.feature.chat.BtwState(prompt = question, answer = partial, streaming = true, source = "quick-llm")
            }
            btwState = when (fallback) {
                is com.dsh.ai.DeepSeekQuick.Outcome.Ok ->
                    com.dsh.feature.chat.BtwState(prompt = question, answer = fallback.text, streaming = false, source = "quick-llm")
                com.dsh.ai.DeepSeekQuick.Outcome.NoKey ->
                    com.dsh.feature.chat.BtwState(prompt = question, streaming = false, error = context.getString(R.string.btw_no_key))
                com.dsh.ai.DeepSeekQuick.Outcome.BadKey ->
                    com.dsh.feature.chat.BtwState(prompt = question, streaming = false, error = context.getString(R.string.btw_bad_key))
                com.dsh.ai.DeepSeekQuick.Outcome.NoBalance ->
                    com.dsh.feature.chat.BtwState(prompt = question, streaming = false, error = context.getString(R.string.btw_no_balance))
                com.dsh.ai.DeepSeekQuick.Outcome.Offline ->
                    com.dsh.feature.chat.BtwState(prompt = question, streaming = false, error = context.getString(R.string.btw_offline))
            }
        }
    }

    val subagents by repository.subagentsFlow.collectAsState()
    // Разговор субагента закрыт другим путём (меню, новая сессия) — плашка уходит вместе с ним.
    LaunchedEffect(ui.selectedSessionId) {
        val view = ui.subagentView
        if (view != null && ui.selectedSessionId != view.childSessionId) ui.subagentView = null
    }
    val send: (String) -> Unit = { text ->
        // Перехватываем `/btw` ДО прикрепления/очистки вложений основной сессии.
        val btwPrompt = extractBtwPrompt(text, d.attachments)
        if (btwPrompt != null) {
            launchBtw(btwPrompt)
        } else if (ui.chatMode != ChatMode.AGENT) {
            val quote = ui.activeDirectQuote
            ui.activeDirectQuote = null
            val snapshot = d.attachments.toList()
            d.attachments.clear()
            d.directCoordinator.send(
                text = text,
                preferredProviderId = activeProviderId,
                preferredModelId = activeSelectedModelId,
                attachments = snapshot,
                workspaceDir = workspaceDir,
                quote = quote,
            )
        } else {
            val view = ui.subagentView
            if (view != null && view.mode == com.dsh.core.model.SubagentInfo.Mode.CONTINUABLE) {
                scope.launch {
                    repository.context.promptSubagent(hostId, view.parentSessionId, view.childSessionId, text)
                        .onFailure { toast(context.getString(R.string.send_failed_toast, it.message.orEmpty()).trimEnd(' ', ':'), long = true) }
                }
            } else d.sender.send(text, ModelChoice(model.id, model.providerGroup?.id ?: defaultProvider, model.reasoningId))
        }
    }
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
        defaultModelId = d.catalog.defaultModel.ifBlank { null },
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
            val sid = ui.selectedSessionId
            if (sid != null) repository.context.candidates(hostId, sid, query, filesOnly)
            else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                // Новый чат: у Host ещё нет сессии — файлы берутся из рабочей папки на устройстве.
                val root = java.io.File(StorageAccess.workspaceRoot(context), runtimeUi.activeWorkspaceName)
                com.dsh.core.data.ContextRepository.Candidates(com.dsh.core.data.localFileCandidates(root, query), failed = false)
            }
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
        onHostCommand = { line ->
            withSession { sid ->
                val result = repository.commands.executeHostCommand(hostId, sid, line)
                toast(result?.text ?: result?.kind ?: context.getString(R.string.cmd_unknown))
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
        workspaceNames = d.workspaceNames,
        onWorkspaceSelected = { name -> runtimeUi.activeWorkspaceName = name },
        onAddWorkspace = {
            runtimeUi.newWorkspaceName = ""
            runtimeUi.showAddWorkspaceDialog = true
        },
        onWorkspaceClick = d.onOpenDrawer,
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
            // Новый пресет — для новых сессий; текущая остаётся как есть.
            ui.pendingAgentPreset = preset
            scope.launch { d.settingsRepository.updateSettings { it.copy(transcriptView = preset) } }
        },
        modelGroups = effectiveModelGroups,
        onModelSelected = { provider, modelId, name ->
            // Провайдер и id — из группы каталога Host, а не по названию (иначе Claude/Kimi
            // записались бы как deepseek-*). У новой сессии id ещё нет: выбор станет моделью
            // по умолчанию и уйдёт с первым сообщением.
            val displayName = name.ifBlank { modelId }
            model.rememberChoice(displayName)
            if (ui.chatMode == ChatMode.AGENT) {
                withSession { sid ->
                    repository.selectModel(
                        hostId,
                        sid,
                        modelId.ifBlank { d.modelIdByName[displayName] ?: displayName },
                        provider.ifBlank { defaultProvider },
                        displayName = displayName,
                    ).onFailure { error ->
                        toast(context.getString(R.string.model_switch_failed, error.message.orEmpty()), long = true)
                    }
                }
            }
        },
        selectedPermission = permissionPresetOf(d.activeSession?.permissionPreset ?: ui.pendingPermissionPreset.takeIf { sessionId == null }),
        onPermissionSelected = { preset ->
            // Сессии ещё нет — права применятся к новой сессии с первым сообщением (G-23).
            if (ui.selectedSessionId == null) ui.pendingPermissionPreset = preset.hostId()
            // Права шире «Только чтения» в проекте с клонированным кодом — пользователь доверяет проекту (G-50).
            if (preset != PermissionPreset.READ_ONLY) {
                (context.applicationContext as? DshApplication)?.runtimeLayout?.let { layout ->
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) { com.dsh.runtime.host.ClonedProjects.trust(layout, runtimeUi.activeWorkspaceName) }
                }
            }
            if (ui.chatMode == ChatMode.AGENT) {
                withSession {
                    if (!repository.selectPermissionPreset(hostId, it, preset.hostId())) {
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
            // Разделяем effort модели (`defaultReasoningEffort`) и пресет `defaultReasoningLevel` — не перезаписываем настройки.
            model.rememberEffort(option.id)
            if (ui.chatMode == ChatMode.AGENT) {
                scope.launch {
                    // Без сессии уровень уйдёт с первым сообщением (ModelChoice.reasoningEffort); отказ Host — тост (G-24).
                    ui.selectedSessionId?.let { sid ->
                        repository.selectModel(hostId, sid, model.id, model.providerGroup?.id, option.id).onFailure { error ->
                            toast(context.getString(R.string.model_switch_failed, error.message.orEmpty()), long = true)
                        }
                    }
                }
            }
        },
        onReasoningLevelChange = { level ->
            reasoningLevel = level
            scope.launch { d.settingsRepository.updateSettings { it.copy(defaultReasoningLevel = level.name) } }
        },
        stats = stats,
        // Provider usage is recorded from durable events, independently of opening Settings; read off the main thread.
        spentToday = androidx.compose.runtime.produceState<String?>(null, sessionId, stats) {
            value = withContext(Dispatchers.IO) {
                val usage = com.dsh.feature.settings.logic.UsageLedger.peek(context)
                usage.todayCost.display()?.let { if (usage.todayCost.unknown > 0) "$it *" else it }
                    ?: context.getString(R.string.usage_tokens, usage.today)
            }
        }.value,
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
        voiceTranscript = runtimeUi.voiceTranscript,
        onVoiceStart = d.voice::start,
        onVoiceStop = d.voice::stop,
        onVoiceCancel = d.voice::cancel,
        onVoiceTranscriptConsumed = { runtimeUi.voiceTranscript = null },
        translateReasoning = if (d.translateReasoning) {
            { text -> repository.translation.cotTranslationTranslate(hostId, text, ui.selectedSessionId.orEmpty()) }
        } else null,
        bandSnapshot = runtimeUi.bandSnapshot,
        bandPressing = runtimeUi.bandPressing,
        onBandPress = { generation, actionId ->
            withSession { sid ->
                runtimeUi.bandPressing = true
                repository.pressClaudeCodeBand(hostId, sid, generation, actionId)
                    .onSuccess { snapshot -> if (snapshot != null) runtimeUi.bandSnapshot = snapshot }
                runtimeUi.bandPressing = false
            }
        },
        attachments = d.attachments,
        onRemoveAttachment = { d.attachments.remove(it) },
        onPickAttachments = d.onPickAttachments,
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

/**
 * Извлечь эфемерный запрос `/btw <вопрос>` ДО прикрепления вложений (даже если экран чата
 * уже добавил префикс `@файл` для не-графических вложений основной сессии).
 */
internal fun extractBtwPrompt(text: String, attachments: List<ChatAttachment>): String? {
    parseBtwCommand(text)?.let { return it }
    val nonImagePrefix = attachments
        .filterNot { it.isImageAttachment() }
        .joinToString(" ") { it.asMessageReference() }
    if (nonImagePrefix.isNotBlank() && text.startsWith(nonImagePrefix)) {
        val remainder = text.removePrefix(nonImagePrefix).trimStart()
        parseBtwCommand(remainder)?.let { return it }
    }
    return null
}

/** Корень рабочих папок внутри Host. */
private const val HOST_WORKSPACE = "/workspace/"

/**
 * Файл телефона для пути из ответа агента: `/workspace/<x>` — это `<рабочая папка>/<x>`.
 * Путь вне рабочей папки (в том числе через `..` или ссылку) — null: агент не открывает другие папки телефона.
 */
internal fun workspaceFileOf(path: String, workspace: File): File? {
    val candidate = when {
        path.startsWith(HOST_WORKSPACE) -> File(workspace, path.removePrefix(HOST_WORKSPACE))
        path.startsWith(workspace.absolutePath + File.separator) -> File(path)
        else -> return null
    }
    val root = workspace.canonicalFile.toPath()
    val real = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
    return real.takeIf { it.toPath().startsWith(root) }
}

/**
 * Пресет Host → вариант меню. Имена Host пишутся через дефис (`read-only`); вариант с подчёркиванием
 * принимается для строк, сохранённых прежними версиями приложения.
 */
private fun permissionPresetOf(hostId: String?): PermissionPreset = when (hostId?.replace('_', '-')) {
    "read-only" -> PermissionPreset.READ_ONLY
    "danger-full-access" -> PermissionPreset.FULL_ACCESS
    "auto", "auto-review" -> PermissionPreset.AUTO_REVIEW
    else -> PermissionPreset.WORKSPACE_WRITE
}

/** Имя пресета для команды Host `/permission` — как в каталоге Host (`permissionPresets/catalog`). */
private fun PermissionPreset.hostId(): String = when (this) {
    PermissionPreset.READ_ONLY -> READ_ONLY_PRESET
    PermissionPreset.FULL_ACCESS -> "danger-full-access"
    PermissionPreset.AUTO_REVIEW -> "auto"
    else -> "workspace-write"
}
