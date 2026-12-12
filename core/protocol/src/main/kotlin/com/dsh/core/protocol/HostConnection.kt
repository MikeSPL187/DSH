package com.dsh.core.protocol

import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Соединение с Host: адрес (меняется, когда локальный Host поднялся на новом порту),
 * HTTP-клиент, единый WebSocket-мультиплексор [mux], машина состояний [stateMachine],
 * сериализованное продление аутентификации [renewAuthentication] и общие RPC-хелперы.
 */
internal class HostConnection(
    @Volatile var baseUrl: String,
    @Volatile var client: OkHttpClient,
    val json: Json = Json { ignoreUnknownKeys = true },
    wsPingIntervalMs: Long = RemoteStreamMux.DEFAULT_PING_INTERVAL_MS,
) : HostRpcApi {
    val mediaTypeJson = "application/json; charset=utf-8".toMediaType()
    val stateMachine = ConnectionStateMachine()
    val mux = RemoteStreamMux(this, stateMachine, wsPingIntervalMs)

    @Volatile
    private var credentials: Pair<String, String?>? = null
    @Volatile
    var activeHostId: String = "local-host"
        private set
    private val stateLock = Any()
    private val bindGeneration = AtomicLong(0L)
    private val authMutex = Mutex()
    private val authEpoch = AtomicLong(0L)
    private val resetListeners = CopyOnWriteArrayList<() -> Unit>()

    fun currentAuthEpoch(): Long = authEpoch.get()

    fun currentActiveHostId(): String = activeHostId

    fun currentBindGeneration(): Long = bindGeneration.get()

    fun addResetListener(listener: () -> Unit) {
        resetListeners.add(listener)
    }

    fun updateBaseUrl(newBaseUrl: String) {
        val normalized = newBaseUrl.trimEnd('/')
        val changed: Boolean
        synchronized(stateLock) {
            changed = baseUrl != normalized
            baseUrl = normalized
            if (changed) {
                bindGeneration.incrementAndGet()
                if (credentials?.first != normalized) {
                    credentials = null
                }
            }
        }
        if (changed) {
            mux.reset("baseUrl changed")
            resetListeners.forEach { runCatching { it() } }
        }
    }

    /** Переключить рабочий адрес и HTTP/WS-клиент (например, на pinned TLS-клиент удалённого Host). */
    fun rebind(newBaseUrl: String, newClient: OkHttpClient, hostId: String = activeHostId) {
        val normalized = newBaseUrl.trimEnd('/')
        val changed: Boolean
        synchronized(stateLock) {
            changed = baseUrl != normalized || client !== newClient || activeHostId != hostId
            activeHostId = hostId
            baseUrl = normalized
            client = newClient
            if (changed) {
                bindGeneration.incrementAndGet()
                credentials = null
            }
        }
        if (changed) {
            mux.reset("host rebound")
            resetListeners.forEach { runCatching { it() } }
        }
    }

    fun clearAuthState() {
        synchronized(stateLock) {
            bindGeneration.incrementAndGet()
            credentials = null
        }
        mux.clearAuthBlock()
        stateMachine.transitionTo(ConnectionState.Idle)
    }

    fun isAuthFailureCode(httpCode: Int): Boolean = httpCode == 401 || httpCode == 403

    fun authFailure(httpCode: Int, detail: String? = null): RemoteResult.Failure =
        RemoteResult.Failure(
            ProtocolErrorCode.AUTH_REQUIRED,
            detail?.takeIf { it.isNotBlank() } ?: "Authentication required (HTTP $httpCode)",
        )

    private fun markFatalAuth(reason: String) {
        stateMachine.transitionTo(ConnectionState.FatalAuth(activeHostId, stateMachine.currentGeneration(), reason))
    }

    override suspend fun authenticate(baseUrl: String, token: String?): RemoteResult<String> = authMutex.withLock {
        val normalized = baseUrl.trimEnd('/')
        val (genAtStart, httpClient) = synchronized(stateLock) {
            bindGeneration.get() to client
        }
        val auth = HostAuthenticator(client = httpClient)
        when (val res = auth.exchangeTokenForCookie(normalized, token)) {
            is RemoteResult.Success -> {
                val applied = synchronized(stateLock) {
                    if (bindGeneration.get() != genAtStart) {
                        false
                    } else {
                        credentials = normalized to token
                        authEpoch.incrementAndGet()
                        true
                    }
                }
                if (!applied) {
                    return@withLock RemoteResult.Failure(
                        "dsh/auth/stale",
                        "Host binding changed during authentication",
                    )
                }
                mux.clearAuthBlock()
                if (stateMachine.state.value is ConnectionState.FatalAuth) {
                    stateMachine.transitionTo(ConnectionState.Idle)
                }
                RemoteResult.Success("Authenticated, ${res.data.size} cookies acquired")
            }
            is RemoteResult.Failure -> {
                val stillCurrent = synchronized(stateLock) { bindGeneration.get() == genAtStart }
                if (stillCurrent && res.isAuthRequired) markFatalAuth(res.message)
                res
            }
        }
    }

    /**
     * Обновить отклонённый Host cookie под [authMutex] (защита от thundering herd).
     * Если другой параллельный запрос уже обновил cookie (`authEpoch != failedEpoch`),
     * сразу возвращает `true` без повторного `GET /?token=`.
     */
    suspend fun renewAuthentication(failedEpoch: Long = authEpoch.get()): Boolean = authMutex.withLock {
        if (authEpoch.get() != failedEpoch) return@withLock true
        val (genAtStart, saved, httpClient) = synchronized(stateLock) {
            Triple(bindGeneration.get(), credentials?.takeIf { it.first == baseUrl }, client)
        }
        if (saved == null) return@withLock false
        val auth = HostAuthenticator(client = httpClient)
        val res = auth.exchangeTokenForCookie(saved.first, saved.second)
        if (res is RemoteResult.Success) {
            val applied = synchronized(stateLock) {
                if (bindGeneration.get() != genAtStart) {
                    false
                } else {
                    authEpoch.incrementAndGet()
                    true
                }
            }
            if (applied) {
                mux.clearAuthBlock()
                true
            } else {
                false
            }
        } else {
            false
        }
    }

    /**
     * Выполнить отменяемый HTTP-запрос (`Call.await()`) с автоматическим продлением cookie при 401/403.
     *
     * @param retryOnAuth `true` для идемпотентных RPC (повтор ровно 1 раз после обновления cookie);
     *   `false` для неидемпотентных мутаций вроде `session/prompt` (cookie обновляется, запрос не дублируется).
     */
    suspend fun executeWithAuth(
        requestBuilder: () -> Request,
        retryOnAuth: Boolean = true,
    ): Response {
        val epoch = authEpoch.get()
        val first = client.newCall(requestBuilder()).await()
        if (first.code != 401 && first.code != 403) {
            return first
        }
        val renewed = try {
            runSuspendCatching { renewAuthentication(epoch) }.getOrDefault(false)
        } catch (e: Throwable) {
            runCatching { first.close() }
            throw e
        }
        if (!renewed) {
            markFatalAuth("HTTP ${first.code}")
            return first
        }
        if (!retryOnAuth) {
            return first
        }
        runCatching { first.close() }
        val second = client.newCall(requestBuilder()).await()
        if (second.code == 401 || second.code == 403) {
            markFatalAuth("HTTP ${second.code}")
        }
        return second
    }

    /**
     * Проверить, что тело RPC-ответа содержит строгий `result.ok == true`, и вернуть `result`-объект.
     * Возвращает `null`, если JSON невалиден, глубже лимита, или `result.ok !== true`.
     */
    fun confirmedResult(body: String): JsonObject? {
        val root = runCatching { json.parseHostJson(body) as? JsonObject }.getOrNull() ?: return null
        val result = root["result"] as? JsonObject ?: return null
        return result.takeIf { it.isStrictTrue("ok") }
    }

    /** Читаемая ошибка из ответа RPC; null, если её нет. */
    fun extractRpcError(body: String): String? {
        val root = runCatching { json.parseHostJson(body) as? JsonObject }
            .getOrNull() ?: return null
        val error = (root["result"] as? JsonObject)?.get("error") as? JsonObject
        val message = error?.optString("message")
        if (!message.isNullOrBlank()) return message
        val diagnostic = error?.optString("diagnostic")
        if (!diagnostic.isNullOrBlank()) return diagnostic
        return root.optString("message")?.takeIf { it.isNotBlank() }
    }

    override suspend fun rpcRaw(hostId: String, method: String, argsJson: String): RemoteResult<String> =
        withContext(Dispatchers.IO) {
            val args = runCatching { json.parseHostJson(argsJson) }.getOrNull() ?: buildJsonObject {}
            val payload = buildJsonObject {
                put("type", "client-request")
                put("rpcId", java.util.UUID.randomUUID().toString())
                put("method", method)
                put("payload", buildJsonObject { put("args", args) })
            }.toString()
            val url = HostUrls.apiUrl(baseUrl, method)
                ?: return@withContext RemoteResult.Failure("dsh/rpc-failed", "Invalid baseUrl or method")
            val buildRequest = {
                Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody(mediaTypeJson))
                    .build()
            }
            runSuspendCatching {
                executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                    val text = readBoundedBody(response.body, MAX_RPC_RESPONSE_BYTES)
                        ?: return@use RemoteResult.Failure(
                            "dsh/rpc-too-large",
                            "RPC response exceeds ${MAX_RPC_RESPONSE_BYTES / (1024 * 1024)} MiB limit",
                        )
                    when {
                        response.isSuccessful -> RemoteResult.Success(text)
                        isAuthFailureCode(response.code) -> authFailure(response.code, extractRpcError(text))
                        else -> RemoteResult.Failure("dsh/rpc-failed", "HTTP ${response.code}: ${text.take(200)}")
                    }
                }
            }.getOrElse { e ->
                RemoteResult.Failure("dsh/rpc-network", e.message ?: "rpc failed")
            }
        }

    private fun readBoundedBody(body: okhttp3.ResponseBody?, maxBytes: Long): String? {
        if (body == null) return ""
        val contentLength = body.contentLength()
        if (contentLength > maxBytes) return null
        val source = body.source()
        if (source.request(maxBytes + 1L)) return null
        val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        return source.readString(charset)
    }

    companion object {
        const val MAX_RPC_RESPONSE_BYTES: Long = 8L * 1024 * 1024
    }
}
