package com.dsh.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot
import com.dsh.core.data.AgentMemory
import com.dsh.core.data.ClaudeCodeBandSnapshot
import com.dsh.core.data.ContextRepository
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSheetScaffold
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.core.model.AgentPresetGroupInfo
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ComposerStats
import com.dsh.core.model.GoalInfo
import com.dsh.core.model.HostCommandInfo
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.QueuedMessageInfo
import com.dsh.core.model.SkillInfo
import com.dsh.core.model.SubagentInfo
import com.dsh.core.model.TodoEntryInfo
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.ChangesDiffInfo
import com.dsh.core.protocol.ChangesSummaryInfo
import com.dsh.core.protocol.PresentedFileInfo
import com.dsh.plugin.nativehost.NativeHost
import com.dsh.plugin.nativehost.OfficialSlot
import com.dsh.plugin.nativehost.SlotArrangement
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Главный экран чата: ход агента, лента сообщений и поле ввода.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ModernChatScreen(
    messages: List<ChatMessage>,
    onSendMessage: (String) -> Unit,
    hostDenied: Boolean = false,
    onRestartHost: () -> Unit = {},
    onRetryMessage: (String) -> Unit = {},
    isSending: Boolean = false,
    streamingText: String = "",
    streamingReasoning: String = "",
    streamingTextFlow: StateFlow<String>? = null,
    streamingReasoningFlow: StateFlow<String>? = null,
    sessionId: String? = null,
    onLoadOlder: () -> Unit = {},
    hostCommands: List<HostCommandInfo> = emptyList(),
    skills: List<SkillInfo> = emptyList(),
    onRefreshSkills: () -> Unit = {},
    loadSkills: suspend () -> List<SkillInfo> = { emptyList() },
    todos: List<TodoEntryInfo> = emptyList(),
    goal: GoalInfo? = null,
    onGoalAction: suspend (GoalAction, String?) -> Result<Unit> = { _, _ -> Result.failure(IllegalStateException("goal")) },
    loadReferences: suspend (query: String, filesOnly: Boolean) -> ContextRepository.Candidates? = { _, _ -> null },
    subagents: List<SubagentInfo> = emptyList(),
    runningSessionIds: Set<String> = emptySet(),
    onOpenSubagent: (SubagentInfo) -> Unit = {},
    subagentView: SubagentView? = null,
    onSubagentBack: () -> Unit = {},
    pendingPlan: PlanReviewInfo? = null,
    onOpenPlan: () -> Unit = {},
    deliverables: List<PresentedFileInfo> = emptyList(),
    changes: ChangesSummaryInfo? = null,
    queuedMessages: List<QueuedMessageInfo> = emptyList(),
    onQueueAction: (id: String, kind: String, text: String?) -> Unit = { _, _, _ -> },
    onLoadChangeDiff: suspend (Int) -> ChangesDiffInfo? = { null },
    onOpenDeliverable: (PresentedFileInfo) -> Unit = {},
    workspaceName: String = stringResource(R.string.chat_default_workspace),
    attachments: List<ChatAttachment> = emptyList(),
    onRemoveAttachment: (ChatAttachment) -> Unit = {},
    onPickAttachments: () -> Unit = {},
    planMode: Boolean = false,
    onPlanModeChange: (Boolean) -> Unit = {},
    onAnswerUserQuestion: (callId: String, questionId: String, selected: String) -> Unit = { _, _, _ -> },
    selectedModel: String = "",
    selectedModelId: String = "",
    selectedProviderId: String = "",
    onNativeModelSelect: suspend (provider: String, model: String, reasoningEffort: String?) -> Result<Unit> =
        { _, _, _ -> Result.failure(IllegalStateException("Model switching is not supported")) },
    availableModels: List<String> = emptyList(),
    modelGroups: List<ModelProviderGroup> = emptyList(),
    onModelSelected: (provider: String, modelId: String, name: String) -> Unit = { _, _, _ -> },
    selectedPermission: PermissionPreset = PermissionPreset.WORKSPACE_WRITE,
    agentPresetLabel: String = stringResource(R.string.chat_preset_standard_label),
    agentPresetSelectedId: String = "standard",
    agentPresets: List<AgentPresetGroupInfo> = emptyList(),
    btwState: BtwState? = null,
    onBtwPrompt: ((String) -> Unit)? = null,
    onDismissBtw: () -> Unit = {},
    onAgentPresetSelected: (String) -> Unit = {},
    onPermissionSelected: (PermissionPreset) -> Unit = {},
    permissionSyncTick: Int = 0,
    reasoningLevel: ReasoningLevel = ReasoningLevel.FAST,
    reasoningOptions: List<ReasoningOption> = emptyList(),
    selectedReasoningId: String = "",
    effortLabelOverride: String? = null,
    onReasoningSelected: (ReasoningOption) -> Unit = {},
    stats: ComposerStats = ComposerStats(),
    translateReasoning: (suspend (String) -> Result<String>)? = null,
    bandSnapshot: ClaudeCodeBandSnapshot? = null,
    bandPressing: Boolean = false,
    onBandPress: (Long, String) -> Unit = { _, _ -> },
    voiceEnabled: Boolean = false,
    voiceRecording: Boolean = false,
    voiceSeconds: Int = 0,
    voiceLevel: Float = 0f,
    voiceBusy: Boolean = false,
    voiceError: String? = null,
    voiceTranscript: String? = null,
    onVoiceStart: () -> Unit = {},
    onVoiceStop: () -> Unit = {},
    onVoiceCancel: () -> Unit = {},
    onVoiceTranscriptConsumed: () -> Unit = {},
    isThinking: Boolean = false,
    onStopClick: () -> Unit = {},
    topBar: (@Composable (scrolled: Boolean, context: ChatContextChip?) -> Unit)? = null,
    spentToday: String? = null,
    onOpenSpending: () -> Unit = {},
    onOpenMemory: () -> Unit = {},
    onCompactNow: () -> Unit = {},
    userName: String? = null,
    resume: ChatResume? = null,
    onResume: (ChatResume) -> Unit = {},
    filesBadge: Int = 0,
    onOpenFiles: () -> Unit = {},
    onOpenTerminal: (() -> Unit)? = null,
    approval: ChatApproval? = null,
    sessionTitle: String? = null,
    onTakePhoto: (() -> Unit)? = null,
    onPickPhotos: () -> Unit = {},
    terminalContext: ChatTerminalContext? = null,
    online: Boolean? = null,
    initialSheet: String? = null,
    defaultModelId: String? = null,
    hostId: String = "",
    pendingChatId: String = "",
    modifier: Modifier = Modifier,
    wave6State: ChatWave6State = ChatWave6State(),
    wave6Actions: ChatWave6Actions = ChatWave6Actions(),
) {
    val memory by AgentMemory.state.collectAsState()
    val memProject by AgentMemory.project.collectAsState()
    val memProposals = remember(messages) { extractMemoryProposals(messages) }
    if (!wave6State.isIncognito) {
        AutoSaveMemoryProposalsEffect(messages, memProposals, memory, memProject)
    }
    @Suppress("NAME_SHADOWING")
    val messages = remember(messages) { stripMemoryTagsFromMessages(messages) }

    val persistedDraftKey = if (wave6State.isIncognito) null else SessionDraftStore.keyFor(hostId, sessionId, pendingChatId)
    val draftKey = persistedDraftKey ?: "incognito:$hostId:${sessionId ?: pendingChatId}"
    // В режиме Инкогнито черновик хранится только в RAM (без rememberSaveable Bundle на диске).
    var persistedInput by rememberSaveable(draftKey, stateSaver = DraftValueSaver) {
        mutableStateOf(persistedDraftKey?.let { SessionDraftStore.get(it) } ?: TextFieldValue(""))
    }
    var incognitoInput by remember(draftKey, wave6State.isIncognito) { mutableStateOf(TextFieldValue("")) }
    val inputValue = if (wave6State.isIncognito) incognitoInput else persistedInput
    fun updateInputValue(next: TextFieldValue) {
        if (wave6State.isIncognito) {
            incognitoInput = next
        } else {
            persistedInput = next
            if (persistedDraftKey != null) SessionDraftStore.put(persistedDraftKey, next)
        }
    }
    fun updateInputText(nextText: String) {
        updateInputValue(TextFieldValue(nextText, TextRange(nextText.length)))
    }
    fun insertAtCursor(snippet: String) {
        updateInputValue(insertTextAtSelection(inputValue, snippet))
    }

    LaunchedEffect(voiceTranscript) {
        val transcript = voiceTranscript?.trim()
        if (!transcript.isNullOrEmpty()) insertAtCursor(transcript)
        if (voiceTranscript != null) onVoiceTranscriptConsumed()
    }

    var currentPermission by remember(selectedPermission, permissionSyncTick) { mutableStateOf(selectedPermission) }
    val sheets = remember(initialSheet) { ChatSheetHolder(initialSheet, messages) }
    val reader = rememberSpeechReader()
    val sheetSkills = remember { mutableStateOf(skills) }
    val sheetScope = rememberCoroutineScope()
    LaunchedEffect(skills) { if (skills.isNotEmpty()) sheetSkills.value = skills }

    var activeCommandToken by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(sheets.changeDiffIndex) {
        val index = sheets.changeDiffIndex ?: return@LaunchedEffect
        sheets.changeDiff = null; sheets.changeDiffLoading = true
        sheets.changeDiff = onLoadChangeDiff(index)
        sheets.changeDiffLoading = false
    }

    val services = LocalChatServices.current
    val feedbackFlow = services.feedback
    val feedback by (feedbackFlow ?: remember { MutableStateFlow(emptyMap<String, MessageFeedbackInfo>()) }).collectAsState()
    val messageImages by services.images.collectAsState()
    val workflowRuns by services.workflowRuns.collectAsState(initial = emptyList())
    LaunchedEffect(messages.size, messages.firstOrNull()?.sessionId) {
        if (messages.isNotEmpty()) services.refreshFeedback()
    }

    val listState = rememberLazyListState()
    var stickyToBottom by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(draftKey) { stickyToBottom = true }
    val stickyScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) stickyToBottom = false
                return Offset.Zero
            }
        }
    }
    val collapsedTurns = rememberSaveable(saver = CollapsedTurnsSaver) { mutableStateMapOf<String, Boolean>() }
    val chatRows = remember(messages, isThinking) { buildChatRows(messages, isThinking) }
    val decided = remember { mutableStateMapOf<String, Pair<Boolean, Boolean>>() }
    var dangerOpen by remember { mutableStateOf(false) }
    var dangerInfo by remember { mutableStateOf<DangerInfo?>(null) }
    val pendingApproval = approval?.takeIf { a -> a.callId == null || a.callId !in decided }
    val destructive = pendingApproval?.tier == ApprovalTier.DESTRUCTIVE
    DangerInspectEffect(pendingApproval, { dangerInfo = it }, { dangerOpen = it })
    fun decide(a: ChatApproval, allowed: Boolean) {
        a.callId?.let { decided[it] = allowed to (a.tier == ApprovalTier.DESTRUCTIVE) }
        dangerOpen = false
    }
    val runningWorkKey = chatRows.lastOrNull { it is ChatRow.Work && !it.done }?.let { (it as ChatRow.Work).key }
    val finalAnswerId = remember(chatRows) {
        val lastWork = chatRows.indexOfLast { it is ChatRow.Work }
        chatRows.drop(lastWork + 1).filterIsInstance<ChatRow.Single>()
            .lastOrNull { it.message.role == MessageRole.ASSISTANT }?.message?.messageId
            ?.takeIf { lastWork >= 0 && (chatRows[lastWork] as ChatRow.Work).done }
    }
    DisposableEffect(onNativeModelSelect) {
        NativeHost.modelSelectHandler = onNativeModelSelect
        onDispose {
            if (NativeHost.modelSelectHandler === onNativeModelSelect) {
                NativeHost.modelSelectHandler = null
            }
        }
    }

    val searchMatches = remember(messages, wave6State.searchOpen, wave6State.searchQuery) {
        if (wave6State.searchOpen) findChatSearchMatchMessageIds(messages, wave6State.searchQuery) else emptyList()
    }
    var searchMatchIdx by remember(wave6State.searchQuery, wave6State.searchOpen) { mutableIntStateOf(0) }
    SearchMatchScrollEffect(listState, chatRows, wave6State.searchOpen, searchMatches, searchMatchIdx) { stickyToBottom = false }
    PendingMessageScrollEffect(
        listState = listState,
        chatRows = chatRows,
        targetMessageId = wave6State.scrollToMessageId,
        onDisableSticky = { stickyToBottom = false },
        onConsumed = wave6Actions.onConsumedScrollToMessage,
    )
    LaunchedEffect(wave6State.outlineOpenTick) {
        if (wave6State.outlineOpenTick > 0) sheets.wave6Sheet = ChatWave6SheetTarget.Outline
    }

    var composerFocused by remember { mutableStateOf(false) }
    val canSend = inputValue.text.isNotBlank() || attachments.isNotEmpty() || activeCommandToken != null
    val mention = remember(inputValue.text, inputValue.selection, wave6State.isCodingMode) {
        if (wave6State.isCodingMode) mentionAt(inputValue.text, inputValue.selection.end) else null
    }
    var mentionUi by remember(hostId, sessionId, workspaceName) { mutableStateOf<MentionUi>(MentionUi.Loading) }
    var mentionRetry by remember { mutableIntStateOf(0) }
    var composerFocusTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(mention?.query, mention?.quoted, mentionRetry, hostId, sessionId, workspaceName) {
        val q = mention ?: return@LaunchedEffect
        if (mentionUi !is MentionUi.Ready) mentionUi = MentionUi.Loading
        delay(120)
        val result = loadReferences(q.query, q.filesOnly)
        mentionUi = if (result == null || result.failed) MentionUi.Failed else MentionUi.Ready(result.items)
    }

    fun send() {
        if (!canSend) return
        val attachmentBlock = if (wave6State.chatMode == com.dsh.core.model.ChatMode.AGENT) {
            attachments.filterNot { it.isImageAttachment() }
                .joinToString(" ") { it.asMessageReference() }
                .let { block -> if (block.isBlank()) "" else block + "\n\n" }
        } else {
            ""
        }
        val commandPrefix = activeCommandToken?.let { "/$it " } ?: ""
        val text = commandPrefix + attachmentBlock + inputValue.text.trim()
        updateInputValue(TextFieldValue(""))
        if (!wave6State.isIncognito) SessionDraftStore.clear(draftKey)
        activeCommandToken = null
        val btwPrompt = parseBtwCommand(text)
        if (btwPrompt != null && onBtwPrompt != null) {
            onBtwPrompt(btwPrompt)
            return
        }
        stickyToBottom = true
        onSendMessage(text)
    }

    val density = LocalDensity.current
    val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val (net, onRetryNet) = rememberChatNetState(online, hostDenied)
    var topBannersHeightPx by remember { mutableIntStateOf(0) }
    val bannerExtra by animateDpAsState(
        targetValue = if (topBannersHeightPx > 0) with(density) { topBannersHeightPx.toDp() } + 8.dp else 0.dp,
        animationSpec = DshMotion.smooth(),
        label = "banner",
    )
    val compactHeight = LocalConfiguration.current.screenHeightDp < 480
    val threadTop = maxOf(if (compactHeight) 72.dp else 112.dp, statusTop + if (compactHeight) 56.dp else 70.dp) + bannerExtra
    var composerTop by remember { mutableIntStateOf(0) }
    val bottomInset = maxOf(WindowInsets.ime.getBottom(density), WindowInsets.navigationBars.getBottom(density))
    val threadBottom = 16.dp
    ChatThreadAutoScrollEffects(listState, chatRows.size, isThinking, approval?.eventId, stickyToBottom, streamingTextFlow, bottomInset, composerTop)
    val homeScroll = rememberScrollState()
    val scrolled by remember { derivedStateOf { homeScroll.value > 8 || listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8 } }
    var dockCompact by remember { mutableStateOf(false) }
    TrackScrollStickyAndDockEffect(listState, { dockCompact = it }, { stickyToBottom = true })

    val coreSheet = resolveChatSheet(
        sheets = sheets,
        modelGroups = modelGroups,
        availableModels = availableModels,
        selectedModel = selectedModel,
        selectedModelId = selectedModelId,
        selectedProviderId = selectedProviderId,
        defaultModelId = defaultModelId,
        reasoningOptions = reasoningOptions,
        selectedReasoningId = selectedReasoningId,
        onModelSelected = onModelSelected,
        onReasoningSelected = onReasoningSelected,
        currentPermission = currentPermission,
        onPermissionCommitted = { preset -> currentPermission = preset; onPermissionSelected(preset) },
        changes = changes,
        messages = messages,
        sessionTitle = sessionTitle,
        services = services,
        onSendMessage = onSendMessage,
        onTakePhoto = onTakePhoto,
        onPickPhotos = onPickPhotos,
        onPickAttachments = onPickAttachments,
        terminalContext = terminalContext,
        planMode = planMode,
        onPlanModeChange = onPlanModeChange,
        sheetSkills = sheetSkills.value,
        hostCommands = hostCommands,
        onAppendToComposer = { text -> insertAtCursor(text); composerFocused = true },
        onInsertReference = { insertAtCursor("@"); composerFocusTick++ },
        onSetActiveCommand = { activeCommandToken = it },
        memory = memory,
        memProject = memProject,
        reader = reader,
        subagents = subagents,
        runningSessionIds = runningSessionIds,
        onOpenSubagent = onOpenSubagent,
        stats = stats,
        spentToday = spentToday,
        onOpenSpending = onOpenSpending,
        onCompactNow = onCompactNow,
        agentPresetSelectedId = agentPresetSelectedId,
        agentPresets = agentPresets,
        onSelectAgentPreset = onAgentPresetSelected,
        wave6State = wave6State,
        wave6Actions = wave6Actions,
    )
    val sheet = coreSheet ?: resolveWave6ChatSheet(
        target = sheets.wave6Sheet,
        messages = messages,
        modelGroups = modelGroups,
        availableModels = availableModels,
        selectedModel = selectedModel,
        selectedModelId = selectedModelId,
        selectedProviderId = selectedProviderId,
        wave6Actions = wave6Actions,
        onJumpToMessage = { targetId ->
            val idx = findRowIndexForMessage(chatRows, targetId)
            if (idx != null) {
                stickyToBottom = false
                sheetScope.launch { listState.animateScrollToItem(idx) }
            }
        },
        onDismiss = { sheets.wave6Sheet = null },
        composerText = inputValue.text,
        onClearComposer = { updateInputValue(TextFieldValue("")) },
    )

    DshSheetScaffold(sheet = sheet, onDismiss = sheets::closeAll, modifier = modifier) {
        val dangerOverlayOpen = dangerOpen && destructive
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Dsh.colors.bg)
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal)),
        ) {
            Column(Modifier.fillMaxSize().dshHideBehindOverlay(dangerOverlayOpen)) {
                Box(Modifier.weight(1f).fillMaxWidth().testTag("chat-content-pane")) {
                    OfficialSlot(slot = NativeSlot.CONVERSATION_VIEW, arrangement = SlotArrangement.BLOCK) {}
                    val hasActiveDeepResearch = wave6State.deepResearchProgress != null &&
                        wave6State.deepResearchProgress.phase != com.dsh.core.model.DeepResearchPhase.IDLE
                    if (messages.isEmpty() && wave6State.arenaState == null && !hasActiveDeepResearch) {
                        ChatEmptyState(
                            isSending = isSending,
                            homeScroll = homeScroll,
                            threadTop = threadTop,
                            threadBottom = threadBottom,
                            userName = userName,
                            resume = resume,
                            onResume = onResume,
                            onCardPrompt = { prompt ->
                                updateInputText(prompt)
                                composerFocused = true
                                composerFocusTick++
                            },
                            isCodingMode = wave6State.isCodingMode,
                            isIncognito = wave6State.isIncognito,
                        )
                    } else {
                        ChatMessageList(
                            messages = messages,
                            chatRows = chatRows,
                            listState = listState,
                            stickyScrollConnection = stickyScrollConnection,
                            threadTop = threadTop,
                            threadBottom = threadBottom,
                            collapsedTurns = collapsedTurns,
                            runningWorkKey = runningWorkKey,
                            finalAnswerId = finalAnswerId,
                            streamingText = streamingText,
                            streamingReasoning = streamingReasoning,
                            streamingTextFlow = streamingTextFlow,
                            streamingReasoningFlow = streamingReasoningFlow,
                            translateReasoning = translateReasoning,
                            pendingApproval = pendingApproval,
                            destructive = destructive,
                            dangerInfo = dangerInfo,
                            decided = decided,
                            onDecide = ::decide,
                            onOpenDanger = { dangerOpen = true },
                            onOpenToolDetail = { sheets.toolDetail = it },
                            onOpenTrajectory = { sheets.trajectoryOpen = true },
                            onAnswerUserQuestion = onAnswerUserQuestion,
                            onActionMessage = { sheets.actionMessage = it },
                            onRetryMessage = onRetryMessage,
                            onVariantFor = { sheets.variantFor = it },
                            onOpenVariants = { sheets.variantsOpen = true },
                            onOpenChangeDiff = { sheets.changeDiffIndex = it },
                            onOpenMemory = onOpenMemory,
                            onOpenPlan = onOpenPlan,
                            onOpenDeliverable = onOpenDeliverable,
                            onLoadOlder = onLoadOlder,
                            memoryEnabled = memory.on,
                            memProposals = memProposals,
                            memProject = memProject,
                            messageImages = messageImages,
                            feedbackEnabled = feedbackFlow != null && wave6State.chatMode == com.dsh.core.model.ChatMode.AGENT,
                            feedback = feedback,
                            services = services,
                            changes = changes,
                            workflowRuns = workflowRuns,
                            pendingPlan = pendingPlan,
                            deliverables = deliverables,
                            wave6State = wave6State,
                            wave6Actions = wave6Actions,
                            onInspectCitation = { src -> sheets.wave6Sheet = ChatWave6SheetTarget.SourceDetail(src) },
                            onMarkupArtifact = { artifact ->
                                wave6Actions.onMarkupGeneratedImage(artifact)
                                sheets.markupRequest = buildMarkupRequestForArtifact(artifact)
                            },
                            onEditArtifact = { artifact ->
                                sheets.wave6Sheet = ChatWave6SheetTarget.ImageGenPrompt(artifact)
                            },
                            onOpenArenaPicker = { sheets.wave6Sheet = ChatWave6SheetTarget.ArenaPicker },
                        )
                    }

                    ChatFade(Modifier.align(Alignment.BottomCenter))

                    topBar?.invoke(
                        scrolled,
                        if (stats.hasContext && messages.isNotEmpty() && subagentView == null && wave6State.isCodingMode) {
                            ChatContextChip(stats.contextPercent) { sheets.contextOpen = true }
                        } else null,
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = statusTop + 64.dp)
                            .onSizeChanged { topBannersHeightPx = it.height },
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = net != null,
                            enter = fadeIn(DshMotion.lively()) + slideInVertically(DshMotion.lively()) { -it / 2 },
                            exit = fadeOut(DshMotion.smooth()) + slideOutVertically(DshMotion.smooth()) { -it / 3 },
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            NetBar(net ?: NetState.Back, onRetry = { if (net == NetState.HostDenied) onRestartHost() else onRetryNet() })
                        }
                        if (subagentView != null) {
                            SubagentBand(subagentView, onSubagentBack)
                        }
                        if (wave6State.searchOpen) {
                            ChatSearchBar(
                                query = wave6State.searchQuery,
                                onQueryChange = wave6Actions.onSearchQueryChange,
                                matchIndex = searchMatchIdx,
                                totalMatches = searchMatches.size,
                                onPrevMatch = {
                                    if (searchMatches.isNotEmpty()) {
                                        searchMatchIdx = if (searchMatchIdx <= 0) searchMatches.lastIndex else searchMatchIdx - 1
                                    }
                                },
                                onNextMatch = {
                                    if (searchMatches.isNotEmpty()) {
                                        searchMatchIdx = (searchMatchIdx + 1) % searchMatches.size
                                    }
                                },
                                onClose = wave6Actions.onToggleSearch,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                        }
                    }
                }

                ChatComposerArea(
                    modifier = Modifier.fillMaxWidth().background(Dsh.colors.bg),
                    listState = listState,
                    hasMessages = messages.isNotEmpty(),
                    readerSpeaking = reader.speaking,
                    onStopReading = { reader.stop() },
                    onJumpBottom = { stickyToBottom = true },
                    queuedMessages = queuedMessages,
                    isThinking = isThinking,
                    onQueueAction = onQueueAction,
                    goal = goal,
                    todos = todos,
                    onGoalAction = onGoalAction,
                    composerFocused = composerFocused,
                    onComposerFocusChange = { composerFocused = it },
                    filesBadge = filesBadge,
                    dockCompact = dockCompact,
                    onOpenFiles = onOpenFiles,
                    onOpenTerminal = onOpenTerminal,
                    subagentsCount = subagents.size,
                    onOpenSubagents = { sheets.subagentsOpen = true },
                    destructive = destructive,
                    pendingApproval = pendingApproval,
                    dangerInfo = dangerInfo,
                    onDecide = ::decide,
                    subagentView = subagentView,
                    btwState = btwState,
                    onDismissBtw = onDismissBtw,
                    planMode = planMode,
                    onPlanModeChange = onPlanModeChange,
                    bandSnapshot = bandSnapshot,
                    bandPressing = bandPressing,
                    onBandPress = onBandPress,
                    voiceEnabled = voiceEnabled,
                    voiceRecording = voiceRecording,
                    voiceSeconds = voiceSeconds,
                    voiceLevel = voiceLevel,
                    voiceBusy = voiceBusy,
                    voiceError = voiceError,
                    onVoiceStart = onVoiceStart,
                    onVoiceStop = onVoiceStop,
                    onVoiceCancel = onVoiceCancel,
                    inputValue = inputValue,
                    onUpdateInputValue = ::updateInputValue,
                    onUpdateInputText = ::updateInputText,
                    canSend = canSend,
                    onPlus = {
                        onRefreshSkills()
                        sheets.commandSheetOpen = true
                        sheetScope.launch {
                            val loaded = runSuspendCatching { loadSkills() }.getOrNull().orEmpty()
                            if (loaded.isNotEmpty()) sheetSkills.value = loaded
                        }
                    },
                    onSend = ::send,
                    onStopClick = onStopClick,
                    composerFocusTick = composerFocusTick,
                    activeCommandToken = activeCommandToken,
                    onClearActiveCommand = { activeCommandToken = null },
                    mention = mention,
                    mentionUi = mentionUi,
                    onRetryMention = { mentionRetry++ },
                    attachments = attachments,
                    onRemoveAttachment = onRemoveAttachment,
                    availableModels = availableModels,
                    selectedModel = selectedModel,
                    selectedModelId = selectedModelId,
                    selectedReasoningId = selectedReasoningId,
                    reasoningLevel = reasoningLevel,
                    effortLabelOverride = effortLabelOverride,
                    currentPermission = currentPermission,
                    agentPresetLabel = agentPresetLabel,
                    onOpenModelMenu = { sheets.modelMenuOpen = true },
                    onOpenPermissionMenu = { sheets.permissionMenuOpen = true },
                    onOpenAgentPresetMenu = { sheets.agentPresetMenuOpen = true },
                    onComposerHeightChanged = { composerTop = it },
                    wave6State = wave6State,
                    wave6Actions = wave6Actions,
                    onOpenArenaPicker = { sheets.wave6Sheet = ChatWave6SheetTarget.ArenaPicker },
                    onOpenImageGen = { sheets.wave6Sheet = ChatWave6SheetTarget.ImageGenPrompt() },
                    onMarkupAttachment = { att ->
                        wave6Actions.onMarkupAttachment(att)
                        sheets.markupRequest = ChatWave6MarkupRequest(
                            sourcePath = att.localPath,
                            sourceBytes = att.inMemoryBytes,
                            sourceAttachment = att,
                        )
                    },
                )
            }
            AnimatedVisibility(
                visible = dangerOverlayOpen,
                enter = slideInHorizontally(DshMotion.smooth()) { it },
                exit = slideOutHorizontally(DshMotion.smooth()) { it },
            ) {
                val a = pendingApproval
                if (a != null) DangerScreen(a, dangerInfo, sessionTitle, onBack = { dangerOpen = false }, onDecided = { allowed -> decide(a, allowed) })
            }
            val activeMarkup = sheets.markupRequest
            if (activeMarkup != null) {
                ImageMarkupSheet(
                    sourcePath = activeMarkup.sourcePath,
                    sourceBytes = activeMarkup.sourceBytes,
                    onExport = { bytes ->
                        val req = activeMarkup
                        sheets.markupRequest = null
                        wave6Actions.onMarkupExported(bytes, req.sourceAttachment, req.sourceArtifact)
                    },
                    onDismiss = { sheets.markupRequest = null },
                )
            }
        }
    }
}
