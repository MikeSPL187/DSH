package com.dsh.plugin.nativehost

import android.content.Context
import android.content.SharedPreferences
import com.deepseek.dsh.plugin.nativesdk.host.PluginStorage
import java.security.MessageDigest

/**
 * Изолированное хранилище ключ-значение для одного нативного плагина (`pluginId`).
 *
 * Каждый плагин получает собственный приватный файл `SharedPreferences` по SHA-256 от `pluginId`,
 * поэтому плагин A не может читать, перезаписывать или исчерпывать квоту плагина B.
 */
class ScopedPluginStorage internal constructor(
    private val pluginId: String,
    private val backend: KvBackend,
) : PluginStorage {

    init {
        require(pluginId.isNotBlank()) { "pluginId must not be blank" }
    }

    constructor(context: Context, pluginId: String) : this(
        pluginId = pluginId,
        backend = SharedPrefsBackend(
            context.applicationContext.getSharedPreferences(prefsNameFor(pluginId), Context.MODE_PRIVATE),
        ),
    )

    override fun get(key: String): String? {
        validateKey(key)
        return backend.get(key)
    }

    override fun put(key: String, value: String) {
        validateKey(key)
        require(value.length <= MAX_VALUE_CHARS) {
            "Plugin storage value exceeds limit ($MAX_VALUE_CHARS chars)"
        }
        synchronized(backend) {
            val existing = backend.contains(key)
            if (!existing && backend.size() >= MAX_KEYS) {
                throw IllegalStateException("Plugin $pluginId exceeded storage key limit ($MAX_KEYS)")
            }
            backend.put(key, value)
        }
    }

    override fun remove(key: String) {
        validateKey(key)
        synchronized(backend) {
            backend.remove(key)
        }
    }

    fun clear() {
        synchronized(backend) {
            backend.clear()
        }
    }

    private fun validateKey(key: String) {
        require(key.isNotBlank() && key.length <= MAX_KEY_CHARS) {
            "Invalid plugin storage key"
        }
    }

    internal interface KvBackend {
        fun get(key: String): String?
        fun put(key: String, value: String)
        fun remove(key: String)
        fun contains(key: String): Boolean
        fun size(): Int
        fun clear()
    }

    private class SharedPrefsBackend(private val prefs: SharedPreferences) : KvBackend {
        override fun get(key: String): String? = prefs.getString(key, null)
        override fun put(key: String, value: String) {
            prefs.edit().putString(key, value).apply()
        }
        override fun remove(key: String) {
            prefs.edit().remove(key).apply()
        }
        override fun contains(key: String): Boolean = prefs.contains(key)
        override fun size(): Int = prefs.all.size
        override fun clear() {
            prefs.edit().clear().apply()
        }
    }

    internal class InMemoryBackend : KvBackend {
        private val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun size(): Int = map.size
        override fun clear() { map.clear() }
    }

    companion object {
        const val MAX_KEY_CHARS = 128
        const val MAX_VALUE_CHARS = 64 * 1024
        const val MAX_KEYS = 256

        fun prefsNameFor(pluginId: String): String {
            require(pluginId.isNotBlank()) { "pluginId must not be blank" }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(pluginId.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            return "dsh_plugin_kv_${digest.take(24)}"
        }

        fun clear(context: Context, pluginId: String) {
            if (pluginId.isBlank()) return
            context.applicationContext
                .getSharedPreferences(prefsNameFor(pluginId), Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }
}
