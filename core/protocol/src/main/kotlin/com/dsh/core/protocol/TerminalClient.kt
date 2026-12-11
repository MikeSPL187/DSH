package com.dsh.core.protocol

import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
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

        val frames = MutableSharedFlow<String>(
            replay = 16,
            extraBufferCapacity = 240,
        )
        val sequence = AtomicInteger(1)
        val closed = AtomicBoolean(false)
        val opened = CompletableDeferred<Unit>()
        lateinit var streamHandle: MuxStreamHandle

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
                    value?.let { frames.tryEmit(it.toString()) }
                },
                onError = { _, message ->
                    if (!opened.isCompleted) {
                        opened.completeExceptionally(IllegalStateException(message))
                    }
                    frames.tryEmit(
                        buildJsonObject {
                            put("type", "error")
                            put("message", message)
                        }.toString(),
                    )
                    frames.tryEmit("{\"type\":\"closed\"}")
                },
                onEnd = {
                    if (!opened.isCompleted) {
                        opened.completeExceptionally(IllegalStateException("terminal stream ended before open"))
                    }
                    frames.tryEmit("{\"type\":\"closed\"}")
                },
                onTransportClosed = { err ->
                    if (!opened.isCompleted) {
                        opened.completeExceptionally(err ?: IllegalStateException("terminal socket failed"))
                    }
                    if (err != null) {
                        frames.tryEmit(
                            "{\"type\":\"error\",\"message\":" +
                                JsonPrimitive(err.message ?: "terminal socket failed").toString() +
                                "}",
                        )
                    }
                    frames.tryEmit("{\"type\":\"closed\"}")
                },
            ),
        )

        val handle = object : TerminalConnection {
            override val frames: Flow<String> = frames

            override fun write(data: String) {
                if (closed.get()) return
                val seq = sequence.getAndIncrement()
                streamHandle.sendItem(
                    buildJsonObject {
                        put("type", "write")
                        put("sequence", seq)
                        put("data", data)
                    },
                )
            }

            override fun resize(cols: Int, rows: Int) {
                if (closed.get()) return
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
            }
        }

        val openResult = runSuspendCatching {
            withTimeoutOrNull(TERMINAL_OPEN_TIMEOUT_MS) { opened.await() }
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
            ?: return@withContext RemoteResult.Success(false)
        val buildRequest = {
            Request.Builder()
                .url(closeUrl)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val ok = response.isSuccessful && conn.confirmedResult(response.body?.string().orEmpty()) != null
                RemoteResult.Success(ok)
            }
        }.getOrElse {
            RemoteResult.Success(false)
        }
    }

    private companion object {
        const val TERMINAL_OPEN_TIMEOUT_MS = 5_000L
    }
}
