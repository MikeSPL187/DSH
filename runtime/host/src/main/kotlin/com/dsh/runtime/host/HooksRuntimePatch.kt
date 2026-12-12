package com.dsh.runtime.host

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
 * Проверка и SHA-256 подтверждение доверия для проектного `<projectDir>/.dsh/hooks.json`.
 *
 * Проектные command-хуки выполняют shell-команды, поэтому `@deepseek-ai/dsh-hooks-claude-code`
 * запускает их только тогда, когда в `cordis.patch.yml` передан подтверждённый пользователем
 * `trustedSha256`, совпадающий с текущим SHA-256 файла `.dsh/hooks.json`.
 */
class HooksProjectTrust(
    private val trustFile: File,
) {
    constructor(layout: RuntimeLayout) : this(File(layout.runtimeMetaDir, "hooks-project-trust.json"))

    data class ProjectHooksInfo(
        val path: String,
        val sha256: String,
        val trusted: Boolean,
        val commandCount: Int,
        val previewCommands: List<String> = emptyList(),
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun inspectProject(projectDir: File): ProjectHooksInfo? {
        if (!projectDir.isDirectory || WorkspacePathGuard.isSymlink(projectDir)) return null
        val dotDsh = WorkspacePathGuard.resolveInside(projectDir, ".dsh", allowRoot = false) ?: return null
        if (!dotDsh.isDirectory || WorkspacePathGuard.isSymlink(dotDsh)) return null
        val file = WorkspacePathGuard.resolveInside(projectDir, ".dsh/hooks.json", allowRoot = false) ?: return null
        if (!file.isFile || WorkspacePathGuard.isSymlink(file)) return null
        if (file.length() > MAX_PROJECT_HOOKS_BYTES) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.size > MAX_PROJECT_HOOKS_BYTES) return null
        val sha = sha256Hex(bytes)
        val parsed = extractCommandHooksOrNull(json, bytes.toString(Charsets.UTF_8)) ?: return null
        val trusted = trustedSha256(projectDir) == sha
        return ProjectHooksInfo(
            path = file.absolutePath,
            sha256 = sha,
            trusted = trusted,
            commandCount = parsed.size,
            previewCommands = parsed.take(MAX_PREVIEW_COMMANDS),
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
        if (trustFile.length() > MAX_PROJECT_HOOKS_BYTES) return emptyMap()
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
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        const val MAX_PROJECT_HOOKS_BYTES = 256 * 1024
        private const val MAX_PREVIEW_COMMANDS = 8
        internal val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

        val CLAUDE_HOOK_EVENTS: Set<String> = linkedSetOf(
            "SessionStart",
            "UserPromptSubmit",
            "PreToolUse",
            "PostToolUse",
            "Stop",
            "SubagentStart",
            "SubagentStop",
        )

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /**
         * Извлечь список описаний runnable `type == "command"` хуков по событиям Claude Code.
         * Возвращает `null`, если текст не является валидным JSON-объектом конфигурации хуков.
         */
        internal fun extractCommandHooksOrNull(json: Json, raw: String): List<String>? {
            if (raw.isBlank()) return null
            val root = runCatching { json.parseBoundedJson(raw) as? JsonObject }.getOrNull() ?: return null
            val container = if (root.containsKey("hooks")) {
                root["hooks"] as? JsonObject ?: return null
            } else {
                root
            }
            val commands = ArrayList<String>()
            for ((eventKey, value) in container) {
                if (eventKey !in CLAUDE_HOOK_EVENTS) continue
                val groups = value as? JsonArray ?: continue
                for (groupEl in groups) {
                    val group = groupEl as? JsonObject ?: continue
                    val matcher = (group["matcher"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
                    val nestedHooks = group["hooks"] as? JsonArray
                    if (nestedHooks != null) {
                        for (hookEl in nestedHooks) {
                            val hook = hookEl as? JsonObject ?: continue
                            val type = (hook["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: "command"
                            if (type != "command") continue
                            val cmd = (hook["command"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
                            if (cmd.isNotEmpty()) {
                                commands += formatPreview(eventKey, matcher, cmd)
                            }
                        }
                    } else {
                        val type = (group["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: "command"
                        if (type != "command") continue
                        val cmd = (group["command"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
                        if (cmd.isNotEmpty()) {
                            commands += formatPreview(eventKey, matcher, cmd)
                        }
                    }
                }
            }
            return commands
        }

        private fun formatPreview(event: String, matcher: String, cmd: String): String {
            val prefix = if (matcher.isNotEmpty() && event != "UserPromptSubmit" && event != "Stop") {
                "$event($matcher)"
            } else {
                event
            }
            return "$prefix: ${SecretScrubber.scrub(cmd).take(140)}"
        }
    }
}

/**
 * Монтирование `@deepseek-ai/dsh-hooks-claude-code` в `cordis.patch.yml` (`WebAppPatchStore.KIND_HOOKS`).
 *
 * Подключается только тогда, когда пакет присутствует в rootfs И есть хотя бы один глобальный
 * command-хук в `$DSH_HOME/hooks.json` либо подтверждённый пользователем проектный `.dsh/hooks.json`.
 */
class HooksRuntime(
    private val layout: RuntimeLayout,
    private val trust: HooksProjectTrust = HooksProjectTrust(layout),
) {
    data class MountSpec(
        val trustedSha256: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun hasHooksPackage(): Boolean {
        val globalPkg = File(
            layout.rootfsDir,
            "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-hooks-claude-code/package.json",
        )
        if (globalPkg.isFile) return true
        val profilePkg = File(
            layout.rootfsDir,
            "root/.dsh/profiles/web/node_modules/@deepseek-ai/dsh-hooks-claude-code/package.json",
        )
        return profilePkg.isFile
    }

    fun globalCommandCount(): Int {
        val dshHome = File(layout.rootfsDir, "root/.dsh")
        if (!dshHome.isDirectory || WorkspacePathGuard.isSymlink(dshHome)) return 0
        val file = WorkspacePathGuard.resolveInside(dshHome, "hooks.json", allowRoot = false) ?: return 0
        if (!file.isFile || WorkspacePathGuard.isSymlink(file) || file.length() > HooksProjectTrust.MAX_PROJECT_HOOKS_BYTES) {
            return 0
        }
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return 0
        return HooksProjectTrust.extractCommandHooksOrNull(json, raw)?.size ?: 0
    }

    fun resolveMountSpec(activeProjectDir: File? = currentActiveProjectDir()): MountSpec? {
        if (!hasHooksPackage()) return null
        val globalCount = globalCommandCount()
        val projInfo = activeProjectDir?.let { trust.inspectProject(it) }
        val trustedSha = projInfo
            ?.takeIf { it.trusted && it.commandCount >= 1 && HooksProjectTrust.SHA256_REGEX.matches(it.sha256) }
            ?.sha256
        if (globalCount < 1 && trustedSha == null) return null
        return MountSpec(trustedSha256 = trustedSha)
    }

    fun fingerprint(activeProjectDir: File? = currentActiveProjectDir()): String {
        val spec = resolveMountSpec(activeProjectDir)
        val raw = if (spec == null) "none" else "mounted:${spec.trustedSha256.orEmpty()}"
        return HooksProjectTrust.sha256Hex(raw.toByteArray(Charsets.UTF_8))
    }

    fun restartNeeded(activeProjectDir: File? = currentActiveProjectDir()): Boolean {
        if (!hasHooksPackage()) return false
        val applied = File(layout.runtimeMetaDir, "hooks-applied.sha256")
        val spec = resolveMountSpec(activeProjectDir)
        val fp = fingerprint(activeProjectDir)
        if (!applied.isFile && spec == null) return false
        return runCatching { applied.readText(Charsets.UTF_8).trim() }.getOrNull() != fp
    }

    fun markApplied(fp: String) {
        val applied = File(layout.runtimeMetaDir, "hooks-applied.sha256")
        applied.parentFile?.mkdirs()
        WebAppPatchStore.atomicWrite(applied, fp)
    }

    fun applyOrClear(activeProjectDir: File? = currentActiveProjectDir()): String {
        val spec = resolveMountSpec(activeProjectDir)
        val patch = webAppPatchFile(layout)
        val fp = fingerprint(activeProjectDir)
        if (!patch.isFile && spec == null) return fp
        if (patch.isFile) {
            val entries = if (spec == null) emptyList() else listOf("active" to renderBody(spec))
            WebAppPatchStore.replaceKind(patch, WebAppPatchStore.KIND_HOOKS, entries)
        }
        return fp
    }

    private fun currentActiveProjectDir(): File? =
        runCatching { HostRuntimeHolder.activeProjectDirProvider?.invoke() }.getOrNull()

    companion object {
        private fun q(s: String): String = JsonPrimitive(s).toString()

        internal fun renderBody(spec: MountSpec): String {
            val sha = spec.trustedSha256
            if (sha != null) {
                require(HooksProjectTrust.SHA256_REGEX.matches(sha)) { "trustedSha256 must be 64 lowercase hex chars" }
            }
            return buildString {
                appendLine("- insert:")
                appendLine("    - id: hooks-claude-code")
                appendLine("      name: '@deepseek-ai/dsh-hooks-claude-code'")
                if (sha != null) {
                    appendLine("      config:")
                    append("        trustedSha256: ").append(q(sha)).append('\n')
                }
            }.trimEnd()
        }

        fun render(spec: MountSpec): String =
            WebAppPatchStore.formatBlock(WebAppPatchStore.KIND_HOOKS, "active", renderBody(spec))

        fun mount(text: String, spec: MountSpec?): String {
            val entries = if (spec == null) emptyList() else listOf("active" to renderBody(spec))
            return WebAppPatchStore.replaceKindInText(text, WebAppPatchStore.KIND_HOOKS, entries)
        }
    }
}
