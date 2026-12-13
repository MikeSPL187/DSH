package com.dsh.core.protocol

import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Терминалы Host (`terminal/...`): окружение, открытие PTY, закрытие. */
internal class TerminalClient(private val conn: HostConnection) : TerminalApi {
    private val baseUrl get() = conn.baseUrl
    private val mediaTypeJson get() = conn.mediaTypeJson

    /** Открыть (или переиспользовать) терминал и подключиться через общий мультиплексор `/api/remote.mux`. */
    override suspend fun openTerminal(
        hostId: String,
        sessionId: String,
        cols: Int,
        rows: Int,
        terminalId: String,
    ): RemoteResult<TerminalConnection> = withContext(Dispatchers.IO) {
        val createPayload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "terminal/create")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("agentId", sessionId)
                    put("request", buildJsonObject {
                        put("id", terminalId)
                        put("cols", cols)
                        put("rows", rows)
                    })
                })
            })
        }.toString()
        val createUrl = HostUrls.apiUrl(baseUrl, "terminal", "create")
            ?: return@withContext RemoteResult.Failure("dsh/terminal-create", "Invalid baseUrl")
        val buildCreateRequest = {
            Request.Builder()
                .url(createUrl)
                .post(createPayload.toRequestBody(mediaTypeJson))
                .build()
        }
        val createError = runSuspendCatching {
            conn.executeWithAuth(buildCreateRequest, retryOnAuth = true).use { response ->
                val body = response.body?.string().orEmpty()
                when {
                    !response.isSuccessful && conn.isAuthFailureCode(response.code) ->
                        conn.authFailure(response.code, conn.extractRpcError(body))
                    !response.isSuccessful -> RemoteResult.Failure(
                        "dsh/terminal-create",
                        conn.extractRpcError(body) ?: "HTTP ${response.code}",
                    )
                    conn.confirmedResult(body) == null -> RemoteResult.Failure(
                        "dsh/terminal-create",
                        conn.extractRpcError(body) ?: "terminal/create did not confirm ok=true",
                    )
                    else -> null
                }
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/terminal-create-network", e.message ?: "terminal create failed")
        }
        if (createError != null) return@withContext createError

        // Коалесирующая очередь типизированных кадров: последовательные `output`-чанки сливаются с сохранением хвоста,
        // без двойной JSON-сериализации/десериализации (`OPT-13`, DSH-068, DSH-071).
        val queueLock = Any()
        val pendingFrames = ArrayDeque<Any>() // TerminalFrame | StringBuilder (coalesced output data)
        val wakeSignal = Channel<Unit>(capacity = Channel.CONFLATED)
        val maxCoalescedOutputChars = 512 * 1024
        val sequence = AtomicInteger(1)
        val closed = AtomicBoolean(false)
        val streamClosed = AtomicBoolean(false)
        val opened = CompletableDeferred<Unit>()
        lateinit var streamHandle: MuxStreamHandle

        fun enqueueControl(frame: TerminalFrame) {
            synchronized(queueLock) { pendingFrames.addLast(frame) }
            wakeSignal.trySend(Unit)
        }

        fun enqueueOutput(data: String) {
            if (data.isEmpty()) return
            synchronized(queueLock) {
                val tail = pendingFrames.lastOrNull() as? StringBuilder
                val target = tail ?: StringBuilder(minOf(data.length, 4096)).also { pendingFrames.addLast(it) }
                target.append(data)
                if (target.length > maxCoalescedOutputChars) {
                    target.delete(0, target.length - maxCoalescedOutputChars)
                }
            }
            wakeSignal.trySend(Unit)
        }

        fun finishStream(errorMessage: String? = null) {
            // Атомарно кладём финальные error/closed и ставим streamClosed=true под queueLock, чтобы читатель не вышел раньше (P1-1).
            val shouldClose = synchronized(queueLock) {
                if (!streamClosed.compareAndSet(false, true)) return@synchronized false
                if (errorMessage != null) {
                    pendingFrames.addLast(TerminalFrame.Error(errorMessage))
                }
                pendingFrames.addLast(TerminalFrame.Closed)
                true
            }
            if (shouldClose) {
                wakeSignal.trySend(Unit)
                wakeSignal.close()
            }
        }

        streamHandle = conn.mux.openStream(
            hostId = hostId,
            endpoint = "terminal/attach",
            payload = buildJsonObject {
                put("args", buildJsonObject {
                    put("agentId", sessionId)
                    put("id", terminalId)
                })
            },
            callbacks = MuxStreamCallbacks(
                onOpen = {
                    opened.complete(Unit)
                },
                onItem = { value ->
                    val obj = value as? JsonObject ?: return@MuxStreamCallbacks
                    when (obj.optString("type")) {
                        "output" -> enqueueOutput(obj.optString("data").orEmpty())
                        "snapshot" -> {
                            val info = obj["info"] as? JsonObject
                            val writable = (obj["writable"] as? JsonPrimitive)?.booleanOrNull
                                ?: (obj["writable"]?.toString() == "true")
                            val exited = info?.optString("state") == "exited"
                            val echo = (obj["echo"] as? JsonPrimitive)?.booleanOrNull
                                ?: (info?.get("echo") as? JsonPrimitive)?.booleanOrNull
                            enqueueControl(
                                TerminalFrame.Snapshot(
                                    screen = obj.optString("screen").orEmpty(),
                                    writable = writable,
                                    exited = exited,
                                    echo = echo,
                                ),
                            )
                        }
                        "state" -> {
                            val info = obj["info"] as? JsonObject
                            val writable = (obj["writable"] as? JsonPrimitive)?.booleanOrNull
                                ?: (obj["writable"]?.toString() == "true")
                            val exited = info?.optString("state") == "exited"
                            val echo = (obj["echo"] as? JsonPrimitive)?.booleanOrNull
                                ?: (info?.get("echo") as? JsonPrimitive)?.booleanOrNull
                            enqueueControl(TerminalFrame.State(writable = writable, exited = exited, echo = echo))
                        }
                        "closed" -> enqueueControl(TerminalFrame.Closed)
                        "error" -> enqueueControl(TerminalFrame.Error(obj.optString("message").orEmpty()))
                    }
                },
                onError = { _, message ->
                    if (!opened.isCompleted) {
                        opened.completeExceptionally(IllegalStateException(message))
                    }
                    finishStream(message)
                },
                onEnd = {
                    if (!opened.isCompleted) {
                        opened.completeExceptionally(IllegalStateException("terminal stream ended before open"))
                    }
                    finishStream(null)
                },
                onTransportClosed = { err ->
                    if (!opened.isCompleted) {
                        opened.completeExceptionally(err ?: IllegalStateException("terminal socket failed"))
                    }
                    finishStream(err?.message ?: if (err != null) "terminal socket failed" else null)
                },
            ),
        )

        val typedFramesFlow: Flow<TerminalFrame> = flow {
            while (true) {
                val next: TerminalFrame? = synchronized(queueLock) {
                    val item = pendingFrames.removeFirstOrNull()
                    when (item) {
                        is TerminalFrame -> item
                        is StringBuilder -> TerminalFrame.Output(item.toString())
                        else -> null
                    }
                }
                if (next != null) {
                    emit(next)
                    continue
                }
                val done = synchronized(queueLock) { streamClosed.get() && pendingFrames.isEmpty() }
                if (done) break
                if (wakeSignal.receiveCatching().isClosed) {
                    val hasMore = synchronized(queueLock) { pendingFrames.isNotEmpty() }
                    if (!hasMore) break
                }
            }
        }

        val framesFlow: Flow<String> = typedFramesFlow.map { frame ->
            when (frame) {
                is TerminalFrame.Output -> buildJsonObject {
                    put("type", "output")
                    put("data", frame.data)
                }.toString()
                is TerminalFrame.Snapshot -> buildJsonObject {
                    put("type", "snapshot")
                    put("screen", frame.screen)
                    put("writable", frame.writable)
                    frame.echo?.let { put("echo", it) }
                    if (frame.exited) put("info", buildJsonObject { put("state", "exited") })
                }.toString()
                is TerminalFrame.State -> buildJsonObject {
                    put("type", "state")
                    put("writable", frame.writable)
                    frame.echo?.let { put("echo", it) }
                    if (frame.exited) put("info", buildJsonObject { put("state", "exited") })
                }.toString()
                is TerminalFrame.Error -> buildJsonObject {
                    put("type", "error")
                    put("message", frame.message)
                }.toString()
                TerminalFrame.Closed -> "{\"type\":\"closed\"}"
            }
        }

        val handle = object : TerminalConnection {
            override val frames: Flow<String> = framesFlow
            override val typedFrames: Flow<TerminalFrame> = typedFramesFlow

            override fun write(data: String): Boolean {
                if (closed.get() || streamClosed.get()) return false
                val seq = sequence.getAndIncrement()
                return streamHandle.sendItem(
                    buildJsonObject {
                        put("type", "write")
                        put("sequence", seq)
                        put("data", data)
                    },
                )
            }

            override fun resize(cols: Int, rows: Int) {
                if (closed.get() || streamClosed.get()) return
                val seq = sequence.getAndIncrement()
                streamHandle.sendItem(
                    buildJsonObject {
                        put("type", "resize")
                        put("sequence", seq)
                        put("cols", cols)
                        put("rows", rows)
                    },
                )
            }

            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                streamHandle.cancel()
                finishStream(null)
            }
        }

        val openResult = try {
            runSuspendCatching {
                withTimeoutOrNull(TERMINAL_OPEN_TIMEOUT_MS) { opened.await() }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            handle.close()
            throw ce
        }
        val openedOk = openResult.isSuccess && openResult.getOrNull() != null
        if (!openedOk) {
            handle.close()
            val reason = openResult.exceptionOrNull()?.message ?: "terminal open timed out"
            return@withContext RemoteResult.Failure("dsh/terminal-open-failed", reason)
        }
        RemoteResult.Success(handle)
    }

    /** `terminal/close`. */
    override suspend fun closeTerminal(
        hostId: String,
        sessionId: String,
        id: String,
    ): RemoteResult<Boolean> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "terminal/close")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("agentId", sessionId)
                    put("id", id)
                })
            })
        }.toString()
        val closeUrl = HostUrls.apiUrl(baseUrl, "terminal", "close")
            ?: return@withContext RemoteResult.Failure("dsh/terminal-close", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(closeUrl)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val body = response.body?.string().orEmpty()
                when {
                    !response.isSuccessful && conn.isAuthFailureCode(response.code) ->
                        conn.authFailure(response.code, conn.extractRpcError(body))
                    !response.isSuccessful -> RemoteResult.Failure(
                        "dsh/terminal-close",
                        conn.extractRpcError(body) ?: "HTTP ${response.code}",
                    )
                    conn.confirmedResult(body) == null -> RemoteResult.Failure(
                        "dsh/terminal-close",
                        conn.extractRpcError(body) ?: "terminal/close rejected",
                    )
                    else -> RemoteResult.Success(true)
                }
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/terminal-close-network", e.message ?: "terminal close failed")
        }
    }

    private companion object {
        const val TERMINAL_OPEN_TIMEOUT_MS = 5_000L
    }
}
