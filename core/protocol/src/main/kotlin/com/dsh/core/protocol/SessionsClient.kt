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
import java.util.concurrent.atomic.AtomicLong

/** Имя пресета прав Host: `read-only`, `workspace-write`, `danger-full-access`, `auto`. */
private val PERMISSION_PRESET_NAME = Regex("[a-z0-9][a-z0-9_-]{0,63}")

/** Метаданные вызова инструмента, сопоставляемые с `tool/result` строго в пределах `(hostId, sessionId, callId)`. */
internal data class ToolCallMeta(
    val name: String,
    val args: String,
)

/** Сессии: список, создание, модель и доступ, отправка, поток follow с историей, поиск. */
internal class SessionsClient(internal val conn: HostConnection) : SessionsApi {
    internal val baseUrl get() = conn.baseUrl
    private val json get() = conn.json
    internal val mediaTypeJson get() = conn.mediaTypeJson
    private fun extractRpcError(body: String) = conn.extractRpcError(body)

    internal val followScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val followHandles = ConcurrentHashMap<SessionKey, MuxStreamHandle>()
    internal val followRetries = ConcurrentHashMap<SessionKey, Int>()
    internal val followReconnectJobs = ConcurrentHashMap<SessionKey, Job>()
    internal val desiredFollowsLock = Any()
    internal val desiredFollows = LinkedHashSet<SessionKey>()

    internal val workflowRuns = BoundedLruCache<SessionKey, ConcurrentHashMap<String, WorkflowRunInfo>>(maxSize = MAX_CACHED_SESSIONS)
    internal val rawFrames = BoundedLruCache<SessionKey, ConcurrentLinkedDeque<SessionRawFrame>>(maxSize = MAX_CACHED_SESSIONS) { _, evicted ->
        var freed = 0L
        while (true) {
            val f = evicted.pollFirst() ?: break
            freed += f.text.length.toLong() * 2L
        }
        if (freed > 0L) {
            val updated = totalRawFrameBytes.addAndGet(-freed)
            if (updated < 0L) totalRawFrameBytes.set(0L)
        }
    }
    internal val rawFrameCounters = BoundedLruCache<SessionKey, AtomicInteger>(maxSize = MAX_CACHED_SESSIONS)
    internal val totalRawFrameBytes = AtomicLong(0L)
    internal val rawFramesBudgetLock = Any()

    internal val eventBus = MutableSharedFlow<RemoteEvent>(extraBufferCapacity = 512)
    private val criticalOverflow = Channel<RemoteEvent>(Channel.UNLIMITED)
    private val preSubscriberBuffer = ArrayDeque<RemoteEvent>()
    private val pendingCritical = AtomicInteger(0)
    private val criticalEmitLock = Any()

    internal val historyCursors = BoundedLruCache<SessionKey, Long>(maxSize = MAX_CACHED_SESSIONS)
    internal val historyHasMore = BoundedLruCache<SessionKey, Boolean>(maxSize = MAX_CACHED_SESSIONS)
    internal val usageAttempts = BoundedLruCache<Pair<SessionKey, String>, MutableSet<Long>>(maxSize = MAX_USAGE_ATTEMPTS)
    internal val toolMetaCache = BoundedLruCache<Pair<SessionKey, String>, ToolCallMeta>(maxSize = 512)

    init {
        conn.addResetListener { onConnectionReset() }
        followScope.launch {
            eventBus.subscriptionCount.collect { count ->
                if (count > 0) flushPreSubscriberBuffer()
            }
        }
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

    internal fun <K : Any, V : Any> BoundedLruCache<K, V>.getOrCreate(key: K, factory: () -> V): V {
        get(key)?.let { return it }
        val created = factory()
        return if (putIfAbsent(key, created)) created else (get(key) ?: created)
    }

    /** Гарантированная FIFO-доставка критичных событий с буферизацией до подключения первого подписчика (DSH-043). */
    internal fun emitCritical(event: RemoteEvent) {
        synchronized(criticalEmitLock) {
            if (eventBus.subscriptionCount.value <= 0) {
                if (preSubscriberBuffer.size >= MAX_PRE_SUBSCRIBER_EVENTS) {
                    preSubscriberBuffer.removeFirst()
                }
                preSubscriberBuffer.addLast(event)
                return
            }
            if (preSubscriberBuffer.isNotEmpty()) {
                while (preSubscriberBuffer.isNotEmpty()) {
                    val queued = preSubscriberBuffer.removeFirst()
                    pendingCritical.incrementAndGet()
                    criticalOverflow.trySend(queued)
                }
            }
            if (pendingCritical.get() == 0 && eventBus.tryEmit(event)) return
            pendingCritical.incrementAndGet()
            criticalOverflow.trySend(event)
        }
    }

    private fun flushPreSubscriberBuffer() {
        synchronized(criticalEmitLock) {
            if (eventBus.subscriptionCount.value <= 0 || preSubscriberBuffer.isEmpty()) return
            while (preSubscriberBuffer.isNotEmpty()) {
                val queued = preSubscriberBuffer.removeFirst()
                pendingCritical.incrementAndGet()
                criticalOverflow.trySend(queued)
            }
        }
    }

    internal fun recordDesiredFollow(key: SessionKey): List<SessionKey> = synchronized(desiredFollowsLock) {
        desiredFollows.remove(key)
        desiredFollows.add(key)
        val evicted = mutableListOf<SessionKey>()
        while (desiredFollows.size > MAX_DESIRED_FOLLOWS) {
            val oldest = desiredFollows.firstOrNull() ?: break
            desiredFollows.remove(oldest)
            evicted += oldest
        }
        evicted
    }

    internal fun isDesiredFollow(key: SessionKey): Boolean = synchronized(desiredFollowsLock) {
        key in desiredFollows
    }

    internal fun removeDesiredFollow(key: SessionKey): Boolean = synchronized(desiredFollowsLock) {
        desiredFollows.remove(key)
    }

    private fun onConnectionReset() {
        val jobs = followReconnectJobs.keys.toList()
        jobs.forEach { followReconnectJobs.remove(it)?.cancel() }
        val handles = followHandles.keys.toList()
        handles.forEach { followHandles.remove(it)?.cancel() }
        followRetries.clear()
        usageAttempts.clear()
        val activeHost = conn.currentActiveHostId()
        val toReopen = synchronized(desiredFollowsLock) {
            desiredFollows.filter { it.hostId == activeHost }
        }
        if (baseUrl.isNotBlank()) {
            toReopen.forEach { key -> startSessionFollowImpl(key.sessionId, key.hostId) }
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
        mode: String,
    ): RemoteResult<ChatMessage> = withContext(Dispatchers.IO) {
        val effectiveRequestId = requestId.ifBlank { UUID.randomUUID().toString() }
        val wireMode = com.dsh.core.model.PromptDeliveryMode.fromWire(mode).wireValue
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "session/prompt")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("request", buildJsonObject {
                        put("requestId", effectiveRequestId)
                        put("sessionId", sessionId)
                        put("mode", wireMode)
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

        startSessionFollowImpl(sessionId, hostId)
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

    override fun rawSessionFrames(hostId: String, sessionId: String): List<SessionRawFrame> =
        rawFrames.get(SessionKey(hostId, sessionId))?.toList() ?: emptyList()

    override fun rawSessionFrames(sessionId: String): List<SessionRawFrame> =
        rawSessionFrames(conn.currentActiveHostId(), sessionId)

    override suspend fun loadOlderHistory(
        hostId: String,
        sessionId: String,
    ): RemoteResult<Boolean> = loadOlderHistoryImpl(hostId, sessionId, persistBatch = null)

    override suspend fun loadOlderHistoryPage(
        hostId: String,
        sessionId: String,
        persistBatch: suspend (List<ChatMessage>) -> Unit,
    ): RemoteResult<Boolean> = loadOlderHistoryImpl(hostId, sessionId, persistBatch = persistBatch)

    override fun workspaceFollow(hostId: String): Flow<String> = workspaceFollowImpl(hostId)

    override suspend fun searchSessions(
        hostId: String,
        query: String,
    ): RemoteResult<List<SessionSearchHit>> = searchSessionsImpl(hostId, query)

    override fun sessionControl(hostId: String): Flow<String> = sessionControlImpl(hostId)

    override fun watchClaudeCodeBand(hostId: String, sessionId: String): Flow<JsonElement?> =
        watchClaudeCodeBandImpl(hostId, sessionId)

    override fun followSession(hostId: String, sessionId: String) {
        startSessionFollowImpl(sessionId, hostId)
    }

    override fun unfollowSession(hostId: String, sessionId: String) {
        stopSessionFollowImpl(sessionId, hostId)
    }

    override fun streamBtw(
        hostId: String,
        sessionId: String,
        prompt: String,
        maxTokens: Int,
    ): Flow<SessionBtwChunk> = streamBtwImpl(hostId, sessionId, prompt, maxTokens)

    override fun subscribeEvents(hostId: String): Flow<RemoteEvent> = eventBus

    internal companion object {
        const val MAX_CACHED_SESSIONS = 128
        const val MAX_USAGE_ATTEMPTS = 512
        const val MAX_DESIRED_FOLLOWS = 32
        const val MAX_PRE_SUBSCRIBER_EVENTS = 512
        const val MAX_RAW_FRAME_BYTES = 64 * 1024
        const val MAX_TOTAL_RAW_FRAME_BYTES = 4L * 1024 * 1024
    }
}
