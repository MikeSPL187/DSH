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
)

/**
 * CRUD-хранилище пользовательских субагентов (`.dsh/agents/<id>.md`).
 * Проверяет идентификаторы и пути через [WorkspacePathGuard] и пишет файлы атомарно.
 */
object SubagentsStore {
    const val MAX_FILE_BYTES = 256 * 1024
    val STANDARD_TOOLS: List<String> = listOf("bash", "fs", "search", "jobs", "skill", "todo", "web")
    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")

    fun validId(id: String): Boolean = ID_REGEX.matches(id)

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
            val stem = f.name.removeSuffix(".md").lowercase()
            if (!validId(stem)) continue
            val safe = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$stem.md", allowRoot = false) ?: continue
            val raw = runCatching { safe.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            out += parseMarkdown(raw, fallbackId = stem, scope = scope)
        }
    }

    fun save(dshHome: File, projectDir: File?, spec: SubagentSpec): Boolean {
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
        val target = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$id.md", allowRoot = false) ?: return false
        if (WorkspacePathGuard.isSymlink(target)) return false
        val content = renderMarkdown(spec.copy(id = id))
        if (content.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES) return false
        return atomicWrite(target, content)
    }

    fun delete(dshHome: File, projectDir: File?, id: String, scope: ConfigScope): Boolean {
        val clean = id.trim().lowercase()
        if (!validId(clean)) return false
        val (baseDir, relRoot) = scopeAnchor(dshHome, projectDir, scope) ?: return false
        if (!baseDir.isDirectory || WorkspacePathGuard.isSymlink(baseDir)) return false
        if (scope == ConfigScope.PROJECT) {
            val dotDsh = WorkspacePathGuard.resolveInside(baseDir, ".dsh", allowRoot = false) ?: return false
            if (!dotDsh.isDirectory || WorkspacePathGuard.isSymlink(dotDsh)) return false
        }
        val target = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$clean.md", allowRoot = false) ?: return false
        return if (target.isFile && !WorkspacePathGuard.isSymlink(target)) target.delete() else false
    }

    private fun scopeAnchor(dshHome: File, projectDir: File?, scope: ConfigScope): Pair<File, String>? = when (scope) {
        ConfigScope.GLOBAL -> dshHome to "agents"
        ConfigScope.PROJECT -> projectDir?.let { it to ".dsh/agents" }
    }

    /** Разобрать `.dsh/agents/<id>.md` с YAML frontmatter (`name`, `description`, `tools`, `disallowedTools`). */
    fun parseMarkdown(raw: String, fallbackId: String, scope: ConfigScope): SubagentSpec {
        val normalized = raw.replace("\r\n", "\n")
        if (!normalized.startsWith("---\n")) {
            return SubagentSpec(id = fallbackId, scope = scope, name = fallbackId, prompt = normalized.trim())
        }
        val endIdx = normalized.indexOf("\n---", startIndex = 4)
        if (endIdx < 0) {
            return SubagentSpec(id = fallbackId, scope = scope, name = fallbackId, prompt = normalized.trim())
        }
        val fm = normalized.substring(4, endIdx)
        val bodyStart = normalized.indexOf('\n', endIdx + 4).let { if (it < 0) normalized.length else it + 1 }
        val prompt = normalized.substring(bodyStart).trim()

        var id = fallbackId
        var name = ""
        var description = ""
        val tools = mutableListOf<String>()
        val disallowed = mutableListOf<String>()

        val lines = fm.lines()
        var currentListKey: String? = null
        for (line in lines) {
            val trimmed = line.trim()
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
            if (colon <= 0) {
                currentListKey = null
                continue
            }
            val key = trimmed.substring(0, colon).trim()
            val value = trimmed.substring(colon + 1).trim()
            currentListKey = null
            when (key) {
                "id" -> {
                    val candidate = unquote(value).lowercase()
                    if (validId(candidate)) id = candidate
                }
                "name" -> name = unquote(value)
                "description" -> description = unquote(value)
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
        return SubagentSpec(
            id = id,
            scope = scope,
            name = name.ifBlank { id },
            description = description,
            tools = tools.distinct(),
            disallowedTools = disallowed.distinct(),
            prompt = prompt,
        )
    }

    /** Сформировать Markdown-файл с корректно экранированным YAML frontmatter. */
    fun renderMarkdown(spec: SubagentSpec): String = buildString {
        append("---\n")
        append("id: ").append(yamlScalar(spec.id)).append('\n')
        append("name: ").append(yamlScalar(spec.name.ifBlank { spec.id })).append('\n')
        if (spec.description.isNotBlank()) {
            append("description: ").append(yamlScalar(spec.description.trim())).append('\n')
        }
        if (spec.tools.isNotEmpty()) {
            append("tools:\n")
            spec.tools.distinct().forEach { append("  - ").append(yamlScalar(it)).append('\n') }
        }
        if (spec.disallowedTools.isNotEmpty()) {
            append("disallowedTools:\n")
            spec.disallowedTools.distinct().forEach { append("  - ").append(yamlScalar(it)).append('\n') }
        }
        append("---\n")
        if (spec.prompt.isNotBlank()) {
            append('\n').append(spec.prompt.trim()).append('\n')
        }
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
