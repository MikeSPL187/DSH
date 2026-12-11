package com.deepseek.dsh.plugin.nativesdk.ipc

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import com.deepseek.dsh.plugin.nativesdk.render.DshUiSpec
import com.deepseek.dsh.plugin.nativesdk.render.DshUiSpecParser
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Процессно-изолированный IPC-протокол сторонних нативных APK-плагинов (`Bound Service` + `DshUiSpec`).
 *
 * Код внешнего APK НИКОГДА не загружается в процесс DSH (`PathClassLoader` / `CONTEXT_INCLUDE_CODE`
 * полностью запрещены). Вместо этого внешний APK экспортирует `Service`, защищённый signature-разрешением
 * `${bindPluginPermission}`, и возвращает декларативный JSON `DshUiSpec` по ограниченному по размеру
 * и глубине каналу Binder.
 */
object DshPluginIpc {
    const val DESCRIPTOR = "app.dsh.mobile.plugin.v1.IDshUiPluginService"

    /** Получить [PluginIpcDescriptor] в формате JSON. */
    const val TX_GET_DESCRIPTOR = IBinder.FIRST_CALL_TRANSACTION + 0

    /** Отрисовать поверхность: `(surfaceId, stateJson, themeJson) -> DshUiSpec JSON`. */
    const val TX_RENDER_SURFACE = IBinder.FIRST_CALL_TRANSACTION + 1

    /** Передать действие пользователя: `(surfaceId, actionId, payloadJson) -> PluginIpcActionResult JSON`. */
    const val TX_DISPATCH_ACTION = IBinder.FIRST_CALL_TRANSACTION + 2

    /** Максимальный размер одного JSON-сообщения через Binder (512 КБ). */
    const val MAX_IPC_JSON_BYTES = 512 * 1024

    /** Максимальная глубина вложенности JSON (защита от StackOverflowError). */
    const val MAX_IPC_JSON_DEPTH = 256

    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    /** Быстрая проверка глубины вложенности JSON без рекурсивного парсинга. */
    fun isJsonTooDeep(text: String, limit: Int = MAX_IPC_JSON_DEPTH): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (ch in text) {
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> {
                    depth += 1
                    if (depth > limit) return true
                }
                '}', ']' -> if (depth > 0) depth -= 1
            }
        }
        return false
    }

    fun isBoundedJson(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        if (text.length > MAX_IPC_JSON_BYTES) return false
        if (text.toByteArray(Charsets.UTF_8).size > MAX_IPC_JSON_BYTES) return false
        return !isJsonTooDeep(text)
    }
}

/** Объявление поверхности (страницы или слота), которую компаньон рендерит через `DshUiSpec`. */
@Serializable
data class PluginIpcSurfaceDecl(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    /** `"settings_page"`, `"plugins_page"` или `"slot"`. */
    val kind: String = KIND_SETTINGS_PAGE,
    /** Имя `NativeSlot` для `kind == "slot"` (например `"COMPOSER_DOCK"`). */
    val slot: String? = null,
    val order: Int = 0,
) {
    companion object {
        const val KIND_SETTINGS_PAGE = "settings_page"
        const val KIND_PLUGINS_PAGE = "plugins_page"
        const val KIND_SLOT = "slot"
    }
}

/** Идентичность, возможности и поверхности внешнего IPC-плагина. */
@Serializable
data class PluginIpcDescriptor(
    val id: String,
    val name: String,
    val version: Int = 1,
    val capabilities: List<String> = emptyList(),
    val allowedUrlHosts: List<String> = emptyList(),
    val surfaces: List<PluginIpcSurfaceDecl> = emptyList(),
)

/** Запрошенный плагином вызов к `PluginHostApi` (выполняется хостом с проверкой capabilities и allowlist). */
@Serializable
data class PluginIpcHostCall(
    /** `"openUrl"` или `"dispatchEvent"`. */
    val type: String,
    val url: String? = null,
    val componentId: String? = null,
    val event: String? = null,
    val payload: JsonObject = JsonObject(emptyMap()),
)

/** Ответ на [DshPluginIpc.TX_DISPATCH_ACTION]: опциональный обновлённый `DshUiSpec` и вызовы к хосту. */
@Serializable
data class PluginIpcActionResult(
    val spec: JsonObject? = null,
    val hostCalls: List<PluginIpcHostCall> = emptyList(),
)

/**
 * Базовый класс `Service` для сторонних нативных APK-плагинов.
 *
 * Плагин работает строго в своём процессе и отдаёт только декларативный JSON `DshUiSpec`.
 */
abstract class DshPluginIpcService : Service() {

    abstract fun descriptor(): PluginIpcDescriptor

    abstract fun renderSurface(surfaceId: String, stateJson: String, themeJson: String): String

    open fun dispatchAction(surfaceId: String, actionId: String, payloadJson: String): String = "{}"

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            return when (code) {
                IBinder.INTERFACE_TRANSACTION -> {
                    reply?.writeString(DshPluginIpc.DESCRIPTOR)
                    true
                }

                DshPluginIpc.TX_GET_DESCRIPTOR -> {
                    data.enforceInterface(DshPluginIpc.DESCRIPTOR)
                    val encoded = DshPluginIpc.json.encodeToString(descriptor())
                    writeBoundedReply(reply, encoded)
                    true
                }

                DshPluginIpc.TX_RENDER_SURFACE -> {
                    data.enforceInterface(DshPluginIpc.DESCRIPTOR)
                    val surfaceId = data.readString().orEmpty()
                    val stateJson = data.readString().orEmpty()
                    val themeJson = data.readString().orEmpty()
                    val specJson = renderSurface(surfaceId, stateJson, themeJson)
                    writeBoundedReply(reply, specJson)
                    true
                }

                DshPluginIpc.TX_DISPATCH_ACTION -> {
                    data.enforceInterface(DshPluginIpc.DESCRIPTOR)
                    val surfaceId = data.readString().orEmpty()
                    val actionId = data.readString().orEmpty()
                    val payloadJson = data.readString().orEmpty()
                    val resultJson = dispatchAction(surfaceId, actionId, payloadJson)
                    writeBoundedReply(reply, resultJson)
                    true
                }

                else -> super.onTransact(code, data, reply, flags)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun writeBoundedReply(reply: Parcel?, jsonText: String) {
        if (reply == null) return
        require(DshPluginIpc.isBoundedJson(jsonText)) {
            "Plugin IPC response exceeded size or nesting bounds"
        }
        reply.writeNoException()
        reply.writeString(jsonText)
    }
}

/**
 * Клиент IPC-канала на стороне хоста DSH.
 * Проверяет размер и глубину каждого JSON-ответа до разбора.
 */
class DshPluginIpcClient(private val remote: IBinder) {

    val isAlive: Boolean
        get() = runCatching { remote.isBinderAlive }.getOrDefault(false)

    fun getDescriptor(): PluginIpcDescriptor? {
        val raw = transact(DshPluginIpc.TX_GET_DESCRIPTOR) { /* no args */ } ?: return null
        if (!DshPluginIpc.isBoundedJson(raw)) return null
        return runCatching { DshPluginIpc.json.decodeFromString<PluginIpcDescriptor>(raw) }.getOrNull()
    }

    fun renderSurface(surfaceId: String, stateJson: String, themeJson: String): DshUiSpec? {
        if (!DshPluginIpc.isBoundedJson(stateJson) && stateJson.isNotBlank()) return null
        val raw = transact(DshPluginIpc.TX_RENDER_SURFACE) { data ->
            data.writeString(surfaceId)
            data.writeString(stateJson)
            data.writeString(themeJson)
        } ?: return null
        if (!DshPluginIpc.isBoundedJson(raw)) return null
        return DshUiSpecParser.fromRaw(raw)
    }

    fun dispatchAction(surfaceId: String, actionId: String, payloadJson: String): PluginIpcActionResult? {
        val raw = transact(DshPluginIpc.TX_DISPATCH_ACTION) { data ->
            data.writeString(surfaceId)
            data.writeString(actionId)
            data.writeString(payloadJson)
        } ?: return null
        if (!DshPluginIpc.isBoundedJson(raw)) return null
        return runCatching { DshPluginIpc.json.decodeFromString<PluginIpcActionResult>(raw) }.getOrNull()
    }

    private fun transact(code: Int, writeArgs: (Parcel) -> Unit): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DshPluginIpc.DESCRIPTOR)
            writeArgs(data)
            val ok = remote.transact(code, data, reply, 0)
            if (!ok) return null
            reply.readException()
            reply.readString()
        } catch (_: Throwable) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
