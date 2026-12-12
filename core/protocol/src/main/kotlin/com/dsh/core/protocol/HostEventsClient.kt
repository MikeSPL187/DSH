package com.dsh.core.protocol

import com.dsh.core.model.BoundedLruCache
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** События Host, пересланные клиенту (approval/request и др.), и ответы на них. */
internal class HostEventsClient(private val conn: HostConnection) : HostEventsApi {
    private val baseUrl get() = conn.baseUrl
    private val json get() = conn.json
    private val mediaTypeJson get() = conn.mediaTypeJson

    /** Имена событий, пересылаемых Host (поток Gateway `$events`). */
    private val forwardedBus = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Запросы waterfall от Host (approval/request и др.), ждущие ответа приложения. */
    private val waterfallBus = MutableSharedFlow<ForwardedWaterfall>(extraBufferCapacity = 32)

    /** Пересланные события с параметрами (прогресс установки плагина и т. п.). */
    private val eventPayloadBus = MutableSharedFlow<ForwardedEvent>(extraBufferCapacity = 64)

    private val forwardedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val forwardedJobs = ConcurrentHashMap<String, Job>()
    private val pendingTimeouts = ConcurrentHashMap<String, Job>()
    private val answeredWaterfalls = BoundedLruCache<String, Boolean>(maxSize = MAX_ANSWERED_WATERFALLS)

    @Volatile
    internal var forwardedClientId: String? = null

    /** Пауза между повторами ответа на waterfall; тесты уменьшают. */
    internal var answerRetryDelayMs = 1_000L

    init {
        conn.addResetListener { onConnectionReset() }
    }

    private fun onConnectionReset() {
        forwardedClientId = null
        cancelAllTimeouts()
        val activeHost = conn.currentActiveHostId()
        val existingHosts = forwardedJobs.keys.toList()
        var hadActiveHost = false
        for (hostId in existingHosts) {
            forwardedJobs.remove(hostId)?.cancel()
            if (hostId == activeHost) {
                hadActiveHost = true
            }
        }
        if (hadActiveHost && baseUrl.isNotBlank()) {
            ensureForwardedStream(activeHost)
        }
    }

    private fun cancelAllTimeouts() {
        val keys = pendingTimeouts.keys.toList()
        for (k in keys) {
            pendingTimeouts.remove(k)?.cancel()
        }
    }

    override fun forwardedHostEvents(hostId: String): Flow<String> =
        forwardedBus.onStart { ensureForwardedStream(hostId) }

    private fun ensureForwardedStream(hostId: String) {
        forwardedJobs.compute(hostId) { _, existing ->
            if (existing != null && existing.isActive) {
                existing
            } else {
                forwardedScope.launch {
                    var failures = 0
                    while (isActive) {
                        val startedAt = System.currentTimeMillis()
                        runSuspendCatching { pumpForwardedStream(hostId) }
                        if (!isActive) break
                        if (conn.stateMachine.state.value is ConnectionState.FatalAuth) {
                            delay(5_000L)
                            continue
                        }
                        failures = if (System.currentTimeMillis() - startedAt > 10_000L) 0 else failures + 1
                        delay(followRetryDelayMs(failures.coerceAtLeast(1)).coerceAtLeast(2_000L))
                    }
                }
            }
        }
    }

    /** Одно подключение к `$events` поверх общего мультиплексора [HostConnection.mux]. */
    private suspend fun pumpForwardedStream(hostId: String) {
        if (baseUrl.isBlank()) return
        val closed = CompletableDeferred<Unit>()
        val handle = conn.mux.openStream(
            hostId = hostId,
            endpoint = "\$events",
            payload = buildJsonObject { put("args", buildJsonObject { }) },
            callbacks = MuxStreamCallbacks(
                onItem = { valueEl ->
                    val value = valueEl as? JsonObject ?: return@MuxStreamCallbacks
                    when (value.optString("type")) {
                        "ready" -> {
                            forwardedClientId = value.optString("clientId")
                        }
                        "emit" -> {
                            val name = value.optString("event") ?: return@MuxStreamCallbacks
                            forwardedBus.tryEmit(name)
                            val args = value["args"] as? JsonArray ?: JsonArray(emptyList())
                            eventPayloadBus.tryEmit(ForwardedEvent(name, args))
                        }
                        "waterfall" -> {
                            val eventId = value.optString("eventId") ?: return@MuxStreamCallbacks
                            val event = value.optString("event").orEmpty()
                            val request = value["request"] as? JsonObject ?: JsonObject(emptyMap())
                            val agentId = value.optString("agentId")
                            if (event == "approval/request" || event == "user-questions/request") {
                                val timeout = if (event == "user-questions/request") {
                                    QUESTION_TIMEOUT_MS
                                } else {
                                    ANSWER_TIMEOUT_MS
                                }
                                val timeoutJob = forwardedScope.launch {
                                    delay(timeout)
                                    pendingTimeouts.remove(eventId)
                                    answerForwardedEvent(eventId, null)
                                }
                                pendingTimeouts.put(eventId, timeoutJob)?.cancel()
                                waterfallBus.tryEmit(
                                    ForwardedWaterfall(
                                        hostId = hostId,
                                        event = event,
                                        eventId = eventId,
                                        agentId = agentId,
                                        request = request,
                                    ),
                                )
                                if (answeredWaterfalls.get(eventId) == true) {
                                    pendingTimeouts.remove(eventId)?.cancel()
                                }
                            } else {
                                answerForwardedEvent(eventId, null)
                            }
                        }
                    }
                },
                onError = { _, _ -> closed.complete(Unit) },
                onEnd = { closed.complete(Unit) },
                onTransportClosed = { closed.complete(Unit) },
            ),
        )
        try {
            closed.await()
        } finally {
            forwardedClientId = null
            cancelAllTimeouts()
            handle.cancel()
        }
    }

    /** На waterfall, которые клиент не обрабатывает, — `next`: Host продолжит по умолчанию. */
    private fun answerForwardedEvent(eventId: String, valueJson: String?) {
        pendingTimeouts.remove(eventId)?.cancel()
        if (forwardedClientId == null) return
        if (!answeredWaterfalls.putIfAbsent(eventId, true)) return
        forwardedScope.launch {
            val delivered = (0 until ANSWER_ATTEMPTS).any { attempt ->
                if (attempt > 0) delay(answerRetryDelayMs * attempt)
                val clientId = forwardedClientId ?: return@any false
                runSuspendCatching { postForwardedAnswer(clientId, eventId, valueJson) }.getOrDefault(false)
            }
            if (!delivered) answeredWaterfalls.remove(eventId)
        }
    }

    private suspend fun postForwardedAnswer(clientId: String, eventId: String, valueJson: String?): Boolean {
        val outcome = if (valueJson == null) {
            buildJsonObject { put("kind", "next") }
        } else {
            buildJsonObject {
                put("kind", "result")
                put("value", json.parseHostJson(valueJson))
            }
        }
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "\$events/result")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("clientId", clientId)
                    put("eventId", eventId)
                    put("outcome", outcome)
                })
            })
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, "\$events", "result") ?: return false
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }
        return conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
            response.isSuccessful && conn.confirmedResult(response.body?.string().orEmpty()) != null
        }
    }

    override fun forwardedWaterfalls(hostId: String): Flow<ForwardedWaterfall> = waterfallBus

    override fun forwardedEventPayloads(hostId: String): Flow<ForwardedEvent> = eventPayloadBus

    override fun answerWaterfall(hostId: String, eventId: String, valueJson: String?) =
        answerForwardedEvent(eventId, valueJson)

    internal fun activeTimeoutCount(): Int = pendingTimeouts.size

    private companion object {
        const val MAX_ANSWERED_WATERFALLS = 512
    }
}

/** Попыток доставить ответ на waterfall (H-2). */
private const val ANSWER_ATTEMPTS = 3
