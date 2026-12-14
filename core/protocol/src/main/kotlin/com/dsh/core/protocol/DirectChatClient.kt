package com.dsh.core.protocol

import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Прямой многоходовый потоковый клиент к LLM-провайдерам (OpenAI-compat / Anthropic / Gemini)
 * через OkHttp без запуска Linux/`proot`.
 */
class DirectChatClient internal constructor(
    private val baseClient: OkHttpClient,
    private val allowLoopbackOverride: Boolean,
) {
    constructor(baseClient: OkHttpClient = OkHttpClient()) : this(baseClient, false)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun streamChat(
        profile: DirectLlmProfile,
        apiKey: String,
        messages: List<DirectTurnMessage>,
        systemPrompt: String = DirectChatDefaults.MINIMAL_SYSTEM_PROMPT,
        temperature: Double? = null,
        maxTokens: Int? = null,
    ): Flow<DirectStreamEvent> = callbackFlow {
        val activeCall = AtomicReference<Call?>(null)
        val activeRelay = AtomicReference<LanCleartextBridge.RelaySession?>(null)
        val allowLoopback = profile.isLocalOllama || allowLoopbackOverride
        val allowLan = profile.allowLan

        val job = launch(Dispatchers.IO) {
            val resolved = DirectChatDefaults.resolveDirectUrl(
                baseUrl = profile.baseUrl,
                protocol = profile.protocol,
                modelId = profile.modelId,
                stream = true,
            )
            val safeUrl = resolved?.let {
                PublicNetGuard.validateLanOrRemoteHttpUrl(
                    url = it,
                    allowLoopback = allowLoopback,
                    allowLan = allowLan,
                )
            }
            if (safeUrl == null) {
                trySend(DirectStreamEvent.Failed(0, "Blocked or invalid provider URL"))
                close()
                return@launch
            }
            val isHttp = safeUrl.startsWith("http://", ignoreCase = true)

            try {
                val relay = LanCleartextBridge.openIfNeeded(
                    url = safeUrl,
                    allowLan = allowLan,
                    dns = baseClient.dns,
                )
                activeRelay.set(relay)
                relay.use { session ->
                    val client = LanCleartextBridge.configureClientBuilder(
                        baseClient = baseClient,
                        relay = session,
                        allowLoopback = allowLoopback,
                        allowLan = allowLan,
                        isHttp = isHttp,
                    )
                        .connectTimeout(15, TimeUnit.SECONDS)
                        .readTimeout(90, TimeUnit.SECONDS)
                        .writeTimeout(30, TimeUnit.SECONDS)
                        .build()

                    val payload = buildRequestPayload(profile, messages, systemPrompt, temperature, maxTokens)
                    val reqBuilder = Request.Builder()
                        .also { session.applyTo(it) }
                        .header("Accept", "text/event-stream")
                        .header("Content-Type", "application/json")
                        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

                    when (profile.protocol) {
                        DirectLlmProtocol.OPENAI_COMPAT -> {
                            if (apiKey.isNotBlank()) {
                                reqBuilder.header("Authorization", "Bearer $apiKey")
                            }
                        }
                        DirectLlmProtocol.ANTHROPIC -> {
                            reqBuilder.header("x-api-key", apiKey)
                            reqBuilder.header("anthropic-version", "2023-06-01")
                        }
                        DirectLlmProtocol.GEMINI -> {
                            if (apiKey.isNotBlank()) {
                                reqBuilder.header("x-goog-api-key", apiKey)
                            }
                        }
                    }

                    val call = client.newCall(reqBuilder.build())
                    activeCall.set(call)

                    call.execute().use { response ->
                        if (response.code in 300..399) {
                            trySend(DirectStreamEvent.Failed(response.code, "Redirects are not allowed"))
                            return@use
                        }
                        val body = response.body
                        if (!response.isSuccessful) {
                            val rawErr = body?.let { readBoundedString(it, MAX_ERROR_BYTES) }.orEmpty()
                            val msg = extractErrorMessage(rawErr) ?: "HTTP ${response.code}"
                            trySend(DirectStreamEvent.Failed(response.code, SecretScrubber.scrub(msg)))
                            return@use
                        }
                        if (body == null) {
                            trySend(DirectStreamEvent.Failed(response.code, "Empty response body"))
                            return@use
                        }

                        val contentType = response.header("Content-Type").orEmpty().lowercase()
                        if ("application/json" in contentType && "text/event-stream" !in contentType) {
                            val rawJson = readBoundedString(body, BoundedSseReader.DEFAULT_MAX_TOTAL_CHARS)
                            handleSingleJsonResponse(profile.protocol, response.code, rawJson) { event ->
                                trySend(event)
                            }
                            return@use
                        }

                        var lastFinishReason: String? = null
                        var terminalEmitted = false
                        BoundedSseReader.read(body) { sse ->
                            if (terminalEmitted) return@read
                            val data = sse.data.trim()
                            if (data.isEmpty()) return@read
                            if (data == "[DONE]") {
                                terminalEmitted = true
                                trySend(DirectStreamEvent.Completed(lastFinishReason))
                                return@read
                            }
                            parseSsePayload(
                                protocol = profile.protocol,
                                eventName = sse.event,
                                data = data,
                                httpCode = response.code,
                                onFinishReason = { lastFinishReason = it },
                                onEmit = { ev ->
                                    if (ev is DirectStreamEvent.Completed || ev is DirectStreamEvent.Failed) {
                                        terminalEmitted = true
                                    }
                                    trySend(ev)
                                },
                            )
                        }
                        if (!terminalEmitted) {
                            trySend(DirectStreamEvent.Completed(lastFinishReason))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val safeMsg = SecretScrubber.scrub(e.message ?: e::class.java.simpleName)
                trySend(DirectStreamEvent.Failed(0, safeMsg))
            } finally {
                activeCall.set(null)
                activeRelay.getAndSet(null)?.close()
                close()
            }
        }

        awaitClose {
            activeCall.getAndSet(null)?.cancel()
            activeRelay.getAndSet(null)?.close()
            job.cancel()
        }
    }

    suspend fun completeOnce(
        profile: DirectLlmProfile,
        apiKey: String,
        messages: List<DirectTurnMessage>,
        systemPrompt: String = DirectChatDefaults.MINIMAL_SYSTEM_PROMPT,
        temperature: Double? = null,
        maxTokens: Int? = null,
    ): Result<String> = runSuspendCatching {
        val textOut = StringBuilder()
        var failure: DirectStreamEvent.Failed? = null
        streamChat(profile, apiKey, messages, systemPrompt, temperature, maxTokens).collect { ev ->
            when (ev) {
                is DirectStreamEvent.TextDelta -> textOut.append(ev.text)
                is DirectStreamEvent.ThinkingDelta -> Unit
                is DirectStreamEvent.Completed -> Unit
                is DirectStreamEvent.Failed -> failure = ev
            }
        }
        failure?.let { throw IllegalStateException("HTTP ${it.httpCode}: ${it.message}") }
        textOut.toString()
    }

    private fun buildRequestPayload(
        profile: DirectLlmProfile,
        messages: List<DirectTurnMessage>,
        systemPrompt: String,
        temperature: Double?,
        maxTokens: Int?,
    ): JsonObject = when (profile.protocol) {
        DirectLlmProtocol.OPENAI_COMPAT -> buildOpenAiPayload(profile, messages, systemPrompt, temperature, maxTokens)
        DirectLlmProtocol.ANTHROPIC -> buildAnthropicPayload(profile, messages, systemPrompt, temperature, maxTokens)
        DirectLlmProtocol.GEMINI -> buildGeminiPayload(messages, systemPrompt, temperature, maxTokens)
    }

    private fun formatTurnText(turn: DirectTurnMessage): String {
        val cleanText = SecretScrubber.scrub(turn.text)
        val quote = turn.quote ?: return cleanText
        val cleanExcerpt = SecretScrubber.scrub(quote.excerpt.take(400))
        val cleanAuthor = SecretScrubber.scrub(quote.authorLabel.take(64))
        return if (cleanText.isBlank()) {
            "[Quote ($cleanAuthor): \"$cleanExcerpt\"]"
        } else {
            "[Quote ($cleanAuthor): \"$cleanExcerpt\"]\n\n$cleanText"
        }
    }

    private fun buildOpenAiPayload(
        profile: DirectLlmProfile,
        messages: List<DirectTurnMessage>,
        systemPrompt: String,
        temperature: Double?,
        maxTokens: Int?,
    ): JsonObject = buildJsonObject {
        put("model", profile.modelId)
        put("stream", true)
        if (temperature != null) put("temperature", temperature)
        if (maxTokens != null) put("max_tokens", maxTokens)
        put("messages", buildJsonArray {
            val cleanSystem = SecretScrubber.scrub(systemPrompt).trim()
            if (cleanSystem.isNotEmpty()) {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", cleanSystem)
                })
            }
            val normalizedTurns = normalizeConsecutiveUserTurns(messages)
            for (turn in normalizedTurns) {
                val role = when (turn.role.lowercase()) {
                    "assistant", "model" -> "assistant"
                    "system" -> "system"
                    else -> "user"
                }
                val text = formatTurnText(turn)
                add(buildJsonObject {
                    put("role", role)
                    if (turn.imageParts.isEmpty()) {
                        put("content", text)
                    } else {
                        put("content", buildJsonArray {
                            if (text.isNotEmpty()) {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", text)
                                })
                            }
                            for (img in turn.imageParts) {
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject {
                                        put("url", "data:${img.mediaType};base64,${img.base64}")
                                    })
                                })
                            }
                        })
                    }
                })
            }
        })
    }

    private fun normalizeConsecutiveUserTurns(messages: List<DirectTurnMessage>): List<DirectTurnMessage> {
        if (messages.size < 2) return messages
        val out = ArrayList<DirectTurnMessage>(messages.size)
        for (turn in messages) {
            val isUser = !turn.role.equals("assistant", ignoreCase = true) &&
                !turn.role.equals("model", ignoreCase = true) &&
                !turn.role.equals("system", ignoreCase = true)
            val prev = out.lastOrNull()
            val prevIsUser = prev != null &&
                !prev.role.equals("assistant", ignoreCase = true) &&
                !prev.role.equals("model", ignoreCase = true) &&
                !prev.role.equals("system", ignoreCase = true)
            if (isUser && prevIsUser) {
                val mergedText = listOf(formatTurnText(prev), formatTurnText(turn))
                    .filter { it.isNotBlank() }
                    .joinToString("\n\n")
                out[out.lastIndex] = DirectTurnMessage(
                    role = "user",
                    text = mergedText,
                    quote = null,
                    imageParts = prev.imageParts + turn.imageParts,
                )
            } else {
                out.add(turn)
            }
        }
        return out
    }

    private fun buildAnthropicPayload(
        profile: DirectLlmProfile,
        messages: List<DirectTurnMessage>,
        systemPrompt: String,
        temperature: Double?,
        maxTokens: Int?,
    ): JsonObject = buildJsonObject {
        put("model", profile.modelId)
        put("stream", true)
        put("max_tokens", maxTokens ?: 4096)
        if (temperature != null) put("temperature", temperature)
        val systemParts = ArrayList<String>(2)
        SecretScrubber.scrub(systemPrompt).trim().takeIf { it.isNotEmpty() }?.let { systemParts.add(it) }
        for (turn in messages) {
            if (turn.role.equals("system", ignoreCase = true)) {
                SecretScrubber.scrub(turn.text).trim().takeIf { it.isNotEmpty() }?.let { systemParts.add(it) }
            }
        }
        if (systemParts.isNotEmpty()) {
            put("system", systemParts.joinToString("\n\n"))
        }
        put("messages", buildJsonArray {
            for (turn in messages) {
                if (turn.role.equals("system", ignoreCase = true)) continue
                val role = if (turn.role.equals("assistant", ignoreCase = true) || turn.role.equals("model", ignoreCase = true)) {
                    "assistant"
                } else {
                    "user"
                }
                val text = formatTurnText(turn)
                add(buildJsonObject {
                    put("role", role)
                    if (turn.imageParts.isEmpty()) {
                        put("content", text)
                    } else {
                        put("content", buildJsonArray {
                            for (img in turn.imageParts) {
                                add(buildJsonObject {
                                    put("type", "image")
                                    put("source", buildJsonObject {
                                        put("type", "base64")
                                        put("media_type", img.mediaType)
                                        put("data", img.base64)
                                    })
                                })
                            }
                            if (text.isNotEmpty()) {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", text)
                                })
                            }
                        })
                    }
                })
            }
        })
    }

    private fun buildGeminiPayload(
        messages: List<DirectTurnMessage>,
        systemPrompt: String,
        temperature: Double?,
        maxTokens: Int?,
    ): JsonObject = buildJsonObject {
        val systemParts = ArrayList<String>(2)
        SecretScrubber.scrub(systemPrompt).trim().takeIf { it.isNotEmpty() }?.let { systemParts.add(it) }
        for (turn in messages) {
            if (turn.role.equals("system", ignoreCase = true)) {
                SecretScrubber.scrub(turn.text).trim().takeIf { it.isNotEmpty() }?.let { systemParts.add(it) }
            }
        }
        if (systemParts.isNotEmpty()) {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", systemParts.joinToString("\n\n")) })
                })
            })
        }
        put("contents", buildJsonArray {
            for (turn in messages) {
                if (turn.role.equals("system", ignoreCase = true)) continue
                val role = if (turn.role.equals("assistant", ignoreCase = true) || turn.role.equals("model", ignoreCase = true)) {
                    "model"
                } else {
                    "user"
                }
                val text = formatTurnText(turn)
                add(buildJsonObject {
                    put("role", role)
                    put("parts", buildJsonArray {
                        for (img in turn.imageParts) {
                            add(buildJsonObject {
                                put("inlineData", buildJsonObject {
                                    put("mimeType", img.mediaType)
                                    put("data", img.base64)
                                })
                            })
                        }
                        if (text.isNotEmpty() || turn.imageParts.isEmpty()) {
                            add(buildJsonObject { put("text", text) })
                        }
                    })
                })
            }
        })
        if (temperature != null || maxTokens != null) {
            put("generationConfig", buildJsonObject {
                if (temperature != null) put("temperature", temperature)
                if (maxTokens != null) put("maxOutputTokens", maxTokens)
            })
        }
    }

    private fun parseSsePayload(
        protocol: DirectLlmProtocol,
        eventName: String?,
        data: String,
        httpCode: Int,
        onFinishReason: (String) -> Unit,
        onEmit: (DirectStreamEvent) -> Unit,
    ) {
        val root = runCatching { json.parseHostJson(data) as? JsonObject }.getOrNull() ?: return
        (root["error"] as? JsonObject)?.let { errObj ->
            val msg = errObj.optString("message") ?: errObj.optString("type") ?: "Stream error"
            onEmit(DirectStreamEvent.Failed(httpCode, SecretScrubber.scrub(msg)))
            return
        }
        when (protocol) {
            DirectLlmProtocol.OPENAI_COMPAT -> {
                val choices = root["choices"] as? JsonArray ?: return
                val first = choices.firstOrNull() as? JsonObject ?: return
                first.optString("finish_reason")?.let(onFinishReason)
                val delta = first["delta"] as? JsonObject ?: return
                val reasoning = delta.optString("reasoning_content") ?: delta.optString("reasoning")
                if (!reasoning.isNullOrEmpty()) onEmit(DirectStreamEvent.ThinkingDelta(reasoning))
                val content = delta.optString("content")
                if (!content.isNullOrEmpty()) onEmit(DirectStreamEvent.TextDelta(content))
            }
            DirectLlmProtocol.ANTHROPIC -> {
                val type = root.optString("type") ?: eventName.orEmpty()
                when (type) {
                    "content_block_delta" -> {
                        val delta = root["delta"] as? JsonObject ?: return
                        when (delta.optString("type")) {
                            "thinking_delta" -> delta.optString("thinking")?.takeIf { it.isNotEmpty() }?.let {
                                onEmit(DirectStreamEvent.ThinkingDelta(it))
                            }
                            "text_delta" -> delta.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                                onEmit(DirectStreamEvent.TextDelta(it))
                            }
                        }
                    }
                    "message_delta" -> {
                        (root["delta"] as? JsonObject)?.optString("stop_reason")?.let(onFinishReason)
                    }
                    "message_stop" -> {
                        onEmit(DirectStreamEvent.Completed(null))
                    }
                }
            }
            DirectLlmProtocol.GEMINI -> {
                val candidates = root["candidates"] as? JsonArray ?: return
                val first = candidates.firstOrNull() as? JsonObject ?: return
                first.optString("finishReason")?.let(onFinishReason)
                val content = first["content"] as? JsonObject ?: return
                val parts = content["parts"] as? JsonArray ?: return
                for (item in parts) {
                    val part = item as? JsonObject ?: continue
                    val text = part.optString("text")?.takeIf { it.isNotEmpty() } ?: continue
                    if (part.isStrictTrue("thought")) {
                        onEmit(DirectStreamEvent.ThinkingDelta(text))
                    } else {
                        onEmit(DirectStreamEvent.TextDelta(text))
                    }
                }
            }
        }
    }

    private fun handleSingleJsonResponse(
        protocol: DirectLlmProtocol,
        httpCode: Int,
        raw: String,
        onEmit: (DirectStreamEvent) -> Unit,
    ) {
        val root = runCatching { json.parseHostJson(raw) as? JsonObject }.getOrNull()
        if (root == null) {
            onEmit(DirectStreamEvent.Failed(httpCode, "Invalid JSON response"))
            return
        }
        (root["error"] as? JsonObject)?.let { err ->
            onEmit(DirectStreamEvent.Failed(httpCode, SecretScrubber.scrub(err.optString("message") ?: "Error")))
            return
        }
        when (protocol) {
            DirectLlmProtocol.OPENAI_COMPAT -> {
                val first = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
                val msg = first?.get("message") as? JsonObject
                msg?.optString("reasoning_content")?.takeIf { it.isNotEmpty() }?.let { onEmit(DirectStreamEvent.ThinkingDelta(it)) }
                msg?.optString("content")?.takeIf { it.isNotEmpty() }?.let { onEmit(DirectStreamEvent.TextDelta(it)) }
                onEmit(DirectStreamEvent.Completed(first?.optString("finish_reason")))
            }
            DirectLlmProtocol.ANTHROPIC -> {
                val content = root["content"] as? JsonArray
                content?.forEach { el ->
                    val block = el as? JsonObject ?: return@forEach
                    when (block.optString("type")) {
                        "thinking" -> block.optString("thinking")?.takeIf { it.isNotEmpty() }?.let { onEmit(DirectStreamEvent.ThinkingDelta(it)) }
                        "text" -> block.optString("text")?.takeIf { it.isNotEmpty() }?.let { onEmit(DirectStreamEvent.TextDelta(it)) }
                    }
                }
                onEmit(DirectStreamEvent.Completed(root.optString("stop_reason")))
            }
            DirectLlmProtocol.GEMINI -> {
                val first = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
                val parts = (first?.get("content") as? JsonObject)?.get("parts") as? JsonArray
                parts?.forEach { el ->
                    val part = el as? JsonObject ?: return@forEach
                    val text = part.optString("text")?.takeIf { it.isNotEmpty() } ?: return@forEach
                    if (part.isStrictTrue("thought")) onEmit(DirectStreamEvent.ThinkingDelta(text))
                    else onEmit(DirectStreamEvent.TextDelta(text))
                }
                onEmit(DirectStreamEvent.Completed(first?.optString("finishReason")))
            }
        }
    }

    private fun extractErrorMessage(raw: String): String? {
        if (raw.isBlank()) return null
        val obj = runCatching { json.parseHostJson(raw) as? JsonObject }.getOrNull()
        val err = (obj?.get("error") as? JsonObject) ?: obj
        return err?.optString("message")?.takeIf { it.isNotBlank() }
            ?: (obj?.get("error") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: raw.trim().take(240)
    }

    private fun readBoundedString(body: okhttp3.ResponseBody, maxBytes: Int): String {
        val source = body.source()
        val out = okio.Buffer()
        while (!source.exhausted() && out.size < maxBytes.toLong()) {
            val toRead = minOf(8192L, maxBytes.toLong() - out.size)
            val read = source.read(out, toRead)
            if (read <= 0L) break
        }
        return out.readUtf8()
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val MAX_ERROR_BYTES = 4096
    }
}
