package com.dsh

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.ModelCatalogInfo
import com.dsh.core.model.ModelItem
import com.dsh.core.model.ModelProviderGroup
import com.dsh.feature.chat.ReasoningOption

/**
 * Модель и уровень рассуждений для поля ввода чата.
 *
 * Модель сессии — из проекции Host `modelSelection`; модель из кэша сессий — запас, пока Host
 * не ответил; последняя выбранная — только для новой сессии. Пока каталог Host не пришёл,
 * показывается последняя выбранная, чтобы не мигало «Выберите модель».
 */
internal class ChatModelSelection(
    /** Название выбранной модели (как в каталоге). */
    val name: String,
    /** id модели для Host. */
    val id: String,
    /** Группа провайдера выбранной модели; null — модель не нашлась в каталоге. */
    val providerGroup: ModelProviderGroup?,
    /** Группы каталога для листа «Модель» (каталог Host или его кэш). */
    val groups: List<ModelProviderGroup>,
    /** Уровни рассуждений модели из каталога Host. */
    val efforts: List<ReasoningOption>,
    reasoning: MutableState<String>,
    private val lastUsed: LastUsedModel,
    private val available: List<String>,
    private val hostId: String = "",
    private val onExplicitChoice: (providerId: String, modelId: String, name: String) -> Unit = { _, _, _ -> },
) {
    /** Выбранный уровень рассуждений; сбрасывается при смене модели. */
    var reasoningId by reasoning

    /** Подпись выбранного уровня рассуждений. */
    val effortLabel: String get() = efforts.firstOrNull { it.id == reasoningId }?.label.orEmpty()

    /** Запомнить модель по уникальному ключу `(providerId, modelId)` (DSH-167, DSH-168). */
    fun rememberChoice(providerId: String, modelId: String, name: String) {
        lastUsed.setSelection(providerId, modelId, name, hostId)
        onExplicitChoice(providerId, modelId, name)
    }

    /** Запомнить модель по имени (совместимость со старыми вызовами). */
    fun rememberChoice(name: String) {
        val matched = groups.firstNotNullOfOrNull { g ->
            g.models.firstOrNull { it.name == name }?.let { g.id to it }
        }
        if (matched != null) {
            rememberChoice(matched.first, matched.second.id, matched.second.name)
        } else {
            lastUsed.set(name, available, hostId)
            onExplicitChoice("", "", name)
        }
    }

    /** Запомнить выбранный уровень усилий модели (defaultReasoningEffort, отдельно от defaultReasoningLevel). */
    fun rememberEffort(effortId: String) {
        reasoningId = effortId
        lastUsed.setEffort(id, effortId, hostId)
    }
}

internal data class SavedModelSelection(
    val providerId: String,
    val modelId: String,
    val name: String,
)

/** Последняя выбранная модель `(providerId, modelId, name)` и усилие рассуждения; хранятся по `hostId` в SharedPreferences (Инкогнито — строго в RAM). */
@Stable
internal class LastUsedModel(context: Context) {
    private val prefs = context.getSharedPreferences("dsh_model_prefs", Context.MODE_PRIVATE)
    var name by mutableStateOf(prefs.getString(KEY, "").orEmpty())
        private set
    var providerId by mutableStateOf(prefs.getString(KEY_PROVIDER, "").orEmpty())
        private set
    var modelId by mutableStateOf(prefs.getString(KEY_MODEL_ID, "").orEmpty())
        private set
    var hostId by mutableStateOf(prefs.getString(KEY_HOST_ID, "").orEmpty())
        private set
    private var revision by mutableIntStateOf(0)
    private var incognitoSelection by mutableStateOf<SavedModelSelection?>(null)
    private val incognitoEfforts = mutableMapOf<String, String>()

    private fun isEphemeralHost(host: String): Boolean = host == INCOGNITO_HOST_ID

    fun selectionFor(host: String): SavedModelSelection? {
        @Suppress("UNUSED_VARIABLE")
        val rev = revision
        if (isEphemeralHost(host)) return incognitoSelection
        if (host.isNotBlank()) {
            val prefix = hostKeyPrefix(host)
            val p = prefs.getString(prefix + "provider", null).orEmpty()
            val id = prefs.getString(prefix + "id", null).orEmpty()
            val n = prefs.getString(prefix + "name", null).orEmpty()
            if (id.isNotBlank() || n.isNotBlank()) return SavedModelSelection(p, id, n)
            if (hostId.isBlank() || hostId == host) {
                if (modelId.isNotBlank() || name.isNotBlank()) return SavedModelSelection(providerId, modelId, name)
            }
            return null
        }
        return if (modelId.isNotBlank() || name.isNotBlank()) SavedModelSelection(providerId, modelId, name) else null
    }

    fun set(model: String, available: List<String>, host: String = "") {
        if (model !in available) return
        if (isEphemeralHost(host)) {
            incognitoSelection = SavedModelSelection("", "", model)
            return
        }
        val prev = selectionFor(host)
        if (prev != null && prev.name == model && prev.modelId.isBlank() && prev.providerId.isBlank() && (host.isBlank() || hostId == host)) return
        name = model
        if (host.isNotBlank()) hostId = host
        prefs.edit().apply {
            putString(KEY, model)
            if (host.isNotBlank()) {
                putString(KEY_HOST_ID, host)
                val prefix = hostKeyPrefix(host)
                putString(prefix + "provider", "")
                putString(prefix + "id", "")
                putString(prefix + "name", model)
            }
        }.apply()
        revision++
    }

    fun setSelection(provider: String, id: String, displayName: String, host: String = "") {
        val cleanName = displayName.ifBlank { id }
        if (cleanName.isBlank() && id.isBlank()) return
        if (isEphemeralHost(host)) {
            incognitoSelection = SavedModelSelection(provider, id, cleanName)
            return
        }
        val prev = selectionFor(host)
        if (prev != null && prev.providerId == provider && prev.modelId == id && prev.name == cleanName && (host.isBlank() || hostId == host)) return
        providerId = provider
        modelId = id
        name = cleanName
        if (host.isNotBlank()) hostId = host
        prefs.edit().apply {
            putString(KEY_PROVIDER, provider)
            putString(KEY_MODEL_ID, id)
            putString(KEY, cleanName)
            if (host.isNotBlank()) {
                putString(KEY_HOST_ID, host)
                val prefix = hostKeyPrefix(host)
                putString(prefix + "provider", provider)
                putString(prefix + "id", id)
                putString(prefix + "name", cleanName)
            }
        }.apply()
        revision++
    }

    fun effortFor(modelId: String, host: String = ""): String? {
        if (isEphemeralHost(host)) {
            incognitoEfforts[modelId]?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return prefs.getString(effortKey(modelId), null)?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_DEFAULT_EFFORT, null)?.takeIf { it.isNotBlank() }
    }

    fun setEffort(modelId: String, effortId: String, host: String = "") {
        if (effortId.isBlank()) return
        if (isEphemeralHost(host)) {
            if (modelId.isNotBlank()) incognitoEfforts[modelId] = effortId
            return
        }
        prefs.edit()
            .putString(KEY_DEFAULT_EFFORT, effortId)
            .apply { if (modelId.isNotBlank()) putString(effortKey(modelId), effortId) }
            .apply()
    }

    private companion object {
        const val KEY = "last_model_name"
        const val KEY_PROVIDER = "last_model_provider"
        const val KEY_MODEL_ID = "last_model_id"
        const val KEY_HOST_ID = "last_model_host_id"
        const val KEY_DEFAULT_EFFORT = "default_reasoning_effort"
        fun effortKey(modelId: String): String = "effort_$modelId"
        fun hostKeyPrefix(host: String): String = "host_${host}_"
    }
}

/**
 * Разрешение выбранной модели строго по паре `(providerId, modelId)` в каталоге групп,
 * исключая смешивание одноимённых моделей разных провайдеров (DSH-167) и уважая явный
 * выбор пользователя в меню нового чата поверх `defaultModel` (DSH-168).
 */
internal fun resolveModelEntry(
    groups: List<ModelProviderGroup>,
    preferredProviderId: String?,
    preferredModelId: String?,
    preferredName: String?,
): Pair<ModelProviderGroup, ModelItem>? {
    if (!preferredProviderId.isNullOrBlank() && !preferredModelId.isNullOrBlank()) {
        groups.firstOrNull { it.id == preferredProviderId }
            ?.let { g -> g.models.firstOrNull { it.id == preferredModelId }?.let { return g to it } }
    }
    // Поддержка квалифицированного токена `"providerId/modelId"` из Host или Room (DSH-167).
    if (preferredProviderId.isNullOrBlank() && !preferredModelId.isNullOrBlank()) {
        val slash = preferredModelId.indexOf('/')
        if (slash > 0 && slash < preferredModelId.lastIndex) {
            val prov = preferredModelId.substring(0, slash)
            val mod = preferredModelId.substring(slash + 1)
            groups.firstOrNull { it.id == prov }
                ?.let { g -> g.models.firstOrNull { it.id == mod || it.name == mod }?.let { return g to it } }
        }
    }
    if (!preferredModelId.isNullOrBlank()) {
        groups.firstNotNullOfOrNull { g -> g.models.firstOrNull { it.id == preferredModelId }?.let { g to it } }
            ?.let { return it }
    }
    if (!preferredProviderId.isNullOrBlank() && !preferredName.isNullOrBlank()) {
        groups.firstOrNull { it.id == preferredProviderId }
            ?.let { g -> g.models.firstOrNull { it.name == preferredName }?.let { return g to it } }
    }
    if (!preferredName.isNullOrBlank()) {
        groups.firstNotNullOfOrNull { g -> g.models.firstOrNull { it.id == preferredName }?.let { g to it } }
            ?.let { return it }
        groups.firstNotNullOfOrNull { g -> g.models.firstOrNull { it.name == preferredName }?.let { g to it } }
            ?.let { return it }
    }
    return null
}

/**
 * @param catalog каталог моделей Host.
 * @param cachedGroups группы из кэша каталога (пока Host запускается).
 * @param available названия доступных моделей (Host или кэш).
 * @param idByName id модели по названию (запасной словарь при пустых группах).
 * @param sessionModel модель открытой сессии из кэша сессий (null для нового чата).
 * @param hostSessionModel модель открытой сессии из проекции Host.
 * @param defaultModel модель по умолчанию из настроек приложения.
 * @param hasActiveSession true — открыта существующая сессия; false — новый чат.
 */
@Composable
internal fun rememberChatModelSelection(
    catalog: ModelCatalogInfo,
    cachedGroups: List<ModelProviderGroup>,
    available: List<String>,
    idByName: Map<String, String>,
    sessionModel: String?,
    hostSessionModel: String?,
    defaultModel: String = "",
    hasActiveSession: Boolean = sessionModel != null || hostSessionModel != null,
    hostId: String = "",
    chatScopeKey: String = "",
    extraGroups: List<ModelProviderGroup> = emptyList(),
): ChatModelSelection {
    val context = LocalContext.current
    val lastUsed = remember { LastUsedModel(context) }
    val isIncognito = hostId == INCOGNITO_HOST_ID
    val effectiveScopeKey = chatScopeKey.ifBlank { hostId }
    // В Инкогнито явный выбор хранится строго в RAM (без rememberSaveable Bundle на диске).
    var persistedExplicitRaw by rememberSaveable(effectiveScopeKey) { mutableStateOf<String?>(null) }
    var incognitoExplicitRaw by remember(effectiveScopeKey, isIncognito) { mutableStateOf<String?>(null) }
    val explicitRaw = if (isIncognito) incognitoExplicitRaw else persistedExplicitRaw
    val explicitChoice: Triple<String, String, String>? = remember(explicitRaw) {
        val raw = explicitRaw ?: return@remember null
        val parts = raw.split('\u0000')
        if (parts.size == 3) Triple(parts[0], parts[1], parts[2]) else null
    }

    val baseGroups = catalog.groups.ifEmpty { cachedGroups }
    val groups = if (extraGroups.isNotEmpty()) (extraGroups + baseGroups).distinctBy { it.id } else baseGroups
    fun findInGroups(token: String?): Pair<ModelProviderGroup, ModelItem>? =
        resolveModelEntry(groups, preferredProviderId = null, preferredModelId = token, preferredName = token)

    val savedForHost = lastUsed.selectionFor(hostId)
    val hostEntry = findInGroups(hostSessionModel)
    val sessionEntry = findInGroups(sessionModel)
    val explicitEntry = explicitChoice?.let { (p, id, n) -> resolveModelEntry(groups, p, id, n) }
    val lastUsedEntry = savedForHost?.let { resolveModelEntry(groups, it.providerId, it.modelId, it.name) }
    val defaultEntry = findInGroups(defaultModel)
    val catalogDefaultEntry = findInGroups(catalog.defaultModel)
    val firstGroupEntry = groups.firstOrNull()?.let { g -> g.models.firstOrNull()?.let { g to it } }

    // Для существующей сессии приоритет у модели сессии; в новом чате явный выбор в меню главнее defaultModel (DSH-168).
    val resolved: Pair<ModelProviderGroup, ModelItem>? = if (hasActiveSession) {
        hostEntry ?: sessionEntry ?: explicitEntry ?: lastUsedEntry ?: defaultEntry ?: catalogDefaultEntry ?: firstGroupEntry
    } else {
        explicitEntry ?: defaultEntry ?: lastUsedEntry ?: catalogDefaultEntry ?: firstGroupEntry
    }

    val currentName = resolved?.second?.name ?: when {
        available.isEmpty() -> when {
            explicitChoice != null && explicitChoice.third.isNotBlank() -> explicitChoice.third
            savedForHost != null -> savedForHost.name
            else -> ""
        }
        !hostSessionModel.isNullOrBlank() && hostSessionModel in available -> hostSessionModel
        !sessionModel.isNullOrBlank() && sessionModel in available -> sessionModel
        explicitChoice != null && explicitChoice.third in available -> explicitChoice.third
        defaultModel in available -> defaultModel
        savedForHost != null && savedForHost.name in available -> savedForHost.name
        else -> available.first()
    }
    val group = resolved?.first
    val meta: ModelItem? = resolved?.second
    val modelId = meta?.id ?: explicitChoice?.second?.takeIf { it.isNotBlank() } ?: idByName[currentName] ?: currentName

    LaunchedEffect(hostId, group?.id, modelId, currentName) {
        if (isIncognito) return@LaunchedEffect
        if (group != null && modelId.isNotBlank()) {
            lastUsed.setSelection(group.id, modelId, currentName, hostId)
        } else if (currentName.isNotBlank() && currentName in available) {
            lastUsed.set(currentName, available, hostId)
        }
    }

    val efforts = meta?.reasoningEfforts?.map { ReasoningOption(it.id, it.name, it.description) }.orEmpty()
    val savedEffort = remember(modelId, efforts, hostId) {
        lastUsed.effortFor(modelId, hostId)?.takeIf { saved -> efforts.any { it.id == saved } }
    }
    val defaultEffort = savedEffort ?: meta?.defaultReasoningEffort ?: efforts.firstOrNull()?.id.orEmpty()

    val selectionKey = "${group?.id.orEmpty()}:$modelId"
    val reasoning = remember(selectionKey) { mutableStateOf(defaultEffort) }
    // Уровень, которого у модели нет (каталог ещё не пришёл), заменяется сохранённым или уровнем по умолчанию.
    LaunchedEffect(selectionKey, meta, savedEffort) {
        if (efforts.none { it.id == reasoning.value }) reasoning.value = defaultEffort
    }
    return ChatModelSelection(
        name = currentName,
        id = modelId,
        providerGroup = group,
        groups = groups,
        efforts = efforts,
        reasoning = reasoning,
        lastUsed = lastUsed,
        available = available,
        hostId = hostId,
        onExplicitChoice = { p, id, n ->
            val encoded = "$p\u0000$id\u0000$n"
            if (isIncognito) incognitoExplicitRaw = encoded else persistedExplicitRaw = encoded
        },
    )
}
