package com.dsh.runtime.host

import com.dsh.core.model.McpProjectReloadInfo
import com.dsh.core.model.McpProjectServerItem
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Проверка и SHA-256 подтверждение доверия для проектного `<project>/.mcp.json`.
 *
 * Перед передачей `trustedSha256` в `mcp/reloadProject` пользователь видит точный список
 * серверов (без секретов) и SHA-256 отпечаток файла; любое изменение `.mcp.json` меняет
 * отпечаток и снова требует явного подтверждения.
 */
class McpProjectTrust(
    private val trustFile: File,
) {
    constructor(layout: RuntimeLayout) : this(File(layout.runtimeMetaDir, "mcp-project-trust.json"))

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    companion object {
        const val MAX_PROJECT_MCP_BYTES = 256 * 1024
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    /** Прочитать `<projectDir>/.mcp.json`, посчитать SHA-256 и проверить, доверяет ли пользователь этой версии. */
    fun inspectProject(projectDir: File): McpProjectReloadInfo? {
        val file = WorkspacePathGuard.resolveInside(projectDir, ".mcp.json", allowRoot = false) ?: return null
        if (!file.isFile || WorkspacePathGuard.isSymlink(file)) return null
        if (file.length() > MAX_PROJECT_MCP_BYTES) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val sha = sha256Hex(bytes)
        val root = runCatching { json.parseBoundedJson(bytes.toString(Charsets.UTF_8)).jsonObject }.getOrNull()
            ?: return null
        val container = (root["mcpServers"] as? JsonObject) ?: (root["servers"] as? JsonObject) ?: return null
        val servers = mutableListOf<McpProjectServerItem>()
        for ((name, value) in container) {
            // Fail-closed: любая невалидная запись или неизвестный транспорт отклоняет весь проектный конфиг.
            if (!McpServers.validName(name)) return null
            val spec = value as? JsonObject ?: return null
            val url = (spec["url"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            val command = (spec["command"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            val args = (spec["args"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
                .orEmpty()
            val transport = when {
                !url.isNullOrBlank() -> "streamable-http"
                !command.isNullOrBlank() -> "stdio"
                else -> return null
            }
            servers += McpProjectServerItem(
                serverName = name,
                transport = transport,
                command = command,
                args = args,
                url = url,
            )
        }
        val trusted = trustedSha256(projectDir) == sha
        return McpProjectReloadInfo(
            path = file.absolutePath,
            sha256 = sha,
            trusted = trusted,
            servers = servers.sortedBy { it.serverName },
        )
    }

    fun trustedSha256(projectDir: File): String? = synchronized(lock) {
        val key = canonicalKey(projectDir) ?: return null
        readMapLocked()[key]?.takeIf { SHA256_REGEX.matches(it) }
    }

    fun trustProject(projectDir: File, sha256: String) {
        val normalized = sha256.trim().lowercase()
        require(SHA256_REGEX.matches(normalized)) { "bad sha256" }
        val key = canonicalKey(projectDir) ?: error("invalid project dir")
        synchronized(lock) {
            val map = readMapLocked().toMutableMap()
            map[key] = normalized
            writeMapLocked(map)
        }
    }

    fun revokeProject(projectDir: File) {
        val key = canonicalKey(projectDir) ?: return
        synchronized(lock) {
            val map = readMapLocked().toMutableMap()
            if (map.remove(key) != null) writeMapLocked(map)
        }
    }

    private fun canonicalKey(dir: File): String? = runCatching { dir.canonicalPath }.getOrNull()

    private fun readMapLocked(): Map<String, String> {
        if (!trustFile.isFile || WorkspacePathGuard.isSymlink(trustFile)) return emptyMap()
        val raw = runCatching { trustFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyMap()
        val obj = runCatching { json.parseBoundedJson(raw).jsonObject }.getOrNull() ?: return emptyMap()
        val result = LinkedHashMap<String, String>()
        for ((k, v) in obj) {
            val sha = (v as? JsonPrimitive)?.contentOrNull?.lowercase() ?: continue
            if (SHA256_REGEX.matches(sha)) result[k] = sha
        }
        return result
    }

    private fun writeMapLocked(map: Map<String, String>) {
        trustFile.parentFile?.mkdirs()
        val obj = buildJsonObject {
            map.toSortedMap().forEach { (k, v) -> put(k, v) }
        }
        val tmp = File(trustFile.parentFile, ".${trustFile.name}.tmp-${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use {
                it.write(json.encodeToString(JsonObject.serializer(), obj).toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            if (!tmp.renameTo(trustFile)) error("cannot write ${trustFile.name}")
        } finally {
            tmp.delete()
        }
    }
}
