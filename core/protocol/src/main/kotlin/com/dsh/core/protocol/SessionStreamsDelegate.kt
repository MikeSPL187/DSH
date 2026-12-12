package com.dsh.core.protocol

import com.dsh.core.model.SessionInfo
import com.dsh.core.model.Tr
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/**
 * Потоковые подписки (`workspace/follow`, `session/control`, `claudeCodeMods/watchBand`, `session/btw`),
 * поиск сессий и парсеры `session/list`. Выделено из [SessionsClient] для модульности (`< 700` строк).
 */
internal fun SessionsClient.workspaceFollowImpl(hostId: String): Flow<String> = callbackFlow {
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

internal suspend fun SessionsClient.searchSessionsImpl(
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
                if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code, conn.extractRpcError(body))
                return@use RemoteResult.Failure("dsh/search-failed", "HTTP ${response.code}")
            }
            val result = conn.confirmedResult(body)
                ?: return@use RemoteResult.Failure(
                    "dsh/search-rejected",
                    conn.extractRpcError(body) ?: "session/search rejected by Host",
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

internal fun SessionsClient.sessionControlImpl(hostId: String): Flow<String> = callbackFlow {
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

internal fun SessionsClient.watchClaudeCodeBandImpl(hostId: String, sessionId: String): Flow<JsonElement?> = callbackFlow {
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

internal fun SessionsClient.streamBtwImpl(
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

/** Значение `session/list` Host → сессии приложения; null — ответ не того вида. */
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
