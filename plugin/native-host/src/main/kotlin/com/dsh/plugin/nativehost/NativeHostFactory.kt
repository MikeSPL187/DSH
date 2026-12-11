package com.dsh.plugin.nativehost

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.deepseek.dsh.plugin.nativesdk.contract.PluginCapabilities
import com.deepseek.dsh.plugin.nativesdk.host.PluginHostApi
import com.deepseek.dsh.plugin.nativesdk.host.PluginStorage
import com.deepseek.dsh.plugin.nativesdk.theme.PluginTheme
import kotlinx.serialization.json.JsonObject

/**
 * Создать изолированный [PluginHostApi] для конкретного внешнего IPC-плагина:
 * - непустой `pluginId`;
 * - только объявленные и допустимые `capabilities`;
 * - реальная проверка `urlAllowlist` по [allowedUrlHosts];
 * - изолированное по `pluginId` хранилище [ScopedPluginStorage];
 * - запись всех вызовов в [NativePluginAuditLog].
 */
fun createScopedPluginHostApi(
    context: Context,
    pluginId: String,
    declaredCapabilities: Set<String>,
    allowedUrlHosts: Set<String>,
    themeProvider: () -> PluginTheme,
    dispatcher: suspend (componentId: String, event: String, payload: JsonObject) -> Unit,
    urlOpener: (url: String) -> Unit = { url -> defaultUrlOpener(context, url) },
): PluginHostApi = PluginHostApiImpl(
    pluginId = pluginId,
    declaredCapabilities = declaredCapabilities.intersect(PluginCapabilities.ALL),
    themeProvider = themeProvider,
    dispatcher = dispatcher,
    urlOpener = urlOpener,
    urlAllowlist = { raw -> PluginHostApiImpl.isAllowedPluginUrl(raw, allowedUrlHosts) },
    storageBackend = ScopedPluginStorage(context, pluginId),
    audit = { pid, cap -> NativePluginAuditLog.record(pid, cap) },
)

/**
 * Базовый fail-closed экземпляр [PluginHostApi] для корня композиции (когда конкретный плагин не выбран).
 *
 * Не выдаёт никаких capabilities (`emptySet()`), блокирует `openUrl` (`{ false }`) и `storage`
 * ([DeniedPluginStorage]), и пишет все попытки в [NativePluginAuditLog].
 */
@Composable
fun rememberNativeHostApi(
    dispatcher: suspend (componentId: String, event: String, payload: JsonObject) -> Unit,
): PluginHostApi {
    val theme = rememberPluginTheme()
    val currentTheme = androidx.compose.runtime.rememberUpdatedState(theme)
    return remember(dispatcher) {
        PluginHostApiImpl(
            pluginId = ROOT_BUS_PLUGIN_ID,
            declaredCapabilities = emptySet(),
            themeProvider = { currentTheme.value },
            dispatcher = dispatcher,
            urlOpener = { /* fail-closed: openUrl запрещён без конкретного плагина */ },
            urlAllowlist = { false },
            storageBackend = DeniedPluginStorage,
            audit = { pid, cap -> NativePluginAuditLog.record(pid, cap) },
        )
    }
}

private const val ROOT_BUS_PLUGIN_ID = "dsh.host.bus"

private fun defaultUrlOpener(context: Context, url: String) {
    runCatching {
        context.applicationContext.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** Fail-closed заглушка хранилища для корневой шины без привязки к плагину. */
private object DeniedPluginStorage : PluginStorage {
    override fun get(key: String): String? = throw SecurityException("Storage is not available without a plugin scope")
    override fun put(key: String, value: String) = throw SecurityException("Storage is not available without a plugin scope")
    override fun remove(key: String) = throw SecurityException("Storage is not available without a plugin scope")
}
