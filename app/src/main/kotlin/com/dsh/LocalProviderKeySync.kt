package com.dsh

import com.dsh.core.data.DshRepository
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.ModelProviderUi
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.feature.settings.logic.ProviderCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Автоматическая синхронизация API-ключей провайдеров из локального Android [ApiKeyVault]
 * в локальный Linux Host при его запуске.
 *
 * Решает сценарий «0 мс Direct Chat → переключение в Агента»: если ключ был сохранён
 * до запуска Linux Host (на онбординге с пропуском Linux или в Настройках при остановленном Host),
 * после старта Host ключи провайдеров прозрачно пробрасываются в локальный Host и каталог моделей
 * сразу обновляется. Никогда не отправляет ключи на удалённые хосты.
 */
internal object LocalProviderKeySync {

    /**
     * Пробросить ненастроенные на локальном Host ключи из [ApiKeyVault] и обновить каталог моделей.
     * @return число провайдеров, для которых ключ был синхронизирован.
     */
    suspend fun syncToLocalHost(
        hostId: String,
        repository: DshRepository,
        modelProviders: ModelProviders,
        hasKey: (String) -> Boolean = ApiKeyVault::has,
        useKey: suspend (String, suspend (String) -> Boolean) -> Boolean = { ref, block ->
            withContext(Dispatchers.IO) { ApiKeyVault.use(ref) { raw -> block(raw) } == true }
        },
    ): Int {
        if (hostId != HostDescriptor.Local().id) return 0
        if (!modelProviders.hasRefreshed) {
            runSuspendCatching { modelProviders.refresh(hostId) }
        }
        val officialNamespaces = repository.plugins.officialSettingsNamespaces()
        val existing = modelProviders.list(officialNamespaces)
        var synced = 0

        // 1. Официальный DeepSeek API-ключ (самый частый путь после Direct-онбординга).
        val deepSeekProvider = existing.firstOrNull(::isDeepSeek)
        if (hasKey(DEEPSEEK_VAULT_REF) && deepSeekProvider?.keyConfigured != true) {
            val ok = runSuspendCatching {
                useKey(DEEPSEEK_VAULT_REF) { rawKey ->
                    val clean = rawKey.trim()
                    if (clean.isEmpty() || ProviderCatalog.isSubscriptionToken(clean)) {
                        false
                    } else if (deepSeekProvider != null && modelProviders.hasRefreshed) {
                        modelProviders.save(hostId, deepSeekProvider, clean)
                    } else {
                        repository.plugins.setCredential(hostId, DEEPSEEK_KEY_REF, clean)
                    }
                }
            }.getOrDefault(false)
            if (ok) synced++
        }

        // 2. Каталоговые провайдеры (Anthropic, OpenAI, Google Gemini, OpenRouter).
        for (spec in ProviderCatalog.all) {
            val vaultRef = catalogVaultRefFor(spec.id)
            val hostProvider = existing.firstOrNull { it.id == spec.id }
            val candidateRef = when {
                hasKey(vaultRef) -> vaultRef
                hostProvider != null && hasKey(hostProvider.keyRef) -> hostProvider.keyRef
                else -> null
            } ?: continue
            if (hostProvider == null || hostProvider.keyConfigured) continue
            val ok = runSuspendCatching {
                useKey(candidateRef) { rawKey ->
                    val clean = rawKey.trim()
                    if (clean.isEmpty() || ProviderCatalog.isSubscriptionToken(clean)) false
                    else modelProviders.save(hostId, hostProvider, clean)
                }
            }.getOrDefault(false)
            if (ok) synced++
        }

        // 3. Пользовательский OpenAI-совместимый API, добавленный в Direct-режиме.
        val customBaseUrl = DshUserPrefs.customDirectBaseUrl.trim()
        val normCustomUrl = normalizedProviderBaseUrl(customBaseUrl)
        if (customBaseUrl.isNotBlank() && hasKey("CUSTOM_API_API_KEY") &&
            existing.none {
                it.configured && (it.id == "custom-api" || normalizedProviderBaseUrl(it.baseUrl) == normCustomUrl)
            }
        ) {
            val customModels = DshUserPrefs.customDirectModels
                .split(',')
                .map { it.trim() }
                .filter { it.isNotBlank() }
            val customProvider = ModelProviderUi(
                id = "custom-api",
                name = "Custom API",
                models = customModels,
                keyRef = "CUSTOM_API_API_KEY",
                keyConfigured = false,
                settingsNs = "llm-pi-ai",
                settingsPath = listOf("providers", "custom-api"),
                baseUrl = customBaseUrl,
                declared = false,
                configured = false,
            )
            val ok = runSuspendCatching {
                useKey("CUSTOM_API_API_KEY") { rawKey ->
                    val clean = rawKey.trim()
                    if (clean.isEmpty() || ProviderCatalog.isSubscriptionToken(clean)) false
                    else modelProviders.save(hostId, customProvider, clean, customBaseUrl, customModels)
                }
            }.getOrDefault(false)
            if (ok) synced++
        }

        // 4. Локальные / LAN провайдеры Ollama и LM Studio — пробрасываем в локальный Host для режима Агента.
        suspend fun syncLocalPreset(
            enabled: Boolean,
            id: String,
            altId: String,
            name: String,
            vaultRef: String,
            fallbackKey: String,
            rawBaseUrl: String,
            rawModels: String,
        ) {
            if (!enabled && !hasKey(vaultRef)) return
            val baseUrl = rawBaseUrl.trim()
            if (baseUrl.isBlank()) return
            val normUrl = normalizedProviderBaseUrl(baseUrl)
            if (existing.any {
                    it.configured && (it.id == id || it.id == altId || normalizedProviderBaseUrl(it.baseUrl) == normUrl)
                }
            ) return
            val models = rawModels.split(',').map { it.trim() }.filter { it.isNotBlank() }
            val provider = ModelProviderUi(
                id = id,
                name = name,
                models = models,
                keyRef = vaultRef,
                keyConfigured = false,
                settingsNs = "llm-pi-ai",
                settingsPath = listOf("providers", id),
                baseUrl = baseUrl,
                declared = false,
                configured = false,
            )
            val ok = runSuspendCatching {
                if (hasKey(vaultRef)) {
                    useKey(vaultRef) { rawKey ->
                        val clean = rawKey.trim().ifBlank { fallbackKey }
                        if (ProviderCatalog.isSubscriptionToken(clean)) false
                        else modelProviders.save(hostId, provider, clean, baseUrl, models)
                    }
                } else {
                    modelProviders.save(hostId, provider, fallbackKey, baseUrl, models)
                }
            }.getOrDefault(false)
            if (ok) synced++
        }
        syncLocalPreset(
            enabled = DshUserPrefs.ollamaEnabled,
            id = "ollama-local",
            altId = "ollama",
            name = "Ollama",
            vaultRef = "OLLAMA_API_KEY",
            fallbackKey = "ollama",
            rawBaseUrl = DshUserPrefs.ollamaBaseUrl,
            rawModels = DshUserPrefs.ollamaModels,
        )
        syncLocalPreset(
            enabled = DshUserPrefs.lmStudioEnabled,
            id = "lmstudio-local",
            altId = "lmstudio",
            name = "LM Studio",
            vaultRef = "LMSTUDIO_API_KEY",
            fallbackKey = "lm-studio",
            rawBaseUrl = DshUserPrefs.lmStudioBaseUrl,
            rawModels = DshUserPrefs.lmStudioModels,
        )

        if (synced > 0) {
            runSuspendCatching { modelProviders.refresh(hostId) }
            runSuspendCatching { repository.hostSettings.refreshModelCatalog(hostId) }
        }
        return synced
    }
}
