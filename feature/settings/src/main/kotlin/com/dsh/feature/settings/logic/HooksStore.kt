package com.dsh.feature.settings.logic

import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream

/** События жизненного цикла агента, поддерживаемые `@deepseek-ai/dsh-hooks-claude-code`. */
enum class HookEventName(val wireName: String) {
    SESSION_START("SessionStart"),
    USER_PROMPT_SUBMIT("UserPromptSubmit"),
    PRE_TOOL_USE("PreToolUse"),
    POST_TOOL_USE("PostToolUse"),
    STOP("Stop"),
    SUBAGENT_START("SubagentStart"),
    SUBAGENT_STOP("SubagentStop"),
    ;

    companion object {
        fun fromWire(name: String): HookEventName? = entries.firstOrNull { it.wireName == name }
    }
}

/** Одно правило хука: событие, необязательный matcher (имя инструмента/паттерн), команда и таймаут. */
data class HookRule(
    val event: HookEventName,
    val scope: ConfigScope,
    val matcher: String = "",
    val command: String,
    val timeoutSeconds: Int? = null,
)

/**
 * Хранилище Lifecycle Hooks для `<project>/.dsh/hooks.json` и `$DSH_HOME/hooks.json`.
 *
 * Полностью совместимо с форматом `@deepseek-ai/dsh-hooks-claude-code`:
 * `{ "hooks": { "PreToolUse": [ { "matcher": "bash", "hooks": [ { "type": "command", "command": "...", "timeout": 30 } ] } ] } }`
 * При чтении также поддерживает плоский формат без внешней обёртки `"hooks"`.
 */
object HooksStore {
    const val MAX_FILE_BYTES = 256 * 1024
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun hooksFile(dshHome: File, projectDir: File?, scope: ConfigScope): File? = when (scope) {
        ConfigScope.GLOBAL -> File(dshHome, "hooks.json")
        ConfigScope.PROJECT -> projectDir?.let { File(it, ".dsh/hooks.json") }
    }

    fun list(dshHome: File, projectDir: File?): List<HookRule> {
        val out = mutableListOf<HookRule>()
        out += readScope(dshHome, projectDir, ConfigScope.GLOBAL)
        if (projectDir != null) {
            out += readScope(dshHome, projectDir, ConfigScope.PROJECT)
        }
        return out
    }

    fun readScope(dshHome: File, projectDir: File?, scope: ConfigScope): List<HookRule> {
        val (baseDir, relPath) = scopeAnchor(dshHome, projectDir, scope) ?: return emptyList()
        if (!baseDir.isDirectory || WorkspacePathGuard.isSymlink(baseDir)) return emptyList()
        if (scope == ConfigScope.PROJECT) {
            val dotDsh = WorkspacePathGuard.resolveInside(baseDir, ".dsh", allowRoot = false) ?: return emptyList()
            if (!dotDsh.isDirectory || WorkspacePathGuard.isSymlink(dotDsh)) return emptyList()
        }
        val safe = WorkspacePathGuard.resolveInside(baseDir, relPath, allowRoot = false) ?: return emptyList()
        if (!safe.isFile || WorkspacePathGuard.isSymlink(safe) || safe.length() > MAX_FILE_BYTES) return emptyList()
        val raw = runCatching { safe.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return parseJson(raw, scope)
    }

    fun saveScope(dshHome: File, projectDir: File?, scope: ConfigScope, rules: List<HookRule>): Boolean {
        val (baseDir, relPath) = scopeAnchor(dshHome, projectDir, scope) ?: return false
        if (WorkspacePathGuard.isSymlink(baseDir)) return false
        if (!baseDir.exists() && !baseDir.mkdirs()) return false
        if (scope == ConfigScope.PROJECT) {
            val dotDsh = WorkspacePathGuard.resolveInside(baseDir, ".dsh", allowRoot = false) ?: return false
            if (WorkspacePathGuard.isSymlink(dotDsh)) return false
            if (!dotDsh.exists() && !dotDsh.mkdirs()) return false
            if (!dotDsh.isDirectory || WorkspacePathGuard.isSymlink(dotDsh)) return false
        }
        val safe = WorkspacePathGuard.resolveInside(baseDir, relPath, allowRoot = false) ?: return false
        if (WorkspacePathGuard.isSymlink(safe)) return false
        val filtered = rules.filter { it.scope == scope && it.command.isNotBlank() }
        val text = renderJson(filtered)
        if (text.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES) return false
        return atomicWrite(safe, text)
    }

    private fun scopeAnchor(dshHome: File, projectDir: File?, scope: ConfigScope): Pair<File, String>? = when (scope) {
        ConfigScope.GLOBAL -> dshHome to "hooks.json"
        ConfigScope.PROJECT -> projectDir?.let { it to ".dsh/hooks.json" }
    }

    fun parseJson(raw: String, scope: ConfigScope): List<HookRule> {
        val root = runCatching { json.parseBoundedJson(raw).jsonObject }.getOrNull() ?: return emptyList()
        val container = (root["hooks"] as? JsonObject) ?: root
        val rules = mutableListOf<HookRule>()
        for ((eventKey, value) in container) {
            val event = HookEventName.fromWire(eventKey) ?: continue
            val entries = value as? JsonArray ?: continue
            for (entryEl in entries) {
                val entry = entryEl as? JsonObject ?: continue
                val matcher = (entry["matcher"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val nestedHooks = entry["hooks"] as? JsonArray
                if (nestedHooks != null) {
                    for (hEl in nestedHooks) {
                        val h = hEl as? JsonObject ?: continue
                        val type = (h["type"] as? JsonPrimitive)?.contentOrNull ?: "command"
                        if (type != "command") continue
                        val cmd = (h["command"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                        if (cmd.isEmpty()) continue
                        val timeout = (h["timeout"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
                        rules += HookRule(event = event, scope = scope, matcher = matcher, command = cmd, timeoutSeconds = timeout)
                    }
                } else {
                    // Упрощённая запись `{ "matcher": "...", "command": "..." }`
                    val cmd = (entry["command"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (cmd.isNotEmpty()) {
                        val timeout = (entry["timeout"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
                        rules += HookRule(event = event, scope = scope, matcher = matcher, command = cmd, timeoutSeconds = timeout)
                    }
                }
            }
        }
        return rules
    }

    fun renderJson(rules: List<HookRule>): String {
        val byEvent = rules.groupBy { it.event }
        val root = buildJsonObject {
            put(
                "hooks",
                buildJsonObject {
                    for (event in HookEventName.entries) {
                        val list = byEvent[event].orEmpty()
                        if (list.isEmpty()) continue
                        put(
                            event.wireName,
                            buildJsonArray {
                                list.groupBy { it.matcher.trim() }.forEach { (matcher, group) ->
                                    add(
                                        buildJsonObject {
                                            if (matcher.isNotEmpty()) put("matcher", matcher)
                                            put(
                                                "hooks",
                                                buildJsonArray {
                                                    group.forEach { r ->
                                                        add(
                                                            buildJsonObject {
                                                                put("type", "command")
                                                                put("command", r.command.trim())
                                                                r.timeoutSeconds?.takeIf { it > 0 }?.let { put("timeout", it) }
                                                            },
                                                        )
                                                    }
                                                },
                                            )
                                        },
                                    )
                                }
                            },
                        )
                    }
                },
            )
        }
        return json.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    private fun atomicWrite(target: File, content: String): Boolean {
        val tmp = File(target.parentFile, ".${target.name}.tmp-${System.nanoTime()}")
        return try {
            FileOutputStream(tmp).use {
                it.write(content.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            tmp.renameTo(target)
        } catch (_: Exception) {
            false
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }
}
