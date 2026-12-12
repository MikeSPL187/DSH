package com.dsh.feature.settings.logic

import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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

/** Снимок правил хуков области вместе с SHA-256 ревизией файла `hooks.json` (DSH-078). */
data class HookScopeSnapshot(
    val rules: List<HookRule>,
    val revision: String,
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
    const val EMPTY_REVISION = "EMPTY"
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    /** Стабильный отпечаток правила хука для безопасного редактирования/удаления (DSH-078). */
    fun ruleFingerprint(rule: HookRule): String {
        val canonical = buildString {
            append(rule.event.wireName).append('\u0000')
            append(rule.scope.name).append('\u0000')
            append(rule.matcher.trim()).append('\u0000')
            append(rule.command.trim()).append('\u0000')
            append(rule.timeoutSeconds ?: -1)
        }
        return sha256Hex(canonical)
    }

    private fun sha256Hex(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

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

    fun readScope(dshHome: File, projectDir: File?, scope: ConfigScope): List<HookRule> =
        readScopeSnapshot(dshHome, projectDir, scope).rules

    /** Прочитать правила области вместе со стабильной SHA-256 ревизией исходного `hooks.json` (DSH-078). */
    fun readScopeSnapshot(dshHome: File, projectDir: File?, scope: ConfigScope): HookScopeSnapshot {
        val (baseDir, relPath) = scopeAnchor(dshHome, projectDir, scope) ?: return HookScopeSnapshot(emptyList(), EMPTY_REVISION)
        if (!baseDir.isDirectory || WorkspacePathGuard.isSymlink(baseDir)) return HookScopeSnapshot(emptyList(), EMPTY_REVISION)
        if (scope == ConfigScope.PROJECT) {
            val dotDsh = WorkspacePathGuard.resolveInside(baseDir, ".dsh", allowRoot = false)
                ?: return HookScopeSnapshot(emptyList(), EMPTY_REVISION)
            if (!dotDsh.isDirectory || WorkspacePathGuard.isSymlink(dotDsh)) return HookScopeSnapshot(emptyList(), EMPTY_REVISION)
        }
        val safe = WorkspacePathGuard.resolveInside(baseDir, relPath, allowRoot = false)
            ?: return HookScopeSnapshot(emptyList(), EMPTY_REVISION)
        if (!safe.isFile || WorkspacePathGuard.isSymlink(safe) || safe.length() > MAX_FILE_BYTES) {
            return HookScopeSnapshot(emptyList(), EMPTY_REVISION)
        }
        val raw = runCatching { safe.readText(Charsets.UTF_8) }.getOrNull()
            ?: return HookScopeSnapshot(emptyList(), EMPTY_REVISION)
        return HookScopeSnapshot(parseJson(raw, scope), sha256Hex(raw))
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
        val existingRoot: JsonObject? = if (safe.exists()) {
            if (!safe.isFile || safe.length() > MAX_FILE_BYTES) return false
            val raw = runCatching { safe.readText(Charsets.UTF_8) }.getOrNull() ?: return false
            val parsed = parseRootObjectOrNull(raw) ?: return false
            if (parsed.containsKey("hooks") && parsed["hooks"] !is JsonObject) return false
            parsed
        } else {
            null
        }
        val filtered = rules.filter { it.scope == scope && it.command.isNotBlank() }
        val text = renderJson(filtered, existingRoot)
        if (text.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES) return false
        return atomicWrite(safe, text)
    }

    private fun scopeAnchor(dshHome: File, projectDir: File?, scope: ConfigScope): Pair<File, String>? = when (scope) {
        ConfigScope.GLOBAL -> dshHome to "hooks.json"
        ConfigScope.PROJECT -> projectDir?.let { it to ".dsh/hooks.json" }
    }

    private fun parseRootObjectOrNull(raw: String): JsonObject? {
        if (raw.isBlank()) return null
        return runCatching { json.parseBoundedJson(raw) as? JsonObject }.getOrNull()
    }

    fun parseJson(raw: String, scope: ConfigScope): List<HookRule> {
        val root = parseRootObjectOrNull(raw) ?: return emptyList()
        val container = if (root.containsKey("hooks")) {
            root["hooks"] as? JsonObject ?: return emptyList()
        } else {
            root
        }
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
                    val type = (entry["type"] as? JsonPrimitive)?.contentOrNull ?: "command"
                    if (type != "command") continue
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

    fun renderJson(rules: List<HookRule>): String = renderJson(rules, null)

    private fun renderJson(rules: List<HookRule>, existingRoot: JsonObject?): String {
        val useBare = existingRoot != null && !existingRoot.containsKey("hooks")
        val existingHooksMap: JsonObject? = when {
            existingRoot == null -> null
            useBare -> existingRoot
            else -> existingRoot["hooks"] as? JsonObject
        }
        val byEvent = rules.groupBy { it.event }
        val emittedEvents = mutableSetOf<String>()

        val mergedHooksObject = buildJsonObject {
            existingHooksMap?.forEach { (key, value) ->
                val known = HookEventName.fromWire(key)
                if (known == null) {
                    put(key, value)
                } else {
                    emittedEvents += key
                    if (value !is JsonArray && byEvent[known].isNullOrEmpty()) {
                        put(key, value)
                    } else {
                        val merged = mergeKnownEvent(byEvent[known].orEmpty(), value as? JsonArray)
                        if (merged.isNotEmpty()) put(key, merged)
                    }
                }
            }
            for (event in HookEventName.entries) {
                if (event.wireName in emittedEvents) continue
                val list = byEvent[event].orEmpty()
                if (list.isEmpty()) continue
                val merged = mergeKnownEvent(list, null)
                if (merged.isNotEmpty()) put(event.wireName, merged)
            }
        }

        val root = if (useBare) {
            mergedHooksObject
        } else {
            buildJsonObject {
                existingRoot?.forEach { (k, v) -> if (k != "hooks") put(k, v) }
                put("hooks", mergedHooksObject)
            }
        }
        return json.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    private fun mergeKnownEvent(newRules: List<HookRule>, existingEntries: JsonArray?): JsonArray {
        val nonCommandByMatcher = linkedMapOf<String, MutableList<JsonElement>>()
        val extraEntryFieldsByMatcher = linkedMapOf<String, Map<String, JsonElement>>()
        val extraCommandFields = mutableMapOf<Pair<String, String>, ArrayDeque<Map<String, JsonElement>>>()
        val preservedRawEntries = mutableListOf<JsonElement>()
        val existingMatcherOrder = linkedSetOf<String>()

        existingEntries?.forEach { entryEl ->
            if (entryEl !is JsonObject) {
                preservedRawEntries += entryEl
                return@forEach
            }
            val nestedHooks = entryEl["hooks"] as? JsonArray
            if (nestedHooks != null) {
                val matcher = (entryEl["matcher"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                existingMatcherOrder += matcher
                val entryExtra = entryEl.filterKeys { it != "matcher" && it != "hooks" }
                if (entryExtra.isNotEmpty() && matcher !in extraEntryFieldsByMatcher) {
                    extraEntryFieldsByMatcher[matcher] = entryExtra
                }
                nestedHooks.forEach { hEl ->
                    if (hEl !is JsonObject) {
                        nonCommandByMatcher.getOrPut(matcher) { mutableListOf() }.add(hEl)
                        return@forEach
                    }
                    val type = (hEl["type"] as? JsonPrimitive)?.contentOrNull ?: "command"
                    val cmd = (hEl["command"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (type != "command" || cmd.isEmpty()) {
                        nonCommandByMatcher.getOrPut(matcher) { mutableListOf() }.add(hEl)
                    } else {
                        val cmdExtra = hEl.filterKeys { it != "type" && it != "command" && it != "timeout" }
                        if (cmdExtra.isNotEmpty()) {
                            extraCommandFields.getOrPut(matcher to cmd) { ArrayDeque() }.addLast(cmdExtra)
                        }
                    }
                }
            } else {
                val type = (entryEl["type"] as? JsonPrimitive)?.contentOrNull ?: "command"
                val cmd = (entryEl["command"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (type != "command" || cmd.isEmpty()) {
                    preservedRawEntries += entryEl
                } else {
                    val matcher = (entryEl["matcher"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                    existingMatcherOrder += matcher
                    val cmdExtra = entryEl.filterKeys { it != "matcher" && it != "type" && it != "command" && it != "timeout" }
                    if (cmdExtra.isNotEmpty()) {
                        extraCommandFields.getOrPut(matcher to cmd) { ArrayDeque() }.addLast(cmdExtra)
                    }
                }
            }
        }

        val newByMatcher = newRules.groupBy { it.matcher.trim() }
        val allMatchers = linkedSetOf<String>().apply {
            existingMatcherOrder.forEach { m ->
                if (m in newByMatcher || m in nonCommandByMatcher) add(m)
            }
            addAll(newByMatcher.keys)
            addAll(nonCommandByMatcher.keys)
        }

        return buildJsonArray {
            for (matcher in allMatchers) {
                val cmdRules = newByMatcher[matcher].orEmpty()
                val preserved = nonCommandByMatcher[matcher].orEmpty()
                if (cmdRules.isEmpty() && preserved.isEmpty()) continue
                add(
                    buildJsonObject {
                        extraEntryFieldsByMatcher[matcher]?.forEach { (k, v) -> put(k, v) }
                        if (matcher.isNotEmpty()) put("matcher", matcher)
                        put(
                            "hooks",
                            buildJsonArray {
                                cmdRules.forEach { r ->
                                    val cmd = r.command.trim()
                                    val extra = extraCommandFields[matcher to cmd]?.removeFirstOrNull()
                                    add(
                                        buildJsonObject {
                                            extra?.forEach { (k, v) -> put(k, v) }
                                            put("type", "command")
                                            put("command", cmd)
                                            r.timeoutSeconds?.takeIf { it > 0 }?.let { put("timeout", it) }
                                        },
                                    )
                                }
                                preserved.forEach { add(it) }
                            },
                        )
                    },
                )
            }
            preservedRawEntries.forEach { add(it) }
        }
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
