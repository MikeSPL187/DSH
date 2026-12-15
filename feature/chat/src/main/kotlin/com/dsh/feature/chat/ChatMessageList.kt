package com.dsh.feature.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.data.AgentMemory
import com.dsh.core.data.MemoryProposal
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.CitationSource
import com.dsh.core.model.DeepResearchPhase
import com.dsh.core.model.GeneratedImageArtifact
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.Wave6CardCodec
import com.dsh.core.model.WorkflowRunInfo
import com.dsh.core.model.resolvedBlocks
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.AttachmentImageRef
import com.dsh.core.protocol.ChangesSummaryInfo
import com.dsh.core.protocol.PresentedFileInfo
import com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot
import com.dsh.plugin.nativehost.NativeSlot
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatMessageList(
    messages: List<ChatMessage>,
    chatRows: List<ChatRow>,
    listState: LazyListState,
    stickyScrollConnection: NestedScrollConnection,
    threadTop: Dp,
    threadBottom: Dp,
    collapsedTurns: SnapshotStateMap<String, Boolean>,
    runningWorkKey: String?,
    finalAnswerId: String?,
    streamingText: String,
    streamingReasoning: String,
    streamingTextFlow: StateFlow<String>?,
    streamingReasoningFlow: StateFlow<String>?,
    translateReasoning: (suspend (String) -> Result<String>)?,
    pendingApproval: ChatApproval?,
    destructive: Boolean,
    dangerInfo: DangerInfo?,
    decided: SnapshotStateMap<String, Pair<Boolean, Boolean>>,
    onDecide: (ChatApproval, Boolean) -> Unit,
    onOpenDanger: () -> Unit,
    onOpenToolDetail: (ToolDetailData) -> Unit,
    onOpenTrajectory: () -> Unit,
    onAnswerUserQuestion: (callId: String, questionId: String, selected: String) -> Unit,
    onActionMessage: (ChatMessage) -> Unit,
    onRetryMessage: (String) -> Unit,
    onVariantFor: (ChatMessage) -> Unit,
    onOpenVariants: () -> Unit,
    onOpenChangeDiff: (Int) -> Unit,
    onOpenMemory: () -> Unit,
    onOpenPlan: () -> Unit,
    onOpenDeliverable: (PresentedFileInfo) -> Unit,
    onLoadOlder: () -> Unit,
    memoryEnabled: Boolean,
    memProposals: Map<String, List<MemoryProposal>>,
    memProject: String?,
    messageImages: Map<String, List<AttachmentImageRef>>,
    feedbackEnabled: Boolean,
    feedback: Map<String, MessageFeedbackInfo>,
    services: ChatServices,
    changes: ChangesSummaryInfo?,
    workflowRuns: List<WorkflowRunInfo>,
    pendingPlan: PlanReviewInfo?,
    deliverables: List<PresentedFileInfo>,
    wave6State: ChatWave6State = ChatWave6State(),
    wave6Actions: ChatWave6Actions = ChatWave6Actions(),
    onInspectCitation: (CitationSource) -> Unit = {},
    onMarkupArtifact: (GeneratedImageArtifact) -> Unit = {},
    onEditArtifact: (GeneratedImageArtifact) -> Unit = {},
    onOpenArenaPicker: () -> Unit = {},
) {
    val localContext = LocalContext.current
    val lastAssistantHostId = remember(messages) {
        messages.lastOrNull { it.role == MessageRole.ASSISTANT }?.messageId?.let(::hostMessageIdOf)
    }

    val currentMessageCount by rememberUpdatedState(messages.size)
    val currentOnLoadOlder by rememberUpdatedState(onLoadOlder)
    LaunchedEffect(listState) {
        snapshotFlow {
            currentMessageCount > 0 && listState.firstVisibleItemIndex <= 0
        }.distinctUntilChanged().collect { nearTop ->
            if (nearTop) currentOnLoadOlder()
        }
    }

    val activeHighlight = if (wave6State.searchOpen) wave6State.searchQuery else ""
    CompositionLocalProvider(LocalSearchHighlightQuery provides activeHighlight) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().nestedScroll(stickyScrollConnection).testTag("chat-thread"),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = threadTop, bottom = threadBottom),
        verticalArrangement = Arrangement.Top,
    ) {
        items(
            items = chatRows,
            key = { row ->
                when (row) {
                    is ChatRow.Single -> row.message.messageId
                    is ChatRow.Work -> "work_${row.key}"
                }
            },
            contentType = { row ->
                when (row) {
                    is ChatRow.Work -> "work"
                    is ChatRow.Single -> when (row.message.role) {
                        MessageRole.USER -> "user"
                        MessageRole.ASSISTANT -> "assistant"
                        else -> "system"
                    }
                }
            },
        ) { row ->
            when (row) {
                is ChatRow.Work -> WorkBlock(
                    items = row.items,
                    done = row.done,
                    durationMs = row.durationMs,
                    expanded = collapsedTurns[row.key] ?: !row.done,
                    onToggle = { collapsedTurns[row.key] = !(collapsedTurns[row.key] ?: !row.done) },
                    onLongPress = onOpenTrajectory,
                    liveReasoning = if (!row.done) streamingReasoning else "",
                    liveReasoningFlow = if (!row.done) streamingReasoningFlow else null,
                    translate = translateReasoning,
                    onOpenDetail = onOpenToolDetail,
                    askContent = { t -> AskCard(t.callId, t.body, onAnswerUserQuestion) },
                    approval = if (row.key == runningWorkKey) pendingApproval else null,
                    dangerInfo = dangerInfo,
                    decided = decided,
                    onDecided = onDecide,
                    onOpenDanger = onOpenDanger,
                )

                is ChatRow.Single -> {
                    val m = row.message
                    val normalizedId = hostMessageIdOf(m.messageId)
                    val quote = remember(m.quoteJson) { m.quoteJson?.let { Wave6CardCodec.decodeQuote(it) } }
                    val branch = wave6State.branchesByMessageId[m.messageId] ?: wave6State.branchesByMessageId[normalizedId]
                    Column(
                        modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { onActionMessage(m) }),
                    ) {
                        when (m.role) {
                            MessageRole.USER -> {
                                val refs = messageImages[m.messageId] ?: messageImages[normalizedId]
                                if (!refs.isNullOrEmpty()) MessageImagesRow(images = refs, modifier = Modifier.padding(start = 16.dp))
                                if (quote != null) {
                                    QuotedBubbleBlock(
                                        quote = quote,
                                        modifier = Modifier.align(Alignment.End).padding(top = 4.dp),
                                    )
                                }
                                UserBubble(
                                    m.visibleText().ifBlank { m.content },
                                    Modifier.padding(top = 6.dp, bottom = if (branch != null && branch.siblingCount > 1) 4.dp else 22.dp),
                                    onRetry = if (m.failed) ({ onRetryMessage(m.retryMessageId ?: m.messageId) }) else null,
                                    failureReason = m.failureReason,
                                )
                                if (branch != null && branch.siblingCount > 1) {
                                    ChatBranchControls(
                                        branchIndex = branch.branchIndex,
                                        siblingCount = branch.siblingCount,
                                        onPrevBranch = { wave6Actions.onSelectBranch(m.messageId, branch.branchIndex - 1) },
                                        onNextBranch = { wave6Actions.onSelectBranch(m.messageId, branch.branchIndex + 1) },
                                        modifier = Modifier.align(Alignment.End).padding(bottom = 14.dp),
                                    )
                                }
                            }

                            MessageRole.ASSISTANT -> {
                                if (wave6State.isCodingMode && m.messageId == finalAnswerId) changes?.let { ch ->
                                    ChangedFilesCard(summary = ch, onOpenDiff = onOpenChangeDiff, onOpenDiffReview = wave6Actions.onOpenDiffReview)
                                }
                                val answer = m.visibleText()
                                val cards = remember(m.blocks, m.content, m.role) {
                                    m.resolvedBlocks().filterIsInstance<MessageBlock.Card>()
                                }
                                val citations = remember(cards, wave6State.citationsByMessageId, m.messageId, normalizedId) {
                                    val fromCards = cards.filter { it.kind == Wave6CardCodec.CARD_CITATIONS }
                                        .flatMap { Wave6CardCodec.decodeCitations(it.json) }
                                    val fromState = wave6State.citationsByMessageId[m.messageId]
                                        ?: wave6State.citationsByMessageId[normalizedId].orEmpty()
                                    (fromCards + fromState).distinctBy { it.index to it.url }
                                }
                                val tables = remember(cards, wave6State.dataTables, m.messageId, normalizedId) {
                                    val fromCards = cards.filter { it.kind == Wave6CardCodec.CARD_DATA_TABLE }
                                        .mapNotNull { Wave6CardCodec.decodeDataTable(it.json) }
                                    val fromState = wave6State.dataTables[m.messageId] ?: wave6State.dataTables[normalizedId]
                                    fromCards.ifEmpty { listOfNotNull(fromState) }
                                }
                                val hasNeedsLinuxCard = remember(cards) {
                                    cards.any { it.kind == Wave6CardCodec.CARD_NEEDS_LINUX }
                                }
                                val generatedImages = remember(cards, wave6State.generatedImagesByMessageId, m.messageId, normalizedId) {
                                    val fromCards = cards.filter { it.kind == Wave6CardCodec.CARD_GENERATED_IMAGE }
                                        .mapNotNull { Wave6CardCodec.decodeGeneratedImage(it.json) }
                                    val fromState = wave6State.generatedImagesByMessageId[m.messageId]
                                        ?: wave6State.generatedImagesByMessageId[normalizedId].orEmpty()
                                    (fromCards + fromState).distinctBy { it.id }
                                }
                                if (answer.trimStart().startsWith("⚠️")) {
                                    RunErrorCard(answer.trimStart().removePrefix("⚠️").trim())
                                    KBtn(
                                        text = stringResource(R.string.chat_retry_send),
                                        onClick = {
                                            if (wave6State.chatMode != ChatMode.AGENT) {
                                                wave6Actions.onRegenerateAssistant(m)
                                            } else {
                                                messages.lastOrNull { it.role == MessageRole.USER && it.createdAt <= m.createdAt }?.let(onVariantFor)
                                            }
                                        },
                                        modifier = Modifier.padding(top = 8.dp),
                                        kind = BtnKind.Ghost,
                                        height = 40.dp,
                                        radius = 12.dp,
                                        fontSize = 14.sp,
                                    )
                                    Spacer(Modifier.height(18.dp))
                                } else {
                                    if (quote != null) {
                                        QuotedBubbleBlock(quote = quote, modifier = Modifier.padding(bottom = 6.dp))
                                    }
                                    AiAnswer(
                                        text = answer,
                                        citations = citations,
                                        onCitationClick = if (citations.isEmpty()) null else onInspectCitation,
                                    )
                                    if (citations.isNotEmpty()) {
                                        SourceCarouselRow(
                                            sources = citations,
                                            onOpenSourceUrl = wave6Actions.onOpenSourceUrl,
                                        )
                                    }
                                    tables.forEach { table ->
                                        DataTableView(
                                            payload = table,
                                            needsLinuxPython = wave6State.needsLinuxDataInterpreter,
                                            onInstallLinux = wave6Actions.onInstallLinux,
                                        )
                                    }
                                    if (tables.isEmpty() && hasNeedsLinuxCard) {
                                        LinuxDataInterpreterBanner(onInstallLinux = wave6Actions.onInstallLinux)
                                    }
                                    generatedImages.forEach { artifact ->
                                        GeneratedImageCard(
                                            artifact = artifact,
                                            onSaveToGallery = wave6Actions.onSaveGeneratedImageToGallery,
                                            onMarkup = onMarkupArtifact,
                                            onEdit = { art ->
                                                wave6Actions.onEditGeneratedImage(art)
                                                onEditArtifact(art)
                                            },
                                            onRegenerate = wave6Actions.onRegenerateImage,
                                        )
                                    }
                                    if (memoryEnabled && !wave6State.isIncognito) {
                                        memProposals[normalizedId]?.forEach { p ->
                                            MemoryProposalCard(normalizedId, p, memProject, onOpenMemory)
                                        }
                                    }
                                    if (wave6State.isCodingMode) {
                                        NativeSlot(
                                            slot = NativeSlot.MESSAGE_ACTION,
                                            spec = buildJsonObject {
                                                put("role", JsonPrimitive("assistant"))
                                                put("content", JsonPrimitive(answer))
                                            },
                                        )
                                    }
                                    val copied = stringResource(R.string.ck_copied)
                                    val shareFailed = stringResource(R.string.chat_share_failed)
                                    val bookmarked = m.messageId in wave6State.bookmarkedMessageIds || normalizedId in wave6State.bookmarkedMessageIds
                                    AnswerActions(
                                        onCopy = {
                                            val cm = localContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                            cm.setPrimaryClip(android.content.ClipData.newPlainText("message", answer))
                                            android.widget.Toast.makeText(localContext, copied, android.widget.Toast.LENGTH_SHORT).show()
                                        },
                                        onRetry = {
                                            if (wave6State.chatMode != ChatMode.AGENT) {
                                                wave6Actions.onRegenerateAssistant(m)
                                            } else {
                                                messages.lastOrNull { it.role == MessageRole.USER && it.createdAt <= m.createdAt }?.let(onVariantFor)
                                            }
                                        },
                                        onShare = {
                                            val shareResult = if (services !== ChatServices.None) {
                                                val title = answer.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(60) ?: "DSH"
                                                runCatching { services.shareText(title, answer, "message.md") }
                                            } else {
                                                val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                                                    .setType("text/plain")
                                                    .putExtra(android.content.Intent.EXTRA_TEXT, answer.take(MAX_INLINE_SHARE_CHARS))
                                                runCatching {
                                                    localContext.startActivity(
                                                        android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                                    )
                                                }
                                            }
                                            shareResult.onFailure {
                                                android.widget.Toast.makeText(localContext, shareFailed, android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                    ) {
                                        if (!wave6State.isIncognito && answer.isNotBlank()) {
                                            ChatIconBtn(
                                                icon = DshGlyphs.Pin,
                                                description = stringResource(if (bookmarked) R.string.w6_bookmark_remove else R.string.w6_bookmark_add),
                                                tint = if (bookmarked) Dsh.colors.accent else Dsh.colors.muted,
                                                iconSize = 18.dp,
                                            ) { wave6Actions.onToggleBookmark(m) }
                                        }
                                        if (feedbackEnabled) MessageFeedbackActions(
                                            current = feedback[normalizedId],
                                            onRating = { rating ->
                                                val existing = feedback[normalizedId]
                                                services.rate(normalizedId, if (existing?.rating == rating) null else rating, existing?.note)
                                            },
                                            onNote = { note ->
                                                services.rate(normalizedId, feedback[normalizedId]?.rating ?: "positive", note)
                                            },
                                        )
                                    }
                                    if (branch != null && branch.siblingCount > 1) {
                                        ChatBranchControls(
                                            branchIndex = branch.branchIndex,
                                            siblingCount = branch.siblingCount,
                                            onPrevBranch = { wave6Actions.onSelectBranch(normalizedId, branch.branchIndex - 1) },
                                            onNextBranch = { wave6Actions.onSelectBranch(normalizedId, branch.branchIndex + 1) },
                                        )
                                    }
                                    if (normalizedId == lastAssistantHostId) {
                                        services.variantsInfo()?.let { info -> VariantsBar(info, onOpenVariants) }
                                    }
                                }
                            }

                            else -> SystemNote(m.content)
                        }
                    }
                }
            }
        }

        item(key = "streaming_assistant", contentType = "streaming_assistant") {
            StreamingAssistantLeaf(streamingTextFlow, streamingText)
        }
        val drProgress = wave6State.deepResearchProgress
        if (drProgress != null && drProgress.phase != DeepResearchPhase.IDLE) {
            item(key = "deep_research", contentType = "deep_research") {
                DeepResearchCard(
                    progress = drProgress,
                    onCancel = wave6Actions.onCancelDeepResearch,
                )
            }
        }
        val arena = wave6State.arenaState
        if (arena != null) {
            item(key = "arena_comparison", contentType = "arena_comparison") {
                ArenaComparisonView(
                    state = arena,
                    onSelectWinner = wave6Actions.onSelectArenaWinner,
                    onPickSecondModel = onOpenArenaPicker,
                )
            }
        }
        if (pendingApproval != null && runningWorkKey == null) {
            item(key = "approval_${pendingApproval.eventId}", contentType = "approval") {
                if (destructive) DangerAskCard(pendingApproval, dangerInfo, onOpenDanger)
                else ApproveCard(pendingApproval) { allowed -> onDecide(pendingApproval, allowed) }
            }
        }
        if (wave6State.isCodingMode) {
            item(key = "native_slot_chat_stream", contentType = "native_slot") {
                NativeSlot(
                    slot = NativeSlot.CHAT_STREAM,
                    spec = JsonObject(emptyMap()),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (changes != null && changes.files.isNotEmpty() && finalAnswerId == null) {
                item(key = "changed_files", contentType = "changed_files") {
                    ChangedFilesCard(summary = changes, onOpenDiff = onOpenChangeDiff, onOpenDiffReview = wave6Actions.onOpenDiffReview)
                }
            }
        }
        if (workflowRuns.isNotEmpty()) {
            item(key = "workflow_runs", contentType = "workflow_runs") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    workflowRuns.forEach { run -> WorkflowRunCard(run = run) }
                }
            }
        }
        if (wave6State.isCodingMode && pendingPlan != null) {
            item(key = "plan_review", contentType = "plan_review") { PlanReviewCard(pendingPlan, onOpenPlan) }
        }
        if (wave6State.isCodingMode && deliverables.isNotEmpty()) {
            item(key = "presented_files", contentType = "presented_files") {
                PresentedFilesRow(files = deliverables, onOpen = onOpenDeliverable)
            }
        }
    }
    }
}

private const val MAX_INLINE_SHARE_CHARS = 100_000

/** Листовой компонент стриминга ответа: рекомпозирует только сам себя при 16 мс снимках. */
@Composable
internal fun StreamingAssistantLeaf(
    flow: StateFlow<String>?,
    fallback: String,
) {
    val raw = if (flow != null) flow.collectAsState().value else fallback
    val stripped = remember(raw) { AgentMemory.strip(raw) }
    if (stripped.isNotBlank()) {
        AiAnswer(stripped, isStreaming = true)
    }
}
