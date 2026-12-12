package com.dsh.ai

import com.dsh.DEEPSEEK_VAULT_REF
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.runtime.host.SecretScrubber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/**
 * Модельно-независимый потоковый SSE-клиент для быстрых запросов приложения
 * (`/btw` fallback, коммит-сообщения, объяснение терминала, описание PR).
 *
 * Поддерживает протоколы:
 * - [Protocol.OPENAI_COMPAT] (DeepSeek, OpenAI, Kimi, Qwen, MiniMax, OpenAI-совместимые);
 * - [Protocol.ANTHROPIC] (Anthropic Messages API `content_block_delta`);
 * - [Protocol.GEMINI] (Google Gemini `streamGenerateContent?alt=sse`).
 *
 * Перед отправкой весь пользовательский контекст проходит через [SecretScrubber.scrub],
 * а входящие SSE JSON-фрагменты разбираются строго через [parseBoundedJson].
 */
object QuickLlm {

    enum class Protocol {
        OPENAI_COMPAT,
        ANTHROPIC,
        GEMINI,
    }

    data class Endpoint(
        val protocol: Protocol,
        val url: String,
        val model: String,
        val vaultRef: String,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val MAX_RESPONSE_CHARS = 256 * 1024

    val DEFAULT_ENDPOINTS: List<Endpoint> = listOf(
        Endpoint(Protocol.OPENAI_COMPAT, "https://api.deepseek.com/chat/completions", "deepseek-chat", DEEPSEEK_VAULT_REF),
        Endpoint(Protocol.ANTHROPIC, "https://api.anthropic.com/v1/messages", "claude-sonnet-4-5", "ANTHROPIC_API_KEY"),
        Endpoint(Protocol.OPENAI_COMPAT, "https://api.openai.com/v1/chat/completions", "gpt-4.1-mini", "OPENAI_API_KEY"),
        Endpoint(Protocol.GEMINI, "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", "gemini-2.5-flash", "GOOGLE_API_KEY"),
        Endpoint(Protocol.GEMINI, "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", "gemini-2.5-flash", "GEMINI_API_KEY"),
    )

    /**
     * Выбрать доступный профиль. Если пользователь явно передал [preferred],
     * негласная смена провайдера запрещена (при отсутствии ключа возвращается null).
     */
    fun resolveEndpoint(preferred: Endpoint? = null): Endpoint? {
        if (preferred != null) return preferred.takeIf { ApiKeyVault.has(it.vaultRef) }
        return DEFAULT_ENDPOINTS.firstOrNull { ApiKeyVault.has(it.vaultRef) }
    }

    /**
     * Выполнить быстрый потоковый запрос через активный провайдер (или указанный [endpoint]).
     * Совместим по возвращаемому типу с [DeepSeekQuick.Outcome].
     */
    suspend fun ask(
        system: String,
        user: String,
        maxTokens: Int,
        endpoint: Endpoint? = null,
        onText: (String) -> Unit = {},
    ): DeepSeekQuick.Outcome = withContext(Dispatchers.IO) {
        val target = resolveEndpoint(endpoint) ?: return@withContext DeepSeekQuick.Outcome.NoKey
        var text = ""
        val scrubbedSystem = SecretScrubber.scrub(system)
        val scrubbedUser = SecretScrubber.scrub(user)
        val code = ApiKeyVault.use(target.vaultRef) { key ->
            runSuspendCatching {
                stream(target, key, scrubbedSystem, scrubbedUser, maxTokens) { acc ->
                    text = acc
                    onText(acc)
                }
            }.getOrElse { -1 }
        }
        when (code) {
            null -> DeepSeekQuick.Outcome.NoKey
            in 200..299 -> DeepSeekQuick.Outcome.Ok(text)
            401, 403 -> DeepSeekQuick.Outcome.BadKey
            402 -> DeepSeekQuick.Outcome.NoBalance
            else -> DeepSeekQuick.Outcome.Offline
        }
    }

    /** Извлечь текстовую дельту из одного `data:` JSON-события SSE по протоколу [protocol]. */
    fun parseSseDelta(protocol: Protocol, dataJson: String): String {
        val trimmed = dataJson.trim()
        if (trimmed.isEmpty() || trimmed == "[DONE]") return ""
        val obj = runCatching { json.parseBoundedJson(trimmed).jsonObject }.getOrNull() ?: return ""
        return when (protocol) {
            Protocol.OPENAI_COMPAT -> parseOpenAiDelta(obj)
            Protocol.ANTHROPIC -> parseAnthropicDelta(obj)
            Protocol.GEMINI -> parseGeminiDelta(obj)
        }
    }

    internal fun parseOpenAiDelta(obj: JsonObject): String {
        val choices = obj["choices"] as? JsonArray ?: return ""
        val first = choices.firstOrNull() as? JsonObject ?: return ""
        val delta = first["delta"] as? JsonObject ?: return ""
        return (delta["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    internal fun parseAnthropicDelta(obj: JsonObject): String {
        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
        if (type != "content_block_delta") return ""
        val delta = obj["delta"] as? JsonObject ?: return ""
        return (delta["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    internal fun parseGeminiDelta(obj: JsonObject): String {
        val candidates = obj["candidates"] as? JsonArray ?: return ""
        val first = candidates.firstOrNull() as? JsonObject ?: return ""
        val content = first["content"] as? JsonObject ?: return ""
        val parts = content["parts"] as? JsonArray ?: return ""
        return buildString {
            for (partEl in parts) {
                val p = partEl as? JsonObject ?: continue
                val t = (p["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (t.isNotEmpty()) append(t)
            }
        }
    }

    internal fun buildRequestBody(endpoint: Endpoint, system: String, user: String, maxTokens: Int): String =
        when (endpoint.protocol) {
            Protocol.OPENAI_COMPAT -> buildJsonObject {
                put("model", endpoint.model)
                put("stream", true)
                put("temperature", 0.2)
                put("max_tokens", maxTokens)
                put(
                    "messages",
                    buildJsonArray {
                        if (system.isNotBlank()) {
                            add(buildJsonObject { put("role", "system"); put("content", system) })
                        }
                        add(buildJsonObject { put("role", "user"); put("content", user) })
                    },
                )
            }.toString()

            Protocol.ANTHROPIC -> buildJsonObject {
                put("model", endpoint.model)
                put("stream", true)
                put("max_tokens", maxTokens)
                if (system.isNotBlank()) put("system", system)
                put(
                    "messages",
                    buildJsonArray {
                        add(buildJsonObject { put("role", "user"); put("content", user) })
                    },
                )
            }.toString()

            Protocol.GEMINI -> buildJsonObject {
                if (system.isNotBlank()) {
                    put(
                        "systemInstruction",
                        buildJsonObject {
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", system) }) })
                        },
                    )
                }
                put(
                    "contents",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("role", "user")
                                put("parts", buildJsonArray { add(buildJsonObject { put("text", user) }) })
                            },
                        )
                    },
                )
                put(
                    "generationConfig",
                    buildJsonObject {
                        put("temperature", 0.2)
                        put("maxOutputTokens", maxTokens)
                    },
                )
            }.toString()
        }

    private suspend fun stream(
        endpoint: Endpoint,
        key: String,
        system: String,
        user: String,
        maxTokens: Int,
        onText: (String) -> Unit,
    ): Int {
        val ctx = currentCoroutineContext()
        val conn = (URL(endpoint.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 60_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "text/event-stream")
            when (endpoint.protocol) {
                Protocol.OPENAI_COMPAT -> setRequestProperty("Authorization", "Bearer $key")
                Protocol.ANTHROPIC -> {
                    setRequestProperty("x-api-key", key)
                    setRequestProperty("anthropic-version", "2023-06-01")
                }
                Protocol.GEMINI -> setRequestProperty("x-goog-api-key", key)
            }
        }
        val cancelHandle = ctx.job.invokeOnCompletion {
            runCatching { conn.disconnect() }
        }
        try {
            val payload = buildRequestBody(endpoint, system, user, maxTokens)
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) return code
            val sb = StringBuilder()
            conn.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    if (!ctx.isActive) break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val delta = parseSseDelta(endpoint.protocol, data)
                    if (delta.isEmpty()) continue
                    val remaining = MAX_RESPONSE_CHARS - sb.length
                    if (remaining <= 0) break
                    sb.append(if (delta.length <= remaining) delta else delta.substring(0, remaining))
                    onText(sb.toString())
                }
            }
            return code
        } finally {
            cancelHandle.dispose()
            conn.disconnect()
        }
    }
}
