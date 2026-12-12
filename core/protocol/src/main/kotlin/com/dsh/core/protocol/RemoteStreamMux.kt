package com.dsh.core.protocol

import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal interface MuxStreamHandle {
    val streamId: String
    fun sendItem(value: JsonElement): Boolean
    fun sendEnd(): Boolean
    fun cancel()
}

internal data class MuxStreamCallbacks(
    val onOpen: () -> Unit = {},
    val onItem: (JsonElement?) -> Unit,
    val onError: (code: String, message: String) -> Unit = { _, _ -> },
    val onEnd: () -> Unit = {},
    val onTransportClosed: (Throwable?) -> Unit = {},
)

/**
 * Единый мультиплексор WebSocket `/api/remote.mux` поверх одного [HostConnection].
 *
 * Все потоки (`$events`, `session/follow`, `workspace/follow`, `session/control`,
 * `account/watch`, `job/list`, `job/follow`, `terminal/attach`, `claudeCodeMods/watchBand`)
 * делят одно физическое WebSocket-соединение с `pingInterval`, машиной состояний
 * [ConnectionStateMachine], единой обработкой 401/403 (`renewAuthentication` → `FatalAuth`)
 * и чистым сбросом старого поколения при `updateBaseUrl`.
 */
internal class RemoteStreamMux(
    private val conn: HostConnection,
    private val stateMachine: ConnectionStateMachine,
    private val wsPingIntervalMs: Long = DEFAULT_PING_INTERVAL_MS,
) {
    private class ActiveStream(
        val streamId: String,
        val endpoint: String,
        val payload: JsonObject,
        val callbacks: MuxStreamCallbacks,
        @Volatile var openSent: Boolean = false,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
    )

    private val lock = Any()
    private val streams = ConcurrentHashMap<String, ActiveStream>()
    private val muxScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var socket: WebSocket? = null
    private var socketGen: Long = 0L
    private var connecting: Boolean = false
    private var opened: Boolean = false
    private var lastHostId: String = "local"
    private var fatalAuthForUrl: String? = null

    @Volatile
    private var cachedWsClient: Pair<OkHttpClient, OkHttpClient>? = null

    private fun wsClientFor(base: OkHttpClient): OkHttpClient {
        cachedWsClient?.let { (source, ws) -> if (source === base) return ws }
        val built = if (base.pingIntervalMillis > 0 || wsPingIntervalMs <= 0L) {
            base
        } else {
            base.newBuilder()
                .pingInterval(wsPingIntervalMs, TimeUnit.MILLISECONDS)
                .build()
        }
        cachedWsClient = base to built
        return built
    }

    fun clearAuthBlock() {
        synchronized(lock) {
            fatalAuthForUrl = null
        }
    }

    fun openStream(
        hostId: String,
        endpoint: String,
        payload: JsonObject,
        callbacks: MuxStreamCallbacks,
    ): MuxStreamHandle {
        val streamId = UUID.randomUUID().toString()
        val entry = ActiveStream(
            streamId = streamId,
            endpoint = endpoint,
            payload = payload,
            callbacks = callbacks,
        )
        val immediateSocket: WebSocket?
        val blockedByAuth: Boolean
        synchronized(lock) {
            lastHostId = hostId
            blockedByAuth = fatalAuthForUrl != null && fatalAuthForUrl == conn.baseUrl
            if (blockedByAuth) {
                immediateSocket = null
            } else {
                streams[streamId] = entry
                if (opened && socket != null) {
                    entry.openSent = true
                    immediateSocket = socket
                } else {
                    immediateSocket = null
                    ensureConnectedLocked(hostId)
                }
            }
        }

        if (blockedByAuth) {
            val base = conn.baseUrl
            muxScope.launch {
                runCatching {
                    callbacks.onTransportClosed(IllegalStateException("Authentication rejected for $base"))
                }
            }
        } else if (immediateSocket != null) {
            val sent = sendOpenFrame(immediateSocket, entry)
            if (sent) {
                runCatching { callbacks.onOpen() }
            } else {
                streams.remove(streamId, entry)
                if (entry.cancelled.compareAndSet(false, true)) {
                    runCatching { callbacks.onTransportClosed(IOException("Failed to send open frame")) }
                }
            }
        }

        return object : MuxStreamHandle {
            override val streamId: String = streamId

            override fun sendItem(value: JsonElement): Boolean {
                if (entry.cancelled.get()) return false
                val ws = synchronized(lock) { if (opened) socket else null } ?: return false
                val frame = buildJsonObject {
                    put("type", "item")
                    put("streamId", streamId)
                    put("value", value)
                }
                return runCatching { ws.send(frame.toString()) }.getOrDefault(false)
            }

            override fun sendEnd(): Boolean {
                if (entry.cancelled.get()) return false
                val ws = synchronized(lock) { if (opened) socket else null } ?: return false
                val frame = buildJsonObject {
                    put("type", "end")
                    put("streamId", streamId)
                }
                return runCatching { ws.send(frame.toString()) }.getOrDefault(false)
            }

            override fun cancel() {
                if (!entry.cancelled.compareAndSet(false, true)) return
                val removed = streams.remove(streamId)
                if (removed != null && removed.openSent) {
                    val ws = synchronized(lock) { if (opened) socket else null }
                    if (ws != null) {
                        val frame = buildJsonObject {
                            put("type", "cancel")
                            put("streamId", streamId)
                        }
                        runCatching { ws.send(frame.toString()) }
                    }
                }
            }
        }
    }

    /**
     * Закрыть текущее физическое соединение и перевести все активные потоки в закрытое состояние
     * (вызывается при `updateBaseUrl` или смене хоста).
     */
    fun reset(reason: String) {
        val oldSocket: WebSocket?
        val oldStreams: List<ActiveStream>
        val newGen: Long
        val host: String
        synchronized(lock) {
            newGen = stateMachine.nextGeneration()
            socketGen = newGen
            oldSocket = socket
            socket = null
            connecting = false
            opened = false
            fatalAuthForUrl = null
            host = lastHostId
            oldStreams = streams.values.toList()
            streams.clear()
        }
        stateMachine.transitionTo(ConnectionState.Closed(host, newGen))
        runCatching { oldSocket?.close(1000, reason) }
        val err = IOException("Mux reset: $reason")
        for (stream in oldStreams) {
            if (stream.cancelled.compareAndSet(false, true)) {
                runCatching { stream.callbacks.onTransportClosed(err) }
            }
        }
    }

    private fun ensureConnectedLocked(hostId: String) {
        if (connecting || opened) return
        val currentBase = conn.baseUrl
        val gen = stateMachine.nextGeneration()
        socketGen = gen
        if (currentBase.isBlank()) {
            stateMachine.transitionTo(ConnectionState.Degraded(hostId, gen, "empty baseUrl"))
            val pending = streams.values.toList()
            streams.clear()
            muxScope.launch {
                val err = IllegalStateException("Host baseUrl is blank")
                pending.forEach { s ->
                    if (s.cancelled.compareAndSet(false, true)) {
                        runCatching { s.callbacks.onTransportClosed(err) }
                    }
                }
            }
            return
        }
        val muxUrl = HostUrls.apiUrl(currentBase, "remote.mux")
        if (muxUrl == null) {
            stateMachine.transitionTo(ConnectionState.Degraded(hostId, gen, "invalid baseUrl"))
            val pending = streams.values.toList()
            streams.clear()
            muxScope.launch {
                val err = IllegalStateException("Host baseUrl is invalid")
                pending.forEach { s ->
                    if (s.cancelled.compareAndSet(false, true)) {
                        runCatching { s.callbacks.onTransportClosed(err) }
                    }
                }
            }
            return
        }
        connecting = true
        opened = false
        val authEpochAtConnect = conn.currentAuthEpoch()
        stateMachine.transitionTo(ConnectionState.Resolving(hostId, gen))
        stateMachine.transitionTo(ConnectionState.Handshaking(hostId, gen))
        val ws = wsClientFor(conn.client).newWebSocket(
            Request.Builder().url(muxUrl).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val toOpen: List<ActiveStream>
                    synchronized(lock) {
                        if (gen != socketGen) {
                            runCatching { webSocket.close(1000, "stale generation") }
                            return
                        }
                        socket = webSocket
                        connecting = false
                        opened = true
                        toOpen = streams.values.filter { !it.openSent && !it.cancelled.get() }
                        toOpen.forEach { it.openSent = true }
                    }
                    stateMachine.transitionTo(ConnectionState.Ready(hostId, gen))
                    for (entry in toOpen) {
                        if (sendOpenFrame(webSocket, entry)) {
                            runCatching { entry.callbacks.onOpen() }
                        } else {
                            streams.remove(entry.streamId, entry)
                            if (entry.cancelled.compareAndSet(false, true)) {
                                runCatching {
                                    entry.callbacks.onTransportClosed(IOException("Failed to send open frame"))
                                }
                            }
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val isCurrent = synchronized(lock) { gen == socketGen }
                    if (!isCurrent) return
                    runCatching {
                        val root = conn.json.parseHostJson(text) as? JsonObject ?: return@runCatching
                        val type = root.optString("type") ?: return@runCatching
                        val sid = root.optString("streamId") ?: return@runCatching
                        val target = streams[sid] ?: return@runCatching
                        if (target.cancelled.get()) return@runCatching
                        when (type) {
                            "item" -> target.callbacks.onItem(root["value"])
                            "error" -> {
                                streams.remove(target.streamId)
                                val errObj = root["error"] as? JsonObject
                                val code = errObj?.optString("code") ?: root.optString("code") ?: "mux/error"
                                val msg = errObj?.optString("message") ?: root.optString("message") ?: "stream error"
                                target.callbacks.onError(code, msg)
                            }
                            "end" -> {
                                streams.remove(target.streamId)
                                target.callbacks.onEnd()
                            }
                        }
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    runCatching { webSocket.close(1000, null) }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    handleSocketTerminated(
                        hostId = hostId,
                        gen = gen,
                        baseUrlAtConnect = currentBase,
                        authEpochAtConnect = authEpochAtConnect,
                        error = null,
                        httpCode = null,
                        reason = reason.ifBlank { "closed ($code)" },
                    )
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    handleSocketTerminated(
                        hostId = hostId,
                        gen = gen,
                        baseUrlAtConnect = currentBase,
                        authEpochAtConnect = authEpochAtConnect,
                        error = t,
                        httpCode = response?.code,
                        reason = t.message ?: "socket failure",
                    )
                }
            },
        )
        socket = ws
    }

    private fun handleSocketTerminated(
        hostId: String,
        gen: Long,
        baseUrlAtConnect: String,
        authEpochAtConnect: Long,
        error: Throwable?,
        httpCode: Int?,
        reason: String,
    ) {
        val affected: List<ActiveStream>
        synchronized(lock) {
            if (gen != socketGen) return
            socket = null
            connecting = false
            opened = false
            affected = streams.values.toList()
            streams.clear()
        }

        if (httpCode == 401 || httpCode == 403) {
            muxScope.launch {
                stateMachine.transitionTo(ConnectionState.Authenticating(hostId, gen))
                val renewed = runSuspendCatching { conn.renewAuthentication(authEpochAtConnect) }
                    .getOrDefault(false)
                if (!renewed) {
                    synchronized(lock) {
                        if (conn.baseUrl == baseUrlAtConnect) {
                            fatalAuthForUrl = baseUrlAtConnect
                        }
                    }
                    stateMachine.transitionTo(ConnectionState.FatalAuth(hostId, gen, "HTTP $httpCode"))
                } else {
                    synchronized(lock) {
                        if (fatalAuthForUrl == baseUrlAtConnect) fatalAuthForUrl = null
                    }
                    stateMachine.transitionTo(ConnectionState.Retrying(hostId, gen, attempt = 1, delayMs = 200L))
                }
                notifyStreamsClosed(affected, error ?: IllegalStateException("HTTP $httpCode"))
            }
            return
        }

        stateMachine.transitionTo(ConnectionState.Degraded(hostId, gen, reason))
        notifyStreamsClosed(affected, error)
    }

    private fun notifyStreamsClosed(affected: List<ActiveStream>, error: Throwable?) {
        for (stream in affected) {
            if (stream.cancelled.compareAndSet(false, true)) {
                runCatching { stream.callbacks.onTransportClosed(error) }
            }
        }
    }

    private fun sendOpenFrame(webSocket: WebSocket, entry: ActiveStream): Boolean {
        val open = buildJsonObject {
            put("type", "open")
            put("streamId", entry.streamId)
            put("endpoint", entry.endpoint)
            put("payload", entry.payload)
        }
        return runCatching { webSocket.send(open.toString()) }.getOrDefault(false)
    }

    companion object {
        const val REMOTE_MUX_PATH = "/api/remote.mux"
        const val DEFAULT_PING_INTERVAL_MS = 25_000L
    }
}
