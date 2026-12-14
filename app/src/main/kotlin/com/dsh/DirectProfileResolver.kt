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
                id = "deepseek-flash",
                providerId = "deepseek-official",
                displayName = "DeepSeek-V4.1-Flash",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-flash",
                vaultRef = DEEPSEEK_VAULT_REF,
            ),
            vaultRefs = listOf(DEEPSEEK_VAULT_REF, "DEEPSEEK_API_KEY", "llm_deepseek"),
        ),
        ResolvedProfile(
            profile = DirectLlmProfile(
                id = "deepseek-v4-pro",
                providerId = "deepseek-official",
                displayName = "DeepSeek-V4-Pro",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-v4-pro",
                vaultRef = DEEPSEEK_VAULT_REF,
            ),
            vaultRefs = listOf(DEEPSEEK_VAULT_REF, "DEEPSEEK_API_KEY", "llm_deepseek"),
        ),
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

    val lmStudioDefault = DirectLlmProfile(
        id = "lmstudio-local",
        providerId = "lmstudio",
        displayName = "LM Studio (Local)",
        protocol = DirectLlmProtocol.OPENAI_COMPAT,
        baseUrl = "http://127.0.0.1:1234/v1",
        modelId = "local-model",
        vaultRef = "LMSTUDIO_API_KEY",
        isLocalOllama = true,
    )

    @Volatile
    var currentActiveProviderId: String? = null
        private set

    @Volatile
    var currentActiveModelId: String? = null
        private set

    /** Обновить текущую выбранную пользователем модель из чата (для `QuickLlm`, `/btw`, коммитов, терминала и `ProcessText`). */
    fun setActiveSelection(providerId: String?, modelId: String?) {
        currentActiveProviderId = providerId?.trim()?.takeIf { it.isNotEmpty() }
        currentActiveModelId = modelId?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Выбрать активный профиль по выбранным `providerId` / `modelId` и доступным ключам в [ApiKeyVault]. */
    fun resolveProfile(
        preferredProviderId: String? = null,
        preferredModelId: String? = null,
        customOllamaBaseUrl: String? = DshUserPrefs.ollamaBaseUrl,
        customOllamaEnabled: Boolean = DshUserPrefs.ollamaEnabled,
        customLmStudioBaseUrl: String? = DshUserPrefs.lmStudioBaseUrl,
        customLmStudioEnabled: Boolean = DshUserPrefs.lmStudioEnabled,
        allowLan: Boolean = DshUserPrefs.allowLanLocalModels,
    ): Pair<DirectLlmProfile, List<String>>? {
        val prov = preferredProviderId?.trim().orEmpty().lowercase()
        val model = preferredModelId?.trim().orEmpty()

        if (prov.contains("lmstudio") || prov.contains("lm-studio") || model.startsWith("lmstudio/", ignoreCase = true)) {
            val defaultModel = DshUserPrefs.lmStudioModels.split(',').firstOrNull { it.isNotBlank() }?.trim()
                ?: lmStudioDefault.modelId
            val cleanModel = model.removePrefix("lmstudio/").removePrefix("LMStudio/").ifBlank { defaultModel }
            val url = customLmStudioBaseUrl?.takeIf { it.isNotBlank() } ?: lmStudioDefault.baseUrl
            return lmStudioDefault.copy(baseUrl = url, modelId = cleanModel, displayName = cleanModel, allowLan = allowLan) to
                listOf("LMSTUDIO_API_KEY")
        }

        if (prov.contains("ollama") || model.startsWith("ollama/", ignoreCase = true)) {
            val defaultModel = DshUserPrefs.ollamaModels.split(',').firstOrNull { it.isNotBlank() }?.trim()
                ?: ollamaDefault.modelId
            val cleanModel = model.removePrefix("ollama/").removePrefix("Ollama/").ifBlank { defaultModel }
            val url = customOllamaBaseUrl?.takeIf { it.isNotBlank() } ?: ollamaDefault.baseUrl
            return ollamaDefault.copy(baseUrl = url, modelId = cleanModel, displayName = cleanModel, allowLan = allowLan) to
                listOf("OLLAMA_API_KEY")
        }

        if (prov.contains("openrouter") || (prov.isBlank() && model.contains('/') && (ApiKeyVault.has("OPENROUTER_API_KEY") || ApiKeyVault.has("llm_openrouter")))) {
            val orRefs = listOf("OPENROUTER_API_KEY", "llm_openrouter")
            if (orRefs.any { ApiKeyVault.has(it) }) {
                val orModel = model.ifBlank { "deepseek/deepseek-chat" }
                return DirectLlmProfile(
                    id = "openrouter/$orModel",
                    providerId = "openrouter",
                    displayName = orModel,
                    protocol = DirectLlmProtocol.OPENAI_COMPAT,
                    baseUrl = "https://openrouter.ai/api/v1",
                    modelId = orModel,
                    vaultRef = "OPENROUTER_API_KEY",
                ) to orRefs
            }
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
                allowLan = allowLan,
            ) to listOf("CUSTOM_API_API_KEY")
        }

        if (prov.isNotBlank() || model.isNotBlank()) {
            fun matchesProvider(p: DirectLlmProfile): Boolean = prov.isNotBlank() && (
                p.providerId.equals(prov, ignoreCase = true) ||
                    prov.contains(p.providerId.substringBefore('-')) ||
                    (prov == "google" && p.protocol == DirectLlmProtocol.GEMINI)
                )
            fun matchesModel(p: DirectLlmProfile): Boolean = model.isNotBlank() && (
                p.modelId.equals(model, ignoreCase = true) ||
                    p.displayName.equals(model, ignoreCase = true)
                )
            val matched = defaultEntries.firstOrNull { matchesProvider(it.profile) && matchesModel(it.profile) }
                ?: defaultEntries.firstOrNull { prov.isBlank() && matchesModel(it.profile) }
                ?: defaultEntries.firstOrNull { matchesProvider(it.profile) }
            if (matched != null && matched.vaultRefs.any { ApiKeyVault.has(it) }) {
                val tuned = if (model.isNotBlank() && !matchesModel(matched.profile)) {
                    matched.profile.copy(modelId = model, displayName = model)
                } else {
                    matched.profile
                }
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
            val firstModel = DshUserPrefs.ollamaModels.split(',').firstOrNull { it.isNotBlank() }?.trim() ?: ollamaDefault.modelId
            return ollamaDefault.copy(baseUrl = url, modelId = firstModel, allowLan = allowLan) to listOf("OLLAMA_API_KEY")
        }
        if (customLmStudioEnabled || ApiKeyVault.has("LMSTUDIO_API_KEY")) {
            val url = customLmStudioBaseUrl?.takeIf { it.isNotBlank() } ?: lmStudioDefault.baseUrl
            val firstModel = DshUserPrefs.lmStudioModels.split(',').firstOrNull { it.isNotBlank() }?.trim() ?: lmStudioDefault.modelId
            return lmStudioDefault.copy(baseUrl = url, modelId = firstModel, allowLan = allowLan) to listOf("LMSTUDIO_API_KEY")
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
                allowLan = allowLan,
            ) to listOf("CUSTOM_API_API_KEY")
        }
        return null
    }

    /** Все доступные на устройстве прямые модели (для Arena и быстрого переключения без Linux). */
    fun availableDirectModels(): List<DirectLlmProfile> = buildList {
        val allowLan = DshUserPrefs.allowLanLocalModels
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
                        allowLan = allowLan,
                    ),
                )
            }
        }
        if (DshUserPrefs.ollamaEnabled || ApiKeyVault.has("OLLAMA_API_KEY")) {
            val url = DshUserPrefs.ollamaBaseUrl.takeIf { it.isNotBlank() } ?: ollamaDefault.baseUrl
            val models = DshUserPrefs.ollamaModels.split(',').map { it.trim() }.filter { it.isNotBlank() }
            if (models.isEmpty()) {
                add(ollamaDefault.copy(baseUrl = url, allowLan = allowLan))
            } else {
                models.forEach { m ->
                    add(ollamaDefault.copy(id = "ollama/$m", displayName = "Ollama · $m", baseUrl = url, modelId = m, allowLan = allowLan))
                }
            }
        }
        if (DshUserPrefs.lmStudioEnabled || ApiKeyVault.has("LMSTUDIO_API_KEY")) {
            val url = DshUserPrefs.lmStudioBaseUrl.takeIf { it.isNotBlank() } ?: lmStudioDefault.baseUrl
            val models = DshUserPrefs.lmStudioModels.split(',').map { it.trim() }.filter { it.isNotBlank() }
            if (models.isEmpty()) {
                add(lmStudioDefault.copy(baseUrl = url, allowLan = allowLan))
            } else {
                models.forEach { m ->
                    add(lmStudioDefault.copy(id = "lmstudio/$m", displayName = "LM Studio · $m", baseUrl = url, modelId = m, allowLan = allowLan))
                }
            }
        }
    }

    /** Группы прямых моделей для пикера чата и Arena при работе без Linux Host. */
    fun availableDirectModelGroups(): List<com.dsh.core.model.ModelProviderGroup> =
        availableDirectModels()
            .groupBy { it.providerId }
            .map { (providerId, profiles) ->
                val groupLabel = displayProviderName(providerId)
                com.dsh.core.model.ModelProviderGroup(
                    id = providerId,
                    name = groupLabel,
                    models = profiles.map { p ->
                        com.dsh.core.model.ModelItem(
                            id = p.modelId,
                            name = p.displayName,
                            description = "",
                        )
                    },
                )
            }

    private fun displayProviderName(providerId: String): String = when (providerId.lowercase()) {
        "deepseek-official", "deepseek" -> "DeepSeek"
        "anthropic" -> "Anthropic"
        "openai" -> "OpenAI"
        "google" -> "Google Gemini"
        "openrouter" -> "OpenRouter"
        "custom-api" -> "Custom API"
        "ollama" -> "Ollama"
        "lmstudio" -> "LM Studio"
        else -> providerId.replaceFirstChar { it.uppercase() }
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
