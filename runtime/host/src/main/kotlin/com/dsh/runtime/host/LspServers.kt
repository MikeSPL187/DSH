package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * Реестр языковых серверов (LSP) и монтирование `@deepseek-ai/dsh-lsp` / `@deepseek-ai/dsh-lsp-stdio`
 * в слой патчей `dsh-web-app` (`WebAppPatchStore.KIND_LSP`).
 *
 * КРИТИЧНО: [applyToProfile] монтирует в `cordis.patch.yml` ТОЛЬКО те серверы, для которых
 * `enabled && isCommandInstalled(command)`: иначе `@deepseek-ai/dsh-lsp-stdio` падает при старте Host,
 * если хотя бы один настроенный бинарник отсутствует в rootfs.
 */
class LspServers(
    private val layout: RuntimeLayout,
    private val registryFile: File = File(layout.runtimeMetaDir, "lsp-servers.json"),
) {
    @Serializable
    data class Server(
        val id: String,
        val name: String,
        val command: String,
        val args: List<String> = emptyList(),
        val extensionToLanguage: Map<String, String> = emptyMap(),
        val enabled: Boolean = true,
        val builtin: Boolean = false,
    ) {
        val extensions: List<String> get() = extensionToLanguage.keys.toList()
    }

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private fun backupCorruptRegistry(raw: String) {
        runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .take(4)
                .joinToString("") { "%02x".format(it) }
            val corruptFile = File(registryFile.parentFile, "${registryFile.name}.corrupt-$digest")
            if (!corruptFile.exists()) {
                WebAppPatchStore.atomicWrite(corruptFile, raw)
            }
        }
    }

    private fun mergeStored(stored: List<Server>?): List<Server> {
        if (stored == null) return PRESETS
        val byId = stored.associateBy { it.id }
        val mergedPresets = PRESETS.map { preset ->
            byId[preset.id]?.copy(builtin = true) ?: preset
        }
        val presetIds = PRESETS.mapTo(HashSet()) { it.id }
        val custom = stored.filter { it.id !in presetIds }.map { it.copy(builtin = false) }
        return mergedPresets + custom
    }

    /** Строгое чтение реестра: при битом JSON сохраняет `.corrupt`-копию и блокирует перезапись (DSH-085). */
    private fun listStrict(): List<Server> {
        if (!registryFile.isFile) return PRESETS
        val raw = registryFile.readText()
        val stored = try {
            json.decodeFromString<List<Server>>(raw)
        } catch (t: Exception) {
            backupCorruptRegistry(raw)
            throw IllegalStateException("Corrupted LSP registry: ${registryFile.name}", t)
        }
        return mergeStored(stored)
    }

    /** Список всех известных серверов (встроенные пресеты + пользовательские). */
    fun list(): List<Server> = runCatching { listStrict() }.getOrDefault(PRESETS)

    /** Есть ли исполняемый файл [command] внутри rootfs (без выхода за [RuntimeLayout.rootfsDir]). */
    fun isCommandInstalled(command: String): Boolean = resolveCommandInRootfs(command) != null

    /** Гостевой путь исполняемого файла внутри PRoot для [command], или `null`, если не найден. */
    fun resolveGuestCommand(command: String): String? {
        val hit = resolveCommandInRootfs(command) ?: return null
        val rootPath = layout.rootfsDir.toPath().toAbsolutePath().normalize()
        val hitPath = hit.toPath().toAbsolutePath().normalize()
        if (!hitPath.startsWith(rootPath) || hitPath == rootPath) return null
        return "/" + rootPath.relativize(hitPath).toString().replace('\\', '/')
    }

    /** Серверы, которые реально можно смонтировать при старте Host (без конфликта расширений, с полным гостевым путём). */
    fun activeMountableServers(): List<Server> = mountableOf(list())

    private fun mountableOf(servers: List<Server>): List<Server> = resolveMountable(servers, ::isCommandInstalled).map { server ->
        val resolved = resolveGuestCommand(server.command)
        if (resolved != null) server.copy(command = resolved) else server
    }

    /** Отпечаток активной монтируемой конфигурации LSP (для отслеживания необходимости перезапуска Host). */
    fun fingerprint(): String {
        val mountable = activeMountableServers()
        if (mountable.isEmpty()) return EMPTY_FINGERPRINT
        val payload = json.encodeToString(mountable) + "|toolLsp=" + hasToolLspPackage()
        return MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** Есть ли в текущем rootfs оба пакета Cordis LSP (`@deepseek-ai/dsh-lsp` и `@deepseek-ai/dsh-lsp-stdio`). */
    fun hasLspPackages(): Boolean {
        val modules = File(layout.rootfsDir, "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai")
        return File(modules, "dsh-lsp/package.json").isFile &&
            File(modules, "dsh-lsp-stdio/package.json").isFile
    }

    /** Есть ли в текущем rootfs модельный инструмент `@deepseek-ai/dsh-tool-lsp`. */
    fun hasToolLspPackage(): Boolean {
        val modules = File(layout.rootfsDir, "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai")
        return File(modules, "dsh-tool-lsp/package.json").isFile
    }

    fun restartNeeded(): Boolean {
        if (!hasLspPackages()) return false
        val applied = File(layout.runtimeMetaDir, "lsp-applied.sha256")
        val fp = fingerprint()
        if (!applied.isFile && activeMountableServers().isEmpty()) return false
        return runCatching { applied.readText().trim() }.getOrNull() != fp
    }

    fun markApplied(fp: String) {
        val applied = File(layout.runtimeMetaDir, "lsp-applied.sha256")
        applied.parentFile?.mkdirs()
        WebAppPatchStore.atomicWrite(applied, fp)
    }

    /**
     * Обновить блок `KIND_LSP` в `cordis.patch.yml`:
     * монтируются ТОЛЬКО серверы с `enabled && isCommandInstalled(command)`.
     * Если ни одного нет, блок `KIND_LSP` очищается.
     */
    fun applyToProfile(): String = applyServersToProfile(list())

    private fun applyServersToProfile(servers: List<Server>): String {
        val mountable = mountableOf(servers)
        val patch = webAppPatchFile(layout)
        if (!patch.isFile && mountable.isEmpty()) return fingerprintOf(mountable)
        require(patch.isFile) { "dsh-web-app patch layer is missing" }
        val entries = if (mountable.isEmpty()) {
            emptyList()
        } else {
            listOf("active" to renderBody(mountable, includeToolLsp = hasToolLspPackage()))
        }
        WebAppPatchStore.replaceKind(patch, WebAppPatchStore.KIND_LSP, entries)
        return fingerprintOf(mountable)
    }

    private fun fingerprintOf(mountable: List<Server>): String {
        if (mountable.isEmpty()) return EMPTY_FINGERPRINT
        val payload = json.encodeToString(mountable) + "|toolLsp=" + hasToolLspPackage()
        return MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** Убрать блок `KIND_LSP` из `cordis.patch.yml` (например, на старом rootfs без пакета `dsh-lsp-stdio`). */
    fun clearFromProfile(): String {
        val patch = webAppPatchFile(layout)
        if (patch.isFile) {
            WebAppPatchStore.replaceKind(patch, WebAppPatchStore.KIND_LSP, emptyList())
        }
        return EMPTY_FINGERPRINT
    }

    /** Найти первый активный и установленный сервер для расширения файла (например, `.kt`). */
    fun serverForPath(relativePath: String): Server? {
        val ext = finalExtension(relativePath)
        if (ext.isEmpty()) return null
        return activeMountableServers().firstOrNull { ext in it.extensionToLanguage }
    }

    fun setEnabled(id: String, enabled: Boolean): Boolean {
        val current = listStrict()
        if (current.none { it.id == id }) return false
        val next = current.map { if (it.id == id) it.copy(enabled = enabled) else it }
        save(next)
        return true
    }

    fun put(server: Server) {
        val normalized = normalizeServer(server)
        validate(normalized)
        val current = listStrict()
        val isPreset = PRESETS.any { it.id == normalized.id }
        val updated = current.filter { it.id != normalized.id } + normalized.copy(builtin = isPreset)
        save(updated)
    }

    fun remove(id: String): Boolean {
        if (PRESETS.any { it.id == id }) return false
        val current = listStrict()
        val next = current.filter { it.id != id }
        if (next.size == current.size) return false
        save(next)
        return true
    }

    private fun save(servers: List<Server>) {
        // Сначала обновляем патч-слой (если он существует), затем фиксируем реестр с откатом патча при сбое (DSH-084).
        val patch = webAppPatchFile(layout)
        val prevPatch = if (patch.isFile) patch.readText() else null
        if (patch.isFile) {
            if (hasLspPackages()) applyServersToProfile(servers) else clearFromProfile()
        }
        try {
            registryFile.parentFile?.mkdirs()
            WebAppPatchStore.atomicWrite(registryFile, json.encodeToString(servers))
        } catch (t: Throwable) {
            if (prevPatch != null) runCatching { WebAppPatchStore.atomicWrite(patch, prevPatch) }
            throw t
        }
    }

    /**
     * Найти [command] в [RuntimeLayout.rootfsDir] с проверкой выхода за корень.
     * В отличие от [WorkspacePathGuard.resolveInside], допускает внутренние rootfs-симлинки
     * (например, `/usr/local/bin/typescript-language-server -> ../lib/...` или `/etc/alternatives/...`).
     */
    private fun resolveCommandInRootfs(command: String): File? {
        val trimmed = command.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
        val rootPath = layout.rootfsDir.toPath().toAbsolutePath().normalize()
        if (!layout.rootfsDir.isDirectory) return null

        val expanded = expandHomeCommand(trimmed)
        val candidates: List<String> = if (expanded.startsWith("/")) {
            listOf(expanded.trimStart('/'))
        } else {
            if (!WorkspacePathGuard.isSafeSegment(expanded)) return null
            ROOTFS_BIN_DIRS.map { "$it/$expanded" }
        }

        for (rel in candidates) {
            val resolved = resolveRootfsEntry(rootPath, rel)
            if (resolved != null) return resolved
        }
        return null
    }

    private fun resolveRootfsEntry(rootPath: java.nio.file.Path, relativePath: String): File? {
        val clean = relativePath.trimStart('/')
        if (clean.isEmpty() || '\u0000' in clean || '\\' in clean) return null
        val segments = clean.split('/')
        if (segments.any { !WorkspacePathGuard.isSafeSegment(it) }) return null

        var current = rootPath
        for (seg in segments) current = current.resolve(seg)
        current = current.normalize()
        if (!current.startsWith(rootPath) || current == rootPath) return null

        var hops = 0
        var cursor = current
        while (hops < MAX_SYMLINK_HOPS) {
            if (!cursor.startsWith(rootPath) || cursor == rootPath) return null
            if (!Files.isSymbolicLink(cursor)) {
                val f = cursor.toFile()
                return if (f.isFile) current.toFile() else null
            }
            val target = runCatching { Files.readSymbolicLink(cursor) }.getOrNull() ?: return null
            val next = if (target.isAbsolute) {
                val targetStr = target.toString().trimStart('/')
                if (targetStr.isEmpty()) return null
                rootPath.resolve(targetStr).normalize()
            } else {
                cursor.parent.resolve(target).normalize()
            }
            cursor = next
            hops++
        }
        return null
    }

    companion object {
        private const val MAX_SYMLINK_HOPS = 8
        private val ID_REGEX = Regex("^[A-Za-z0-9_-]{1,32}$")
        private val EXT_REGEX = Regex("^\\.[^./\\\\\\s]{1,24}$")
        private val LANG_REGEX = Regex("^[A-Za-z0-9_+.-]{1,32}$")
        private val EMPTY_FINGERPRINT = MessageDigest.getInstance("SHA-256")
            .digest("[]".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        private val ROOTFS_BIN_DIRS = listOf(
            "opt/dsh/bin",
            "usr/local/sbin",
            "usr/local/bin",
            "usr/sbin",
            "usr/bin",
            "sbin",
            "bin",
            "root/.local/bin",
            "root/.cargo/bin",
            "root/go/bin",
        )

        val PRESETS: List<Server> = listOf(
            Server(
                id = "typescript",
                name = "TypeScript / JavaScript",
                command = "typescript-language-server",
                args = listOf("--stdio"),
                extensionToLanguage = linkedMapOf(
                    ".ts" to "typescript",
                    ".tsx" to "typescriptreact",
                    ".mts" to "typescript",
                    ".cts" to "typescript",
                    ".js" to "javascript",
                    ".jsx" to "javascriptreact",
                    ".mjs" to "javascript",
                    ".cjs" to "javascript",
                ),
                enabled = true,
                builtin = true,
            ),
            Server(
                id = "python",
                name = "Python (Pyright)",
                command = "pyright-langserver",
                args = listOf("--stdio"),
                extensionToLanguage = linkedMapOf(
                    ".py" to "python",
                    ".pyi" to "python",
                ),
                enabled = true,
                builtin = true,
            ),
            Server(
                id = "pylsp",
                name = "Python (pylsp)",
                command = "pylsp",
                args = emptyList(),
                extensionToLanguage = linkedMapOf(
                    ".py" to "python",
                ),
                enabled = false,
                builtin = true,
            ),
            Server(
                id = "kotlin",
                name = "Kotlin",
                command = "kotlin-language-server",
                args = emptyList(),
                extensionToLanguage = linkedMapOf(
                    ".kt" to "kotlin",
                    ".kts" to "kotlin",
                ),
                enabled = true,
                builtin = true,
            ),
            Server(
                id = "rust",
                name = "Rust",
                command = "rust-analyzer",
                args = emptyList(),
                extensionToLanguage = linkedMapOf(
                    ".rs" to "rust",
                ),
                enabled = true,
                builtin = true,
            ),
            Server(
                id = "go",
                name = "Go",
                command = "gopls",
                args = emptyList(),
                extensionToLanguage = linkedMapOf(
                    ".go" to "go",
                ),
                enabled = true,
                builtin = true,
            ),
            Server(
                id = "cpp",
                name = "C / C++",
                command = "clangd",
                args = emptyList(),
                extensionToLanguage = linkedMapOf(
                    ".c" to "c",
                    ".h" to "c",
                    ".cc" to "cpp",
                    ".cpp" to "cpp",
                    ".cxx" to "cpp",
                    ".hpp" to "cpp",
                ),
                enabled = true,
                builtin = true,
            ),
        )

        fun validId(id: String): Boolean = ID_REGEX.matches(id)

        private fun expandHomeCommand(command: String): String =
            if (command.startsWith("~/")) "/root/" + command.removePrefix("~/") else command

        fun validCommand(command: String): Boolean {
            val t = command.trim()
            if (t.isEmpty() || t.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return false
            val expanded = expandHomeCommand(t)
            if (expanded.startsWith("/")) {
                val segs = expanded.trimStart('/').split('/')
                return segs.isNotEmpty() && segs.all { WorkspacePathGuard.isSafeSegment(it) }
            }
            return WorkspacePathGuard.isSafeSegment(expanded)
        }

        fun normalizeExtensionsMap(raw: Map<String, String>): Map<String, String> {
            val out = linkedMapOf<String, String>()
            for ((k, v) in raw) {
                val cleanExt = k.trim().lowercase().let { if (it.startsWith('.')) it else ".$it" }
                val cleanLang = v.trim().lowercase()
                if (cleanExt.isNotEmpty() && cleanLang.isNotEmpty()) {
                    out[cleanExt] = cleanLang
                }
            }
            return out
        }

        fun normalizeServer(server: Server): Server = server.copy(
            id = server.id.trim(),
            name = server.name.trim(),
            command = server.command.trim(),
            args = server.args.map { it.trim() }.filter { it.isNotEmpty() },
            extensionToLanguage = normalizeExtensionsMap(server.extensionToLanguage),
        )

        fun validate(server: Server) {
            require(validId(server.id)) { "bad lsp server id" }
            require(server.name.isNotBlank() && server.name.none { it == '\n' || it == '\r' || it == '\u0000' }) { "bad lsp server name" }
            require(validCommand(server.command)) { "bad lsp command" }
            require(server.args.none { '\u0000' in it || '\n' in it || '\r' in it }) { "bad lsp args" }
            require(server.extensionToLanguage.isNotEmpty()) { "lsp extensions required" }
            for ((ext, lang) in server.extensionToLanguage) {
                require(EXT_REGEX.matches(ext)) { "bad extension: $ext" }
                require(LANG_REGEX.matches(lang)) { "bad languageId: $lang" }
            }
        }

        /** Фильтр монтируемых серверов: только `enabled && installed`, без конфликтов расширений для `dsh-lsp`. */
        internal fun resolveMountable(
            servers: List<Server>,
            installedCheck: (String) -> Boolean,
        ): List<Server> {
            val claimed = HashSet<String>()
            val out = ArrayList<Server>()
            for (s in servers) {
                if (!s.enabled) continue
                if (!installedCheck(s.command)) continue
                val uniqueExt = linkedMapOf<String, String>()
                for ((ext, lang) in s.extensionToLanguage) {
                    val norm = ext.trim().lowercase().let { if (it.startsWith('.')) it else ".$it" }
                    if (norm !in claimed && EXT_REGEX.matches(norm) && lang.isNotBlank()) {
                        claimed += norm
                        uniqueExt[norm] = lang
                    }
                }
                if (uniqueExt.isNotEmpty()) {
                    out += s.copy(extensionToLanguage = uniqueExt)
                }
            }
            return out
        }

        /** Финальное расширение с ведущей точкой (`.kt`), пусто для dotfiles или имён без расширения. */
        fun finalExtension(path: String): String {
            val base = path.substringAfterLast('/').substringAfterLast('\\')
            val dot = base.lastIndexOf('.')
            if (dot <= 0) return ""
            return base.substring(dot).lowercase()
        }

        private fun q(s: String): String = JsonPrimitive(s).toString()

        internal fun renderBody(servers: List<Server>, includeToolLsp: Boolean = true): String {
            require(servers.isNotEmpty()) { "lsp-stdio requires at least one server" }
            return buildString {
                appendLine("- insert:")
                appendLine("    - id: lsp")
                appendLine("      name: '@deepseek-ai/dsh-lsp'")
                appendLine("    - id: lsp-stdio")
                appendLine("      name: '@deepseek-ai/dsh-lsp-stdio'")
                appendLine("      config:")
                appendLine("        servers:")
                for (server in servers) {
                    append("          ").append(q(server.id)).append(":\n")
                    append("            command: ").append(q(server.command)).append('\n')
                    append("            args: [").append(server.args.joinToString(", ") { q(it) }).append("]\n")
                    append("            extensionToLanguage:\n")
                    for ((ext, lang) in server.extensionToLanguage) {
                        append("              ").append(q(ext)).append(": ").append(q(lang)).append('\n')
                    }
                }
                if (includeToolLsp) {
                    appendLine("    - id: tool-lsp")
                    appendLine("      name: '@deepseek-ai/dsh-tool-lsp'")
                }
            }.trimEnd()
        }

        fun render(servers: List<Server>): String =
            WebAppPatchStore.formatBlock(WebAppPatchStore.KIND_LSP, "active", renderBody(servers))

        fun mount(text: String, servers: List<Server>): String {
            val entries = if (servers.isEmpty()) emptyList() else listOf("active" to renderBody(servers))
            return WebAppPatchStore.replaceKindInText(text, WebAppPatchStore.KIND_LSP, entries)
        }
    }
}
