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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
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
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.QueuedMessageInfo
import com.dsh.core.model.SkillInfo
import com.dsh.core.model.SubagentInfo
import com.dsh.core.model.TodoEntryInfo
import com.dsh.core.model.resolvedBlocks
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.ChangesDiffInfo
import com.dsh.core.protocol.ChangesSummaryInfo
import com.dsh.core.protocol.PresentedFileInfo
import com.dsh.plugin.nativehost.NativeHost
import com.dsh.plugin.nativehost.OfficialSlot
import com.dsh.plugin.nativehost.SlotArrangement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Главный экран чата: ход агента и поле ввода.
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
    onHostCommand: (String) -> Unit = {},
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
    workspaceNames: List<String> = emptyList(),
    onWorkspaceSelected: (String) -> Unit = {},
    onAddWorkspace: () -> Unit = {},
    onWorkspaceClick: () -> Unit = {},
    onAnswerUserQuestion: (callId: String, questionId: String, selected: String) -> Unit = { _, _, _ -> },
    selectedModel: String = "",
    selectedModelId: String = "",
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
    reasoningLevel: ReasoningLevel = ReasoningLevel.FAST,
    reasoningOptions: List<ReasoningOption> = emptyList(),
    selectedReasoningId: String = "",
    effortLabelOverride: String? = null,
    onReasoningLevelChange: (ReasoningLevel) -> Unit = {},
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
    modifier: Modifier = Modifier,
) {
    val memory by AgentMemory.state.collectAsState()
    val memProject by AgentMemory.project.collectAsState()
    val memProposals = remember(messages) {
        messages.filter { it.role == MessageRole.ASSISTANT && it.visibleText().contains("<dsh-memory") }
            .associate { m -> hostMessageIdOf(m.messageId) to AgentMemory.proposals(m.visibleText()) }
            .filterValues { it.isNotEmpty() }
    }
    LaunchedEffect(memProposals, memory.on, memory.auto) {
        if (!memory.on || !memory.auto) return@LaunchedEffect
        val created = messages.associate { hostMessageIdOf(it.messageId) to it.createdAt }
        memProposals.forEach { (id, list) ->
            if (id in memory.handled || (created[id] ?: 0L) < memory.autoSince) return@forEach
            withContext(Dispatchers.IO) {
                list.forEach { p -> AgentMemory.add(p.text, fromChat = true, project = if (p.project) memProject else null) }
                AgentMemory.markHandled(id)
            }
        }
    }
    @Suppress("NAME_SHADOWING")
    val messages = remember(messages) {
        messages.map { m ->
            if (m.role == MessageRole.ASSISTANT && m.visibleText().contains("<dsh-mem")) {
                val strippedBlocks = m.resolvedBlocks().map { block ->
                    if (block is MessageBlock.Text) block.copy(text = AgentMemory.strip(block.text)) else block
                }
                m.copy(content = MessageBlocksCodec.visibleText(strippedBlocks), blocks = strippedBlocks)
            } else m
        }
    }

    val persistedDraftKey = sessionId?.takeIf { it.isNotBlank() }
    val draftKey = persistedDraftKey ?: "__new__"
    var rememberText by remember { mutableStateOf(if (initialSheet == "remember") messages.firstOrNull { it.role == MessageRole.USER }?.visibleText() else null) }
    var inputValue by rememberSaveable(draftKey, stateSaver = DraftValueSaver) {
        mutableStateOf(persistedDraftKey?.let { SessionDraftStore.get(it) } ?: TextFieldValue(""))
    }
    fun updateInputValue(next: TextFieldValue) {
        inputValue = next
        if (persistedDraftKey != null) SessionDraftStore.put(persistedDraftKey, next)
    }
    fun updateInputText(nextText: String) {
        updateInputValue(TextFieldValue(nextText, TextRange(nextText.length)))
    }
    fun insertAtCursor(snippet: String) {
        val text = inputValue.text
        val start = inputValue.selection.min.coerceIn(0, text.length)
        val end = inputValue.selection.max.coerceIn(start, text.length)
        val before = text.substring(0, start)
        val after = text.substring(end)
        val needLeadingSpace = before.isNotEmpty() && !before.last().isWhitespace() && snippet.isNotEmpty() && !snippet.first().isWhitespace()
        val piece = (if (needLeadingSpace) " " else "") + snippet
        updateInputValue(TextFieldValue(before + piece + after, TextRange(before.length + piece.length)))
    }

    LaunchedEffect(voiceTranscript) {
        val transcript = voiceTranscript?.trim()
        if (!transcript.isNullOrEmpty() && !inputValue.text.trimEnd().endsWith(transcript)) insertAtCursor(transcript)
        if (voiceTranscript != null) onVoiceTranscriptConsumed()
    }

    var currentPermission by remember(selectedPermission) { mutableStateOf(selectedPermission) }
    var commandSheetOpen by rememberSaveable { mutableStateOf(initialSheet == "plus") }
    var subagentsOpen by rememberSaveable { mutableStateOf(initialSheet == "subagents") }
    var contextOpen by rememberSaveable { mutableStateOf(initialSheet == "context") }
    var trajectoryOpen by rememberSaveable { mutableStateOf(false) }
    var actionMessage by remember { mutableStateOf(if (initialSheet == "msg") messages.firstOrNull { it.role == MessageRole.USER } else if (initialSheet == "msg-ai") messages.firstOrNull { it.role == MessageRole.ASSISTANT } else null) }
    var selectText by remember { mutableStateOf(if (initialSheet == "select") messages.firstOrNull { it.role == MessageRole.ASSISTANT }?.visibleText() else null) }
    val reader = rememberSpeechReader()
    var variantFor by remember { mutableStateOf(if (initialSheet == "variant") messages.firstOrNull { it.role == MessageRole.USER } else null) }
    var variantsOpen by remember { mutableStateOf(initialSheet == "variants") }
    var shareOpen by remember { mutableStateOf(initialSheet == "share") }
    var rewindMessage by remember { mutableStateOf(if (initialSheet == "rewind") messages.firstOrNull { it.role == MessageRole.USER } else null) }
    val sheetSkills = remember { mutableStateOf(skills) }
    val sheetScope = rememberCoroutineScope()
    LaunchedEffect(skills) { if (skills.isNotEmpty()) sheetSkills.value = skills }

    var activeCommandToken by rememberSaveable { mutableStateOf<String?>(null) }
    var toolDetail by remember { mutableStateOf<ToolDetailData?>(null) }
    var changeDiffIndex by remember { mutableStateOf<Int?>(null) }
    var changeDiff by remember { mutableStateOf<ChangesDiffInfo?>(null) }
    var changeDiffLoading by remember { mutableStateOf(false) }
    LaunchedEffect(changeDiffIndex) {
        val index = changeDiffIndex ?: return@LaunchedEffect
        changeDiff = null
        changeDiffLoading = true
        changeDiff = onLoadChangeDiff(index)
        changeDiffLoading = false
    }
    var permissionMenuOpen by rememberSaveable { mutableStateOf(initialSheet == "permission") }
    var modelMenuOpen by rememberSaveable { mutableStateOf(initialSheet == "model") }
    var agentPresetMenuOpen by rememberSaveable { mutableStateOf(false) }
    var pendingConfirm by remember { mutableStateOf<PermissionPreset?>(null) }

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
    LaunchedEffect(pendingApproval?.eventId) {
        dangerInfo = null
        val a = pendingApproval ?: run { dangerOpen = false; return@LaunchedEffect }
        if (a.tier != ApprovalTier.DESTRUCTIVE) return@LaunchedEffect
        a.inspect?.let { inspect -> dangerInfo = runSuspendCatching { inspect(deletionTargets(a.toolName, a.args)) }.getOrNull() }
        delay(700)
        dangerOpen = true
    }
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
    NativeHost.modelSelectHandler = onNativeModelSelect

    LaunchedEffect(chatRows.size, isThinking, approval?.eventId, stickyToBottom) {
        if (stickyToBottom && chatRows.isNotEmpty()) {
            val lastIdx = listState.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1
            listState.requestScrollToItem(lastIdx, Int.MAX_VALUE / 2)
        }
    }
    LaunchedEffect(stickyToBottom, streamingTextFlow) {
        val flow = streamingTextFlow ?: return@LaunchedEffect
        if (!stickyToBottom) return@LaunchedEffect
        flow.collect { chunk ->
            if (stickyToBottom && chunk.isNotEmpty()) {
                val total = listState.layoutInfo.totalItemsCount
                if (total > 0) listState.requestScrollToItem(total - 1, Int.MAX_VALUE / 2)
            }
        }
    }

    var composerFocused by remember { mutableStateOf(false) }
    val canSend = inputValue.text.isNotBlank() || attachments.isNotEmpty() || activeCommandToken != null
    val mention = remember(inputValue.text, inputValue.selection) { mentionAt(inputValue.text, inputValue.selection.end) }
    var mentionUi by remember { mutableStateOf<MentionUi>(MentionUi.Loading) }
    var mentionRetry by remember { mutableStateOf(0) }
    var composerFocusTick by remember { mutableStateOf(0) }
    LaunchedEffect(mention?.query, mention?.quoted, mentionRetry) {
        val q = mention ?: return@LaunchedEffect
        if (mentionUi !is MentionUi.Ready) mentionUi = MentionUi.Loading
        delay(120)
        val result = loadReferences(q.query, q.filesOnly)
        mentionUi = if (result == null || result.failed) MentionUi.Failed else MentionUi.Ready(result.items)
    }

    fun send() {
        if (!canSend) return
        val attachmentBlock = attachments.filterNot { it.isImageAttachment() }
            .joinToString(" ") { it.asMessageReference() }
            .let { block -> if (block.isBlank()) "" else block + "\n\n" }
        val commandPrefix = activeCommandToken?.let { "/$it " } ?: ""
        val text = commandPrefix + attachmentBlock + inputValue.text.trim()
        updateInputValue(TextFieldValue(""))
        SessionDraftStore.clear(draftKey)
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
    val isOnline = online ?: rememberOnline()
    var net by remember { mutableStateOf<NetState?>(if (isOnline) null else NetState.Offline) }
    var netCheck by remember { mutableStateOf(0) }
    LaunchedEffect(isOnline, netCheck, hostDenied) {
        when {
            hostDenied && isOnline -> net = NetState.HostDenied
            !isOnline && netCheck > 0 -> { net = NetState.Checking; delay(900); net = NetState.Offline }
            !isOnline -> net = NetState.Offline
            net != null -> { net = NetState.Back; delay(1600); net = null }
        }
    }
    val netShift by animateDpAsState(if (net != null) 60.dp else 0.dp, DshMotion.smooth(), label = "net")
    val threadTop = maxOf(112.dp, statusTop + 70.dp) + netShift + if (subagentView != null) (if (net != null) 86.dp else 64.dp) else 0.dp
    var composerTop by remember { mutableStateOf(0) }
    val bottomInset = maxOf(WindowInsets.ime.getBottom(density), WindowInsets.navigationBars.getBottom(density))
    val threadBottom = with(density) { composerTop.toDp() } + 16.dp
    LaunchedEffect(bottomInset, composerTop) {
        if (stickyToBottom && chatRows.isNotEmpty() && !listState.isScrollInProgress) {
            val total = listState.layoutInfo.totalItemsCount
            if (total > 0) listState.requestScrollToItem(total - 1, Int.MAX_VALUE / 2)
        }
    }
    val homeScroll = rememberScrollState()
    val scrolled by remember { derivedStateOf { homeScroll.value > 8 || listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8 } }
    var lastScroll by remember { mutableStateOf(0) }
    var dockCompact by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex * 10_000 + listState.firstVisibleItemScrollOffset to listState.canScrollForward }.collect { (y, more) ->
            if (!more) {
                dockCompact = false
                stickyToBottom = true
            } else if (y > lastScroll + 12) {
                dockCompact = true
            } else if (y < lastScroll - 12) {
                dockCompact = false
            }
            lastScroll = y
        }
    }

    val closeSheets = {
        actionMessage = null; selectText = null; rememberText = null; rewindMessage = null
        shareOpen = false; variantFor = null; variantsOpen = false; trajectoryOpen = false
        pendingConfirm = null; modelMenuOpen = false; permissionMenuOpen = false
        agentPresetMenuOpen = false; toolDetail = null; changeDiffIndex = null
        commandSheetOpen = false; subagentsOpen = false; contextOpen = false
    }
    val sheet = resolveChatSheet(
        modelMenuOpen = modelMenuOpen,
        permissionMenuOpen = permissionMenuOpen,
        toolDetail = toolDetail,
        changeDiffIndex = changeDiffIndex,
        changeDiff = changeDiff,
        changeDiffLoading = changeDiffLoading,
        commandSheetOpen = commandSheetOpen,
        pendingConfirm = pendingConfirm,
        variantFor = variantFor,
        variantsOpen = variantsOpen,
        shareOpen = shareOpen,
        rewindMessage = rewindMessage,
        rememberText = rememberText,
        selectText = selectText,
        actionMessage = actionMessage,
        subagentsOpen = subagentsOpen,
        contextOpen = contextOpen,
        trajectoryOpen = trajectoryOpen,
        agentPresetMenuOpen = agentPresetMenuOpen,
        modelGroups = modelGroups,
        availableModels = availableModels,
        selectedModel = selectedModel,
        selectedModelId = selectedModelId,
        defaultModelId = defaultModelId,
        reasoningOptions = reasoningOptions,
        selectedReasoningId = selectedReasoningId,
        onModelSelected = onModelSelected,
        onReasoningSelected = onReasoningSelected,
        currentPermission = currentPermission,
        onSelectPermissionDirect = { preset -> permissionMenuOpen = false; currentPermission = preset; onPermissionSelected(preset) },
        onRequestPermissionConfirm = { preset -> permissionMenuOpen = false; pendingConfirm = preset },
        onConfirmPermission = { preset -> currentPermission = preset; onPermissionSelected(preset); pendingConfirm = null },
        onCancelConfirm = { pendingConfirm = null },
        changes = changes,
        messages = messages,
        sessionTitle = sessionTitle,
        services = services,
        onSendMessage = onSendMessage,
        onCloseCommandSheet = { commandSheetOpen = false },
        onOpenModelMenu = { modelMenuOpen = true },
        onOpenPermissionMenu = { permissionMenuOpen = true },
        onOpenShareSheet = { shareOpen = true },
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
        onCloseVariantFor = { variantFor = null },
        onCloseVariants = { variantsOpen = false },
        onCloseShare = { shareOpen = false },
        onCloseRewind = { rewindMessage = null },
        memory = memory,
        memProject = memProject,
        onCloseRemember = { rememberText = null },
        onCloseActionMessage = { actionMessage = null },
        onOpenRewindFor = { rewindMessage = it },
        onOpenSelectText = { selectText = it },
        onOpenRememberText = { rememberText = it },
        reader = reader,
        subagents = subagents,
        runningSessionIds = runningSessionIds,
        onOpenSubagent = onOpenSubagent,
        onCloseSubagents = { subagentsOpen = false },
        stats = stats,
        spentToday = spentToday,
        onOpenSpending = onOpenSpending,
        onCompactNow = onCompactNow,
        onCloseContext = { contextOpen = false },
        agentPresetSelectedId = agentPresetSelectedId,
        agentPresets = agentPresets,
        onSelectAgentPreset = { id -> agentPresetMenuOpen = false; onAgentPresetSelected(id) },
    )

    DshSheetScaffold(sheet = sheet, onDismiss = closeSheets, modifier = modifier) {
        val dangerOverlayOpen = dangerOpen && destructive && pendingApproval != null
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Dsh.colors.bg)
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal)),
        ) {
            Box(Modifier.fillMaxSize().dshHideBehindOverlay(dangerOverlayOpen)) {
                OfficialSlot(slot = NativeSlot.CONVERSATION_VIEW, arrangement = SlotArrangement.BLOCK) {}
                if (messages.isEmpty()) {
                    ChatEmptyState(
                        isSending = isSending,
                        homeScroll = homeScroll,
                        threadTop = threadTop,
                        threadBottom = threadBottom,
                        userName = userName,
                        resume = resume,
                        onResume = onResume,
                        onCardPrompt = { prompt -> updateInputText(prompt); composerFocused = true },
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
                        onOpenToolDetail = { toolDetail = it },
                        onOpenTrajectory = { trajectoryOpen = true },
                        onAnswerUserQuestion = onAnswerUserQuestion,
                        onActionMessage = { actionMessage = it },
                        onRetryMessage = onRetryMessage,
                        onVariantFor = { variantFor = it },
                        onOpenVariants = { variantsOpen = true },
                        onOpenChangeDiff = { changeDiffIndex = it },
                        onOpenMemory = onOpenMemory,
                        onOpenPlan = onOpenPlan,
                        onOpenDeliverable = onOpenDeliverable,
                        onLoadOlder = onLoadOlder,
                        memoryEnabled = memory.on,
                        memProposals = memProposals,
                        memProject = memProject,
                        messageImages = messageImages,
                        feedbackEnabled = feedbackFlow != null,
                        feedback = feedback,
                        services = services,
                        changes = changes,
                        workflowRuns = workflowRuns,
                        pendingPlan = pendingPlan,
                        deliverables = deliverables,
                    )
                }

                ChatFade(Modifier.align(Alignment.BottomCenter))
                ChatComposerArea(
                    modifier = Modifier.align(Alignment.BottomCenter),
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
                    onOpenSubagents = { subagentsOpen = true },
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
                        commandSheetOpen = true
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
                    onOpenModelMenu = { modelMenuOpen = true },
                    onOpenPermissionMenu = { permissionMenuOpen = true },
                    onOpenAgentPresetMenu = { agentPresetMenuOpen = true },
                    onComposerHeightChanged = { composerTop = it },
                )

                topBar?.invoke(
                    scrolled,
                    if (stats.hasContext && messages.isNotEmpty() && subagentView == null) ChatContextChip(stats.contextPercent) { contextOpen = true } else null,
                )
                if (subagentView != null) {
                    SubagentBand(subagentView, onSubagentBack, Modifier.padding(top = statusTop + 64.dp + netShift + if (net != null) 22.dp else 0.dp))
                }
                AnimatedVisibility(
                    visible = net != null,
                    enter = fadeIn(DshMotion.lively()) + slideInVertically(DshMotion.lively()) { -it / 2 },
                    exit = fadeOut(DshMotion.smooth()) + slideOutVertically(DshMotion.smooth()) { -it / 3 },
                    modifier = Modifier.padding(top = statusTop + 64.dp, start = 12.dp, end = 12.dp),
                ) {
                    NetBar(net ?: NetState.Back, onRetry = { if (net == NetState.HostDenied) onRestartHost() else netCheck++ })
                }
            }
            AnimatedVisibility(
                visible = dangerOverlayOpen,
                enter = slideInHorizontally(DshMotion.smooth()) { it },
                exit = slideOutHorizontally(DshMotion.smooth()) { it },
            ) {
                val a = pendingApproval
                if (a != null) DangerScreen(a, dangerInfo, sessionTitle, onBack = { dangerOpen = false }, onDecided = { allowed -> decide(a, allowed) })
            }
        }
    }
}
