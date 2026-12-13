package com.dsh

import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole

/** Combine Host history with the journal without moving a recovered reply before its user message (`OPT-16`). */
internal fun mergeChatMessages(repoMessages: List<ChatMessage>, requests: List<SavedPrompt>): List<ChatMessage> {
    if (requests.isEmpty()) {
        // O(1) fast-path: если сообщения уже монотонны по createdAt, не копируем и не сортируем.
        var monotonic = true
        for (i in 1 until repoMessages.size) {
            if (repoMessages[i].createdAt < repoMessages[i - 1].createdAt) {
                monotonic = false
                break
            }
        }
        return if (monotonic) repoMessages else repoMessages.sortedBy { it.createdAt }
    }
    val echoed = HashMap<String, ChatMessage>(requests.size * 2)
    val requestsById = HashMap<String, SavedPrompt>(requests.size * 2)
    for (req in requests) {
        if (req.id.isNotBlank()) requestsById.putIfAbsent(req.id, req)
    }
    // Первый проход: O(1) точное связывание по requestId (`messageId` / `retryMessageId`),
    // чтобы одинаковые подряд отправленные сообщения не перепутались.
    val matchedByMessageIndex = HashMap<Int, SavedPrompt>(requests.size * 2)
    repoMessages.forEachIndexed { idx, message ->
        if (message.role != MessageRole.USER) return@forEachIndexed
        val candidate = message.retryMessageId?.let { requestsById[it] }
            ?: requestsById[message.messageId]
        if (candidate != null && candidate.id !in echoed) {
            echoed[candidate.id] = message
            matchedByMessageIndex[idx] = candidate
        }
    }
    // Второй проход: fallback по содержимому и окну времени для Host-сообщений без requestId.
    val history = repoMessages.mapIndexed { idx, message ->
        val request = matchedByMessageIndex[idx] ?: if (message.role == MessageRole.USER && echoed.size < requests.size) {
            requests.firstOrNull {
                it.id !in echoed &&
                    (message.content == it.prompt || message.content == it.text) &&
                    kotlin.math.abs(message.createdAt - it.createdAt) < 60_000
            }?.also { echoed[it.id] = message }
        } else null
        if (request != null) {
            message.copy(failed = request.status !in ChatRunJournal.ACTIVE, failureReason = request.error, retryMessageId = request.id)
        } else message
    }
    val pending = requests.filter { it.id !in echoed }.map { request ->
        ChatMessage(request.hostId, request.sessionId ?: PENDING_SESSION, request.id, MessageRole.USER, request.text,
            createdAt = request.createdAt, failed = request.status !in ChatRunJournal.ACTIVE, failureReason = request.error)
    }
    val partial = requests.filter { it.status !in ChatRunJournal.ACTIVE && it.partial.isNotBlank() }.map { request ->
        // Host acceptance happens after enqueue/session creation, sometimes seconds later.
        val afterUser = maxOf(request.createdAt, echoed[request.id]?.createdAt ?: request.createdAt)
        ChatMessage(request.hostId, request.sessionId ?: PENDING_SESSION, "partial_${request.id}", MessageRole.ASSISTANT,
            request.partial, createdAt = afterUser + 1)
    }
    return (history + pending + partial).sortedBy { it.createdAt }
}
