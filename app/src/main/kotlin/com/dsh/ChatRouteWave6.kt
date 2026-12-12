package com.dsh

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dsh.core.data.DshRepository
import com.dsh.core.data.getResolvedBranchMessages
import com.dsh.core.data.observeActiveBranchByParent
import com.dsh.core.data.observeSessionBookmarkIds
import com.dsh.core.data.toggleBookmark
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshDialogButton
import com.dsh.core.model.BranchResolvedMessage
import com.dsh.core.model.BranchTreeResolver
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.DeepResearchPhase
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageRole
import com.dsh.core.model.Wave6CardCodec
import com.dsh.core.model.resolvedBlocks
import com.dsh.core.model.visibleText
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.chat.ChatWave6Actions
import com.dsh.feature.chat.ChatWave6State
import com.dsh.feature.chat.resolveQuickPromptChips
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.runtime.host.HostRuntimeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

internal class Wave6ChatPresentation(
    val messages: List<ChatMessage>,
    val isThinking: Boolean,
    val streamingTextFlow: StateFlow<String>,
    val streamingReasoningFlow: StateFlow<String>,
    val wave6State: ChatWave6State,
    val wave6Actions: ChatWave6Actions,
)

/**
 * Связующий слой Wave 6 для [ChatRoute]:
 * - переключает источники сообщений/стриминга между `AGENT`, `DIRECT` (Room `direct-local`) и `INCOGNITO` (RAM);
 * - собирает [ChatWave6State] (ветки `< 1 / 2 >`, закладки, таблицы Data Interpreter, сноски, Arena, Deep Research);
 * - обрабатывает все [ChatWave6Actions] и диалог подтверждения эскалации из Инкогнито в Linux Агента.
 */
@Composable
internal fun rememberWave6ChatPresentation(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    repository: DshRepository,
    runtimeManager: HostRuntimeManager,
    directCoordinator: DirectChatCoordinator,
    arenaCoordinator: ArenaCoordinator,
    agentMessages: List<ChatMessage>,
    agentRunning: Boolean,
    workspaceDir: File,
    attachments: MutableList<ChatAttachment>,
    currentProviderId: String?,
    currentModelId: String?,
    currentModelLabel: String?,
    sessionTitle: String?,
    lastUserPrompt: String?,
    voice: VoiceInput,
    lspErrorCount: Int,
    onSendLspErrors: () -> Unit,
    onCaptureClipboardMention: (String) -> Unit,
    scope: CoroutineScope,
): Wave6ChatPresentation {
    val context = LocalContext.current
    val sessionId = ui.selectedSessionId
    val chatMode = ui.chatMode

    val incognitoState by IncognitoStore.state.collectAsState()
    val webSearchEnabled by directCoordinator.webSearchEnabledFlow.collectAsState()
    val deepResearchEnabled by directCoordinator.deepResearchEnabledFlow.collectAsState()
    val deepResearchProgress by directCoordinator.deepResearchProgressFlow.collectAsState()
    val directStreaming by directCoordinator.isStreamingFlow.collectAsState()
    val pendingImageGen by directCoordinator.pendingImageGenFlow.collectAsState()
    val needsLinuxDataInterpreter by directCoordinator.needsLinuxDataInterpreterFlow.collectAsState()
    val dataTables by directCoordinator.dataTablesFlow.collectAsState()
    val directArena by arenaCoordinator.directArenaStateFlow.collectAsState()
    val statusNotice by directCoordinator.statusNoticeFlow.collectAsState()

    LaunchedEffect(statusNotice) {
        val msg = directCoordinator.consumeStatusNotice() ?: return@LaunchedEffect
        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
    }

    val directRawMessages by remember(repository, sessionId, chatMode) {
        if (chatMode == ChatMode.DIRECT && !sessionId.isNullOrBlank()) {
            repository.getMessages(DIRECT_HOST_ID, sessionId)
        } else {
            kotlinx.coroutines.flow.flowOf(emptyList())
        }
    }.collectAsState(initial = emptyList())

    val directActiveBranchMap by remember(repository, sessionId, chatMode) {
        if (chatMode == ChatMode.DIRECT && !sessionId.isNullOrBlank()) {
            repository.observeActiveBranchByParent(DIRECT_HOST_ID, sessionId)
        } else {
            kotlinx.coroutines.flow.flowOf(emptyMap())
        }
    }.collectAsState(initial = emptyMap())

    val directResolved by produceState<List<BranchResolvedMessage>>(
        initialValue = emptyList(),
        key1 = chatMode,
        key2 = sessionId,
        key3 = directRawMessages to directActiveBranchMap,
    ) {
        value = if (chatMode == ChatMode.DIRECT && !sessionId.isNullOrBlank()) {
            repository.getResolvedBranchMessages(DIRECT_HOST_ID, sessionId, directActiveBranchMap)
        } else {
            emptyList()
        }
    }

    val incognitoResolved = remember(incognitoState.messages, incognitoState.activeBranchByParent) {
        BranchTreeResolver.resolve(incognitoState.messages, incognitoState.activeBranchByParent)
    }

    val bookmarkedIds by remember(repository, chatMode, ui.activeHostId, sessionId) {
        when {
            chatMode == ChatMode.INCOGNITO || sessionId.isNullOrBlank() -> kotlinx.coroutines.flow.flowOf(emptySet())
            chatMode == ChatMode.DIRECT -> repository.observeSessionBookmarkIds(DIRECT_HOST_ID, sessionId)
            else -> repository.observeSessionBookmarkIds(ui.activeHostId, sessionId)
        }
    }.collectAsState(initial = emptySet())

    val activeMessages: List<ChatMessage>
    val branchesByMessageId: Map<String, BranchResolvedMessage>
    val activeThinking: Boolean
    val activeStreamText: StateFlow<String>
    val activeStreamReasoning: StateFlow<String>
    val activeArena = if (chatMode == ChatMode.INCOGNITO) incognitoState.arenaState else directArena
    val drRunning = deepResearchProgress?.phase in ACTIVE_DEEP_RESEARCH_PHASES

    when (chatMode) {
        ChatMode.INCOGNITO -> {
            activeMessages = incognitoResolved.map { it.message }
            branchesByMessageId = incognitoResolved.associateBy { it.message.messageId }
            activeThinking = incognitoState.isStreaming || drRunning
            activeStreamText = IncognitoStore.streamingTextFlow
            activeStreamReasoning = IncognitoStore.streamingReasoningFlow
        }
        ChatMode.DIRECT -> {
            activeMessages = directResolved.map { it.message }
            branchesByMessageId = directResolved.associateBy { it.message.messageId }
            activeThinking = directStreaming || drRunning
            activeStreamText = directCoordinator.streamingTextFlow
            activeStreamReasoning = directCoordinator.streamingReasoningFlow
        }
        ChatMode.AGENT -> {
            activeMessages = agentMessages
            branchesByMessageId = emptyMap()
            activeThinking = agentRunning
            activeStreamText = repository.streamingTextFlow
            activeStreamReasoning = repository.streamingReasoningFlow
        }
    }

    val citationsByMessageId = remember(activeMessages) {
        activeMessages.mapNotNull { msg ->
            val list = msg.resolvedBlocks()
                .filterIsInstance<MessageBlock.Card>()
                .filter { it.kind == Wave6CardCodec.CARD_CITATIONS }
                .flatMap { Wave6CardCodec.decodeCitations(it.json) }
            if (list.isEmpty()) null else msg.messageId to list
        }.toMap()
    }

    val generatedImagesByMessageId = remember(activeMessages) {
        activeMessages.mapNotNull { msg ->
            val list = msg.resolvedBlocks()
                .filterIsInstance<MessageBlock.Card>()
                .filter { it.kind == Wave6CardCodec.CARD_GENERATED_IMAGE }
                .mapNotNull { Wave6CardCodec.decodeGeneratedImage(it.json) }
            if (list.isEmpty()) null else msg.messageId to list
        }.toMap()
    }

    val persistedTablesByMessageId = remember(activeMessages) {
        activeMessages.mapNotNull { msg ->
            val table = msg.resolvedBlocks()
                .filterIsInstance<MessageBlock.Card>()
                .lastOrNull { it.kind == Wave6CardCodec.CARD_DATA_TABLE }
                ?.let { Wave6CardCodec.decodeDataTable(it.json) }
            table?.let { msg.messageId to it }
        }.toMap()
    }
    val mergedDataTables = remember(persistedTablesByMessageId, dataTables) {
        persistedTablesByMessageId + dataTables
    }

    if (ui.showIncognitoEscalateConfirm) {
        DshDialog(
            onDismiss = { ui.showIncognitoEscalateConfirm = false },
            title = stringResource(R.string.direct_escalate_title),
            closeLabel = stringResource(R.string.action_cancel),
            description = stringResource(R.string.direct_escalate_incognito_warn),
            footer = {
                DshDialogButton(
                    text = stringResource(R.string.action_cancel),
                    primary = false,
                    enabled = true,
                    onClick = { ui.showIncognitoEscalateConfirm = false },
                )
                DshDialogButton(
                    text = stringResource(R.string.direct_escalate_confirm),
                    primary = true,
                    enabled = true,
                    onClick = {
                        ui.showIncognitoEscalateConfirm = false
                        scope.launch {
                            DirectEscalation.escalate(
                                ui = ui,
                                runtimeUi = runtimeUi,
                                repository = repository,
                                runtimeManager = runtimeManager,
                                workspaceRoot = workspaceDir,
                            )
                        }
                    },
                )
            },
        )
    }

    fun switchToMode(target: ChatMode) {
        if (target == ui.chatMode) return
        when (target) {
            ChatMode.INCOGNITO -> {
                directCoordinator.stopStreaming()
                arenaCoordinator.cancel()
                ui.chatMode = ChatMode.INCOGNITO
                ui.escalatedToAgent = false
                ui.selectedSessionId = null
                ui.activeDirectQuote = null
                attachments.clear()
            }
            ChatMode.DIRECT -> {
                directCoordinator.stopStreaming()
                arenaCoordinator.cancel()
                val leavingIncognito = ui.chatMode == ChatMode.INCOGNITO
                if (leavingIncognito) {
                    IncognitoStore.clear()
                    attachments.forEach { it.inMemoryBytes?.fill(0) }
                    attachments.clear()
                }
                ui.chatMode = ChatMode.DIRECT
                ui.escalatedToAgent = false
                if (leavingIncognito || sessionId?.startsWith("direct-") != true) {
                    ui.selectedSessionId = null
                }
                ui.activeDirectQuote = null
            }
            ChatMode.AGENT -> {
                if (ui.chatMode == ChatMode.INCOGNITO && IncognitoStore.isActiveWithData()) {
                    ui.showIncognitoEscalateConfirm = true
                } else if (ui.chatMode == ChatMode.DIRECT && activeMessages.isNotEmpty()) {
                    scope.launch {
                        DirectEscalation.escalate(
                            ui = ui,
                            runtimeUi = runtimeUi,
                            repository = repository,
                            runtimeManager = runtimeManager,
                            workspaceRoot = workspaceDir,
                        )
                    }
                } else {
                    directCoordinator.stopStreaming()
                    arenaCoordinator.cancel()
                    ui.chatMode = ChatMode.AGENT
                    ui.escalatedToAgent = true
                    ui.selectedSessionId = null
                }
            }
        }
    }

    val quickPromptsEnabled = DshUserPrefs.quickPromptsEnabled
    val quickPromptsJson = DshUserPrefs.quickPromptsJson
    val quickPromptChips = remember(context, quickPromptsJson) {
        resolveQuickPromptChips(context, quickPromptsJson)
    }

    val wave6State = ChatWave6State(
        chatMode = chatMode,
        isCodingMode = ui.effectiveCodingMode,
        canEscalateToAgent = chatMode != ChatMode.AGENT,
        activeQuote = ui.activeDirectQuote,
        searchOpen = ui.chatSearchOpen,
        searchQuery = ui.chatSearchQuery,
        bookmarkedMessageIds = bookmarkedIds,
        branchesByMessageId = branchesByMessageId,
        deepResearchProgress = deepResearchProgress,
        webSearchEnabled = webSearchEnabled,
        deepResearchEnabled = deepResearchEnabled,
        arenaState = activeArena,
        pendingImageGen = pendingImageGen,
        dataTables = mergedDataTables,
        needsLinuxDataInterpreter = needsLinuxDataInterpreter,
        citationsByMessageId = citationsByMessageId,
        generatedImagesByMessageId = generatedImagesByMessageId,
        outlineOpenTick = ui.chatOutlineOpenTick,
        scrollToMessageId = ui.pendingScrollToMessageId,
        incognitoHasData = chatMode == ChatMode.INCOGNITO && (IncognitoStore.isActiveWithData() || attachments.isNotEmpty()),
        voiceDuplexActive = runtimeUi.voiceDuplexActive,
        voiceDuplexSpeaking = runtimeUi.voiceDuplexSpeaking,
        voiceLevel = runtimeUi.voiceLevel,
        voiceTranscribing = runtimeUi.voiceBusy,
        quickPromptsEnabled = quickPromptsEnabled,
        quickPromptChips = quickPromptChips,
        lspErrorCount = lspErrorCount,
    )

    val wave6Actions = ChatWave6Actions(
        onSelectChatMode = ::switchToMode,
        onMarkupAttachment = {},
        onMarkupExported = { bytes, sourceAttachment, _ ->
            val targetContext = listOf(ui.activeHostId, ui.selectedSessionId, ui.pendingChatId, ui.chatMode, runtimeUi.activeWorkspaceName)
            val isIncognito = ui.chatMode == ChatMode.INCOGNITO
            scope.launch {
                val exported = Wave6MediaExport.saveMarkupAttachment(
                    workspaceDir = workspaceDir,
                    pngBytes = bytes,
                    incognito = isIncognito,
                    originalName = sourceAttachment?.displayName,
                )
                if (exported != null) {
                    val sameTarget = targetContext == listOf(ui.activeHostId, ui.selectedSessionId, ui.pendingChatId, ui.chatMode, runtimeUi.activeWorkspaceName)
                    if (!sameTarget) {
                        exported.localPath?.let { p -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { java.io.File(p).delete() } } }
                        return@launch
                    }
                    val enriched = if (isIncognito) exported.copy(inMemoryBytes = bytes) else exported
                    if (sourceAttachment != null) attachments.remove(sourceAttachment)
                    attachments.add(enriched)
                }
            }
        },
        onEscalateToAgent = {
            if (ui.chatMode == ChatMode.INCOGNITO && IncognitoStore.isActiveWithData()) {
                ui.showIncognitoEscalateConfirm = true
            } else {
                scope.launch {
                    DirectEscalation.escalate(
                        ui = ui,
                        runtimeUi = runtimeUi,
                        repository = repository,
                        runtimeManager = runtimeManager,
                        workspaceRoot = workspaceDir,
                    )
                }
            }
        },
        onClearIncognito = {
            directCoordinator.stopStreaming()
            arenaCoordinator.cancel()
            IncognitoStore.clear()
            attachments.forEach { it.inMemoryBytes?.fill(0) }
            attachments.clear()
            ui.activeDirectQuote = null
            ui.chatMode = ChatMode.DIRECT
            ui.selectedSessionId = null
            Toast.makeText(context, context.getString(R.string.direct_incognito_cleared), Toast.LENGTH_SHORT).show()
        },
        onOpenSourceUrl = { url -> ui.browser = BrowserTarget(url) },
        onOpenOutline = { ui.chatOutlineOpenTick += 1 },
        onToggleSearch = {
            val next = !ui.chatSearchOpen
            ui.chatSearchOpen = next
            if (!next) ui.chatSearchQuery = ""
        },
        onSearchQueryChange = { ui.chatSearchQuery = it },
        onToggleIncognito = {
            switchToMode(if (ui.chatMode == ChatMode.INCOGNITO) ChatMode.DIRECT else ChatMode.INCOGNITO)
        },
        onToggleWebSearch = directCoordinator::toggleWebSearch,
        onToggleDeepResearch = directCoordinator::toggleDeepResearch,
        onCancelDeepResearch = directCoordinator::cancelDeepResearch,
        onStartArena = { secProvider, secModelId, secLabel, promptOverride ->
            val prompt = promptOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: lastUserPrompt?.takeIf { it.isNotBlank() }
                ?: activeMessages.lastOrNull { it.role == MessageRole.USER }?.visibleText().orEmpty()
            if (prompt.isNotBlank()) {
                arenaCoordinator.startComparison(
                    prompt = prompt,
                    primaryProviderId = currentProviderId,
                    primaryModelId = currentModelId,
                    primaryLabel = currentModelLabel,
                    secondaryProviderId = secProvider,
                    secondaryModelId = secModelId,
                    secondaryLabel = secLabel,
                )
            } else {
                Toast.makeText(
                    context,
                    context.getString(com.dsh.feature.chat.R.string.w6_arena_empty_prompt),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
        onSelectArenaWinner = { slotId ->
            scope.launch { arenaCoordinator.selectWinner(slotId) }
        },
        onGenerateImage = { prompt ->
            scope.launch { directCoordinator.generateImage(prompt, workspaceDir) }
        },
        onSubmitImageEdit = { artifact, prompt ->
            scope.launch { directCoordinator.generateImage(prompt, workspaceDir, editingArtifact = artifact) }
        },
        onAnalyzeAttachment = { att ->
            scope.launch { directCoordinator.analyzeAttachment(att, workspaceDir) }
        },
        onInstallLinux = {
            if (ui.chatMode == ChatMode.INCOGNITO && IncognitoStore.isActiveWithData()) {
                ui.showIncognitoEscalateConfirm = true
            } else {
                if (ui.chatMode == ChatMode.INCOGNITO) IncognitoStore.clear()
                ui.chatMode = ChatMode.AGENT
                ui.escalatedToAgent = true
                runtimeUi.forceRootfsInstall = true
            }
        },
        onSaveGeneratedImageToGallery = { artifact ->
            scope.launch {
                val ok = Wave6MediaExport.saveImageToGallery(
                    context = context,
                    localPath = artifact.localPath,
                    inMemoryPngBase64 = artifact.inMemoryPngBase64,
                )
                Toast.makeText(
                    context,
                    context.getString(if (ok) R.string.direct_gallery_saved else R.string.direct_gallery_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
        onEditGeneratedImage = {},
        onRegenerateImage = { artifact ->
            scope.launch { directCoordinator.generateImage(artifact.prompt, workspaceDir) }
        },
        onMarkupGeneratedImage = {},
        onSelectBranch = { messageId, branchIndex ->
            scope.launch { directCoordinator.switchBranch(messageId, branchIndex) }
        },
        onRegenerateAssistant = { assistantMsg ->
            directCoordinator.launchRegenerateAssistantReply(
                assistantMessage = assistantMsg,
                preferredProviderId = currentProviderId,
                preferredModelId = currentModelId,
                workspaceDir = workspaceDir,
            )
        },
        onEditUserMessageBranch = { userMsg, newText ->
            directCoordinator.launchEditUserMessageAsBranch(
                userMessage = userMsg,
                newText = newText,
                preferredProviderId = currentProviderId,
                preferredModelId = currentModelId,
                workspaceDir = workspaceDir,
            )
        },
        onConsumedScrollToMessage = { ui.pendingScrollToMessageId = null },
        onToggleBookmark = { message ->
            if (ui.chatMode != ChatMode.INCOGNITO) {
                scope.launch {
                    val targetHost = if (ui.chatMode == ChatMode.DIRECT) DIRECT_HOST_ID else message.hostId.ifBlank { ui.activeHostId }
                    val targetSid = message.sessionId.ifBlank { sessionId.orEmpty() }
                    if (targetSid.isNotBlank() && targetHost != INCOGNITO_HOST_ID) {
                        repository.toggleBookmark(
                            hostId = targetHost,
                            sessionId = targetSid,
                            messageId = message.messageId,
                            sessionTitle = sessionTitle?.takeIf { it.isNotBlank() } ?: targetSid,
                            excerpt = message.visibleText(),
                            role = message.role.name,
                        )
                    }
                }
            }
        },
        onQuoteSelection = { quote -> ui.activeDirectQuote = quote },
        onToggleVoiceDuplex = {
            if (runtimeUi.voiceDuplexActive) voice.stopDuplex() else voice.startDuplex()
        },
        onUpdateQuickPrompts = { enabled, chips ->
            DshUserPrefs.quickPromptsEnabled = enabled
            DshUserPrefs.quickPromptsJson = Wave6CardCodec.encodeQuickPrompts(chips)
        },
        onCaptureClipboardMention = onCaptureClipboardMention,
        onOpenDiffReview = if (ui.effectiveCodingMode) {
            {
                if (ui.ideSplitActive) {
                    ui.ideRightTab = IdeRightTab.DIFF_REVIEW
                } else {
                    ui.filesOpenDiffReviewTick += 1
                    ui.activePage = ActivePage.FILES
                }
            }
        } else null,
        onSendLspErrors = onSendLspErrors,
    )

    return Wave6ChatPresentation(
        messages = activeMessages,
        isThinking = activeThinking,
        streamingTextFlow = activeStreamText,
        streamingReasoningFlow = activeStreamReasoning,
        wave6State = wave6State,
        wave6Actions = wave6Actions,
    )
}

/**
 * Запуск эфемерного побочного вопроса `/btw` (через `session/btw` Host RPC с fallback на [com.dsh.ai.QuickLlm]
 * и передачей активной выбранной пользователем модели [preferredProviderId] / [preferredModelId]).
 */
internal fun launchBtwSideThread(
    context: android.content.Context,
    scope: CoroutineScope,
    repository: DshRepository,
    hostId: String,
    sessionId: String?,
    question: String,
    preferredProviderId: String?,
    preferredModelId: String?,
    onStateChanged: (com.dsh.feature.chat.BtwState) -> Unit,
): Job {
    onStateChanged(com.dsh.feature.chat.BtwState(prompt = question, streaming = true))
    return scope.launch {
        val acc = StringBuilder()
        var rpcSucceeded = false
        if (!sessionId.isNullOrBlank()) {
            com.dsh.core.model.runSuspendCatching {
                repository.streamBtw(hostId, sessionId, question).collect { chunk ->
                    when (chunk) {
                        is com.dsh.core.protocol.SessionBtwChunk.Delta -> {
                            acc.append(chunk.text)
                            onStateChanged(
                                com.dsh.feature.chat.BtwState(
                                    prompt = question,
                                    answer = acc.toString(),
                                    streaming = true,
                                    source = "session/btw",
                                ),
                            )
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
            onStateChanged(
                com.dsh.feature.chat.BtwState(
                    prompt = question,
                    answer = acc.toString(),
                    streaming = false,
                    source = "session/btw",
                ),
            )
            return@launch
        }
        val fallback = com.dsh.ai.QuickLlm.ask(
            system = "Answer concisely in the user's language. Ephemeral side question (/btw).",
            user = question,
            maxTokens = 1024,
            preferredProviderId = preferredProviderId,
            preferredModelId = preferredModelId,
        ) { partial ->
            onStateChanged(
                com.dsh.feature.chat.BtwState(
                    prompt = question,
                    answer = partial,
                    streaming = true,
                    source = "quick-llm",
                ),
            )
        }
        val finalState = when (fallback) {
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
        onStateChanged(finalState)
    }
}

private val ACTIVE_DEEP_RESEARCH_PHASES = setOf(
    DeepResearchPhase.DECOMPOSING,
    DeepResearchPhase.SEARCHING,
    DeepResearchPhase.READING,
    DeepResearchPhase.SYNTHESIZING,
)

/**
 * При выборе пользовательского пресета/субагента с заданным `model` в `.md` frontmatter
 * автоматически применяет его модель к будущей/текущей сессии.
 */
internal suspend fun applyPresetConfiguredModel(
    presetId: String,
    dynamicPresets: List<com.dsh.core.model.AgentPresetGroupInfo>,
    dshHomeDir: File,
    projectDir: File,
    effectiveModelGroups: List<com.dsh.core.model.ModelProviderGroup>,
    modelIdByName: Map<String, String>,
    defaultProvider: String,
    modelSelection: ChatModelSelection,
    settingsRepository: com.dsh.core.data.DefaultSettingsRepository,
    repository: DshRepository,
    hostId: String,
    chatMode: ChatMode,
    sessionId: String?,
) {
    val presetModel = dynamicPresets.firstOrNull { it.id == presetId }?.model?.trim()?.takeIf { it.isNotEmpty() }
        ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.dsh.feature.settings.logic.SubagentsStore.resolvePresetModel(dshHomeDir, projectDir, presetId)
        }
    if (presetModel == null) {
        settingsRepository.updateSettings { it.copy(transcriptView = presetId) }
        return
    }
    var matchedGroup: com.dsh.core.model.ModelProviderGroup? = null
    var matchedItem: com.dsh.core.model.ModelItem? = null
    for (grp in effectiveModelGroups) {
        val found = grp.models.firstOrNull {
            it.id.equals(presetModel, ignoreCase = true) || it.name.equals(presetModel, ignoreCase = true)
        }
        if (found != null) {
            matchedGroup = grp
            matchedItem = found
            break
        }
    }
    val resolvedModelId = matchedItem?.id ?: modelIdByName[presetModel] ?: presetModel
    val resolvedName = matchedItem?.name
        ?: modelIdByName.entries.firstOrNull { it.value.equals(resolvedModelId, ignoreCase = true) }?.key
        ?: resolvedModelId
    val resolvedProvider = matchedGroup?.id ?: defaultProvider
    modelSelection.rememberChoice(resolvedName)
    DirectProfileResolver.setActiveSelection(resolvedProvider, resolvedModelId)
    settingsRepository.updateSettings {
        it.copy(transcriptView = presetId, defaultModel = resolvedModelId)
    }
    if (chatMode == ChatMode.AGENT && sessionId != null) {
        repository.selectModel(hostId, sessionId, resolvedModelId, resolvedProvider, displayName = resolvedName)
    }
}
