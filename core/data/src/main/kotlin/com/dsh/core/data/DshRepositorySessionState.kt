package com.dsh.core.data

import com.dsh.core.model.ChatMessage
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.GoalInfo
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.QueuedMessageInfo
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.TodoEntryInfo
import com.dsh.core.model.WorkflowRunInfo
import com.dsh.core.model.resolvedBlocks
import com.dsh.core.protocol.AttachmentImageRef
import com.dsh.core.protocol.ChangesSummaryInfo
import com.dsh.core.protocol.PresentedFileInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Посессионное временное состояние, host-изолированные наборы сессий и синхронизация истории Room.
 * Выделено из [DshRepository] для соблюдения модульности (`< 700` строк на файл).
 */
internal class SessionTransientState {
    val streamText = StringBuilder()
    val streamReasoning = StringBuilder()
    var todos: List<TodoEntryInfo> = emptyList()
    var goal: GoalInfo? = null
    var subagents: List<com.dsh.core.model.SubagentInfo> = emptyList()
    var queuedMessages: List<QueuedMessageInfo> = emptyList()
    var changesSeq: Long = 0L
    var changes: ChangesSummaryInfo? = null
    var deliverables: List<PresentedFileInfo> = emptyList()
    var workflowRuns: List<WorkflowRunInfo> = emptyList()
    var messageImages: Map<String, List<AttachmentImageRef>> = emptyMap()
    var messageFeedback: Map<String, MessageFeedbackInfo> = emptyMap()
}

// ── Host-изолированные обновления множеств сессий (DSH-041) ───────────────────

internal fun DshRepository.setHostLiveSessionsImpl(hostId: String, ids: Set<String>) {
    _liveSessionsByHostFlow.update { it + (hostId to ids) }
    if (activeSubscribedHostId == null || activeSubscribedHostId == hostId) {
        liveSessionIdsFlow.value = ids
    }
}

internal fun DshRepository.addHostLiveSessionImpl(hostId: String, sessionId: String) {
    _liveSessionsByHostFlow.update { all -> all + (hostId to (all[hostId].orEmpty() + sessionId)) }
    if (activeSubscribedHostId == null || activeSubscribedHostId == hostId) {
        liveSessionIdsFlow.update { it + sessionId }
    }
}

internal fun DshRepository.setHostRunningSessionsImpl(hostId: String, ids: Set<String>) {
    _runningSessionsByHostFlow.update { it + (hostId to ids) }
    if (activeSubscribedHostId == null || activeSubscribedHostId == hostId) {
        runningSessionIdsFlow.value = ids
    }
}

internal fun DshRepository.addHostRunningSessionImpl(hostId: String, sessionId: String) {
    _runningSessionsByHostFlow.update { all -> all + (hostId to (all[hostId].orEmpty() + sessionId)) }
    if (activeSubscribedHostId == null || activeSubscribedHostId == hostId) {
        runningSessionIdsFlow.update { it + sessionId }
    }
}

internal fun DshRepository.removeHostRunningSessionImpl(hostId: String, sessionId: String) {
    _runningSessionsByHostFlow.update { all -> all + (hostId to (all[hostId].orEmpty() - sessionId)) }
    if (activeSubscribedHostId == null || activeSubscribedHostId == hostId) {
        runningSessionIdsFlow.update { it - sessionId }
    }
}

internal fun DshRepository.addHostUnreadSessionImpl(hostId: String, sessionId: String) {
    _unreadSessionsByHostFlow.update { all -> all + (hostId to (all[hostId].orEmpty() + sessionId)) }
    if (activeSubscribedHostId == null || activeSubscribedHostId == hostId) {
        unreadSessionIdsFlow.update { it + sessionId }
    }
}

internal fun DshRepository.removeHostUnreadSessionImpl(hostId: String?, sessionId: String) {
    if (hostId != null) {
        _unreadSessionsByHostFlow.update { all -> all + (hostId to (all[hostId].orEmpty() - sessionId)) }
        if (activeSubscribedHostId == null || activeSubscribedHostId == hostId) {
            unreadSessionIdsFlow.update { it - sessionId }
        }
    } else {
        _unreadSessionsByHostFlow.update { all -> all.mapValues { (_, ids) -> ids - sessionId } }
        unreadSessionIdsFlow.update { it - sessionId }
    }
}

/** Синхронная запись пакета исторических сообщений в Room + FTS (DSH-043, DSH-048). */
internal suspend fun DshRepository.persistHistoryBatchImpl(hostId: String, messages: List<ChatMessage>) {
    val matching = messages.filter { it.hostId == hostId }
    if (matching.isEmpty()) return
    val entities = matching.map { message ->
        recordToolArgs(message)
        message.retryMessageId?.takeIf { it.isNotBlank() }?.let { reqId ->
            messageRequestIds.put(Triple(message.hostId, message.sessionId, message.messageId), reqId)
        }
        message.toEntity()
    }
    dao.insertHistoryBatch(entities)
    indexFtsBestEffort(dao, entities)
}

/** Удалить из локального Room не-Direct сессии, которых больше нет в снимке Host (DSH-046). */
internal suspend fun DshRepository.pruneRemovedHostSessionsImpl(hostId: String, liveSessions: List<SessionInfo>) {
    if (hostId == DIRECT_HOST_ID || hostId == INCOGNITO_HOST_ID) return
    val liveIds = liveSessions.mapTo(HashSet()) { it.sessionId }
    val archivedFromTree = workspaceTree.takeIf { workspaceTreeHost == hostId }?.archivedSessionIds
    val cached = dao.getSessionsForHost(hostId).first()
    for (row in cached) {
        if (row.sessionId in liveIds) continue
        // Архивные сессии не возвращаются в session/list: сохраняем их, если они известны как архивные.
        val isKnownArchived = if (archivedFromTree != null) {
            row.sessionId in archivedFromTree
        } else {
            row.archived == 1
        }
        if (!isKnownArchived) {
            dao.deleteSessionCascade(hostId, row.sessionId)
            client.unfollowSession(hostId, row.sessionId)
        }
    }
}

/** Очистка служебных вставок, дедупликация эхо-пар и маппинг [MessageEntity] -> [ChatMessage]. */
internal fun DshRepository.cleanAndMapMessagesImpl(entities: List<MessageEntity>): List<ChatMessage> {
    val cleaned = entities.filterNot { entity ->
        entity.role == "USER" &&
            isInjectedContextMessage(MessageBlocksCodec.visibleTextFromRaw(entity.contentJson, MessageRole.USER))
    }
    var previous: MessageEntity? = null
    val seenRequestIds = mutableSetOf<String>()
    return cleaned.filter { entity ->
        val prev = previous
        val reqId = messageRequestIds.get(Triple(entity.hostId, entity.sessionId, entity.messageId))
        if (entity.role == "USER" && reqId != null && !seenRequestIds.add(reqId)) {
            return@filter false
        }
        if (entity.role == "USER" && prev != null && prev.role == "USER") {
            val prevReqId = messageRequestIds.get(Triple(prev.hostId, prev.sessionId, prev.messageId))
            val sameRequest = (reqId != null && (reqId == prev.messageId || reqId == prevReqId)) ||
                (prevReqId != null && prevReqId == entity.messageId)
            if (sameRequest) {
                return@filter false
            }
        }
        previous = entity
        prev == null || !isLegacyEchoPair(prev, entity)
    }.map { entity ->
        val reqId = messageRequestIds.get(Triple(entity.hostId, entity.sessionId, entity.messageId))
        entity.toChatMessage(reqId)
    }
}

internal fun DshRepository.recordToolArgsImpl(message: ChatMessage) {
    if (message.role != MessageRole.TOOL) return
    val sessionKey = SessionKey(message.hostId, message.sessionId)
    val wildcardKey = SessionKey(message.hostId, "*")
    for (block in message.resolvedBlocks()) {
        when (block) {
            is MessageBlock.ToolCall -> if (block.callId.isNotBlank() && block.arguments.isNotBlank()) {
                recentToolArgs.put(sessionKey to block.callId, block.arguments)
                recentToolArgs.put(wildcardKey to block.callId, block.arguments)
            }
            is MessageBlock.ToolResult -> if (block.callId.isNotBlank() && block.arguments.isNotBlank()) {
                recentToolArgs.put(sessionKey to block.callId, block.arguments)
                recentToolArgs.put(wildcardKey to block.callId, block.arguments)
            }
            else -> Unit
        }
    }
}
