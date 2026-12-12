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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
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
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.WorkflowRunInfo
import com.dsh.core.model.visibleText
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
    messageImages: Map<String, List<MessageImageRef>>,
    feedbackEnabled: Boolean,
    feedback: Map<String, MessageFeedbackInfo>,
    services: ChatServices,
    changes: ChangesSummaryInfo?,
    workflowRuns: List<WorkflowRunInfo>,
    pendingPlan: PlanReviewInfo?,
    deliverables: List<PresentedFileInfo>,
) {
    val localContext = LocalContext.current
    val lastAssistantHostId = remember(messages) {
        messages.lastOrNull { it.role == MessageRole.ASSISTANT }?.messageId?.let(::hostMessageIdOf)
    }

    LaunchedEffect(listState.firstVisibleItemIndex, messages.size) {
        if (messages.isNotEmpty() && listState.firstVisibleItemIndex <= 0) {
            onLoadOlder()
        }
    }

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
                    Column(
                        modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { onActionMessage(m) }),
                    ) {
                        when (m.role) {
                            MessageRole.USER -> {
                                val refs = messageImages[m.messageId] ?: messageImages[normalizedId]
                                if (!refs.isNullOrEmpty()) MessageImagesRow(images = refs, modifier = Modifier.padding(start = 16.dp))
                                UserBubble(
                                    m.content,
                                    Modifier.padding(top = 6.dp, bottom = 22.dp),
                                    onRetry = if (m.failed) ({ onRetryMessage(m.retryMessageId ?: m.messageId) }) else null,
                                    failureReason = m.failureReason,
                                )
                            }

                            MessageRole.ASSISTANT -> {
                                if (m.messageId == finalAnswerId) changes?.let { ch ->
                                    ChangedFilesCard(summary = ch, onOpenDiff = onOpenChangeDiff)
                                }
                                val answer = m.visibleText()
                                if (answer.trimStart().startsWith("⚠️")) {
                                    RunErrorCard(answer.trimStart().removePrefix("⚠️").trim())
                                    KBtn(
                                        text = stringResource(R.string.chat_retry_send),
                                        onClick = {
                                            messages.lastOrNull { it.role == MessageRole.USER && it.createdAt <= m.createdAt }?.let(onVariantFor)
                                        },
                                        modifier = Modifier.padding(top = 8.dp),
                                        kind = BtnKind.Ghost,
                                        height = 40.dp,
                                        radius = 12.dp,
                                        fontSize = 14.sp,
                                    )
                                    Spacer(Modifier.height(18.dp))
                                } else {
                                    AiAnswer(answer)
                                    if (memoryEnabled) {
                                        memProposals[normalizedId]?.forEach { p ->
                                            MemoryProposalCard(normalizedId, p, memProject, onOpenMemory)
                                        }
                                    }
                                    NativeSlot(
                                        slot = NativeSlot.MESSAGE_ACTION,
                                        spec = buildJsonObject {
                                            put("role", JsonPrimitive("assistant"))
                                            put("content", JsonPrimitive(answer))
                                        },
                                    )
                                    val copied = stringResource(R.string.ck_copied)
                                    AnswerActions(
                                        onCopy = {
                                            val cm = localContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                            cm.setPrimaryClip(android.content.ClipData.newPlainText("message", answer))
                                            android.widget.Toast.makeText(localContext, copied, android.widget.Toast.LENGTH_SHORT).show()
                                        },
                                        onRetry = {
                                            messages.lastOrNull { it.role == MessageRole.USER && it.createdAt <= m.createdAt }?.let(onVariantFor)
                                        },
                                        onShare = {
                                            val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                                                .setType("text/plain")
                                                .putExtra(android.content.Intent.EXTRA_TEXT, answer)
                                            localContext.startActivity(
                                                android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        },
                                    ) {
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

        item(key = "streaming_assistant") {
            StreamingAssistantLeaf(streamingTextFlow, streamingText)
        }
        if (pendingApproval != null && runningWorkKey == null) {
            item(key = "approval_${pendingApproval.eventId}") {
                if (destructive) DangerAskCard(pendingApproval, dangerInfo, onOpenDanger)
                else ApproveCard(pendingApproval) { allowed -> onDecide(pendingApproval, allowed) }
            }
        }
        item(key = "native_slot_chat_stream") {
            NativeSlot(
                slot = NativeSlot.CHAT_STREAM,
                spec = JsonObject(emptyMap()),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (changes != null && changes.files.isNotEmpty() && finalAnswerId == null) {
            item(key = "changed_files") {
                ChangedFilesCard(summary = changes, onOpenDiff = onOpenChangeDiff)
            }
        }
        if (workflowRuns.isNotEmpty()) {
            item(key = "workflow_runs") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    workflowRuns.forEach { run -> WorkflowRunCard(run = run) }
                }
            }
        }
        if (pendingPlan != null) {
            item(key = "plan_review") { PlanReviewCard(pendingPlan, onOpenPlan) }
        }
        if (deliverables.isNotEmpty()) {
            item(key = "presented_files") {
                PresentedFilesRow(files = deliverables, onOpen = onOpenDeliverable)
            }
        }
    }
}

/** Листовой компонент стриминга ответа: рекомпозирует только сам себя при 16 мс снимках. */
@Composable
internal fun StreamingAssistantLeaf(
    flow: StateFlow<String>?,
    fallback: String,
) {
    val raw = if (flow != null) flow.collectAsState().value else fallback
    val stripped = remember(raw) { AgentMemory.strip(raw) }
    if (stripped.isNotBlank()) {
        AiAnswer(stripped)
    }
}
