package com.dsh.ai

import com.dsh.DEEPSEEK_VAULT_REF
import com.dsh.DirectProfileResolver
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.DirectChatClient
import com.dsh.core.protocol.DirectLlmProfile
import com.dsh.core.protocol.DirectLlmProtocol
import com.dsh.core.protocol.DirectStreamEvent
import com.dsh.core.protocol.DirectTurnMessage
import com.dsh.feature.settings.logic.ApiKeyVault
import kotlinx.coroutines.Dispatchers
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
import okhttp3.OkHttpClient

/**
 * Модельно-независимый потоковый SSE-клиент для быстрых запросов приложения
 * (`/btw` fallback, коммит-сообщения, объяснение терминала, описание PR).
 *
 * Делегирует сетевой обмен защищённому [DirectChatClient] (`OkHttp`, `followRedirects(false)`,
 * [com.dsh.core.protocol.SafePublicDns], [com.dsh.core.protocol.BoundedSseReader]).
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
    private val directClient by lazy { DirectChatClient(OkHttpClient()) }

    val DEFAULT_ENDPOINTS: List<Endpoint> = listOf(
        Endpoint(Protocol.OPENAI_COMPAT, "https://api.deepseek.com/chat/completions", "deepseek-chat", DEEPSEEK_VAULT_REF),
        Endpoint(Protocol.ANTHROPIC, "https://api.anthropic.com/v1/messages", "claude-sonnet-4-5", "ANTHROPIC_API_KEY"),
        Endpoint(Protocol.OPENAI_COMPAT, "https://api.openai.com/v1/chat/completions", "gpt-4.1-mini", "OPENAI_API_KEY"),
        Endpoint(Protocol.GEMINI, "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", "gemini-2.5-flash", "GOOGLE_API_KEY"),
        Endpoint(Protocol.GEMINI, "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", "gemini-2.5-flash", "GEMINI_API_KEY"),
        Endpoint(Protocol.OPENAI_COMPAT, "https://openrouter.ai/api/v1/chat/completions", "deepseek/deepseek-chat", "OPENROUTER_API_KEY"),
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
     * Выполнить быстрый потоковый запрос через активный провайдер пользователя (`DirectProfileResolver`:
     * DeepSeek, Anthropic, OpenAI, Gemini, OpenRouter, Ollama, LM Studio, Custom API) или указанный [endpoint].
     */
    suspend fun ask(
        system: String,
        user: String,
        maxTokens: Int,
        endpoint: Endpoint? = null,
        preferredProviderId: String? = null,
        preferredModelId: String? = null,
        onText: (String) -> Unit = {},
    ): DeepSeekQuick.Outcome = withContext(Dispatchers.IO) {
        val scrubbedSystem = SecretScrubber.scrub(system)
        val scrubbedUser = SecretScrubber.scrub(user)

        suspend fun runStream(profile: DirectLlmProfile, apiKey: String): DeepSeekQuick.Outcome {
            val acc = StringBuilder()
            var failureCode: Int? = null
            var hasFailure = false
            runSuspendCatching {
                directClient.streamChat(
                    profile = profile,
                    apiKey = apiKey,
                    messages = listOf(DirectTurnMessage(role = "user", text = scrubbedUser)),
                    systemPrompt = scrubbedSystem,
                    temperature = 0.2,
                    maxTokens = maxTokens,
                ).collect { ev ->
                    when (ev) {
                        is DirectStreamEvent.TextDelta -> {
                            acc.append(ev.text)
                            onText(acc.toString())
                        }
                        is DirectStreamEvent.ThinkingDelta -> Unit
                        is DirectStreamEvent.Completed -> Unit
                        is DirectStreamEvent.Failed -> {
                            hasFailure = true
                            failureCode = ev.httpCode
                        }
                    }
                }
            }.onFailure {
                hasFailure = true
                failureCode = -1
            }
            return when {
                !hasFailure -> DeepSeekQuick.Outcome.Ok(acc.toString())
                failureCode == 401 || failureCode == 403 -> DeepSeekQuick.Outcome.BadKey
                failureCode == 402 -> DeepSeekQuick.Outcome.NoBalance
                else -> DeepSeekQuick.Outcome.Offline
            }
        }

        if (endpoint != null) {
            val target = resolveEndpoint(endpoint) ?: return@withContext DeepSeekQuick.Outcome.NoKey
            val profile = DirectLlmProfile(
                id = target.model,
                providerId = target.vaultRef.lowercase(),
                displayName = target.model,
                protocol = when (target.protocol) {
                    Protocol.OPENAI_COMPAT -> DirectLlmProtocol.OPENAI_COMPAT
                    Protocol.ANTHROPIC -> DirectLlmProtocol.ANTHROPIC
                    Protocol.GEMINI -> DirectLlmProtocol.GEMINI
                },
                baseUrl = target.url,
                modelId = target.model,
                vaultRef = target.vaultRef,
            )
            return@withContext ApiKeyVault.use(target.vaultRef) { key -> runStream(profile, key) }
                ?: DeepSeekQuick.Outcome.NoKey
        }

        val resolved = DirectProfileResolver.resolveProfile(
            preferredProviderId = preferredProviderId ?: DirectProfileResolver.currentActiveProviderId,
            preferredModelId = preferredModelId ?: DirectProfileResolver.currentActiveModelId,
        ) ?: return@withContext DeepSeekQuick.Outcome.NoKey

        val (rawProfile, vaultRefs) = resolved
        // Короткие служебные запросы (/btw, сводки) с рассуждающими моделями DeepSeek
        // расходуют maxTokens на reasoning_content и возвращают пустой content — используем deepseek-chat.
        val profile = if (rawProfile.providerId.contains("deepseek", ignoreCase = true) &&
            rawProfile.modelId in setOf("deepseek-reasoner", "deepseek-v4-pro", "deepseek-flash")
        ) {
            rawProfile.copy(modelId = "deepseek-chat")
        } else {
            rawProfile
        }
        val withVault = DirectProfileResolver.withFirstKey(vaultRefs) { key -> runStream(profile, key) }
        if (withVault != null) return@withContext withVault
        if (profile.isLocalOllama) return@withContext runStream(profile, apiKey = "")
        DeepSeekQuick.Outcome.NoKey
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
}
