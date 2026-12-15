package com.dsh.feature.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import com.dsh.core.data.AgentMemory
import com.dsh.core.data.MemoryState
import com.dsh.core.data.MemoryProposal
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.model.resolvedBlocks
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.ChangesDiffInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

internal fun extractMemoryProposals(messages: List<ChatMessage>): Map<String, List<MemoryProposal>> =
    messages.filter { it.role == MessageRole.ASSISTANT && it.visibleText().contains("<dsh-memory") }
        .associate { m -> hostMessageIdOf(m.messageId) to AgentMemory.proposals(m.visibleText()) }
        .filterValues { it.isNotEmpty() }

internal fun stripMemoryTagsFromMessages(messages: List<ChatMessage>): List<ChatMessage> =
    messages.map { m ->
        if (m.role == MessageRole.ASSISTANT && m.visibleText().contains("<dsh-mem")) {
            val strippedBlocks = m.resolvedBlocks().map { block ->
                if (block is MessageBlock.Text) block.copy(text = AgentMemory.strip(block.text)) else block
            }
            m.copy(content = MessageBlocksCodec.visibleText(strippedBlocks), blocks = strippedBlocks)
        } else {
            m
        }
    }

@Composable
internal fun AutoSaveMemoryProposalsEffect(
    messages: List<ChatMessage>,
    memProposals: Map<String, List<MemoryProposal>>,
    memory: MemoryState,
    memProject: String?,
) {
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
}

@Composable
internal fun rememberChatNetState(
    online: Boolean?,
    hostDenied: Boolean,
): Pair<NetState?, () -> Unit> {
    val isOnline = online ?: rememberOnline()
    var net by remember { mutableStateOf<NetState?>(if (isOnline) null else NetState.Offline) }
    var netCheck by remember { mutableIntStateOf(0) }
    LaunchedEffect(isOnline, netCheck, hostDenied) {
        when {
            hostDenied && isOnline -> net = NetState.HostDenied
            !isOnline && netCheck > 0 -> { net = NetState.Checking; delay(900); net = NetState.Offline }
            !isOnline -> net = NetState.Offline
            net != null -> { net = NetState.Back; delay(1600); net = null }
        }
    }
    return net to { netCheck++ }
}

@Composable
internal fun TrackScrollStickyAndDockEffect(
    listState: LazyListState,
    onDockCompactChange: (Boolean) -> Unit,
    onStickyToBottom: () -> Unit,
) {
    var lastScroll by remember { mutableIntStateOf(0) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex * 10_000 + listState.firstVisibleItemScrollOffset to listState.canScrollForward }
            .collect { (y, more) ->
                if (!more) {
                    onDockCompactChange(false)
                    onStickyToBottom()
                } else if (y > lastScroll + 12) {
                    onDockCompactChange(true)
                } else if (y < lastScroll - 12) {
                    onDockCompactChange(false)
                }
                lastScroll = y
            }
    }
}

@Composable
internal fun ChatThreadAutoScrollEffects(
    listState: LazyListState,
    chatRowsSize: Int,
    isThinking: Boolean,
    approvalEventId: String?,
    stickyToBottom: Boolean,
    streamingTextFlow: StateFlow<String>?,
    bottomInset: Int,
    composerTop: Int,
) {
    LaunchedEffect(chatRowsSize, isThinking, approvalEventId, stickyToBottom) {
        if (stickyToBottom && chatRowsSize > 0) {
            val lastIdx = listState.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1
            listState.requestScrollToItem(lastIdx, Int.MAX_VALUE / 2)
        }
    }
    LaunchedEffect(stickyToBottom, streamingTextFlow) {
        val flow = streamingTextFlow ?: return@LaunchedEffect
        if (!stickyToBottom) return@LaunchedEffect
        // Коалесинг автоскролла не чаще 1 раза за кадр (withFrameNanos + collectLatest, OPT-14).
        flow.collectLatest { chunk ->
            if (stickyToBottom && chunk.isNotEmpty()) {
                withFrameNanos { }
                val total = listState.layoutInfo.totalItemsCount
                if (stickyToBottom && total > 0) {
                    listState.requestScrollToItem(total - 1, Int.MAX_VALUE / 2)
                }
            }
        }
    }
    LaunchedEffect(bottomInset, composerTop) {
        if (stickyToBottom && chatRowsSize > 0 && !listState.isScrollInProgress) {
            val total = listState.layoutInfo.totalItemsCount
            if (total > 0) listState.requestScrollToItem(total - 1, Int.MAX_VALUE / 2)
        }
    }
}

internal fun findRowIndexForMessage(rows: List<ChatRow>, messageId: String): Int? {
    val normalizedTarget = hostMessageIdOf(messageId)
    rows.forEachIndexed { idx, row ->
        when (row) {
            is ChatRow.Single -> {
                if (row.message.messageId == messageId || hostMessageIdOf(row.message.messageId) == normalizedTarget) {
                    return idx
                }
            }
            is ChatRow.Work -> {
                if (row.key == messageId || row.items.any { it.messageId == messageId || hostMessageIdOf(it.messageId) == normalizedTarget }) {
                    return idx
                }
            }
        }
    }
    return null
}

@Stable
internal class ChatSheetHolder(
    initialSheet: String?,
    messages: List<ChatMessage>,
) {
    var rememberText by mutableStateOf(if (initialSheet == "remember") messages.firstOrNull { it.role == MessageRole.USER }?.visibleText() else null)
    var commandSheetOpen by mutableStateOf(initialSheet == "plus")
    var subagentsOpen by mutableStateOf(initialSheet == "subagents")
    var contextOpen by mutableStateOf(initialSheet == "context")
    var trajectoryOpen by mutableStateOf(false)
    var actionMessage by mutableStateOf(
        if (initialSheet == "msg") messages.firstOrNull { it.role == MessageRole.USER }
        else if (initialSheet == "msg-ai") messages.firstOrNull { it.role == MessageRole.ASSISTANT }
        else null,
    )
    var selectTextMessage by mutableStateOf(
        if (initialSheet == "select") messages.firstOrNull { it.role == MessageRole.ASSISTANT } else null,
    )
    var selectText by mutableStateOf(if (initialSheet == "select") messages.firstOrNull { it.role == MessageRole.ASSISTANT }?.visibleText() else null)
    var variantFor by mutableStateOf(if (initialSheet == "variant") messages.firstOrNull { it.role == MessageRole.USER } else null)
    var variantsOpen by mutableStateOf(initialSheet == "variants")
    var shareOpen by mutableStateOf(initialSheet == "share")
    var rewindMessage by mutableStateOf(if (initialSheet == "rewind") messages.firstOrNull { it.role == MessageRole.USER } else null)
    var toolDetail by mutableStateOf<ToolDetailData?>(null)
    var changeDiffIndex by mutableStateOf<Int?>(null)
    var changeDiff by mutableStateOf<ChangesDiffInfo?>(null)
    var changeDiffLoading by mutableStateOf(false)
    var permissionMenuOpen by mutableStateOf(initialSheet == "permission")
    var modelMenuOpen by mutableStateOf(initialSheet == "model")
    var agentPresetMenuOpen by mutableStateOf(false)
    var pendingConfirm by mutableStateOf<PermissionPreset?>(null)
    var pendingRunningSend by mutableStateOf(
        if (initialSheet == "queue-steer") {
            messages.firstOrNull { it.role == MessageRole.USER }?.visibleText()?.ifBlank { null }
                ?: "Покажи результат на телефоне"
        } else null,
    )
    var modeSheetOpen by mutableStateOf(initialSheet == "mode")
    var wave6Sheet by mutableStateOf<ChatWave6SheetTarget?>(null)
    var markupRequest by mutableStateOf<ChatWave6MarkupRequest?>(null)

    fun closeAll() {
        actionMessage = null; selectText = null; selectTextMessage = null; rememberText = null; rewindMessage = null
        shareOpen = false; variantFor = null; variantsOpen = false; trajectoryOpen = false
        pendingConfirm = null; pendingRunningSend = null; modeSheetOpen = false; modelMenuOpen = false; permissionMenuOpen = false
        agentPresetMenuOpen = false; toolDetail = null; changeDiffIndex = null
        commandSheetOpen = false; subagentsOpen = false; contextOpen = false; wave6Sheet = null
    }
}

@Composable
internal fun DangerInspectEffect(
    pendingApproval: ChatApproval?,
    onInfo: (DangerInfo?) -> Unit,
    onOpen: (Boolean) -> Unit,
) {
    LaunchedEffect(pendingApproval?.eventId) {
        onInfo(null)
        val a = pendingApproval ?: run { onOpen(false); return@LaunchedEffect }
        if (a.tier != ApprovalTier.DESTRUCTIVE) return@LaunchedEffect
        a.inspect?.let { inspect ->
            onInfo(runSuspendCatching { inspect(deletionTargets(a.toolName, a.args)) }.getOrNull())
        }
        delay(700)
        onOpen(true)
    }
}

@Composable
internal fun SearchMatchScrollEffect(
    listState: LazyListState,
    chatRows: List<ChatRow>,
    searchOpen: Boolean,
    searchMatches: List<String>,
    searchMatchIdx: Int,
    onDisableSticky: () -> Unit,
) {
    LaunchedEffect(searchMatches, searchMatchIdx, searchOpen) {
        if (!searchOpen || searchMatches.isEmpty()) return@LaunchedEffect
        val targetId = searchMatches[searchMatchIdx.coerceIn(0, searchMatches.lastIndex)]
        val rowIdx = findRowIndexForMessage(chatRows, targetId) ?: return@LaunchedEffect
        onDisableSticky()
        listState.animateScrollToItem(rowIdx)
    }
}

@Composable
internal fun PendingMessageScrollEffect(
    listState: LazyListState,
    chatRows: List<ChatRow>,
    targetMessageId: String?,
    onDisableSticky: () -> Unit,
    onConsumed: () -> Unit,
) {
    LaunchedEffect(targetMessageId, chatRows) {
        val target = targetMessageId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val rowIdx = findRowIndexForMessage(chatRows, target) ?: return@LaunchedEffect
        onDisableSticky()
        listState.animateScrollToItem(rowIdx)
        onConsumed()
    }
}

internal fun insertTextAtSelection(
    current: androidx.compose.ui.text.input.TextFieldValue,
    snippet: String,
): androidx.compose.ui.text.input.TextFieldValue {
    val text = current.text
    val start = current.selection.min.coerceIn(0, text.length)
    val end = current.selection.max.coerceIn(start, text.length)
    val before = text.substring(0, start)
    val after = text.substring(end)
    val needLeadingSpace = before.isNotEmpty() && !before.last().isWhitespace() && snippet.isNotEmpty() && !snippet.first().isWhitespace()
    val piece = (if (needLeadingSpace) " " else "") + snippet
    return androidx.compose.ui.text.input.TextFieldValue(
        before + piece + after,
        androidx.compose.ui.text.TextRange(before.length + piece.length),
    )
}
