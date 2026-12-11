package com.dsh.runtime.host

import com.dsh.core.model.SecretTokenStore
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream

/**
 * Очередь отложенной синхронизации секретов MCP (HTTP-токены и `credentialEnv`) в Host.
 *
 * На диске хранятся ТОЛЬКО имена ссылок `ref` и операция (`set` / `unset`) — сами значения
 * секретов остаются исключительно в [SecretTokenStore] (`ApiKeyVault`, Android Keystore).
 * При запуске или переподключении Host вызывается [flush], который переносит накопленные
 * операции через `credentials/set` / `credentials/unset`.
 */
class McpSecretSyncQueue(
    private val queueFile: File,
) {
    constructor(layout: RuntimeLayout) : this(File(layout.runtimeMetaDir, "mcp-secret-sync-queue.json"))

    enum class Action { SET, UNSET }

    data class PendingOp(val ref: String, val action: Action)

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun vaultKeyFor(ref: String): String = "mcp_cred:$ref"

    fun list(): List<PendingOp> = synchronized(lock) {
        if (!queueFile.isFile) return emptyList()
        val raw = runCatching { queueFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        val arr = runCatching { json.parseBoundedJson(raw).jsonArray }.getOrNull() ?: return emptyList()
        arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val ref = (obj["ref"] as? JsonPrimitive)?.contentOrNull?.takeIf { McpServers.validCredentialRef(it) }
                ?: return@mapNotNull null
            val act = when ((obj["action"] as? JsonPrimitive)?.contentOrNull?.lowercase()) {
                "set" -> Action.SET
                "unset" -> Action.UNSET
                else -> return@mapNotNull null
            }
            PendingOp(ref, act)
        }
    }

    /** Поставить [ref] в очередь синхронизации (перезаписывает предыдущую операцию для того же [ref]). */
    fun enqueue(ref: String, action: Action) {
        require(McpServers.validCredentialRef(ref)) { "bad credential ref" }
        synchronized(lock) {
            val updated = list().filterNot { it.ref == ref } + PendingOp(ref, action)
            writeLocked(updated)
        }
    }

    /** Убрать [ref] из очереди после немедленной успешной синхронизации. */
    fun markSynced(ref: String) {
        synchronized(lock) {
            val current = list()
            val updated = current.filterNot { it.ref == ref }
            if (updated.size != current.size) {
                writeLocked(updated)
            }
        }
    }

    /**
     * Отправить все отложенные секреты в Host. Операция удаляется из очереди только
     * при подтверждённом успехе (`true`); `CancellationException` перебрасывается.
     */
    suspend fun flush(
        vault: SecretTokenStore,
        setCredential: suspend (ref: String, value: String) -> Boolean,
        unsetCredential: suspend (ref: String) -> Boolean,
    ): Int {
        val pending = list()
        if (pending.isEmpty()) return 0
        var synced = 0
        for (op in pending) {
            val ok = when (op.action) {
                Action.SET -> {
                    val value = vault.use(vaultKeyFor(op.ref)) { it }
                    if (value == null) {
                        // Секрета больше нет в Keystore — снимаем висящую запись, чтобы не крутиться вечно.
                        true
                    } else {
                        runSuspendCatching { setCredential(op.ref, value) }.getOrDefault(false)
                    }
                }
                Action.UNSET -> {
                    val removed = runSuspendCatching { unsetCredential(op.ref) }.getOrDefault(false)
                    if (removed) vault.delete(vaultKeyFor(op.ref))
                    removed
                }
            }
            if (ok) {
                markSynced(op.ref)
                synced++
            }
        }
        return synced
    }

    private fun writeLocked(ops: List<PendingOp>) {
        if (ops.isEmpty()) {
            if (queueFile.exists()) runCatching { queueFile.delete() }
            return
        }
        queueFile.parentFile?.mkdirs()
        val array: JsonArray = buildJsonArray {
            for (op in ops) {
                add(
                    buildJsonObject {
                        put("ref", op.ref)
                        put("action", op.action.name.lowercase())
                    },
                )
            }
        }
        val tmp = File(queueFile.parentFile, ".${queueFile.name}.tmp-${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use {
                it.write(json.encodeToString(JsonArray.serializer(), array).toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            if (!tmp.renameTo(queueFile)) error("cannot write ${queueFile.name}")
        } finally {
            tmp.delete()
        }
    }
}
