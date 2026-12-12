package com.dsh.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.core.data.DshRepository
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.atomic.AtomicLong

/** Вариант режима доступа (элемент `permissionPresets/catalog` Host). */
data class PermissionPresetOption(val value: String, val name: String)

/**
 * Режим доступа по умолчанию: варианты — из `permissionPresets/catalog` Host, текущее значение —
 * `permission.defaultPreset` из `settings/describe`, запись — через `settings/mutate`.
 *
 * Список не зашит в клиент: появится в Host новый режим (например, auto review) —
 * он сразу будет в настройках, без нового APK.
 */
object HostPermissionPreset {
    /** Все режимы Host; пусто — ещё не прочитаны. */
    var options by mutableStateOf<List<PermissionPresetOption>>(emptyList())
        private set

    /** Текущий режим по умолчанию; null — ещё не прочитан. */
    var current by mutableStateOf<String?>(null)
        private set

    /** Последняя прочитанная revision настроек — expectedRevision при записи. */
    private var revision: Int = 0

    private val mutex = Mutex()
    private val stateLock = Any()
    private val generation = AtomicLong(0L)

    @Volatile
    private var activeHostId: String? = null

    @Volatile
    private var reader: (() -> Unit)? = null

    @Volatile
    private var writer: ((String) -> Unit)? = null

    fun wire(repository: DshRepository, hostId: String, scope: CoroutineScope) {
        val gen = synchronized(stateLock) {
            if (activeHostId != hostId) {
                activeHostId = hostId
                options = emptyList()
                current = null
                revision = 0
                generation.incrementAndGet()
            } else {
                generation.get()
            }
        }
        reader = {
            scope.launch {
                mutex.withLock {
                    if (isCurrentHost(hostId, gen)) {
                        load(repository, hostId, gen)
                    }
                }
            }
        }
        writer = { value ->
            scope.launch {
                mutex.withLock {
                    if (!isCurrentHost(hostId, gen)) return@withLock
                    runSuspendCatching { mutate(repository, hostId, value) }
                    if (isCurrentHost(hostId, gen)) {
                        load(repository, hostId, gen)
                    }
                }
            }
        }
        reader?.invoke()
    }

    fun refresh() = reader?.invoke()

    fun set(value: String) = writer?.invoke(value)

    private fun isCurrentHost(hostId: String, gen: Long): Boolean =
        activeHostId == hostId && generation.get() == gen

    private suspend fun load(repository: DshRepository, hostId: String, gen: Long) {
        val settings = repository.hostSettings
        val parsedOptions = runSuspendCatching { settings.permissionPresets(hostId) }.getOrDefault(emptyList())
            .map { (value, name) -> PermissionPresetOption(value, name) }
        val doc = runSuspendCatching { settings.namespace(hostId, NS) }.getOrNull()
        synchronized(stateLock) {
            if (!isCurrentHost(hostId, gen)) return
            doc?.revision?.let { revision = it }
            if (parsedOptions.isNotEmpty()) options = parsedOptions
            current = (doc?.value?.get("defaultPreset") as? JsonPrimitive)?.contentOrNull
        }
    }

    private suspend fun mutate(repository: DshRepository, hostId: String, value: String) {
        val rev = synchronized(stateLock) { revision }
        repository.hostSettings.setSettings(hostId, NS, listOf(listOf("defaultPreset") to JsonPrimitive(value)), rev)
    }

    private const val NS = "permission"
}
