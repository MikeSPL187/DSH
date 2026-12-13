package com.dsh.core.protocol

import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageRole
import com.dsh.core.model.RunState
import com.dsh.core.model.RunStatus
import com.dsh.core.model.SessionKey
import com.dsh.core.model.Tr
import com.dsh.core.model.WorkflowMemberInfo
import com.dsh.core.model.WorkflowPhaseInfo
import com.dsh.core.model.WorkflowRunInfo
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Поток `session/follow`, обработка durable-событий, пагинация истории и переподключение.
 * Выделено из [SessionsClient] для модульности (`< 700` строк на файл).
 */
internal fun SessionsClient.recordRawFrameImpl(hostId: String, sessionId: String, type: String, text: String) {
    val key = SessionKey(hostId, sessionId)
    val counter = rawFrameCounters.getOrCreate(key) { AtomicInteger(0) }
    val index = counter.incrementAndGet()
    val boundedText = if (text.length > SessionsClient.MAX_RAW_FRAME_BYTES) {
        text.take(SessionsClient.MAX_RAW_FRAME_BYTES) + "…(truncated)"
    } else {
        text
    }
    val frameBytes = boundedText.length.toLong() * 2L
    synchronized(rawFramesBudgetLock) {
        val queue = rawFrames.getOrCreate(key) { ConcurrentLinkedDeque() }
        queue.addLast(SessionRawFrame(index, type, boundedText, System.currentTimeMillis()))
        totalRawFrameBytes.addAndGet(frameBytes)
        while (queue.size > 500) {
            val evicted = queue.pollFirst() ?: break
            totalRawFrameBytes.addAndGet(-(evicted.text.length.toLong() * 2L))
        }
        // Глобальный байтовый бюджет диагностического кэша rawFrames: сначала вытесняем самые старые LRU-сессии (DSH-045, P2-4).
        if (totalRawFrameBytes.get() > SessionsClient.MAX_TOTAL_RAW_FRAME_BYTES) {
            for ((otherKey, otherQueue) in rawFrames.entriesSnapshot()) {
                if (otherKey == key) continue
                while (totalRawFrameBytes.get() > SessionsClient.MAX_TOTAL_RAW_FRAME_BYTES) {
                    val evicted = otherQueue.pollFirst() ?: break
                    totalRawFrameBytes.addAndGet(-(evicted.text.length.toLong() * 2L))
                }
                if (otherQueue.isEmpty()) rawFrames.remove(otherKey)
                if (totalRawFrameBytes.get() <= SessionsClient.MAX_TOTAL_RAW_FRAME_BYTES) break
            }
            while (totalRawFrameBytes.get() > SessionsClient.MAX_TOTAL_RAW_FRAME_BYTES && queue.size > 1) {
                val evicted = queue.pollFirst() ?: break
                totalRawFrameBytes.addAndGet(-(evicted.text.length.toLong() * 2L))
            }
        }
        if (totalRawFrameBytes.get() < 0L) totalRawFrameBytes.set(0L)
    }
}

internal fun SessionsClient.stopSessionFollowImpl(sessionId: String, hostId: String) {
    val key = SessionKey(hostId, sessionId)
    removeDesiredFollow(key)
    followReconnectJobs.remove(key)?.cancel()
    followHandles.remove(key)?.cancel()
    followRetries.remove(key)
    synchronized(rawFramesBudgetLock) {
        rawFrames.remove(key)?.let { removedQueue ->
            var freed = 0L
            while (true) {
                val f = removedQueue.pollFirst() ?: break
                freed += f.text.length.toLong() * 2L
            }
            if (freed > 0L) {
                val updated = totalRawFrameBytes.addAndGet(-freed)
                if (updated < 0L) totalRawFrameBytes.set(0L)
            }
        }
        rawFrameCounters.remove(key)
    }
}

internal fun SessionsClient.startSessionFollowImpl(sessionId: String, hostId: String) {
    val key = SessionKey(hostId, sessionId)
    val evicted = recordDesiredFollow(key)
    evicted.forEach { oldKey ->
        followReconnectJobs.remove(oldKey)?.cancel()
        followHandles.remove(oldKey)?.cancel()
        followRetries.remove(oldKey)
    }
    if (followHandles[key] != null) return
    followReconnectJobs.remove(key)?.cancel()

    val handleRef = AtomicReference<MuxStreamHandle?>(null)
    val closedBeforeRegister = AtomicBoolean(false)
    fun onTerminal() {
        closedBeforeRegister.set(true)
        handleRef.get()?.let { followHandles.remove(key, it) }
        scheduleFollowReconnectImpl(key)
    }
    val handle = conn.mux.openStream(
        hostId = hostId,
        endpoint = "session/follow",
        payload = buildJsonObject {
            put("args", buildJsonObject {
                put("request", buildJsonObject {
                    put("address", buildJsonObject {
                        put("kind", "session")
                        put("sessionId", sessionId)
                    })
                    put("assistantStream", true)
                })
            })
        },
        callbacks = MuxStreamCallbacks(
            onOpen = {
                followRetries.remove(key)
            },
            onItem = { valueEl ->
                val value = valueEl as? JsonObject ?: return@MuxStreamCallbacks
                val itemType = value.optString("type") ?: "item"
                // Не сериализуем каждый токен `assistant-stream` в строку диагностического буфера (AG-OPT-05).
                if (itemType != "assistant-stream") {
                    recordRawFrameImpl(hostId, sessionId, itemType, value.toString())
                }
                handleFollowValueImpl(sessionId, hostId, value)
            },
            onError = { _, _ -> onTerminal() },
            onEnd = { onTerminal() },
            onTransportClosed = { onTerminal() },
        ),
    )
    handleRef.set(handle)
    if (closedBeforeRegister.get()) {
        followHandles.remove(key, handle)
        return
    }
    val existing = followHandles.putIfAbsent(key, handle)
    if (existing != null) {
        handle.cancel()
    } else if (closedBeforeRegister.get()) {
        followHandles.remove(key, handle)
    }
}

internal fun SessionsClient.handleFollowValueImpl(sessionId: String, hostId: String, value: JsonObject) {
    when (value.optString("type")) {
        "snapshot" -> {
            val records = value["records"] as? JsonArray
            var minSeq = 0L
            val baselineText = StringBuilder()
            val baselineReasoning = StringBuilder()
            val active = (value["assistantStream"] as? JsonObject)?.get("activeAttempt") as? JsonObject
            val hasActiveAttempt = active != null
            (active?.get("stream") as? JsonArray)?.forEach { timed ->
                val chunk = (timed as? JsonObject)?.get("chunk") as? JsonObject ?: return@forEach
                val text = chunk.optString("text").orEmpty()
                when (chunk.optString("type")) {
                    "text-delta" -> baselineText.append(text)
                    "reasoning-delta" -> baselineReasoning.append(text)
                }
            }
            val batch = mutableListOf<ChatMessage>()
            records?.forEach { record ->
                val entry = record as? JsonObject ?: return@forEach
                if (entry.optString("type") != "event") return@forEach
                val event = entry["event"] as? JsonObject ?: return@forEach
                val seq = event.optLong("seq") ?: 0L
                if (seq > 0 && (minSeq == 0L || seq < minSeq)) minSeq = seq
                handleDurableEventImpl(sessionId, hostId, event, batchSink = batch)
            }
            if (batch.isNotEmpty()) {
                emitCritical(RemoteEvent.HistoryBatch(sessionId, batch))
            }
            if (hasActiveAttempt) {
                val attemptReqId = active?.optString("requestId") ?: active?.optString("clientRequestId")
                eventBus.tryEmit(RemoteEvent.ReasoningDelta(sessionId, baselineReasoning.toString(), baseline = true))
                eventBus.tryEmit(RemoteEvent.MessageDelta(sessionId, baselineText.toString(), baseline = true, requestId = attemptReqId))
            }
            val sessionKey = SessionKey(hostId, sessionId)
            val hasMore = value.optBoolean("hasMore") ?: false
            val cursor = value.optLong("cursor") ?: minSeq
            if (cursor > 0) historyCursors.put(sessionKey, cursor)
            historyHasMore.put(sessionKey, hasMore)
            emitCritical(RemoteEvent.SessionSnapshot(sessionId))
        }
        "event" -> {
            val event = value["event"] as? JsonObject ?: return
            handleDurableEventImpl(sessionId, hostId, event, batchSink = null)
        }
        "assistant-stream" -> {
            val frame = value["frame"] as? JsonObject ?: return
            if (frame.optString("type") != "chunk") return
            val chunk = frame["chunk"] as? JsonObject ?: return
            val text = chunk.optString("text")
            if (text.isNullOrEmpty()) return
            val streamReqId = frame.optString("requestId") ?: value.optString("requestId") ?: chunk.optString("requestId")
            when (chunk.optString("type")) {
                "text-delta" -> eventBus.tryEmit(RemoteEvent.MessageDelta(sessionId, text, requestId = streamReqId))
                "reasoning-delta" -> eventBus.tryEmit(RemoteEvent.ReasoningDelta(sessionId, text))
            }
        }
    }
}

internal fun SessionsClient.scheduleFollowReconnectImpl(key: SessionKey) {
    if (!isDesiredFollow(key)) return
    if (key.hostId != conn.currentActiveHostId()) return
    if (conn.stateMachine.state.value is ConnectionState.FatalAuth) return
    val attempt = followRetries.merge(key, 1, Int::plus) ?: 1
    if (attempt > FOLLOW_MAX_RETRIES) {
        followRetries.remove(key)
        return
    }
    val delayMs = followRetryDelayMs(attempt)
    val job = followScope.launch {
        delay(delayMs)
        followReconnectJobs.remove(key)
        if (followHandles[key] == null && baseUrl.isNotBlank() && isDesiredFollow(key) && key.hostId == conn.currentActiveHostId()) {
            runCatching { startSessionFollowImpl(key.sessionId, key.hostId) }
        }
    }
    followReconnectJobs.put(key, job)?.cancel()
}

private fun SessionsClient.emitDurableMessage(
    sessionId: String,
    hostId: String,
    seq: Long,
    messageId: String,
    role: MessageRole,
    content: String,
    at: Long = System.currentTimeMillis(),
    batchSink: MutableList<ChatMessage>? = null,
    blocks: List<MessageBlock> = emptyList(),
    retryMessageId: String? = null,
) {
    if (content.isBlank() && blocks.isEmpty()) return
    val message = ChatMessage(
        hostId = hostId,
        sessionId = sessionId,
        messageId = messageId,
        role = role,
        content = content,
        seq = seq,
        createdAt = at,
        retryMessageId = retryMessageId,
        blocks = blocks,
    )
    if (batchSink != null) {
        batchSink.add(message)
    } else {
        emitCritical(RemoteEvent.MessageDone(sessionId = sessionId, message = message))
    }
}

private fun SessionsClient.applyWorkflowEvent(
    hostId: String,
    sessionId: String,
    eventType: String,
    data: JsonObject,
) {
    val runId = data.optString("runId") ?: return
    val runs = workflowRuns.getOrCreate(SessionKey(hostId, sessionId)) { ConcurrentHashMap() }
    val current = runs[runId] ?: WorkflowRunInfo(runId = runId)

    fun updateMembers(transform: (MutableList<WorkflowPhaseInfo>) -> Unit): List<WorkflowPhaseInfo> {
        val phases = current.phases.map { phase ->
            WorkflowPhaseInfo(phase = phase.phase, members = phase.members.toMutableList())
        }.toMutableList()
        transform(phases)
        return phases
    }

    val next = when (eventType) {
        "tool-workflow/run-start" -> current.copy(
            name = data.optString("name") ?: current.name,
            status = "running",
        )
        "tool-workflow/agent-start" -> {
            val phase = data.optString("phase")
            val member = WorkflowMemberInfo(
                seq = data.optInt("seq") ?: 0,
                label = data.optString("label").orEmpty(),
                childId = data.optString("childId").orEmpty(),
                status = "running",
            )
            val phases = updateMembers { list ->
                val existing = list.firstOrNull { it.phase == phase }
                if (existing != null) {
                    list[list.indexOf(existing)] = existing.copy(members = existing.members + member)
                } else {
                    list += WorkflowPhaseInfo(phase = phase, members = listOf(member))
                }
            }
            current.copy(status = "running", phases = phases)
        }
        "tool-workflow/agent-end" -> {
            val seq = data.optInt("seq")
            val outcome = data.optString("outcome") ?: "completed"
            val phases = updateMembers { list ->
                list.forEachIndexed { index, phase ->
                    if (phase.members.any { it.seq == seq }) {
                        list[index] = phase.copy(
                            members = phase.members.map { member ->
                                if (member.seq == seq) member.copy(status = outcome) else member
                            },
                        )
                    }
                }
            }
            current.copy(phases = phases)
        }
        else -> current.copy(
            status = data.optString("stopReason").orEmpty().let { reason ->
                when (reason) {
                    "completed" -> "completed"
                    "cancelled" -> "cancelled"
                    "error" -> "failed"
                    else -> reason.ifBlank { "completed" }
                }
            },
        )
    }
    runs[runId] = next
    eventBus.tryEmit(RemoteEvent.WorkflowRunUpdated(sessionId, next))
}

internal fun SessionsClient.handleDurableEventImpl(
    sessionId: String,
    hostId: String,
    event: JsonObject,
    batchSink: MutableList<ChatMessage>?,
    isHistoryPage: Boolean = false,
) {
    val eventType = event.optString("type") ?: return
    val data = event["data"] as? JsonObject ?: return
    val seq = event.optLong("seq") ?: System.currentTimeMillis()
    val at = event.optLong("time") ?: System.currentTimeMillis()
    val sessionKey = SessionKey(hostId, sessionId)

    fun emitMsg(
        messageId: String,
        role: MessageRole,
        content: String,
        blocks: List<MessageBlock> = emptyList(),
        retryMessageId: String? = null,
    ) {
        emitDurableMessage(sessionId, hostId, seq, messageId, role, content, at, batchSink, blocks, retryMessageId)
    }

    val usageKey = sessionKey to "${data["turn"]}/${data["step"]}"
    fun reportUsage() {
        // Выбираем наибольший seq попытки <= текущего seq, чтобы догрузка старой истории не затирала свежие попытки (DSH-152).
        val attemptSeq = usageAttempts.get(usageKey)
            ?.filter { it <= seq }
            ?.maxOrNull() ?: 0L
        val report = JsonObject(data + ("_attempt" to JsonPrimitive(attemptSeq)))
        eventBus.tryEmit(RemoteEvent.UsageReported(sessionId, seq, event.optLong("time") ?: 0L, report))
    }

    when (eventType) {
        "llm/retry-started" -> {
            usageAttempts.getOrCreate(usageKey) { ConcurrentHashMap.newKeySet() }.add(seq)
        }
        "tool-workflow/run-start", "tool-workflow/agent-start",
        "tool-workflow/agent-end", "tool-workflow/run-end",
        -> applyWorkflowEvent(hostId, sessionId, eventType, data)

        "user/message" -> {
            val sourceKind = (data["source"] as? JsonObject)?.optString("kind")
            if (sourceKind != null && sourceKind != "user") return
            val message = data["message"] as? JsonObject
            val blocks = (message?.get("content") ?: data["content"]) as? JsonArray
            val body = blocks?.mapNotNull { part ->
                val obj = part as? JsonObject ?: return@mapNotNull null
                if (obj.optString("type") == "text") obj.optString("text") else null
            }?.joinToString("").orEmpty()
            val userMessageId = "user_$seq"
            val reqId = data.optString("requestId") ?: message?.optString("requestId") ?: event.optString("requestId")
            val userBlocks = if (body.isNotBlank()) listOf(MessageBlock.Text(body)) else emptyList()
            emitMsg(userMessageId, MessageRole.USER, body, userBlocks, retryMessageId = reqId)
            val imageRefs = blocks?.mapNotNull { part ->
                val obj = part as? JsonObject ?: return@mapNotNull null
                if (obj.optString("type") != "image") return@mapNotNull null
                val attachment = obj["attachment"] as? JsonObject
                val id = attachment?.optString("attachmentId") ?: return@mapNotNull null
                AttachmentImageRef(
                    attachmentId = id,
                    mediaType = attachment.optString("mediaType").orEmpty(),
                    width = attachment.optInt("width") ?: 0,
                    height = attachment.optInt("height") ?: 0,
                    name = attachment.optString("name"),
                )
            }.orEmpty()
            if (imageRefs.isNotEmpty()) {
                eventBus.tryEmit(RemoteEvent.UserImages(sessionId, userMessageId, imageRefs))
            }
        }

        "deliverables/presented" -> {
            val files = (data["files"] as? JsonArray)?.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val path = obj.optString("path") ?: return@mapNotNull null
                PresentedFileInfo(path = path, description = obj.optString("description"))
            } ?: emptyList()
            if (files.isNotEmpty()) {
                eventBus.tryEmit(RemoteEvent.DeliverablesPresented(sessionId, files))
            }
        }

        "workspace/changes" -> {
            if (isHistoryPage) return
            val turn = data.optInt("turn") ?: return
            eventBus.tryEmit(RemoteEvent.ChangesAnnounced(sessionId, seq, turn))
        }

        "turn/start" -> {
            if (isHistoryPage) return
            val reqId = data.optString("requestId") ?: event.optString("requestId")
            emitCritical(RemoteEvent.SessionRunning(sessionId, true, seq, event.optLong("time") ?: 0L, reqId))
        }

        "turn/end" -> {
            val reqId = data.optString("requestId") ?: event.optString("requestId")
            val reason = data["reason"] as? JsonObject
            val error = reason?.get("error") as? JsonObject
            val message = error?.optString("message")
            val code = error?.optString("code")
            val kind = reason?.optString("kind")
            if (!isHistoryPage) {
                emitCritical(RemoteEvent.SessionRunning(sessionId, false, seq, event.optLong("time") ?: 0L, reqId))
                val status = when {
                    error != null || kind in setOf("error", "blocked", "max-tokens") -> RunStatus.FAILED
                    kind == "interrupted" -> RunStatus.INTERRUPTED
                    kind in setOf("cancelled", "canceled", "aborted", "forked") -> RunStatus.CANCELLED
                    kind == "completed" -> RunStatus.SUCCEEDED
                    else -> RunStatus.FAILED
                }
                emitCritical(
                    RemoteEvent.TurnCompleted(
                        sessionId,
                        RunState(status, seq, event.optLong("time") ?: 0L, code, message?.let { friendlyRunError(code, it) }),
                        reqId,
                        fromSnapshot = batchSink != null,
                    ),
                )
            }
            if (!message.isNullOrBlank()) {
                val full = "⚠️ ${friendlyRunError(code, message)}"
                emitMsg("error_turn_$seq", MessageRole.ASSISTANT, full, listOf(MessageBlock.Text(full)))
            }
        }

        "assistant/attempt" -> reportUsage()

        "assistant/message" -> {
            reportUsage()
            val message = data["message"] as? JsonObject ?: return
            val blocks = message["content"] as? JsonArray
            val reasoning = blocks?.mapNotNull { part ->
                val obj = part as? JsonObject ?: return@mapNotNull null
                if (obj.optString("type") == "reasoning") obj.optString("text") else null
            }?.joinToString("").orEmpty()
            val answer = blocks?.mapNotNull { part ->
                val obj = part as? JsonObject ?: return@mapNotNull null
                if (obj.optString("type") == "text") obj.optString("text") else null
            }?.joinToString("").orEmpty()
            val typedBlocks = buildList {
                if (reasoning.isNotBlank()) add(MessageBlock.Thinking(reasoning))
                if (answer.isNotBlank()) add(MessageBlock.Text(answer))
            }
            val assistantId = message.optString("id") ?: "assistant_$seq"
            emitMsg(assistantId, MessageRole.ASSISTANT, answer, typedBlocks)
        }

        "tool/call" -> {
            val callId = data.optString("callId") ?: data.optString("callID") ?: return
            val name = data.optString("name") ?: "tool"
            val args = data.optString("arguments") ?: data["arguments"]?.takeIf { it !is JsonNull }?.toString() ?: ""
            toolMetaCache.put(sessionKey to callId, ToolCallMeta(name = name, args = args))
            emitMsg(
                "tool_$callId",
                MessageRole.TOOL,
                "",
                listOf(MessageBlock.ToolCall(callId = callId, name = name, arguments = args, status = "running")),
            )
        }

        "tool/result" -> {
            val message = data["message"] as? JsonObject
            val callId = message?.optString("toolCallId") ?: data.optString("callId") ?: return
            val meta = toolMetaCache.remove(sessionKey to callId)
            val name = meta?.name ?: "tool"
            val blocks = message?.get("content") as? JsonArray
            val body = blocks?.mapNotNull { part ->
                val obj = part as? JsonObject ?: return@mapNotNull null
                if (obj.optString("type") == "text") obj.optString("text") else null
            }?.joinToString("\n").orEmpty()
            val failed = (data["error"] != null && data["error"] !is JsonNull) ||
                (message?.optBoolean("isError") == true)
            val failureDetail = body + " " + data["error"].toString()
            val unavailableSandbox = failureDetail.contains("no read-only sandbox backend", true) ||
                failureDetail.contains("read-only-unavailable", true)
            val consentDenied = failureDetail.contains("[android-consent-required]")
            if (!isHistoryPage && failed && (unavailableSandbox || consentDenied)) {
                emitCritical(
                    RemoteEvent.TurnCompleted(
                        sessionId,
                        RunState(
                            RunStatus.FAILED,
                            seq,
                            event.optLong("time") ?: 0L,
                            if (unavailableSandbox) "sandbox/read-only-unavailable" else "approval/required",
                            if (unavailableSandbox) Tr.t("This Host cannot safely run a read-only shell command.", "Этот Host не поддерживает безопасный запуск shell в режиме только чтения.")
                            else Tr.t("The command requires your approval. The run was stopped.", "Команда требует вашего подтверждения. Запуск остановлен."),
                        ),
                        fromSnapshot = batchSink != null,
                    ),
                )
            }
            emitMsg(
                "tool_$callId",
                MessageRole.TOOL,
                "",
                listOf(
                    MessageBlock.ToolResult(
                        callId = callId,
                        name = name,
                        output = body,
                        isError = failed,
                        arguments = meta?.args.orEmpty(),
                        status = if (failed) "error" else "ok",
                    ),
                ),
            )
        }
    }
}

private data class HistoryPage(
    val records: List<JsonObject>,
    val hasMore: Boolean,
    val minSeq: Long,
)

internal suspend fun SessionsClient.loadOlderHistoryImpl(
    hostId: String,
    sessionId: String,
    persistBatch: (suspend (List<ChatMessage>) -> Unit)? = null,
): RemoteResult<Boolean> {
    val key = SessionKey(hostId, sessionId)
    if (historyHasMore.get(key) != true) return RemoteResult.Success(false)
    val through = historyCursors.get(key) ?: return RemoteResult.Success(false)
    val page = fetchSessionPage(sessionId, through, through)
        ?: return RemoteResult.Failure("dsh/session/page-failed", "Failed to fetch older history page")
    if (page.records.isEmpty()) {
        historyHasMore.put(key, false)
        return RemoteResult.Success(false)
    }
    val batch = mutableListOf<ChatMessage>()
    // Разбираем исторические события по возрастанию seq с isHistoryPage = true,
    // чтобы не публиковать live-события SessionRunning/TurnCompleted/ChangesAnnounced (DSH-044, DSH-056, DSH-152).
    val sortedEvents = page.records.mapNotNull { entry ->
        if (entry.optString("type") != "event") null
        else entry["event"] as? JsonObject
    }.sortedBy { it.optLong("seq") ?: 0L }
    sortedEvents.forEach { event ->
        handleDurableEventImpl(sessionId, hostId, event, batchSink = batch, isHistoryPage = true)
    }
    if (batch.isNotEmpty()) {
        if (persistBatch != null) {
            // Сдвигаем historyCursors строго ПОСЛЕ успешной фиксации пакета в Room (DSH-043, DSH-048).
            runSuspendCatching { persistBatch(batch) }.onFailure { err ->
                return RemoteResult.Failure("dsh/session/page-persist-failed", err.message ?: "Failed to persist history page")
            }
        } else {
            emitCritical(RemoteEvent.HistoryBatch(sessionId, batch))
        }
    }
    if (page.minSeq > 1L) historyCursors.put(key, page.minSeq)
    val more = page.hasMore && page.minSeq > 1L
    historyHasMore.put(key, more)
    return RemoteResult.Success(more)
}

private suspend fun SessionsClient.fetchSessionPage(
    sessionId: String,
    throughSeq: Long,
    beforeSeq: Long,
): HistoryPage? = withContext(Dispatchers.IO) {
    val payload = buildJsonObject {
        put("type", "client-request")
        put("rpcId", UUID.randomUUID().toString())
        put("method", "session/page")
        put("payload", buildJsonObject {
            put("args", buildJsonObject {
                put("request", buildJsonObject {
                    put("address", buildJsonObject {
                        put("kind", "session")
                        put("sessionId", sessionId)
                    })
                    put("throughSeq", throughSeq)
                    put("beforeSeq", beforeSeq)
                    put("maxMessages", 60)
                })
            })
        })
    }.toString()
    val url = HostUrls.apiUrl(baseUrl, "session", "page") ?: return@withContext null
    val buildRequest = {
        Request.Builder()
            .url(url)
            .post(payload.toRequestBody(mediaTypeJson))
            .build()
    }
    runSuspendCatching {
        conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
            if (!response.isSuccessful) return@use null
            val result = conn.confirmedResult(response.body?.string().orEmpty()) ?: return@use null
            val value = result["value"] as? JsonObject ?: return@use null
            val records = (value["records"] as? JsonArray)
                ?.mapNotNull { it as? JsonObject }
                ?: emptyList()
            val hasMore = value.optBoolean("hasMore") ?: false
            val minSeq = records.mapNotNull { record ->
                (record["event"] as? JsonObject)?.optLong("seq")
            }.minOrNull() ?: 0L
            HistoryPage(records, hasMore, minSeq)
        }
    }.getOrNull()
}
