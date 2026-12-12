package com.dsh.core.protocol

import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/** Фоновые задачи сессии (`job/list`, `job/follow`, `job/kill`). */
internal class JobsClient(private val conn: HostConnection) : JobsApi {
    private val baseUrl get() = conn.baseUrl
    private val json get() = conn.json
    private val mediaTypeJson get() = conn.mediaTypeJson

    /** Поток `job/list`: каждый кадр item — полный набор видимых задач поверх общего мультиплексора. */
    override fun jobList(hostId: String, sessionId: String): Flow<List<HostJobInfo>> =
        callbackFlow {
            val handle = conn.mux.openStream(
                hostId = hostId,
                endpoint = "job/list",
                payload = buildJsonObject {
                    put("args", buildJsonObject {
                        put("request", buildJsonObject {
                            put("sessionId", sessionId)
                        })
                    })
                },
                callbacks = MuxStreamCallbacks(
                    onItem = { valueEl ->
                        val value = valueEl as? JsonObject ?: return@MuxStreamCallbacks
                        val jobs = (value["jobs"] as? JsonArray)?.mapNotNull(::parseJobView)
                        if (jobs != null) trySend(jobs)
                    },
                    onError = { code, message -> close(IllegalStateException("job/list error ($code): $message")) },
                    onEnd = { close() },
                    onTransportClosed = { err -> close(err) },
                ),
            )
            awaitClose { handle.cancel() }
        }.buffer(Channel.CONFLATED)

    /** Поток `job/follow`: кадры opened / output / status передаются как есть поверх общего мультиплексора. */
    override fun jobFollow(
        hostId: String,
        sessionId: String?,
        jobId: String,
        from: Long?,
    ): Flow<String> = callbackFlow {
        val statusLock = Any()
        var pendingStatusFrame: String? = null
        var statusSendJob: kotlinx.coroutines.Job? = null
        val handle = conn.mux.openStream(
            hostId = hostId,
            endpoint = "job/follow",
            payload = buildJsonObject {
                put("args", buildJsonObject {
                    put("request", buildJsonObject {
                        put("jobId", jobId)
                        if (sessionId != null) put("sessionId", sessionId)
                        if (from != null) put("from", from)
                    })
                })
            },
            callbacks = MuxStreamCallbacks(
                onItem = { valueEl ->
                    val frameText = valueEl?.toString() ?: return@MuxStreamCallbacks
                    val isStatus = (valueEl as? JsonObject)?.optString("type") == "status"
                    if (trySend(frameText).isFailure && isStatus) {
                        // Гарантируем доставку финального статуса при перегрузке буфера без гонки с onEnd (DSH-134).
                        synchronized(statusLock) {
                            pendingStatusFrame = frameText
                            val prev = statusSendJob
                            statusSendJob = launch {
                                prev?.join()
                                val toSend = synchronized(statusLock) {
                                    val s = pendingStatusFrame
                                    pendingStatusFrame = null
                                    s
                                }
                                if (toSend != null) runSuspendCatching { send(toSend) }
                            }
                        }
                    }
                },
                // Пробрасываем причину ошибки подписки в close(cause), чтобы .catch показал сбой (DSH-133).
                onError = { code, message ->
                    close(IllegalStateException("job/follow error ($code): $message"))
                },
                onEnd = {
                    val inFlightJob = synchronized(statusLock) { statusSendJob }
                    launch {
                        inFlightJob?.join()
                        val trailingStatus = synchronized(statusLock) {
                            val s = pendingStatusFrame
                            pendingStatusFrame = null
                            s
                        }
                        if (trailingStatus != null) {
                            runSuspendCatching { send(trailingStatus) }
                        }
                        close()
                    }
                },
                onTransportClosed = { err -> close(err) },
            ),
        )
        awaitClose { handle.cancel() }
    }.buffer(capacity = 1024)

    /** `job/kill`: остановить фоновую задачу вручную. */
    override suspend fun killJob(
        hostId: String,
        sessionId: String,
        jobId: String,
    ): RemoteResult<String> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "job/kill")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("request", buildJsonObject {
                        put("sessionId", sessionId)
                        put("jobId", jobId)
                    })
                })
            })
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, "job", "kill")
            ?: return@withContext RemoteResult.Failure("dsh/job-kill-failed", "Invalid baseUrl")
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
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/job-kill-failed", "HTTP ${response.code}")
                }
                val result = conn.confirmedResult(body)
                if (result == null) {
                    val root = runCatching { json.parseHostJson(body) as? JsonObject }.getOrNull()
                    val error = (root?.get("result") as? JsonObject)?.get("error") as? JsonObject
                    val code = error?.optString("code") ?: "dsh/job-kill-failed"
                    val message = error?.optString("message") ?: "kill failed"
                    return@use RemoteResult.Failure(code, message)
                }
                val value = result["value"] as? JsonObject
                val outcome = value?.optString("outcome") ?: "requested"
                RemoteResult.Success(outcome)
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/job-kill-network", e.message ?: "kill failed")
        }
    }

    /** Разбор проекции JobView. */
    private fun parseJobView(element: JsonElement): HostJobInfo? {
        val obj = element as? JsonObject ?: return null
        val id = obj.optString("id") ?: return null
        return HostJobInfo(
            id = id,
            kind = obj.optString("kind").orEmpty(),
            label = obj.optString("label").orEmpty(),
            owner = obj.optString("owner"),
            status = obj.optString("status") ?: "running",
            progress = obj.optString("progress"),
            detail = obj.optString("detail"),
            startedAt = obj.optLong("startedAt") ?: 0L,
            finishedAt = obj.optLong("finishedAt"),
        )
    }
}
