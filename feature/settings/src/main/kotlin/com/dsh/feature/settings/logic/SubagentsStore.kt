package com.dsh.feature.settings.logic

import com.dsh.core.model.WorkspacePathGuard
import java.io.File
import java.io.FileOutputStream

/** Область хранения субагента, хуков или навыка: проект (`.dsh/...`) или глобально (`$DSH_HOME/...`). */
enum class ConfigScope { PROJECT, GLOBAL }

/**
 * Описание пользовательского субагента из `.dsh/agents/<id>.md` (или `$DSH_HOME/agents/<id>.md`).
 * Формат YAML frontmatter полностью совпадает с загрузчиком `DSH-agent` (`workspace-presets.ts`).
 */
data class SubagentSpec(
    val id: String,
    val scope: ConfigScope,
    val name: String,
    val description: String = "",
    val tools: List<String> = emptyList(),
    val disallowedTools: List<String> = emptyList(),
    val prompt: String = "",
    val fileName: String = "$id.md",
    val extraFrontmatter: List<String> = emptyList(),
    val model: String = "",
)

/**
 * CRUD-хранилище пользовательских субагентов (`.dsh/agents/<id>.md`).
 * Проверяет идентификаторы и пути через [WorkspacePathGuard] и пишет файлы атомарно.
 */
object SubagentsStore {
    const val MAX_FILE_BYTES = 256 * 1024
    val STANDARD_TOOLS: List<String> = listOf("bash", "fs", "search", "jobs", "skill", "todo", "web")
    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")
    private val SAFE_FILENAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}\\.md$")
    private val KNOWN_KEYS = setOf("id", "name", "description", "model", "tools", "disallowedTools", "disallowed_tools")

    fun normalizeModel(raw: String): String {
        val clean = unquote(raw.trim()).filter { !it.isISOControl() }.trim()
        return if (clean.equals("inherit", ignoreCase = true)) "" else clean
    }

    fun validId(id: String): Boolean = ID_REGEX.matches(id)

    fun validFileName(fileName: String): Boolean = SAFE_FILENAME_REGEX.matches(fileName)

    fun agentsDir(dshHome: File, projectDir: File?, scope: ConfigScope): File? = when (scope) {
        ConfigScope.GLOBAL -> File(dshHome, "agents")
        ConfigScope.PROJECT -> projectDir?.let { File(it, ".dsh/agents") }
    }

    fun list(dshHome: File, projectDir: File?): List<SubagentSpec> {
        val result = mutableListOf<SubagentSpec>()
        readScope(dshHome, "agents", ConfigScope.GLOBAL, result)
        if (projectDir != null) {
            readScope(projectDir, ".dsh/agents", ConfigScope.PROJECT, result)
        }
        return result.sortedWith(compareBy<SubagentSpec> { it.scope.ordinal }.thenBy { it.id })
    }

    private fun readScope(baseDir: File, relRoot: String, scope: ConfigScope, out: MutableList<SubagentSpec>) {
        if (!baseDir.isDirectory || WorkspacePathGuard.isSymlink(baseDir)) return
        if (scope == ConfigScope.PROJECT) {
            val dotDsh = WorkspacePathGuard.resolveInside(baseDir, ".dsh", allowRoot = false) ?: return
            if (!dotDsh.isDirectory || WorkspacePathGuard.isSymlink(dotDsh)) return
        }
        val dir = WorkspacePathGuard.resolveInside(baseDir, relRoot, allowRoot = false) ?: return
        if (!dir.isDirectory || WorkspacePathGuard.isSymlink(dir)) return
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".md") && !it.name.startsWith(".") }
            ?.sortedBy { it.name } ?: return
        for (f in files) {
            if (WorkspacePathGuard.isSymlink(f) || f.length() > MAX_FILE_BYTES) continue
            val rawStem = f.name.removeSuffix(".md")
            val normalizedStem = rawStem.lowercase()
            if (!validId(normalizedStem)) continue
            val safe = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/${f.name}", allowRoot = false) ?: continue
            val raw = runCatching { safe.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            out += parseMarkdown(raw, fallbackId = normalizedStem, scope = scope, fileName = f.name)
        }
    }

    fun hasConflict(
        dshHome: File,
        projectDir: File?,
        id: String,
        scope: ConfigScope,
        excludeFileName: String? = null,
    ): Boolean {
        val cleanId = id.trim().lowercase()
        if (!validId(cleanId)) return false
        val (baseDir, relRoot) = scopeAnchor(dshHome, projectDir, scope) ?: return false
        val existing = mutableListOf<SubagentSpec>()
        readScope(baseDir, relRoot, scope, existing)
        return existing.any { item ->
            if (excludeFileName != null && item.fileName == excludeFileName) return@any false
            item.id.equals(cleanId, ignoreCase = true) ||
                item.fileName.removeSuffix(".md").equals(cleanId, ignoreCase = true)
        }
    }

    fun save(dshHome: File, projectDir: File?, spec: SubagentSpec): Boolean =
        save(dshHome, projectDir, spec, allowOverwrite = true)

    fun save(dshHome: File, projectDir: File?, spec: SubagentSpec, allowOverwrite: Boolean): Boolean {
        val id = spec.id.trim().lowercase()
        if (!validId(id)) return false
        val (baseDir, relRoot) = scopeAnchor(dshHome, projectDir, spec.scope) ?: return false
        if (WorkspacePathGuard.isSymlink(baseDir)) return false
        if (!baseDir.exists() && !baseDir.mkdirs()) return false
        if (spec.scope == ConfigScope.PROJECT) {
            val dotDsh = WorkspacePathGuard.resolveInside(baseDir, ".dsh", allowRoot = false) ?: return false
            if (WorkspacePathGuard.isSymlink(dotDsh)) return false
            if (!dotDsh.exists() && !dotDsh.mkdirs()) return false
            if (!dotDsh.isDirectory || WorkspacePathGuard.isSymlink(dotDsh)) return false
        }
        val dir = WorkspacePathGuard.resolveInside(baseDir, relRoot, allowRoot = false) ?: return false
        if (WorkspacePathGuard.isSymlink(dir)) return false
        if (!dir.exists() && !dir.mkdirs()) return false

        val existing = mutableListOf<SubagentSpec>()
        readScope(baseDir, relRoot, spec.scope, existing)

        val requestedFileName = spec.fileName.trim().takeIf { validFileName(it) }
        val existingMatch = existing.firstOrNull { requestedFileName != null && it.fileName == requestedFileName }
            ?: existing.firstOrNull { it.id.equals(id, ignoreCase = true) }
            ?: existing.firstOrNull { it.fileName.removeSuffix(".md").equals(id, ignoreCase = true) }

        if (!allowOverwrite && existingMatch != null) return false

        // Reject if another file with a different filename already claims this ID or collides case-insensitively.
        val resolvedFileName = existingMatch?.fileName ?: requestedFileName ?: "$id.md"
        val conflicting = existing.firstOrNull { other ->
            other.fileName != resolvedFileName && (
                other.id.equals(id, ignoreCase = true) ||
                    other.fileName.equals(resolvedFileName, ignoreCase = true)
                )
        }
        if (conflicting != null) return false

        // Reject if resolvedFileName already exists on disk for a different subagent ID when creating/renaming.
        if (existingMatch != null && !existingMatch.id.equals(id, ignoreCase = true) && requestedFileName != existingMatch.fileName) {
            return false
        }

        val target = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$resolvedFileName", allowRoot = false) ?: return false
        if (WorkspacePathGuard.isSymlink(target)) return false

        val mergedExtra = stripLegacyModelLines(
            if (spec.extraFrontmatter.isNotEmpty()) {
                spec.extraFrontmatter
            } else {
                existingMatch?.extraFrontmatter.orEmpty()
            },
        )
        val content = renderMarkdown(
            spec.copy(
                id = id,
                fileName = resolvedFileName,
                extraFrontmatter = mergedExtra,
                model = normalizeModel(spec.model),
            ),
        )
        if (content.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES) return false
        return atomicWrite(target, content)
    }

    fun delete(
        dshHome: File,
        projectDir: File?,
        id: String,
        scope: ConfigScope,
        fileName: String? = null,
    ): Boolean {
        val rawId = id.trim()
        val clean = rawId.lowercase()
        val explicitFile = fileName?.trim()?.takeIf { it.isNotEmpty() }
        if (explicitFile != null) {
            if (!validFileName(explicitFile)) return false
        } else if (!validId(clean)) {
            return false
        }
        val (baseDir, relRoot) = scopeAnchor(dshHome, projectDir, scope) ?: return false
        if (!baseDir.isDirectory || WorkspacePathGuard.isSymlink(baseDir)) return false
        if (scope == ConfigScope.PROJECT) {
            val dotDsh = WorkspacePathGuard.resolveInside(baseDir, ".dsh", allowRoot = false) ?: return false
            if (!dotDsh.isDirectory || WorkspacePathGuard.isSymlink(dotDsh)) return false
        }
        val dir = WorkspacePathGuard.resolveInside(baseDir, relRoot, allowRoot = false) ?: return false
        if (!dir.isDirectory || WorkspacePathGuard.isSymlink(dir)) return false

        val existing = mutableListOf<SubagentSpec>()
        readScope(baseDir, relRoot, scope, existing)
        val targetName = if (explicitFile != null) {
            existing.firstOrNull { it.fileName == explicitFile }?.fileName ?: return false
        } else {
            val idMatches = existing.filter { it.id.equals(clean, ignoreCase = true) }
            when {
                idMatches.size == 1 -> idMatches.first().fileName
                idMatches.size > 1 -> idMatches.firstOrNull { it.fileName.equals("$clean.md", ignoreCase = true) }?.fileName ?: return false
                else -> existing.firstOrNull { it.fileName == "$rawId.md" }?.fileName
                    ?: existing.firstOrNull { it.fileName.removeSuffix(".md").equals(clean, ignoreCase = true) }?.fileName
                    ?: return false
            }
        }

        val target = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$targetName", allowRoot = false) ?: return false
        return if (target.isFile && !WorkspacePathGuard.isSymlink(target)) target.delete() else false
    }

    private fun scopeAnchor(dshHome: File, projectDir: File?, scope: ConfigScope): Pair<File, String>? = when (scope) {
        ConfigScope.GLOBAL -> dshHome to "agents"
        ConfigScope.PROJECT -> projectDir?.let { it to ".dsh/agents" }
    }

    /** Найти настроенный `model` пользовательского субагента по `presetId` (как bare `<id>`, так и `ws-<hash>/<id>`). */
    fun resolvePresetModel(dshHome: File, projectDir: File?, presetId: String): String? {
        val raw = presetId.trim()
        if (raw.isEmpty()) return null
        val isWorkspaceScoped = raw.startsWith("ws-") && '/' in raw
        val localId = if (isWorkspaceScoped) raw.substringAfter('/').trim() else raw
        if (localId.isEmpty()) return null
        val specs = list(dshHome, projectDir)
        val match = if (isWorkspaceScoped) {
            specs.firstOrNull { it.scope == ConfigScope.PROJECT && it.id.equals(localId, ignoreCase = true) }
        } else {
            specs.firstOrNull { it.scope == ConfigScope.PROJECT && it.id.equals(localId, ignoreCase = true) }
                ?: specs.firstOrNull { it.scope == ConfigScope.GLOBAL && it.id.equals(localId, ignoreCase = true) }
        }
        return match?.model?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Разобрать `.dsh/agents/<id>.md` с YAML frontmatter (`name`, `description`, `tools`, `disallowedTools`). */
    fun parseMarkdown(raw: String, fallbackId: String, scope: ConfigScope): SubagentSpec =
        parseMarkdown(raw, fallbackId, scope, "$fallbackId.md")

    fun parseMarkdown(raw: String, fallbackId: String, scope: ConfigScope, fileName: String): SubagentSpec {
        val normalized = raw.replace("\r\n", "\n")
        if (!normalized.startsWith("---\n")) {
            return SubagentSpec(id = fallbackId, scope = scope, name = fallbackId, prompt = normalized.trim(), fileName = fileName)
        }
        val endIdx = normalized.indexOf("\n---", startIndex = 4)
        if (endIdx < 0) {
            return SubagentSpec(id = fallbackId, scope = scope, name = fallbackId, prompt = normalized.trim(), fileName = fileName)
        }
        val fm = normalized.substring(4, endIdx)
        val bodyStart = normalized.indexOf('\n', endIdx + 4).let { if (it < 0) normalized.length else it + 1 }
        val prompt = normalized.substring(bodyStart).trim()

        var id = fallbackId
        var name = ""
        var description = ""
        var model = ""
        val tools = mutableListOf<String>()
        val disallowed = mutableListOf<String>()
        val extraFrontmatter = mutableListOf<String>()

        val lines = fm.lines()
        var currentListKey: String? = null
        var capturingUnknown = false
        var blockKey: String? = null
        var blockHeader: YamlBlockHeader? = null
        val blockLines = mutableListOf<String>()

        fun flushBlock() {
            val k = blockKey ?: return
            val h = blockHeader ?: return
            val decoded = decodeYamlBlockScalar(blockLines, h)
            when (k) {
                "name" -> name = decoded
                "description" -> description = decoded
                "model" -> model = normalizeModel(decoded)
            }
            blockKey = null
            blockHeader = null
            blockLines.clear()
        }

        for (line in lines) {
            val trimmed = line.trim()
            val isIndented = line.isNotEmpty() && (line[0] == ' ' || line[0] == '\t')
            if (blockKey != null) {
                if (trimmed.isEmpty() || isIndented) {
                    blockLines += line
                    continue
                }
                flushBlock()
            }
            if (capturingUnknown) {
                if (trimmed.isEmpty() || isIndented || trimmed.startsWith("- ")) {
                    extraFrontmatter += line
                    continue
                }
                capturingUnknown = false
            }
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (trimmed.startsWith("- ") && currentListKey != null) {
                val item = unquote(trimmed.removePrefix("- ").trim())
                if (item.isNotEmpty()) {
                    when (currentListKey) {
                        "tools" -> tools += item
                        "disallowedTools", "disallowed_tools" -> disallowed += item
                    }
                }
                continue
            }
            val colon = trimmed.indexOf(':')
            if (colon <= 0 || isIndented) {
                currentListKey = null
                extraFrontmatter += line
                continue
            }
            val key = trimmed.substring(0, colon).trim()
            val value = trimmed.substring(colon + 1).trim()
            currentListKey = null
            if (key !in KNOWN_KEYS) {
                extraFrontmatter += line
                capturingUnknown = true
                continue
            }
            when (key) {
                "id" -> {
                    val candidate = unquote(value).lowercase()
                    if (validId(candidate)) id = candidate
                }
                "name", "description", "model" -> {
                    val header = parseYamlBlockHeader(value)
                    if (header != null) {
                        blockKey = key
                        blockHeader = header
                    } else {
                        when (key) {
                            "name" -> name = unquote(value)
                            "description" -> description = unquote(value)
                            "model" -> model = normalizeModel(value)
                        }
                    }
                }
                "tools" -> {
                    if (value.isEmpty()) currentListKey = "tools"
                    else tools += parseInlineList(value)
                }
                "disallowedTools", "disallowed_tools" -> {
                    if (value.isEmpty()) currentListKey = "disallowedTools"
                    else disallowed += parseInlineList(value)
                }
            }
        }
        flushBlock()
        return SubagentSpec(
            id = id,
            scope = scope,
            name = name.ifBlank { id },
            description = description,
            tools = tools.distinct(),
            disallowedTools = disallowed.distinct(),
            prompt = prompt,
            fileName = fileName,
            extraFrontmatter = stripLegacyModelLines(extraFrontmatter),
            model = model,
        )
    }

    /** Сформировать Markdown-файл с корректно экранированным YAML frontmatter. */
    fun renderMarkdown(spec: SubagentSpec): String = buildString {
        append("---\n")
        append("id: ").append(yamlScalar(spec.id)).append('\n')
        append("name: ").append(yamlScalar(spec.name.ifBlank { spec.id })).append('\n')
        if (spec.description.isNotBlank()) {
            appendYamlField(this, "description", spec.description.trim())
        }
        val cleanModel = normalizeModel(spec.model)
        if (cleanModel.isNotEmpty()) {
            append("model: ").append(yamlScalar(cleanModel)).append('\n')
        }
        if (spec.tools.isNotEmpty()) {
            append("tools:\n")
            spec.tools.distinct().forEach { append("  - ").append(yamlScalar(it)).append('\n') }
        }
        if (spec.disallowedTools.isNotEmpty()) {
            append("disallowedTools:\n")
            spec.disallowedTools.distinct().forEach { append("  - ").append(yamlScalar(it)).append('\n') }
        }
        stripLegacyModelLines(spec.extraFrontmatter).forEach { extraLine ->
            append(extraLine.replace("\r", "")).append('\n')
        }
        append("---\n")
        if (spec.prompt.isNotBlank()) {
            append('\n').append(spec.prompt.trim()).append('\n')
        }
    }

    private fun stripLegacyModelLines(lines: List<String>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val out = ArrayList<String>(lines.size)
        var skippingContinuation = false
        for (line in lines) {
            val trimmed = line.trim()
            val isIndented = line.isNotEmpty() && (line[0] == ' ' || line[0] == '\t')
            if (skippingContinuation) {
                if (trimmed.isEmpty() || isIndented || trimmed.startsWith("- ")) continue
                skippingContinuation = false
            }
            if (!isIndented && ':' in trimmed && trimmed.substringBefore(':').trim() == "model") {
                skippingContinuation = true
                continue
            }
            out += line
        }
        return out.dropLastWhile { it.isBlank() }
    }

    private fun parseInlineList(raw: String): List<String> {
        val inner = raw.trim().removePrefix("[").removeSuffix("]")
        if (inner.isBlank()) return emptyList()
        return inner.split(',').map { unquote(it.trim()) }.filter { it.isNotEmpty() }
    }

    private fun unquote(s: String): String {
        val t = s.trim()
        if (t.length >= 2 && ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'")))) {
            return t.substring(1, t.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
        }
        return t
    }

    private fun yamlScalar(s: String): String {
        val clean = s.replace("\r", "").replace("\n", " ")
        return "\"" + clean.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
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
