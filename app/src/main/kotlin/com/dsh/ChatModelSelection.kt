package com.dsh

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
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
    private val onExplicitChoice: (providerId: String, modelId: String, name: String) -> Unit = { _, _, _ -> },
) {
    /** Выбранный уровень рассуждений; сбрасывается при смене модели. */
    var reasoningId by reasoning

    /** Подпись выбранного уровня рассуждений. */
    val effortLabel: String get() = efforts.firstOrNull { it.id == reasoningId }?.label.orEmpty()

    /** Запомнить модель по уникальному ключу `(providerId, modelId)` (DSH-167, DSH-168). */
    fun rememberChoice(providerId: String, modelId: String, name: String) {
        lastUsed.setSelection(providerId, modelId, name)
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
            lastUsed.set(name, available)
            onExplicitChoice("", "", name)
        }
    }

    /** Запомнить выбранный уровень усилий модели (defaultReasoningEffort, отдельно от defaultReasoningLevel). */
    fun rememberEffort(effortId: String) {
        reasoningId = effortId
        lastUsed.setEffort(id, effortId)
    }
}

/** Последняя выбранная модель `(providerId, modelId, name)` и усилие рассуждения; хранятся в SharedPreferences. */
@Stable
internal class LastUsedModel(context: Context) {
    private val prefs = context.getSharedPreferences("dsh_model_prefs", Context.MODE_PRIVATE)
    var name by mutableStateOf(prefs.getString(KEY, "").orEmpty())
        private set
    var providerId by mutableStateOf(prefs.getString(KEY_PROVIDER, "").orEmpty())
        private set
    var modelId by mutableStateOf(prefs.getString(KEY_MODEL_ID, "").orEmpty())
        private set

    fun set(model: String, available: List<String>) {
        if (model in available && model != name) {
            name = model
            prefs.edit().putString(KEY, model).apply()
        }
    }

    fun setSelection(provider: String, id: String, displayName: String) {
        val cleanName = displayName.ifBlank { id }
        if (cleanName.isBlank() && id.isBlank()) return
        providerId = provider
        modelId = id
        name = cleanName
        prefs.edit()
            .putString(KEY_PROVIDER, provider)
            .putString(KEY_MODEL_ID, id)
            .putString(KEY, cleanName)
            .apply()
    }

    fun effortFor(modelId: String): String? =
        prefs.getString(effortKey(modelId), null)?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_DEFAULT_EFFORT, null)?.takeIf { it.isNotBlank() }

    fun setEffort(modelId: String, effortId: String) {
        if (effortId.isBlank()) return
        prefs.edit()
            .putString(KEY_DEFAULT_EFFORT, effortId)
            .apply { if (modelId.isNotBlank()) putString(effortKey(modelId), effortId) }
            .apply()
    }

    private companion object {
        const val KEY = "last_model_name"
        const val KEY_PROVIDER = "last_model_provider"
        const val KEY_MODEL_ID = "last_model_id"
        const val KEY_DEFAULT_EFFORT = "default_reasoning_effort"
        fun effortKey(modelId: String): String = "effort_$modelId"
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
): ChatModelSelection {
    val context = LocalContext.current
    val lastUsed = remember { LastUsedModel(context) }
    var explicitChoice by remember { mutableStateOf<Triple<String, String, String>?>(null) }

    val groups = catalog.groups.ifEmpty { cachedGroups }
    fun findInGroups(token: String?): Pair<ModelProviderGroup, ModelItem>? =
        resolveModelEntry(groups, preferredProviderId = null, preferredModelId = token, preferredName = token)

    val hostEntry = findInGroups(hostSessionModel)
    val sessionEntry = findInGroups(sessionModel)
    val explicitEntry = explicitChoice?.let { (p, id, n) -> resolveModelEntry(groups, p, id, n) }
    val lastUsedEntry = resolveModelEntry(groups, lastUsed.providerId, lastUsed.modelId, lastUsed.name)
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
        available.isEmpty() -> explicitChoice?.third?.ifBlank { lastUsed.name } ?: lastUsed.name
        !hostSessionModel.isNullOrBlank() && hostSessionModel in available -> hostSessionModel
        !sessionModel.isNullOrBlank() && sessionModel in available -> sessionModel
        explicitChoice != null && explicitChoice!!.third in available -> explicitChoice!!.third
        defaultModel in available -> defaultModel
        lastUsed.name in available -> lastUsed.name
        else -> available.first()
    }
    val group = resolved?.first
    val meta: ModelItem? = resolved?.second
    val modelId = meta?.id ?: explicitChoice?.second?.takeIf { it.isNotBlank() } ?: idByName[currentName] ?: currentName

    LaunchedEffect(group?.id, modelId, currentName) {
        if (group != null && modelId.isNotBlank()) {
            lastUsed.setSelection(group.id, modelId, currentName)
        } else if (currentName.isNotBlank()) {
            lastUsed.set(currentName, available)
        }
    }

    val efforts = meta?.reasoningEfforts?.map { ReasoningOption(it.id, it.name, it.description) }.orEmpty()
    val savedEffort = remember(modelId, efforts) {
        lastUsed.effortFor(modelId)?.takeIf { saved -> efforts.any { it.id == saved } }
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
        onExplicitChoice = { p, id, n -> explicitChoice = Triple(p, id, n) },
    )
}
