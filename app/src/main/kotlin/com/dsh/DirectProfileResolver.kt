package com.dsh

import com.dsh.core.protocol.DirectChatDefaults
import com.dsh.core.protocol.DirectLlmProfile
import com.dsh.core.protocol.DirectLlmProtocol
import com.dsh.core.protocol.ImageGenProviderKind
import com.dsh.core.protocol.WebSearchProviderKind
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.feature.settings.logic.DshUserPrefs

/**
 * Разрешает профиль прямого LLM-подключения (0ms Direct Chat, Arena, ProcessText, Deep Research)
 * и API-ключ строго через [ApiKeyVault] без запуска Linux/`proot`.
 */
object DirectProfileResolver {

    data class ResolvedProfile(
        val profile: DirectLlmProfile,
        val vaultRefs: List<String>,
    )

    private val defaultEntries: List<ResolvedProfile> = listOf(
        ResolvedProfile(
            profile = DirectLlmProfile(
                id = "deepseek-chat",
                providerId = "deepseek-official",
                displayName = "DeepSeek Chat",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-chat",
                vaultRef = DEEPSEEK_VAULT_REF,
            ),
            vaultRefs = listOf(DEEPSEEK_VAULT_REF, "DEEPSEEK_API_KEY", "llm_deepseek"),
        ),
        ResolvedProfile(
            profile = DirectLlmProfile(
                id = "deepseek-reasoner",
                providerId = "deepseek-official",
                displayName = "DeepSeek R1",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-reasoner",
                vaultRef = DEEPSEEK_VAULT_REF,
            ),
            vaultRefs = listOf(DEEPSEEK_VAULT_REF, "DEEPSEEK_API_KEY", "llm_deepseek"),
        ),
        ResolvedProfile(
            profile = DirectLlmProfile(
                id = "anthropic-sonnet",
                providerId = "anthropic",
                displayName = "Claude Sonnet",
                protocol = DirectLlmProtocol.ANTHROPIC,
                baseUrl = "https://api.anthropic.com/v1",
                modelId = "claude-sonnet-4-5",
                vaultRef = "ANTHROPIC_API_KEY",
            ),
            vaultRefs = listOf("ANTHROPIC_API_KEY", "llm_anthropic"),
        ),
        ResolvedProfile(
            profile = DirectLlmProfile(
                id = "openai-gpt",
                providerId = "openai",
                displayName = "GPT-4o mini",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = "https://api.openai.com/v1",
                modelId = "gpt-4.1-mini",
                vaultRef = "OPENAI_API_KEY",
            ),
            vaultRefs = listOf("OPENAI_API_KEY", "llm_openai"),
        ),
        ResolvedProfile(
            profile = DirectLlmProfile(
                id = "gemini-flash",
                providerId = "google",
                displayName = "Gemini 2.5 Flash",
                protocol = DirectLlmProtocol.GEMINI,
                baseUrl = "https://generativelanguage.googleapis.com/v1beta",
                modelId = "gemini-2.5-flash",
                vaultRef = "GOOGLE_API_KEY",
            ),
            vaultRefs = listOf("GOOGLE_API_KEY", "GEMINI_API_KEY", "llm_gemini"),
        ),
        ResolvedProfile(
            profile = DirectLlmProfile(
                id = "openrouter-auto",
                providerId = "openrouter",
                displayName = "OpenRouter",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = "https://openrouter.ai/api/v1",
                modelId = "deepseek/deepseek-chat",
                vaultRef = "OPENROUTER_API_KEY",
            ),
            vaultRefs = listOf("OPENROUTER_API_KEY", "llm_openrouter"),
        ),
    )

    val ollamaDefault = DirectLlmProfile(
        id = "ollama-local",
        providerId = "ollama",
        displayName = "Ollama (Local)",
        protocol = DirectLlmProtocol.OPENAI_COMPAT,
        baseUrl = "http://127.0.0.1:11434/v1",
        modelId = "llama3.2",
        vaultRef = "OLLAMA_API_KEY",
        isLocalOllama = true,
    )

    /** Выбрать активный профиль по выбранным `providerId` / `modelId` и доступным ключам в [ApiKeyVault]. */
    fun resolveProfile(
        preferredProviderId: String? = null,
        preferredModelId: String? = null,
        customOllamaBaseUrl: String? = DshUserPrefs.ollamaBaseUrl,
        customOllamaEnabled: Boolean = DshUserPrefs.ollamaEnabled,
    ): Pair<DirectLlmProfile, List<String>>? {
        val prov = preferredProviderId?.trim().orEmpty().lowercase()
        val model = preferredModelId?.trim().orEmpty()

        if (prov.contains("ollama") || model.startsWith("ollama/", ignoreCase = true)) {
            val cleanModel = model.removePrefix("ollama/").ifBlank { ollamaDefault.modelId }
            val url = customOllamaBaseUrl?.takeIf { it.isNotBlank() } ?: ollamaDefault.baseUrl
            return ollamaDefault.copy(baseUrl = url, modelId = cleanModel) to listOf("OLLAMA_API_KEY")
        }

        if (prov.contains("custom") && DshUserPrefs.customDirectBaseUrl.isNotBlank() && ApiKeyVault.has("CUSTOM_API_API_KEY")) {
            val customModel = model.ifBlank {
                DshUserPrefs.customDirectModels.split(',').firstOrNull { it.isNotBlank() }?.trim() ?: "gpt-4o-mini"
            }
            return DirectLlmProfile(
                id = "custom/$customModel",
                providerId = "custom-api",
                displayName = customModel,
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = DshUserPrefs.customDirectBaseUrl,
                modelId = customModel,
                vaultRef = "CUSTOM_API_API_KEY",
            ) to listOf("CUSTOM_API_API_KEY")
        }

        if (prov.isNotBlank() || model.isNotBlank()) {
            val matched = defaultEntries.firstOrNull { entry ->
                val p = entry.profile
                val providerMatch = prov.isNotBlank() && (
                    p.providerId.equals(prov, ignoreCase = true) ||
                        prov.contains(p.providerId.substringBefore('-')) ||
                        (prov == "google" && p.protocol == DirectLlmProtocol.GEMINI)
                    )
                val modelMatch = model.isNotBlank() && p.modelId.equals(model, ignoreCase = true)
                (providerMatch || prov.isBlank()) && (modelMatch || providerMatch)
            }
            if (matched != null && matched.vaultRefs.any { ApiKeyVault.has(it) }) {
                val tuned = if (model.isNotBlank()) matched.profile.copy(modelId = model) else matched.profile
                return tuned to matched.vaultRefs
            }
            if (prov.isNotBlank() && model.isNotBlank()) {
                val fallbackRefs = candidateVaultRefs(prov)
                if (fallbackRefs.any { ApiKeyVault.has(it) }) {
                    val proto = DirectChatDefaults.defaultProtocol(prov)
                    val baseUrl = DirectChatDefaults.defaultBaseUrl(prov)
                    return DirectLlmProfile(
                        id = "$prov/$model",
                        providerId = prov,
                        displayName = model,
                        protocol = proto,
                        baseUrl = baseUrl,
                        modelId = model,
                        vaultRef = fallbackRefs.first(),
                    ) to fallbackRefs
                }
            }
        }

        for (entry in defaultEntries) {
            if (entry.vaultRefs.any { ApiKeyVault.has(it) }) {
                return entry.profile to entry.vaultRefs
            }
        }

        if (customOllamaEnabled || ApiKeyVault.has("OLLAMA_API_KEY")) {
            val url = customOllamaBaseUrl?.takeIf { it.isNotBlank() } ?: ollamaDefault.baseUrl
            return ollamaDefault.copy(baseUrl = url) to listOf("OLLAMA_API_KEY")
        }
        if (DshUserPrefs.customDirectBaseUrl.isNotBlank() && ApiKeyVault.has("CUSTOM_API_API_KEY")) {
            val customModel = DshUserPrefs.customDirectModels.split(',').firstOrNull { it.isNotBlank() }?.trim() ?: "gpt-4o-mini"
            return DirectLlmProfile(
                id = "custom/$customModel",
                providerId = "custom-api",
                displayName = customModel,
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = DshUserPrefs.customDirectBaseUrl,
                modelId = customModel,
                vaultRef = "CUSTOM_API_API_KEY",
            ) to listOf("CUSTOM_API_API_KEY")
        }
        return null
    }

    /** Все доступные на устройстве прямые модели (для Arena и быстрого переключения без Linux). */
    fun availableDirectModels(): List<DirectLlmProfile> = buildList {
        for (entry in defaultEntries) {
            if (entry.vaultRefs.any { ApiKeyVault.has(it) }) {
                add(entry.profile)
            }
        }
        if (DshUserPrefs.customDirectBaseUrl.isNotBlank() && ApiKeyVault.has("CUSTOM_API_API_KEY")) {
            val models = DshUserPrefs.customDirectModels.split(',').map { it.trim() }.filter { it.isNotBlank() }
                .ifEmpty { listOf("custom-model") }
            models.forEach { m ->
                add(
                    DirectLlmProfile(
                        id = "custom/$m",
                        providerId = "custom-api",
                        displayName = m,
                        protocol = DirectLlmProtocol.OPENAI_COMPAT,
                        baseUrl = DshUserPrefs.customDirectBaseUrl,
                        modelId = m,
                        vaultRef = "CUSTOM_API_API_KEY",
                    ),
                )
            }
        }
        if (DshUserPrefs.ollamaEnabled || ApiKeyVault.has("OLLAMA_API_KEY")) {
            val url = DshUserPrefs.ollamaBaseUrl.takeIf { it.isNotBlank() } ?: ollamaDefault.baseUrl
            add(ollamaDefault.copy(baseUrl = url))
        }
    }

    /** Группы прямых моделей для пикера чата и Arena при работе без Linux Host. */
    fun availableDirectModelGroups(): List<com.dsh.core.model.ModelProviderGroup> =
        availableDirectModels()
            .groupBy { it.providerId }
            .map { (providerId, profiles) ->
                com.dsh.core.model.ModelProviderGroup(
                    id = providerId,
                    name = providerId.replaceFirstChar { it.uppercase() },
                    models = profiles.map { p ->
                        com.dsh.core.model.ModelItem(
                            id = p.modelId,
                            name = p.displayName,
                            description = p.providerId,
                        )
                    },
                )
            }

    /** Безопасно расшифровать первый доступный ключ из [vaultRefs] на время выполнения [block]. */
    suspend fun <T> withFirstKey(vaultRefs: List<String>, block: suspend (String) -> T): T? {
        for (ref in vaultRefs) {
            if (ApiKeyVault.has(ref)) {
                return ApiKeyVault.use(ref, block)
            }
        }
        return null
    }

    fun searchVaultRefs(provider: WebSearchProviderKind): List<String> = when (provider) {
        WebSearchProviderKind.DEEPSEEK_SEARCH -> listOf(DEEPSEEK_VAULT_REF, "DEEPSEEK_API_KEY", "llm_deepseek")
        WebSearchProviderKind.PERPLEXITY -> listOf("PERPLEXITY_API_KEY")
        WebSearchProviderKind.EXA -> listOf("EXA_API_KEY")
        WebSearchProviderKind.TAVILY -> listOf("TAVILY_API_KEY")
        WebSearchProviderKind.SEARXNG -> listOf("SEARXNG_API_KEY")
    }

    fun resolveImageGenTarget(preferredKind: String? = null): Triple<ImageGenProviderKind, String, List<String>>? {
        val wantGemini = preferredKind.equals("GEMINI_IMAGEN", ignoreCase = true) ||
            preferredKind.equals("GEMINI", ignoreCase = true)
        val wantOpenRouter = preferredKind.equals("OPENROUTER", ignoreCase = true)
        val hasOpenAi = ApiKeyVault.has("OPENAI_API_KEY") || ApiKeyVault.has("llm_openai")
        val hasGemini = ApiKeyVault.has("GOOGLE_API_KEY") || ApiKeyVault.has("GEMINI_API_KEY") || ApiKeyVault.has("llm_gemini")
        val hasOpenRouter = ApiKeyVault.has("OPENROUTER_API_KEY") || ApiKeyVault.has("llm_openrouter")
        return when {
            wantOpenRouter && hasOpenRouter -> Triple(
                ImageGenProviderKind.OPENROUTER,
                "https://openrouter.ai/api/v1",
                listOf("OPENROUTER_API_KEY", "llm_openrouter"),
            )
            wantGemini && hasGemini -> Triple(
                ImageGenProviderKind.GEMINI_IMAGEN,
                "https://generativelanguage.googleapis.com/v1beta",
                listOf("GOOGLE_API_KEY", "GEMINI_API_KEY", "llm_gemini"),
            )
            hasOpenAi -> Triple(
                ImageGenProviderKind.OPENAI_COMPAT,
                "https://api.openai.com/v1",
                listOf("OPENAI_API_KEY", "llm_openai"),
            )
            hasGemini -> Triple(
                ImageGenProviderKind.GEMINI_IMAGEN,
                "https://generativelanguage.googleapis.com/v1beta",
                listOf("GOOGLE_API_KEY", "GEMINI_API_KEY", "llm_gemini"),
            )
            hasOpenRouter -> Triple(
                ImageGenProviderKind.OPENROUTER,
                "https://openrouter.ai/api/v1",
                listOf("OPENROUTER_API_KEY", "llm_openrouter"),
            )
            else -> null
        }
    }

    private fun candidateVaultRefs(providerId: String): List<String> {
        val upper = providerId.uppercase().replace('-', '_')
        return when {
            providerId.contains("deepseek") -> listOf(DEEPSEEK_VAULT_REF, "DEEPSEEK_API_KEY", "llm_deepseek")
            providerId.contains("anthropic") -> listOf("ANTHROPIC_API_KEY", "llm_anthropic")
            providerId.contains("openai") -> listOf("OPENAI_API_KEY", "llm_openai")
            providerId.contains("google") || providerId.contains("gemini") -> listOf("GOOGLE_API_KEY", "GEMINI_API_KEY", "llm_gemini")
            providerId.contains("openrouter") -> listOf("OPENROUTER_API_KEY", "llm_openrouter")
            else -> listOf("${upper}_API_KEY", upper)
        }
    }
}
