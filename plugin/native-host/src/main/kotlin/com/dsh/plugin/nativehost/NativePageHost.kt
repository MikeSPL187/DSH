package com.dsh.plugin.nativehost

import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.parseHostJson
import com.deepseek.dsh.plugin.nativesdk.host.PluginHostApi
import com.deepseek.dsh.plugin.nativesdk.host.PluginRpcHost
import com.deepseek.dsh.plugin.nativesdk.host.PluginStorage
import kotlinx.serialization.json.JsonElement
import com.deepseek.dsh.plugin.nativesdk.theme.PluginTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Restricts a native page to its own component and forwards its events to the Host.
 * Generic events use the existing client-slots/dispatch route; [callRpc] invokes
 * an existing plugin-owned Host route without adding a Host-side protocol.
 */
internal class NativePageHost(
    private val componentId: String,
    private val delegate: PluginHostApi,
    private val pluginRpc: suspend (method: String, payload: JsonObject) -> Result<String>,
    private val dispatch: suspend (componentId: String, event: String, payload: JsonObject) -> Unit,
) : PluginHostApi, PluginRpcHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var closed = false

    val isClosed: Boolean
        get() = closed

    fun close() {
        closed = true
        scope.cancel()
    }

    override fun callRpc(method: String, payload: JsonObject, onResult: (Result<JsonElement>) -> Unit) {
        if (closed) return
        scope.launch {
            val result = runSuspendCatching {
                val raw = pluginRpc(method, payload).getOrThrow()
                kotlinx.serialization.json.Json.parseHostJson(raw)
            }
            if (!closed) onResult(result)
        }
    }

    override fun dispatchEvent(componentId: String, event: String, payload: JsonObject) {
        require(componentId == this.componentId) { com.dsh.core.model.Tr.t("A native page may only send events to its own component", "Нативная страница может отправлять события только своему компоненту") }
        if (closed) return
        scope.launch {
            runSuspendCatching { dispatch(componentId, event, payload) }
        }
    }

    override fun openUrl(url: String) = delegate.openUrl(url)
    override fun currentTheme(): PluginTheme = delegate.currentTheme()
    override fun requestCapability(capability: String): Boolean = delegate.requestCapability(capability)
    override fun storage(): PluginStorage = delegate.storage()
}
