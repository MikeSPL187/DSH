package com.dsh.feature.settings.logic

import com.dsh.core.model.WorkspacePathGuard
import java.io.File
import java.io.FileOutputStream

/** Пользовательский навык из `.dsh/skills/<id>/SKILL.md` или `$DSH_HOME/skills/<id>/SKILL.md`. */
data class SkillSpec(
    val id: String,
    val scope: ConfigScope,
    val name: String,
    val description: String = "",
    val whenToUse: String = "",
    val modelInvocable: Boolean = true,
    val body: String = "",
)

/**
 * CRUD-хранилище навыков (`.dsh/skills/<id>/SKILL.md`).
 * Проверяет идентификаторы и пути через [WorkspacePathGuard] и пишет файлы атомарно.
 */
object SkillsStore {
    const val MAX_FILE_BYTES = 256 * 1024
    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,48}$")

    fun validId(id: String): Boolean = ID_REGEX.matches(id)

    fun skillsDir(dshHome: File, projectDir: File?, scope: ConfigScope): File? = when (scope) {
        ConfigScope.GLOBAL -> File(dshHome, "skills")
        ConfigScope.PROJECT -> projectDir?.let { File(it, ".dsh/skills") }
    }

    fun list(dshHome: File, projectDir: File?): List<SkillSpec> {
        val out = mutableListOf<SkillSpec>()
        readScope(dshHome, "skills", ConfigScope.GLOBAL, out)
        if (projectDir != null) {
            readScope(projectDir, ".dsh/skills", ConfigScope.PROJECT, out)
        }
        return out.sortedWith(compareBy<SkillSpec> { it.scope.ordinal }.thenBy { it.id })
    }

    private fun readScope(baseDir: File, relRoot: String, scope: ConfigScope, out: MutableList<SkillSpec>) {
        if (!baseDir.isDirectory || WorkspacePathGuard.isSymlink(baseDir)) return
        if (scope == ConfigScope.PROJECT) {
            val dotDsh = WorkspacePathGuard.resolveInside(baseDir, ".dsh", allowRoot = false) ?: return
            if (!dotDsh.isDirectory || WorkspacePathGuard.isSymlink(dotDsh)) return
        }
        val root = WorkspacePathGuard.resolveInside(baseDir, relRoot, allowRoot = false) ?: return
        if (!root.isDirectory || WorkspacePathGuard.isSymlink(root)) return
        val dirs = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name } ?: return
        for (dir in dirs) {
            val id = dir.name.lowercase()
            if (!validId(id) || WorkspacePathGuard.isSymlink(dir)) continue
            val skillFile = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$id/SKILL.md", allowRoot = false) ?: continue
            if (!skillFile.isFile || WorkspacePathGuard.isSymlink(skillFile) || skillFile.length() > MAX_FILE_BYTES) continue
            val raw = runCatching { skillFile.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            out += parseMarkdown(raw, fallbackId = id, scope = scope)
        }
    }

    fun save(dshHome: File, projectDir: File?, spec: SkillSpec): Boolean {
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
        val root = WorkspacePathGuard.resolveInside(baseDir, relRoot, allowRoot = false) ?: return false
        if (WorkspacePathGuard.isSymlink(root)) return false
        if (!root.exists() && !root.mkdirs()) return false
        val skillDir = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$id", allowRoot = false) ?: return false
        if (WorkspacePathGuard.isSymlink(skillDir)) return false
        if (!skillDir.exists() && !skillDir.mkdirs()) return false
        val target = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$id/SKILL.md", allowRoot = false) ?: return false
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
        val skillDir = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$clean", allowRoot = false) ?: return false
        if (!skillDir.isDirectory || WorkspacePathGuard.isSymlink(skillDir)) return false
        val target = WorkspacePathGuard.resolveInside(baseDir, "$relRoot/$clean/SKILL.md", allowRoot = false) ?: return false
        val removed = if (target.isFile && !WorkspacePathGuard.isSymlink(target)) target.delete() else false
        if (removed && skillDir.listFiles().isNullOrEmpty()) runCatching { skillDir.delete() }
        return removed
    }

    private fun scopeAnchor(dshHome: File, projectDir: File?, scope: ConfigScope): Pair<File, String>? = when (scope) {
        ConfigScope.GLOBAL -> dshHome to "skills"
        ConfigScope.PROJECT -> projectDir?.let { it to ".dsh/skills" }
    }

    fun parseMarkdown(raw: String, fallbackId: String, scope: ConfigScope): SkillSpec {
        val normalized = raw.replace("\r\n", "\n")
        if (!normalized.startsWith("---\n")) {
            return SkillSpec(id = fallbackId, scope = scope, name = fallbackId, body = normalized.trim())
        }
        val endIdx = normalized.indexOf("\n---", startIndex = 4)
        if (endIdx < 0) {
            return SkillSpec(id = fallbackId, scope = scope, name = fallbackId, body = normalized.trim())
        }
        val fm = normalized.substring(4, endIdx)
        val bodyStart = normalized.indexOf('\n', endIdx + 4).let { if (it < 0) normalized.length else it + 1 }
        val body = normalized.substring(bodyStart).trim()

        var name = fallbackId
        var description = ""
        var whenToUse = ""
        var modelInvocable = true
        for (line in fm.lines()) {
            val t = line.trim()
            val c = t.indexOf(':')
            if (c <= 0) continue
            val k = t.substring(0, c).trim()
            val v = unquote(t.substring(c + 1).trim())
            when (k) {
                "name" -> if (v.isNotBlank()) name = v
                "description" -> description = v
                "whenToUse", "when_to_use" -> whenToUse = v
                "modelInvocable", "model_invocable" -> modelInvocable = !v.equals("false", ignoreCase = true)
            }
        }
        return SkillSpec(
            id = fallbackId,
            scope = scope,
            name = name,
            description = description,
            whenToUse = whenToUse,
            modelInvocable = modelInvocable,
            body = body,
        )
    }

    fun renderMarkdown(spec: SkillSpec): String = buildString {
        append("---\n")
        append("name: ").append(yamlScalar(spec.name.ifBlank { spec.id })).append('\n')
        if (spec.description.isNotBlank()) {
            append("description: ").append(yamlScalar(spec.description.trim())).append('\n')
        }
        if (spec.whenToUse.isNotBlank()) {
            append("whenToUse: ").append(yamlScalar(spec.whenToUse.trim())).append('\n')
        }
        append("modelInvocable: ").append(spec.modelInvocable).append('\n')
        append("---\n")
        if (spec.body.isNotBlank()) {
            append('\n').append(spec.body.trim()).append('\n')
        }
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
