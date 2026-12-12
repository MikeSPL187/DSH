package com.dsh.core.protocol

import com.dsh.core.model.BoundedLruCache
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ComposerStats
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageRole
import com.dsh.core.model.RunState
import com.dsh.core.model.RunStatus
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.SessionKey
import com.dsh.core.model.Tr
import com.dsh.core.model.WorkflowMemberInfo
import com.dsh.core.model.WorkflowPhaseInfo
import com.dsh.core.model.WorkflowRunInfo
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicInteger

/** Имя пресета прав Host: `read-only`, `workspace-write`, `danger-full-access`, `auto`. */
private val PERMISSION_PRESET_NAME = Regex("[a-z0-9][a-z0-9_-]{0,63}")

/** Метаданные вызова инструмента, сопоставляемые с `tool/result` строго в пределах `(hostId, sessionId, callId)`. */
internal data class ToolCallMeta(
    val name: String,
    val args: String,
)

/** Сессии: список, создание, модель и доступ, отправка, поток follow с историей, поиск. */
internal class SessionsClient(private val conn: HostConnection) : SessionsApi {
    private val baseUrl get() = conn.baseUrl
    private val json get() = conn.json
    private val mediaTypeJson get() = conn.mediaTypeJson
    private fun extractRpcError(body: String) = conn.extractRpcError(body)

    private val followScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val followHandles = ConcurrentHashMap<SessionKey, MuxStreamHandle>()
    private val followRetries = ConcurrentHashMap<SessionKey, Int>()
    private val followReconnectJobs = ConcurrentHashMap<SessionKey, Job>()
    private val desiredFollows = ConcurrentHashMap.newKeySet<SessionKey>()

    private val workflowRuns = BoundedLruCache<SessionKey, ConcurrentHashMap<String, WorkflowRunInfo>>(maxSize = MAX_CACHED_SESSIONS)
    private val rawFrames = BoundedLruCache<SessionKey, ConcurrentLinkedDeque<SessionRawFrame>>(maxSize = MAX_CACHED_SESSIONS)
    private val rawFrameCounters = BoundedLruCache<SessionKey, AtomicInteger>(maxSize = MAX_CACHED_SESSIONS)

    private val eventBus = MutableSharedFlow<RemoteEvent>(extraBufferCapacity = 512)
    private val criticalOverflow = Channel<RemoteEvent>(Channel.UNLIMITED)
    private val pendingCritical = AtomicInteger(0)
    private val criticalEmitLock = Any()

    private val historyCursors = BoundedLruCache<SessionKey, Long>(maxSize = MAX_CACHED_SESSIONS)
    private val historyHasMore = BoundedLruCache<SessionKey, Boolean>(maxSize = MAX_CACHED_SESSIONS)
    private val usageAttempts = BoundedLruCache<Pair<SessionKey, String>, Long>(maxSize = MAX_USAGE_ATTEMPTS)
    private val toolMetaCache = BoundedLruCache<Pair<SessionKey, String>, ToolCallMeta>(maxSize = 512)

    init {
        conn.addResetListener { onConnectionReset() }
        followScope.launch {
            for (event in criticalOverflow) {
                try {
                    eventBus.emit(event)
                } finally {
                    pendingCritical.decrementAndGet()
                }
            }
        }
    }

    private fun <K : Any, V : Any> BoundedLruCache<K, V>.getOrCreate(key: K, factory: () -> V): V {
        get(key)?.let { return it }
        val created = factory()
        return if (putIfAbsent(key, created)) created else (get(key) ?: created)
    }

    /** Гарантированная FIFO-доставка критичных событий (`TurnCompleted`, `SessionSnapshot`, и т. п.). */
    private fun emitCritical(event: RemoteEvent) {
        synchronized(criticalEmitLock) {
            if (pendingCritical.get() == 0 && eventBus.tryEmit(event)) return
            pendingCritical.incrementAndGet()
            criticalOverflow.trySend(event)
        }
    }

    private fun onConnectionReset() {
        val jobs = followReconnectJobs.keys.toList()
        jobs.forEach { followReconnectJobs.remove(it)?.cancel() }
        val handles = followHandles.keys.toList()
        handles.forEach { followHandles.remove(it)?.cancel() }
        followRetries.clear()
        val activeHost = conn.currentActiveHostId()
        val toReopen = desiredFollows.filter { it.hostId == activeHost }
        if (baseUrl.isNotBlank()) {
            toReopen.forEach { key -> startSessionFollow(key.sessionId, key.hostId) }
        }
    }

    /** Первый `sessionId` в дереве JSON ответа. */
    private fun findFirstSessionId(element: JsonElement?): String? {
        when (element) {
            is JsonObject -> {
                element.optString("sessionId")?.takeIf { it.isNotBlank() }?.let { return it }
                element.values.forEach { value ->
                    findFirstSessionId(value)?.let { return it }
                }
            }
            is JsonArray -> element.forEach { value ->
                findFirstSessionId(value)?.let { return it }
            }
            else -> Unit
        }
        return null
    }

    override suspend fun listSessions(hostId: String): RemoteResult<List<SessionInfo>> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "session/list")
            put("payload", buildJsonObject {
                put("args", buildJsonObject { put("_request", buildJsonObject {}) })
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "session", "list")
            ?: return@withContext RemoteResult.Failure("dsh/remote/error", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code, extractRpcError(bodyStr))
                    return@use RemoteResult.Failure(
                        "dsh/remote/error",
                        extractRpcError(bodyStr) ?: "Failed to list sessions, HTTP ${response.code}",
                    )
                }
                val result = conn.confirmedResult(bodyStr)
                    ?: return@use RemoteResult.Failure(
                        "dsh/session/list-rejected",
                        extractRpcError(bodyStr) ?: "Host did not confirm the session list",
                    )
                parseSessionList(hostId, result["value"])?.let { RemoteResult.Success(it) }
                    ?: RemoteResult.Failure("dsh/session/list-malformed", "Failed to decode session list from DSH Host")
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/net/timeout", e.message ?: "Network error listing sessions")
        }
    }

    override suspend fun createSession(
        hostId: String,
        title: String,
        workspacePath: String?,
        agentPreset: String?,
    ): RemoteResult<SessionInfo> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "session/create")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("request", buildJsonObject {
                        if (workspacePath != null) put("cwd", workspacePath)
                        if (!agentPreset.isNullOrBlank()) put("agentPreset", agentPreset)
                    })
                })
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "session", "create")
            ?: return@withContext RemoteResult.Failure("dsh/session/create-failed", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code, extractRpcError(bodyStr))
                    return@use RemoteResult.Failure(
                        "dsh/session/create-failed",
                        extractRpcError(bodyStr) ?: Tr.t("Host returned an error: HTTP ${response.code}", "Host вернул ошибку: HTTP ${response.code}"),
                    )
                }
                val result = conn.confirmedResult(bodyStr)
                    ?: return@use RemoteResult.Failure(
                        "dsh/session/create-rejected",
                        extractRpcError(bodyStr) ?: "Host did not confirm session creation",
                    )
                val value = result["value"] as? JsonObject
                val createdId = value?.optString("sessionId")?.takeIf { it.isNotBlank() }
                    ?: findFirstSessionId(result["value"])
                if (createdId.isNullOrBlank()) {
                    return@use RemoteResult.Failure("dsh/session/create-malformed", "Host did not return sessionId")
                }
                RemoteResult.Success(
                    SessionInfo(
                        hostId = hostId,
                        sessionId = createdId,
                        title = title,
                        workspacePath = workspacePath,
                        status = "ready",
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }.getOrElse { e ->
            RemoteResult.Failure(
                "dsh/session/create-error",
                e.message ?: Tr.t("Cannot reach the Host; session was not created", "Нет связи с Host: сессия не создана"),
            )
        }
    }

    override suspend fun selectModel(
        hostId: String,
        sessionId: String,
        modelId: String,
        provider: String?,
        reasoningEffort: String?,
    ): RemoteResult<Boolean> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "session/selectModel")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("request", buildJsonObject {
                        put("sessionId", sessionId)
                        if (!provider.isNullOrBlank()) put("provider", provider)
                        put("model", modelId)
                        if (!reasoningEffort.isNullOrBlank()) {
                            put("reasoningEffort", reasoningEffort)
                        }
                    })
                })
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "session", "selectModel")
            ?: return@withContext RemoteResult.Failure("dsh/session/select-model", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code, extractRpcError(body))
                    return@use RemoteResult.Failure(
                        "dsh/session/select-model",
                        extractRpcError(body) ?: "HTTP ${response.code}",
                    )
                }
                if (conn.confirmedResult(body) == null) {
                    RemoteResult.Failure("dsh/session/select-model", extractRpcError(body) ?: "Host did not confirm the model")
                } else {
                    RemoteResult.Success(true)
                }
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/session/select-model", e.message ?: "network error")
        }
    }

    override suspend fun selectPermissionPreset(
        hostId: String,
        sessionId: String,
        preset: String,
    ): RemoteResult<Boolean> = withContext(Dispatchers.IO) {
        if (!PERMISSION_PRESET_NAME.matches(preset)) {
            return@withContext RemoteResult.Failure("dsh/session/select-permission", "invalid permission preset")
        }
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "commands/execute")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("agentId", sessionId)
                    put("line", "/permission $preset")
                    put("submittedAttachments", buildJsonArray {})
                })
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "commands", "execute")
            ?: return@withContext RemoteResult.Failure("dsh/session/select-permission", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code, extractRpcError(body))
                    return@use RemoteResult.Failure("dsh/session/select-permission", extractRpcError(body) ?: "HTTP ${response.code}")
                }
                val result = conn.confirmedResult(body)
                    ?: return@use RemoteResult.Failure("dsh/session/select-permission", extractRpcError(body) ?: "rejected by Host")
                val outcome = (result["value"] as? JsonObject)?.get("result") as? JsonObject
                val kind = outcome?.optString("kind")
                if (kind == "success") {
                    RemoteResult.Success(true)
                } else {
                    val text = outcome?.optString("text")
                    RemoteResult.Failure("dsh/session/select-permission", text ?: "the Host has no /permission command")
                }
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/session/select-permission", e.message ?: "network error")
        }
    }

    override suspend fun cancelSession(hostId: String, sessionId: String): Boolean =
        withContext(Dispatchers.IO) {
            val payload = buildJsonObject {
                put("type", "client-request")
                put("rpcId", UUID.randomUUID().toString())
                put("method", "session/cancel")
                put("payload", buildJsonObject {
                    put("args", buildJsonObject { put("request", buildJsonObject { put("sessionId", sessionId) }) })
                })
            }.toString()
            val url = HostUrls.apiUrl(baseUrl, "session", "cancel") ?: return@withContext false
            val buildRequest = {
                Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody(mediaTypeJson))
                    .build()
            }
            runSuspendCatching {
                conn.executeWithAuth(buildRequest, retryOnAuth = true).use(::hostAccepted)
            }.getOrDefault(false)
        }

    override suspend fun answerUserQuestion(
        hostId: String,
        sessionId: String,
        callId: String,
        questionId: String,
        selected: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "userQuestions/answer")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("agentId", sessionId)
                    put("callId", callId)
                    put("answer", buildJsonObject {
                        put(
                            "answers",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("id", questionId)
                                        put("selected", JsonArray(listOf(JsonPrimitive(selected))))
                                    },
                                ),
                            ),
                        )
                    })
                })
            })
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, "userQuestions", "answer") ?: return@withContext false
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use(::hostAccepted)
        }.getOrDefault(false)
    }

    private fun hostAccepted(response: okhttp3.Response): Boolean =
        response.isSuccessful && conn.confirmedResult(response.body?.string().orEmpty()) != null

    override suspend fun getSessionStats(
        hostId: String,
        sessionId: String,
    ): RemoteResult<ComposerStats> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "session/projections")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("request", buildJsonObject {
                        put("sessionId", sessionId)
                    })
                })
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "session", "projections")
            ?: return@withContext RemoteResult.Failure("dsh/session/stats-unavailable", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code, extractRpcError(bodyStr))
                    return@use RemoteResult.Failure("dsh/session/stats-unavailable", "HTTP ${response.code}")
                }
                val result = conn.confirmedResult(bodyStr)
                    ?: return@use RemoteResult.Failure(
                        "dsh/session/stats-rejected",
                        extractRpcError(bodyStr) ?: "Session stats rejected by Host",
                    )
                val values = (result["value"] as? JsonObject)?.get("values") as? JsonObject
                    ?: return@use RemoteResult.Failure("dsh/session/stats-unavailable", "Missing projection values")
                RemoteResult.Success(parseComposerStats(values))
            }
        }.getOrElse {
            RemoteResult.Failure("dsh/session/stats-unavailable", "Session stats are unavailable from DSH Host")
        }
    }

    override suspend fun sendMessage(
        hostId: String,
        sessionId: String,
        text: String,
        images: List<PromptImagePart>,
        requestId: String,
    ): RemoteResult<ChatMessage> = withContext(Dispatchers.IO) {
        val effectiveRequestId = requestId.ifBlank { UUID.randomUUID().toString() }
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "session/prompt")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("request", buildJsonObject {
                        put("requestId", effectiveRequestId)
                        put("sessionId", sessionId)
                        put("mode", "queue")
                        put("content", buildJsonArray {
                            if (text.isNotBlank()) {
                                add(buildJsonObject { put("type", "text"); put("text", text) })
                            }
                            images.forEach { image ->
                                add(buildJsonObject {
                                    put("type", "image")
                                    put("mediaType", image.mediaType)
                                    put("data", image.base64)
                                    image.name?.let { put("name", it) }
                                })
                            }
                        })
                    })
                })
            })
        }.toString()

        startSessionFollow(sessionId, hostId)
        val promptUrl = HostUrls.apiUrl(baseUrl, "session", "prompt")
            ?: return@withContext RemoteResult.Failure("dsh/remote/error", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(promptUrl)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        // Неидемпотентный prompt: при 401/403 executeWithAuth(retryOnAuth = false) обновит cookie,
        // но НЕ повторит отправку промпта автоматически, чтобы избежать дубля.
        val epochBefore = conn.currentAuthEpoch()
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = false).use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (response.code == 401 || response.code == 403) {
                        val renewed = conn.currentAuthEpoch() != epochBefore
                        return@use RemoteResult.Failure(
                            "dsh/auth/expired",
                            if (renewed) Tr.t("Host connection renewed. Retry your message.", "Подключение к Host восстановлено. Повторите сообщение.")
                            else Tr.t("Host authorization expired. Reconnect to the Host and retry.", "Авторизация Host истекла. Переподключитесь к Host и повторите."),
                        )
                    }
                    return@use RemoteResult.Failure(
                        "dsh/remote/error",
                        Tr.t("Host rejected the message (HTTP ${response.code}). You can retry.", "Host отклонил сообщение (HTTP ${response.code}). Можно повторить."),
                    )
                }
                if (conn.confirmedResult(body) == null) {
                    val root = runCatching { json.parseHostJson(body) as? JsonObject }.getOrNull()
                    val error = (root?.get("result") as? JsonObject)?.get("error") as? JsonObject
                    val code = error?.optString("code") ?: "dsh/remote/error"
                    val message = error?.optString("message") ?: "Host rejected the prompt"
                    return@use RemoteResult.Failure(code, message)
                }
                val msg = ChatMessage(
                    hostId = hostId,
                    sessionId = sessionId,
                    messageId = "msg_${System.currentTimeMillis()}",
                    role = MessageRole.USER,
                    content = text,
                    createdAt = System.currentTimeMillis(),
                )
                RemoteResult.Success(msg)
            }
        }.getOrElse { e ->
            val code = if (e is IOException) "dsh/net/timeout" else "dsh/remote/error"
            RemoteResult.Failure(code, e.message ?: "Network error sending message")
        }
    }

    override fun rawSessionFrames(sessionId: String): List<SessionRawFrame> =
        rawFrames.get(SessionKey(conn.currentActiveHostId(), sessionId))?.toList() ?: emptyList()

    private fun recordRawFrame(hostId: String, sessionId: String, type: String, text: String) {
        val key = SessionKey(hostId, sessionId)
        val counter = rawFrameCounters.getOrCreate(key) { AtomicInteger(0) }
        val index = counter.incrementAndGet()
        val queue = rawFrames.getOrCreate(key) { ConcurrentLinkedDeque() }
        queue.addLast(SessionRawFrame(index, type, text, System.currentTimeMillis()))
        while (queue.size > 500) queue.pollFirst()
    }

    /** Подписка session/follow поверх единого мультиплексора [HostConnection.mux]. */
    private fun startSessionFollow(sessionId: String, hostId: String) {
        val key = SessionKey(hostId, sessionId)
        desiredFollows.add(key)
        if (followHandles[key] != null) return
        followReconnectJobs.remove(key)?.cancel()

        val handleRef = AtomicReference<MuxStreamHandle?>(null)
        val closedBeforeRegister = AtomicBoolean(false)
        fun onTerminal() {
            closedBeforeRegister.set(true)
            handleRef.get()?.let { followHandles.remove(key, it) }
            scheduleFollowReconnect(key)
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
                    recordRawFrame(hostId, sessionId, itemType, value.toString())
                    handleFollowValue(sessionId, hostId, value)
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

    private fun handleFollowValue(sessionId: String, hostId: String, value: JsonObject) {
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
                    handleDurableEvent(sessionId, hostId, event, batchSink = batch)
                }
                if (batch.isNotEmpty()) {
                    emitCritical(RemoteEvent.HistoryBatch(sessionId, batch))
                }
                if (hasActiveAttempt) {
                    eventBus.tryEmit(RemoteEvent.ReasoningDelta(sessionId, baselineReasoning.toString(), baseline = true))
                    eventBus.tryEmit(RemoteEvent.MessageDelta(sessionId, baselineText.toString(), baseline = true))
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
                handleDurableEvent(sessionId, hostId, event, batchSink = null)
            }
            "assistant-stream" -> {
                val frame = value["frame"] as? JsonObject ?: return
                if (frame.optString("type") != "chunk") return
                val chunk = frame["chunk"] as? JsonObject ?: return
                val text = chunk.optString("text")
                if (text.isNullOrEmpty()) return
                when (chunk.optString("type")) {
                    "text-delta" -> eventBus.tryEmit(RemoteEvent.MessageDelta(sessionId, text))
                    "reasoning-delta" -> eventBus.tryEmit(RemoteEvent.ReasoningDelta(sessionId, text))
                }
            }
        }
    }

    private fun scheduleFollowReconnect(key: SessionKey) {
        if (!desiredFollows.contains(key)) return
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
            if (followHandles[key] == null && baseUrl.isNotBlank() && desiredFollows.contains(key) && key.hostId == conn.currentActiveHostId()) {
                runCatching { startSessionFollow(key.sessionId, key.hostId) }
            }
        }
        followReconnectJobs.put(key, job)?.cancel()
    }

    private fun emitDurableMessage(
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

    private fun applyWorkflowEvent(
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
                WorkflowPhaseInfo(
                    phase = phase.phase,
                    members = phase.members.toMutableList(),
                )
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

    /** Обработка durable-событий — общая для снимка, `session/page` и живых событий. */
    private fun handleDurableEvent(
        sessionId: String,
        hostId: String,
        event: JsonObject,
        batchSink: MutableList<ChatMessage>?,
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
            val report = JsonObject(data + ("_attempt" to JsonPrimitive(usageAttempts.get(usageKey) ?: 0L)))
            eventBus.tryEmit(RemoteEvent.UsageReported(sessionId, seq, event.optLong("time") ?: 0L, report))
        }

        when (eventType) {
            "llm/retry-started" -> { usageAttempts.put(usageKey, seq) }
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
                val turn = data.optInt("turn") ?: return
                eventBus.tryEmit(RemoteEvent.ChangesAnnounced(sessionId, seq, turn))
            }

            "turn/start" -> {
                val reqId = data.optString("requestId") ?: event.optString("requestId")
                emitCritical(RemoteEvent.SessionRunning(sessionId, true, seq, event.optLong("time") ?: 0L, reqId))
            }

            "turn/end" -> {
                val reqId = data.optString("requestId") ?: event.optString("requestId")
                emitCritical(RemoteEvent.SessionRunning(sessionId, false, seq, event.optLong("time") ?: 0L, reqId))
                val reason = data["reason"] as? JsonObject
                val error = reason?.get("error") as? JsonObject
                val message = error?.optString("message")
                val code = error?.optString("code")
                val kind = reason?.optString("kind")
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
                    ),
                )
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
                    listOf(
                        MessageBlock.ToolCall(
                            callId = callId,
                            name = name,
                            arguments = args,
                            status = "running",
                        ),
                    ),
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
                if (failed && (unavailableSandbox || consentDenied)) {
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

    override suspend fun loadOlderHistory(
        hostId: String,
        sessionId: String,
    ): RemoteResult<Boolean> {
        val key = SessionKey(hostId, sessionId)
        if (historyHasMore.get(key) != true) return RemoteResult.Success(false)
        val through = historyCursors.get(key) ?: return RemoteResult.Success(false)
        val page = fetchSessionPage(sessionId, through, through)
            ?: return RemoteResult.Success(false)
        if (page.records.isEmpty()) {
            historyHasMore.put(key, false)
            return RemoteResult.Success(false)
        }
        val batch = mutableListOf<ChatMessage>()
        page.records.forEach { entry ->
            if (entry.optString("type") != "event") return@forEach
            val event = entry["event"] as? JsonObject ?: return@forEach
            handleDurableEvent(sessionId, hostId, event, batchSink = batch)
        }
        if (batch.isNotEmpty()) {
            emitCritical(RemoteEvent.HistoryBatch(sessionId, batch))
        }
        if (page.minSeq > 1L) historyCursors.put(key, page.minSeq)
        val more = page.hasMore && page.minSeq > 1L
        historyHasMore.put(key, more)
        return RemoteResult.Success(more)
    }

    private suspend fun fetchSessionPage(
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

    override fun workspaceFollow(hostId: String): Flow<String> = callbackFlow {
        val handle = conn.mux.openStream(
            hostId = hostId,
            endpoint = "workspace/follow",
            payload = buildJsonObject { put("args", buildJsonObject { }) },
            callbacks = MuxStreamCallbacks(
                onItem = { valueEl -> valueEl?.let { trySend(it.toString()) } },
                onError = { _, _ -> close() },
                onEnd = { close() },
                onTransportClosed = { err -> close(err) },
            ),
        )
        awaitClose { handle.cancel() }
    }

    override suspend fun searchSessions(
        hostId: String,
        query: String,
    ): RemoteResult<List<SessionSearchHit>> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "session/search")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("request", buildJsonObject { put("query", query) })
                })
            })
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, "session", "search")
            ?: return@withContext RemoteResult.Failure("dsh/search-failed", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code, extractRpcError(body))
                    return@use RemoteResult.Failure("dsh/search-failed", "HTTP ${response.code}")
                }
                val result = conn.confirmedResult(body)
                    ?: return@use RemoteResult.Failure(
                        "dsh/search-rejected",
                        extractRpcError(body) ?: "session/search rejected by Host",
                    )
                val value = result["value"] as? JsonObject
                val items = value?.get("items") as? JsonArray
                    ?: return@use RemoteResult.Success(emptyList())
                val hits = items.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    val sessionId = obj.optString("sessionId") ?: return@mapNotNull null
                    SessionSearchHit(sessionId, obj.optString("snippet").orEmpty())
                }
                RemoteResult.Success(hits)
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/search-network", e.message ?: "search failed")
        }
    }

    override fun sessionControl(hostId: String): Flow<String> = callbackFlow {
        val handle = conn.mux.openStream(
            hostId = hostId,
            endpoint = "session/control",
            payload = buildJsonObject { put("args", buildJsonObject { }) },
            callbacks = MuxStreamCallbacks(
                onItem = { valueEl -> valueEl?.let { trySend(it.toString()) } },
                onError = { _, _ -> close() },
                onEnd = { close() },
                onTransportClosed = { err -> close(err) },
            ),
        )
        awaitClose { handle.cancel() }
    }

    override fun watchClaudeCodeBand(hostId: String, sessionId: String): Flow<JsonElement?> = callbackFlow {
        val handle = conn.mux.openStream(
            hostId = hostId,
            endpoint = "claudeCodeMods/watchBand",
            payload = buildJsonObject {
                put("args", buildJsonObject { put("agentId", sessionId) })
            },
            callbacks = MuxStreamCallbacks(
                onItem = { valueEl -> trySend(valueEl) },
                onError = { _, _ ->
                    trySend(null)
                    close()
                },
                onEnd = {
                    trySend(null)
                    close()
                },
                onTransportClosed = { err -> close(err) },
            ),
        )
        awaitClose { handle.cancel() }
    }

    override fun followSession(hostId: String, sessionId: String) {
        startSessionFollow(sessionId, hostId)
    }

    override fun streamBtw(
        hostId: String,
        sessionId: String,
        prompt: String,
        maxTokens: Int,
    ): Flow<SessionBtwChunk> = callbackFlow {
        val handle = conn.mux.openStream(
            hostId = hostId,
            endpoint = "session/btw",
            payload = buildJsonObject {
                put("args", buildJsonObject {
                    put("request", buildJsonObject {
                        put("sessionId", sessionId)
                        put("prompt", prompt)
                        put("maxTokens", maxTokens.coerceIn(64, 4096))
                    })
                })
            },
            callbacks = MuxStreamCallbacks(
                onItem = { valueEl ->
                    val obj = valueEl as? JsonObject ?: return@MuxStreamCallbacks
                    when (obj.optString("type")) {
                        "delta" -> obj.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                            trySend(SessionBtwChunk.Delta(it))
                        }
                        "reasoning" -> obj.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                            trySend(SessionBtwChunk.Reasoning(it))
                        }
                        "done" -> {
                            trySend(
                                SessionBtwChunk.Done(
                                    inputTokens = (obj["inputTokens"] as? JsonPrimitive)?.content?.toLongOrNull(),
                                    outputTokens = (obj["outputTokens"] as? JsonPrimitive)?.content?.toLongOrNull(),
                                ),
                            )
                        }
                        "error" -> trySend(SessionBtwChunk.Error(obj.optString("message") ?: "session/btw error"))
                    }
                },
                onError = { code, message ->
                    trySend(SessionBtwChunk.Error(message.ifBlank { code }))
                    close()
                },
                onEnd = { close() },
                onTransportClosed = { err -> close(err) },
            ),
        )
        awaitClose { handle.cancel() }
    }

    override fun subscribeEvents(hostId: String): Flow<RemoteEvent> = eventBus

    private companion object {
        const val MAX_CACHED_SESSIONS = 128
        const val MAX_USAGE_ATTEMPTS = 512
    }
}

/**
 * Значение `session/list` Host → сессии приложения; null — ответ не того вида.
 */
internal fun parseSessionList(hostId: String, value: JsonElement?): List<SessionInfo>? {
    val items = (value as? JsonObject)?.get("items") as? JsonArray ?: return null
    return items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val sessionId = item.optString("sessionId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (item.optString("origin") == "subagent" || item.optString("parentSessionId") != null) return@mapNotNull null
        val values = (item["projections"] as? JsonObject)?.get("values") as? JsonObject
        val running = item.optBoolean("running") == true
        SessionInfo(
            hostId = hostId,
            sessionId = sessionId,
            title = values?.optString("title").orEmpty(),
            workspacePath = item.optString("cwd"),
            status = if (running) "running" else "idle",
            updatedAt = item.optLong("updatedAt") ?: System.currentTimeMillis(),
            permissionPreset = (values?.get("permissions") as? JsonObject)?.optString("currentValue"),
        )
    }
}

internal fun friendlyRunError(code: String?, message: String): String = when {
    code?.contains("TRANSPORT", true) == true || message.contains("transport failed", true) ->
        Tr.t("The connection to the model was lost. Check your network and try again.", "Соединение с моделью потеряно. Проверьте сеть и повторите запрос.")
    code?.contains("auth", true) == true || code in setOf("401", "403") ->
        Tr.t("The provider rejected the credentials. Check your API key in Settings.", "Провайдер отклонил данные входа. Проверьте API-ключ в настройках.")
    else -> message
}
