package com.dsh

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.core.model.ModelProviderGroup
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
internal data class CachedModelEntry(val id: String, val name: String)

@Serializable
internal data class CachedHostCatalogPayload(
    val groups: List<ModelProviderGroup> = emptyList(),
    val entries: List<CachedModelEntry> = emptyList(),
)

/** Кэш последнего каталога моделей (меню моделей доступно сразу при холодном старте). */
data class CachedModelCatalog(
    val groups: List<ModelProviderGroup>,
    val names: List<String>,
    val ids: List<String>,
)

/** Наблюдаемое состояние кэша каталога моделей; изолировано по `hostId` (DSH-086). */
class ModelCatalogCacheState(initial: CachedModelCatalog = emptyCachedModelCatalog()) {
    var hostId by mutableStateOf<String?>(null)
    var groups by mutableStateOf(initial.groups)
    var names by mutableStateOf(initial.names)
    var ids by mutableStateOf(initial.ids)

    fun applyIfEmpty(loaded: CachedModelCatalog) {
        if (groups.isEmpty() && loaded.groups.isNotEmpty()) groups = loaded.groups
        if (names.isEmpty() && loaded.names.isNotEmpty()) names = loaded.names
        if (ids.isEmpty() && loaded.ids.isNotEmpty()) ids = loaded.ids
    }

    fun replaceForHost(targetHostId: String, catalog: CachedModelCatalog) {
        hostId = targetHostId
        groups = catalog.groups
        names = catalog.names
        ids = catalog.ids
    }
}

fun emptyCachedModelCatalog(): CachedModelCatalog =
    CachedModelCatalog(emptyList(), emptyList(), emptyList())

private const val PREFS = "dsh_model_catalog_cache"
private val catalogCacheJson = Json { ignoreUnknownKeys = true }

private fun hostCacheKey(hostId: String): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(hostId.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return "host_catalog_${digest.take(24)}"
}

/** Прочитать кэш конкретного Host из SharedPreferences; повреждённые данные — пусто. */
fun readCachedModelCatalog(context: Context, hostId: String): CachedModelCatalog {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val raw = prefs.getString(hostCacheKey(hostId), null)
    if (!raw.isNullOrBlank()) {
        val payload = runCatching {
            catalogCacheJson.decodeFromString(CachedHostCatalogPayload.serializer(), raw)
        }.getOrNull()
        if (payload != null) {
            val entries = payload.entries.filter { it.id.isNotBlank() && it.name.isNotBlank() }
            return CachedModelCatalog(
                groups = payload.groups,
                names = entries.map { it.name },
                ids = entries.map { it.id },
            )
        }
    }
    // Обратная совместимость со старым не-scoped кэшем — только для локального хоста.
    if (hostId == com.dsh.core.model.HostDescriptor.Local().id) {
        return readCachedModelCatalog(context)
    }
    return emptyCachedModelCatalog()
}

/** Записать кэш каталога конкретного Host единым атомарным JSON-объектом (группы + модели). */
fun writeCachedModelCatalog(
    context: Context,
    hostId: String,
    groups: List<ModelProviderGroup>,
    names: List<String>,
    ids: List<String>,
) {
    val entries = names.zip(ids)
        .filter { (name, id) -> name.isNotBlank() && id.isNotBlank() }
        .map { (name, id) -> CachedModelEntry(id = id, name = name) }
    val payload = CachedHostCatalogPayload(groups = groups, entries = entries)
    runCatching {
        val encoded = catalogCacheJson.encodeToString(CachedHostCatalogPayload.serializer(), payload)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(hostCacheKey(hostId), encoded)
            .apply()
    }
}

/** Прочитать кэш из SharedPreferences один раз; повреждённые данные — пусто. */
fun readCachedModelCatalog(context: Context): CachedModelCatalog {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val groups = runCatching {
        catalogCacheJson.decodeFromString(
            ListSerializer(ModelProviderGroup.serializer()),
            prefs.getString("groups", "[]").orEmpty(),
        )
    }.getOrDefault(emptyList())
    val entriesRaw = prefs.getString("entries", null)
    if (!entriesRaw.isNullOrBlank()) {
        val entries = runCatching {
            catalogCacheJson.decodeFromString(ListSerializer(CachedModelEntry.serializer()), entriesRaw)
        }.getOrDefault(emptyList()).filter { it.id.isNotBlank() && it.name.isNotBlank() }
        return CachedModelCatalog(
            groups = groups,
            names = entries.map { it.name },
            ids = entries.map { it.id },
        )
    }
    // Обратная совместимость со старым разделённым форматом.
    val legacyNames = prefs.getString("names", "").orEmpty()
        .split('\u0001').filter { it.isNotBlank() }
    val legacyIds = prefs.getString("ids", "").orEmpty()
        .split('\u0001').filter { it.isNotBlank() }
    val pairCount = minOf(legacyNames.size, legacyIds.size)
    return CachedModelCatalog(
        groups = groups,
        names = legacyNames.take(pairCount),
        ids = legacyIds.take(pairCount),
    )
}

/** Записать кэш групп провайдеров. */
fun writeCachedModelGroups(context: Context, groups: List<ModelProviderGroup>) {
    runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(
            "groups",
            catalogCacheJson.encodeToString(ListSerializer(ModelProviderGroup.serializer()), groups),
        ).apply()
    }
}

/** Записать кэш пар `(id, name)` моделей единым атомарным JSON-массивом. */
fun writeCachedModelNames(context: Context, names: List<String>, ids: List<String>) {
    val entries = names.zip(ids)
        .filter { (name, id) -> name.isNotBlank() && id.isNotBlank() }
        .map { (name, id) -> CachedModelEntry(id = id, name = name) }
    runCatching {
        val encoded = catalogCacheJson.encodeToString(ListSerializer(CachedModelEntry.serializer()), entries)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("entries", encoded)
            .remove("names")
            .remove("ids")
            .apply()
    }
}
