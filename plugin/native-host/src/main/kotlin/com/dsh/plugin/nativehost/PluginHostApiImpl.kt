package com.dsh.plugin.nativehost

import com.deepseek.dsh.plugin.nativesdk.contract.PluginCapabilities
import com.deepseek.dsh.plugin.nativesdk.host.PluginHostApi
import com.deepseek.dsh.plugin.nativesdk.host.PluginStorage
import com.deepseek.dsh.plugin.nativesdk.theme.PluginTheme
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.net.URI

/**
 * Реализация [PluginHostApi] в приложении — единственное, к чему плагин может прикоснуться.
 *
 * Каждая возможность проходит три проверки:
 * 1. **Объявление**: возможность указана в `descriptor.capabilities` плагина;
 * 2. **Белый список**: домены URL (`urlAllowlist`) и строгое пространство имён `componentId`;
 * 3. **Журнал**: каждый вызов (включая отклонённые) записывается в [NativePluginAuditLog].
 */
class PluginHostApiImpl(
    private val pluginId: String,
    private val declaredCapabilities: Set<String>,
    private val themeProvider: () -> PluginTheme,
    private val dispatcher: suspend (componentId: String, event: String, payload: JsonObject) -> Unit,
    private val urlOpener: (url: String) -> Unit,
    private val urlAllowlist: (url: String) -> Boolean,
    private val storageBackend: PluginStorage,
    private val audit: (pluginId: String, capability: String) -> Unit,
) : PluginHostApi {

    init {
        require(pluginId.isNotBlank()) { "pluginId must not be blank" }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val dispatchScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1),
    )

    override fun dispatchEvent(componentId: String, event: String, payload: JsonObject) {
        if (!ownsComponent(pluginId, componentId)) {
            audit(pluginId, "dispatch:denied")
            throw IllegalArgumentException(
                com.dsh.core.model.Tr.t(
                    "componentId namespace must match plugin id ($pluginId), got: $componentId",
                    "Пространство имён componentId должно совпадать с id плагина ($pluginId), получено: $componentId",
                ),
            )
        }
        audit(pluginId, "dispatch:$event")
        dispatchScope.launch {
            try {
                dispatcher(componentId, event, payload)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("PluginHostApi", "dispatch $event failed for $pluginId", e)
            }
        }
    }

    override fun openUrl(url: String) {
        requireCapability(PluginCapabilities.OPEN_URL)
        val trimmed = url.trim()
        if (!urlAllowlist(trimmed)) {
            audit(pluginId, "openUrl:denied")
            throw SecurityException(
                com.dsh.core.model.Tr.t(
                    "URL is not in allowlist for plugin $pluginId",
                    "URL не входит в разрешённый список для плагина $pluginId",
                ),
            )
        }
        val host = runCatching { URI(trimmed).host.orEmpty() }.getOrDefault("")
        audit(pluginId, if (host.isNotBlank()) "openUrl:$host" else "openUrl")
        urlOpener(trimmed)
    }

    override fun currentTheme(): PluginTheme = themeProvider()

    override fun requestCapability(capability: String): Boolean =
        capability in declaredCapabilities

    override fun storage(): PluginStorage {
        requireCapability(PluginCapabilities.STORAGE)
        audit(pluginId, "storage")
        return storageBackend
    }

    fun close() {
        dispatchScope.cancel()
    }

    private fun requireCapability(capability: String) {
        if (capability !in declaredCapabilities) {
            audit(pluginId, "capability:denied:$capability")
            throw IllegalStateException(
                com.dsh.core.model.Tr.t(
                    "Plugin $pluginId did not declare capability $capability",
                    "Плагин $pluginId не объявил возможность $capability",
                ),
            )
        }
    }

    companion object {
        /** Проверка принадлежности `componentId` к пространству имён `pluginId` без коллизии префиксов (`foo` != `foobar`). */
        fun ownsComponent(pluginId: String, componentId: String): Boolean {
            if (pluginId.isBlank() || componentId.isBlank()) return false
            if (componentId == pluginId) return true
            return componentId.startsWith("$pluginId.") ||
                componentId.startsWith("$pluginId:") ||
                componentId.startsWith("$pluginId/") ||
                componentId.startsWith("$pluginId#")
        }

        /**
         * Проверка URL плагина: только `https://`, без учётных данных и пробелов, не loopback/wildcard,
         * и хост строго совпадает с [allowedHosts] (точное совпадение или субдомен).
         * При пустом [allowedHosts] — всегда `false` (fail-closed).
         */
        fun isAllowedPluginUrl(raw: String, allowedHosts: Set<String>): Boolean {
            if (allowedHosts.isEmpty()) return false
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (!uri.userInfo.isNullOrEmpty()) return false
            val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
            if (host == "localhost" || host.endsWith(".localhost") ||
                host == "0.0.0.0" || host == "::1" || host == "[::1]" || host.startsWith("127.")
            ) {
                return false
            }
            return allowedHosts.any { allowed ->
                val clean = allowed.trim().lowercase().removePrefix(".").trimEnd('.')
                clean.isNotEmpty() && (host == clean || host.endsWith(".$clean"))
            }
        }
    }
}
