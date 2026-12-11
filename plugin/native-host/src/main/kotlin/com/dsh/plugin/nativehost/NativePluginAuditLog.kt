package com.dsh.plugin.nativehost

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Кольцевой журнал аудита вызовов сторонних нативных плагинов (`MAX_ENTRIES = 500`).
 *
 * Записывает каждый вызов [PluginHostApiImpl] (включая отклонённые `openUrl:denied`),
 * хранится в приватных `SharedPreferences` приложения и доступен в настройках безопасности.
 */
object NativePluginAuditLog {
    const val MAX_ENTRIES = 500
    private const val PREFS_NAME = "dsh_native_plugin_audit"
    private const val KEY_ENTRIES = "entries_json"

    @Serializable
    data class AuditEntry(
        val timestampMs: Long,
        val pluginId: String,
        val capability: String,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val buffer = ArrayDeque<AuditEntry>(MAX_ENTRIES)
    private var prefs: SharedPreferences? = null

    private val _entries = MutableStateFlow<List<AuditEntry>>(emptyList())
    val entries: StateFlow<List<AuditEntry>> = _entries.asStateFlow()

    fun init(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(lock) {
            prefs = sp
            val raw = sp.getString(KEY_ENTRIES, null)
            buffer.clear()
            if (!raw.isNullOrBlank() && !com.dsh.core.model.jsonTooDeep(raw)) {
                val restored = runCatching { json.decodeFromString<List<AuditEntry>>(raw) }.getOrDefault(emptyList())
                restored.takeLast(MAX_ENTRIES).forEach { buffer.addLast(it) }
            }
            _entries.value = buffer.toList()
        }
    }

    fun record(pluginId: String, capability: String, nowMs: Long = System.currentTimeMillis()) {
        val cleanPlugin = pluginId.trim().take(128)
        val cleanCap = capability.trim().take(128)
        if (cleanPlugin.isEmpty() || cleanCap.isEmpty()) return
        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(AuditEntry(timestampMs = nowMs, pluginId = cleanPlugin, capability = cleanCap))
            val snapshot = buffer.toList()
            _entries.value = snapshot
            prefs?.let { sp ->
                runCatching {
                    sp.edit().putString(KEY_ENTRIES, json.encodeToString(snapshot)).apply()
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
            prefs?.edit()?.remove(KEY_ENTRIES)?.apply()
        }
    }
}
