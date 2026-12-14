package com.dsh

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.core.data.DshRepository
import com.dsh.feature.settings.ModelProviderUi
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.feature.settings.parseModelProviders
import com.dsh.runtime.host.AgentNetworkPolicy
import com.dsh.runtime.host.hostOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Провайдеры моделей Host: документы, из которых строится список (каталог провайдеров,
 * настройки, состояние ключей), чтение и сохранение ключа и полей провайдера.
 *
 * Одна копия на приложение: её читают «Настройки», первый запуск и вход по ключу.
 */
@Stable
internal class ModelProviders(
    private val repository: DshRepository,
    private val saveLocalKey: (String, String) -> Boolean = ApiKeyVault::save,
) {
    private data class CacheEntry(
        val p: String?,
        val s: String?,
        val c: String?,
        val ns: Set<String>,
        val result: List<ModelProviderUi>,
    )

    private var providersRaw by mutableStateOf<String?>(null)
    private var settingsRaw by mutableStateOf<String?>(null)
    private var credentialsRaw by mutableStateOf<String?>(null)
    private var lastHostId: String? = null
    @Volatile
    private var cache: CacheEntry? = null

    /** Загружен ли каталог настраиваемых провайдеров с текущего Host (не синтетический fallback). */
    val hasRefreshed: Boolean get() = providersRaw != null

    /** Провайдеры для экрана; [officialNamespaces] отделяют официальных от провайдеров плагинов. */
    fun list(officialNamespaces: Set<String>): List<ModelProviderUi> {
        val p = providersRaw
        val s = settingsRaw
        val c = credentialsRaw
        val cached = cache
        if (cached != null && cached.p == p && cached.s == s && cached.c == c && cached.ns == officialNamespaces) {
            return cached.result
        }
        val parsed = runCatching { parseModelProviders(p, s, c, officialNamespaces) }.getOrDefault(emptyList())
        cache = CacheEntry(p, s, c, officialNamespaces.toSet(), parsed)
        return parsed
    }

    /** Провайдер DeepSeek из каталога Host (свой API-ключ). */
    fun deepSeek(officialNamespaces: Set<String>): ModelProviderUi? = list(officialNamespaces).firstOrNull(::isDeepSeek)

    private fun syncDynamicNetworkHosts(officialNamespaces: Set<String>) {
        // Адреса настроенных провайдеров нужны агенту — сеть агента их пропускает (G-50).
        AgentNetworkPolicy.addDynamic(list(officialNamespaces).flatMap { listOf(it.baseUrl, it.defaultBaseUrl) })
    }

    /** Перечитать каталог, настройки и состояние ключей всех провайдеров. */
    suspend fun refresh(hostId: String) {
        if (lastHostId != null && lastHostId != hostId) {
            providersRaw = null
            settingsRaw = null
            credentialsRaw = null
            cache = null
        }
        lastHostId = hostId
        val settings = repository.hostSettings
        settings.describeSettingsRaw(hostId)?.let { settingsRaw = it }
        settings.configurableProvidersRaw(hostId)?.let { providersRaw = it }
        val officialNamespaces = repository.plugins.officialSettingsNamespaces()
        val refs = list(officialNamespaces).map { it.keyRef }.distinct()
        settings.describeCredentialsRaw(hostId, refs)?.let { credentialsRaw = it }
        syncDynamicNetworkHosts(officialNamespaces)
    }

    /**
     * Сохранить провайдера: ключ — в Host и в Keystore (в «Настройках» видно только ••••1234),
     * поля — в пространство настроек провайдера. Затем перечитать список и каталог моделей.
     * @param key новый ключ; пусто — ключ не меняется.
     * @param baseUrl свой адрес API; пусто — не меняется.
     * @param models модели провайдера; пусто — не меняются.
     * @return false — Host не принял ключ или настройки провайдера: экран не сообщает «сохранено» (DSH-05).
     *   Новый провайдер при отказе в настройках откатывается: его ключ убирается из Host и Keystore,
     *   чтобы не остаться наполовину настроенным (ключ есть, адреса и протокола нет).
     */
    suspend fun save(hostId: String, provider: ModelProviderUi, key: String, baseUrl: String = "", models: List<String> = emptyList()): Boolean {
        // Токен входа по подписке (Claude Pro/Max, ChatGPT, Google) в стороннем приложении запрещён правилами провайдеров —
        // за него блокируют аккаунт. Не сохраняется ни в один провайдер, включая «свой», где бы его ни вставили.
        if (com.dsh.feature.settings.logic.ProviderCatalog.isSubscriptionToken(key)) return false
        if (com.dsh.feature.settings.logic.ProviderCatalog.blocked(provider.id)) return false
        val vaultRef = vaultRefOf(provider)
        val previousKey = if (key.isNotBlank()) withContext(Dispatchers.IO) { ApiKeyVault.use(vaultRef) { it } } else null
        val values = if (provider.settingsNs.isNotBlank()) {
            val path = provider.settingsPath
            buildList<Pair<List<String>, JsonElement>> {
                if (key.isNotBlank()) add(path + "apiKeyEnv" to JsonPrimitive(provider.keyRef))
                // Маршрут не из адаптера обязан объявить протокол, иначе Host отклонит весь провайдер.
                if (!provider.declared) add(path + "api" to JsonPrimitive(wireProtocolFor(provider.id)))
                if (baseUrl.isNotBlank()) add(path + "baseURL" to JsonPrimitive(baseUrl))
                if (models.isNotEmpty()) {
                    add(path + "models" to JsonArray(models.map { buildJsonObject { put("id", it); put("name", it) } }))
                }
            }
        } else emptyList()

        // Для уже настроенного провайдера сначала проверяем setSettings ДО мутации ключа/allowlist (DSH-172).
        var preAppliedSettings = false
        var stagedRemoteCred = false
        val saved = try {
            if (provider.configured && values.isNotEmpty()) {
                if (!repository.hostSettings.setSettings(hostId, provider.settingsNs, values, null)) {
                    refresh(hostId)
                    repository.hostSettings.refreshModelCatalog(hostId)
                    return false
                }
                preAppliedSettings = true
            }

            if (key.isNotBlank()) {
                val credOk = repository.plugins.setCredential(hostId, provider.keyRef, key)
                stagedRemoteCred = credOk
                val localOk = credOk && withContext(Dispatchers.IO) { saveLocalKey(vaultRef, key) }
                if (!credOk || !localOk) {
                    withContext(NonCancellable) {
                        if (credOk) {
                            if (previousKey != null) {
                                repository.plugins.setCredential(hostId, provider.keyRef, previousKey)
                            } else if (!provider.configured) {
                                repository.plugins.unsetCredential(hostId, provider.keyRef)
                            }
                        }
                        if (preAppliedSettings) rollbackProviderSettings(hostId, provider, baseUrl, models)
                    }
                    return false
                }
            }
            var ok = true
            if (!provider.configured && values.isNotEmpty()) {
                ok = repository.hostSettings.setSettings(hostId, provider.settingsNs, values, null)
            }
            // При отказе setSettings откатываем ключ под NonCancellable; saveLocalKey — только после успешного отката в Host (DSH-172, P1-4).
            if (!ok && key.isNotBlank()) {
                withContext(NonCancellable) {
                    if (previousKey != null) {
                        if (repository.plugins.setCredential(hostId, provider.keyRef, previousKey)) {
                            withContext(Dispatchers.IO) { saveLocalKey(vaultRef, previousKey) }
                        }
                    } else if (!provider.configured) {
                        if (repository.plugins.unsetCredential(hostId, provider.keyRef)) {
                            withContext(Dispatchers.IO) { ApiKeyVault.delete(vaultRef) }
                        }
                    }
                }
            }
            if (ok && baseUrl.isNotBlank()) {
                // Свой адрес API — разрешён сети агента только после подтверждённого сохранения (G-50, DSH-172).
                hostOf(baseUrl)?.let { AgentNetworkPolicy.allowHost(it) }
            }
            preAppliedSettings = false
            stagedRemoteCred = false
            ok
        } catch (ce: kotlinx.coroutines.CancellationException) {
            withContext(NonCancellable) {
                if (stagedRemoteCred && key.isNotBlank()) {
                    if (previousKey != null) {
                        if (repository.plugins.setCredential(hostId, provider.keyRef, previousKey)) {
                            withContext(Dispatchers.IO) { saveLocalKey(vaultRef, previousKey) }
                        }
                    } else if (!provider.configured) {
                        if (repository.plugins.unsetCredential(hostId, provider.keyRef)) {
                            withContext(Dispatchers.IO) { ApiKeyVault.delete(vaultRef) }
                        }
                    }
                }
                if (preAppliedSettings) rollbackProviderSettings(hostId, provider, baseUrl, models)
            }
            throw ce
        }
        // Пост-коммитное обновление каталога вынесено за пределы rollback-блока, чтобы закрытие диалога не откатывало сохранённый ключ.
        refresh(hostId)
        repository.hostSettings.refreshModelCatalog(hostId)
        return saved
    }

    private suspend fun rollbackProviderSettings(
        hostId: String,
        provider: ModelProviderUi,
        attemptedBaseUrl: String,
        attemptedModels: List<String>,
    ) {
        val path = provider.settingsPath
        val restore = buildList<Pair<List<String>, JsonElement>> {
            if (attemptedBaseUrl.isNotBlank() && provider.baseUrl.isNotBlank()) {
                add(path + "baseURL" to JsonPrimitive(provider.baseUrl))
            }
            if (attemptedModels.isNotEmpty() && provider.models.isNotEmpty()) {
                add(path + "models" to JsonArray(provider.models.map { buildJsonObject { put("id", it); put("name", it) } }))
            }
        }
        if (restore.isNotEmpty()) {
            repository.hostSettings.setSettings(hostId, provider.settingsNs, restore, null)
        }
    }

    /** Удалить провайдера целиком: СНАЧАЛА профиль настроек (unsetSettings), и только затем ключи из Host и Keystore (DSH-173). */
    suspend fun remove(hostId: String, provider: ModelProviderUi): Boolean {
        if (provider.settingsNs.isNotBlank() && provider.settingsPath.isNotEmpty()) {
            if (!repository.hostSettings.unsetSettings(hostId, provider.settingsNs, listOf(provider.settingsPath))) {
                refresh(hostId)
                return false
            }
        }
        if (!repository.plugins.unsetCredential(hostId, provider.keyRef)) {
            refresh(hostId)
            repository.hostSettings.refreshModelCatalog(hostId)
            return false
        }
        withContext(Dispatchers.IO) { ApiKeyVault.delete(vaultRefOf(provider)) }
        refresh(hostId)
        repository.hostSettings.refreshModelCatalog(hostId)
        return true
    }

    /**
     * Удалить ключ провайдера из Host и Keystore.
     * @return false — Host не подтвердил удаление: локальная отметка о ключе остаётся, потому что Host
     *   продолжает хранить и использовать ключ (DSH-06). Повтор безопасен: удаление в Host идемпотентно.
     */
    suspend fun deleteKey(hostId: String, provider: ModelProviderUi?): Boolean {
        if (provider != null && !repository.plugins.unsetCredential(hostId, provider.keyRef)) return false
        withContext(Dispatchers.IO) {
            ApiKeyVault.delete(if (provider == null) DEEPSEEK_VAULT_REF else vaultRefOf(provider))
        }
        refresh(hostId)
        repository.hostSettings.refreshModelCatalog(hostId)
        return true
    }
}

internal fun normalizedProviderBaseUrl(url: String): String =
    url.trim().trimEnd('/').lowercase(java.util.Locale.ROOT)

/** Строки провайдеров из локального Keystore/Prefs, пока Host не запущен или не синхронизирован. */
internal fun buildDirectOnlyProviderRows(
    context: android.content.Context,
    hostCustom: List<ModelProviderUi>,
): List<com.dsh.feature.settings.ui.ProviderRow> = buildList {
    for (spec in com.dsh.feature.settings.logic.ProviderCatalog.all) {
        val ref = catalogVaultRefFor(spec.id)
        if (ApiKeyVault.has(ref)) {
            val last4 = ApiKeyVault.last4(ref)
            add(
                com.dsh.feature.settings.ui.ProviderRow(
                    id = spec.id,
                    name = spec.name,
                    sub = last4?.let { context.getString(R.string.settings_key_dots, it) } ?: spec.site,
                    ok = true,
                    last4 = last4,
                    catalog = true,
                ),
            )
        }
    }
    val ollamaNorm = normalizedProviderBaseUrl(com.dsh.feature.settings.logic.DshUserPrefs.ollamaBaseUrl)
    if ((com.dsh.feature.settings.logic.DshUserPrefs.ollamaEnabled || ApiKeyVault.has("OLLAMA_API_KEY")) &&
        hostCustom.none { it.id == "ollama-local" || it.id == "ollama" || normalizedProviderBaseUrl(it.baseUrl) == ollamaNorm }
    ) {
        add(
            com.dsh.feature.settings.ui.ProviderRow(
                id = "ollama-local",
                name = "Ollama",
                sub = com.dsh.feature.settings.logic.DshUserPrefs.ollamaBaseUrl.removePrefix("http://"),
                ok = true,
                last4 = null,
                catalog = false,
            ),
        )
    }
    val lmNorm = normalizedProviderBaseUrl(com.dsh.feature.settings.logic.DshUserPrefs.lmStudioBaseUrl)
    if ((com.dsh.feature.settings.logic.DshUserPrefs.lmStudioEnabled || ApiKeyVault.has("LMSTUDIO_API_KEY")) &&
        hostCustom.none { it.id == "lmstudio-local" || it.id == "lmstudio" || normalizedProviderBaseUrl(it.baseUrl) == lmNorm }
    ) {
        add(
            com.dsh.feature.settings.ui.ProviderRow(
                id = "lmstudio-local",
                name = "LM Studio",
                sub = com.dsh.feature.settings.logic.DshUserPrefs.lmStudioBaseUrl.removePrefix("http://"),
                ok = true,
                last4 = null,
                catalog = false,
            ),
        )
    }
    val directCustomUrl = com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl.trim()
    val normDirectUrl = normalizedProviderBaseUrl(directCustomUrl)
    if (directCustomUrl.isNotBlank() && ApiKeyVault.has("CUSTOM_API_API_KEY") &&
        hostCustom.none { it.id == "custom-api" || normalizedProviderBaseUrl(it.baseUrl) == normDirectUrl }
    ) {
        val last4 = ApiKeyVault.last4("CUSTOM_API_API_KEY")
        add(
            com.dsh.feature.settings.ui.ProviderRow(
                id = "custom-api",
                name = "Custom API",
                sub = last4?.let { context.getString(R.string.settings_key_dots, it) }
                    ?: directCustomUrl.removePrefix("https://").removePrefix("http://"),
                ok = true,
                last4 = last4,
                catalog = false,
            ),
        )
    }
}

/** Ссылка на ключ в Keystore: у официального DeepSeek — общий слот, у остальных — свой. */
private fun vaultRefOf(provider: ModelProviderUi): String = if (isDeepSeek(provider)) DEEPSEEK_VAULT_REF else provider.keyRef

/** Ключ официального DeepSeek в Host. */
internal const val DEEPSEEK_KEY_REF = "DEEPSEEK_API_KEY"

/** id официального DeepSeek: маршрут Host и общий провайдер pi-ai, который подменяет его без маршрута. */
private val DEEPSEEK_PROVIDER_IDS = setOf("deepseek-official", "deepseek")

/**
 * Провайдер — официальный DeepSeek. Только точные id и ссылка на ключ: подстрока в имени своего шлюза
 * (`my-deepseek-proxy`) не делает его DeepSeek — иначе его ключ лёг бы в слот официального ключа,
 * а баланс и быстрые функции отправляли бы ключ шлюза в api.deepseek.com (DSH-07).
 */
internal fun isDeepSeek(provider: ModelProviderUi): Boolean =
    provider.id in DEEPSEEK_PROVIDER_IDS || provider.keyRef == DEEPSEEK_KEY_REF

/**
 * id нового своего провайдера из [name]: не совпадает ни с одним провайдером каталога [taken]
 * и с официальным DeepSeek — иначе «свой» провайдер переписал бы чужой профиль и ключ.
 */
internal fun customProviderId(name: String, taken: Set<String>): String {
    val base = name.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "custom-api" }
    val reserved = taken + DEEPSEEK_PROVIDER_IDS + "deepseek-account"
    if (base !in reserved && base.uppercase(java.util.Locale.ROOT).replace('-', '_') + "_API_KEY" != DEEPSEEK_KEY_REF) return base
    return generateSequence(1) { it + 1 }.map { if (it == 1) "$base-custom" else "$base-custom-$it" }.first { it !in reserved }
}
