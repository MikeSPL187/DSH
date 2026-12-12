package com.dsh.core.protocol

import com.dsh.core.model.QuotedReply
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class DirectLlmProtocol {
    OPENAI_COMPAT,
    ANTHROPIC,
    GEMINI,
}

data class DirectLlmProfile(
    val id: String,
    val providerId: String,
    val displayName: String,
    val protocol: DirectLlmProtocol,
    val baseUrl: String,
    val modelId: String,
    val vaultRef: String,
    val isLocalOllama: Boolean = false,
    val allowLan: Boolean = false,
)

data class DirectTurnMessage(
    val role: String,
    val text: String,
    val quote: QuotedReply? = null,
    val imageParts: List<PromptImagePart> = emptyList(),
)

sealed interface DirectStreamEvent {
    data class ThinkingDelta(val text: String) : DirectStreamEvent
    data class TextDelta(val text: String) : DirectStreamEvent
    data class Completed(val finishReason: String? = null) : DirectStreamEvent
    data class Failed(val httpCode: Int, val message: String) : DirectStreamEvent
}

object DirectChatDefaults {
    const val MINIMAL_SYSTEM_PROMPT =
        "You are DSH, a fast, helpful, accurate AI assistant. Answer clearly and concisely in the user's language."

    val DEFAULT_BASE_URLS: Map<String, String> = mapOf(
        "deepseek" to "https://api.deepseek.com/v1",
        "openai" to "https://api.openai.com/v1",
        "anthropic" to "https://api.anthropic.com/v1",
        "gemini" to "https://generativelanguage.googleapis.com/v1beta",
        "openrouter" to "https://openrouter.ai/api/v1",
        "ollama" to "http://127.0.0.1:11434/v1",
        "lmstudio" to "http://127.0.0.1:1234/v1",
    )

    fun defaultBaseUrl(providerId: String): String =
        DEFAULT_BASE_URLS[providerId.lowercase()] ?: "https://api.openai.com/v1"

    fun defaultProtocol(providerId: String): DirectLlmProtocol = when (providerId.lowercase()) {
        "anthropic" -> DirectLlmProtocol.ANTHROPIC
        "gemini", "google" -> DirectLlmProtocol.GEMINI
        else -> DirectLlmProtocol.OPENAI_COMPAT
    }

    fun defaultProfiles(): List<DirectLlmProfile> = listOf(
        DirectLlmProfile(
            id = "deepseek-chat",
            providerId = "deepseek",
            displayName = "DeepSeek Chat",
            protocol = DirectLlmProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-chat",
            vaultRef = "llm_deepseek",
        ),
        DirectLlmProfile(
            id = "deepseek-reasoner",
            providerId = "deepseek",
            displayName = "DeepSeek R1",
            protocol = DirectLlmProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-reasoner",
            vaultRef = "llm_deepseek",
        ),
        DirectLlmProfile(
            id = "anthropic-sonnet",
            providerId = "anthropic",
            displayName = "Claude Sonnet",
            protocol = DirectLlmProtocol.ANTHROPIC,
            baseUrl = "https://api.anthropic.com/v1",
            modelId = "claude-sonnet-4-5",
            vaultRef = "llm_anthropic",
        ),
        DirectLlmProfile(
            id = "openai-gpt",
            providerId = "openai",
            displayName = "GPT-4o",
            protocol = DirectLlmProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o",
            vaultRef = "llm_openai",
        ),
        DirectLlmProfile(
            id = "gemini-flash",
            providerId = "gemini",
            displayName = "Gemini 2.5 Flash",
            protocol = DirectLlmProtocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            modelId = "gemini-2.5-flash",
            vaultRef = "llm_gemini",
        ),
        DirectLlmProfile(
            id = "openrouter-auto",
            providerId = "openrouter",
            displayName = "OpenRouter",
            protocol = DirectLlmProtocol.OPENAI_COMPAT,
            baseUrl = "https://openrouter.ai/api/v1",
            modelId = "deepseek/deepseek-chat",
            vaultRef = "llm_openrouter",
        ),
        DirectLlmProfile(
            id = "ollama-local",
            providerId = "ollama",
            displayName = "Ollama (Local)",
            protocol = DirectLlmProtocol.OPENAI_COMPAT,
            baseUrl = "http://127.0.0.1:11434/v1",
            modelId = "llama3.2",
            vaultRef = "",
            isLocalOllama = true,
        ),
    )

    fun resolveDirectUrl(
        baseUrl: String,
        protocol: DirectLlmProtocol,
        modelId: String = "",
        stream: Boolean = true,
    ): String? {
        val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        val path = parsed.encodedPath.trimEnd('/')
        return when (protocol) {
            DirectLlmProtocol.OPENAI_COMPAT -> {
                when {
                    path.endsWith("/chat/completions") -> parsed.newBuilder().query(null).fragment(null).build().toString()
                    path.endsWith("/v1") || path.endsWith("/v1beta") || path.endsWith("/openai") ||
                        path.endsWith("/v2") || path.endsWith("/v4") ->
                        parsed.newBuilder().query(null).fragment(null).addPathSegments("chat/completions").build().toString()
                    path.isEmpty() ->
                        parsed.newBuilder().query(null).fragment(null).addPathSegments("v1/chat/completions").build().toString()
                    else ->
                        parsed.newBuilder().query(null).fragment(null).addPathSegments("chat/completions").build().toString()
                }
            }
            DirectLlmProtocol.ANTHROPIC -> {
                when {
                    path.endsWith("/messages") -> parsed.newBuilder().query(null).fragment(null).build().toString()
                    path.endsWith("/v1") ->
                        parsed.newBuilder().query(null).fragment(null).addPathSegment("messages").build().toString()
                    else ->
                        parsed.newBuilder().query(null).fragment(null).addPathSegments("v1/messages").build().toString()
                }
            }
            DirectLlmProtocol.GEMINI -> {
                val cleanModel = modelId.trim().removePrefix("models/").ifEmpty { "gemini-2.5-flash" }
                if ('/' in cleanModel || '?' in cleanModel || '#' in cleanModel || ".." in cleanModel || cleanModel.any { it.isISOControl() }) {
                    return null
                }
                val action = if (stream) "streamGenerateContent" else "generateContent"
                val builder = parsed.newBuilder().query(null).fragment(null)
                when {
                    path.endsWith(":streamGenerateContent") || path.endsWith(":generateContent") -> {
                        val lastSeg = parsed.pathSegments.lastOrNull().orEmpty().substringBefore(':')
                        if (lastSeg.isEmpty()) return null
                        builder.removePathSegment(parsed.pathSize - 1)
                        builder.addPathSegment("$lastSeg:$action")
                    }
                    path.endsWith("/v1beta") || path.endsWith("/v1") -> {
                        builder.addPathSegment("models")
                        builder.addPathSegment("$cleanModel:$action")
                    }
                    else -> {
                        builder.addPathSegment("v1beta")
                        builder.addPathSegment("models")
                        builder.addPathSegment("$cleanModel:$action")
                    }
                }
                if (stream) builder.addQueryParameter("alt", "sse")
                builder.build().toString()
            }
        }
    }
}
