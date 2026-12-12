package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import org.eclipse.jgit.errors.ConfigInvalidException
import org.eclipse.jgit.lib.Config
import java.io.File
import java.net.URI
import java.nio.file.Files

/**
 * Единая проверка безопасности конфигурации и структуры git-репозитория перед запуском `git` или JGit.
 *
 * Вместо обходимых построчных regex (`[core][http]`, UTF-8 BOM `\uFEFF`, пробелы и переносы строк)
 * разбирает конфиг парсером JGit [Config.fromText] в режиме fail-closed, а также проверяет
 * `.git/config.worktree`, `.git/modules/**/config` и отклоняет символические ссылки `.git`.
 */
object GitConfigGuard {

    private const val MAX_CONFIG_BYTES = 512L * 1024
    private const val MAX_MODULE_DEPTH = 8
    private const val MAX_MODULE_CONFIGS = 200

    /** Секции git-конфига, способные запускать команды, подключать внешние файлы или перенаправлять/ослаблять HTTP/TLS. */
    private val UNSAFE_SECTIONS = setOf(
        "filter",
        "include",
        "includeif",
        "url",
        "http",
        "credential",
        "alias",
        "diff",
        "difftool",
        "merge",
        "mergetool",
        "gpg",
        "ssh",
        "fsmonitor",
        "uploadpack",
        "receive",
        "protocol",
        "pager",
        "sequence",
        "sendemail",
        "extensions",
        "submodule",
        "interactive",
        "man",
        "web",
        "browser",
    )

    /** Ключи в `[core]`, способные запустить внешнюю программу или подменить пути репозитория. */
    private val UNSAFE_CORE_KEYS = setOf(
        "hookspath",
        "fsmonitor",
        "sshcommand",
        "pager",
        "editor",
        "askpass",
        "gitproxy",
        "attributesfile",
        "excludesfile",
        "alternaterefscommand",
        "worktree",
    )

    /** Ключи в `[remote "<name>"]`, способные перенаправить push/fetch или запустить команду. */
    private val UNSAFE_REMOTE_KEYS = setOf(
        "proxy",
        "pushurl",
        "uploadpack",
        "receivepack",
        "vcs",
        "promisor",
        "partialclonefilter",
    )

    private val SECTION_HEADER_RE = Regex("""\[\s*([A-Za-z0-9-]+)(?:\s+"(?:[^"\\]|\\.)*")?\s*]""")
    private val SAME_LINE_MULTI_SECTION_RE = Regex("""]\s*\[""")

    /**
     * Проверить текст одного файла git-конфига через JGit [Config].
     * При синтаксической ошибке, контрабанде секций в одной строке (`[core][http]`) или наличии
     * опасных секций/ключей возвращает `false` (fail-closed).
     */
    fun isConfigTextSafe(raw: String): Boolean {
        val cleaned = raw.removePrefix("\uFEFF")
        // Запрещаем несколько секций на одной строке ([core][http]) и любые опасные заголовки,
        // даже если JGit пропустил пустую или сдвоенную секцию.
        for (line in cleaned.lineSequence()) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("#") || trimmed.startsWith(";")) continue
            if (trimmed.startsWith("[")) {
                if (SAME_LINE_MULTI_SECTION_RE.containsMatchIn(trimmed)) return false
                for (m in SECTION_HEADER_RE.findAll(trimmed)) {
                    if (m.groupValues[1].lowercase() in UNSAFE_SECTIONS) return false
                }
            }
        }
        val cfg = Config()
        try {
            cfg.fromText(cleaned)
        } catch (_: ConfigInvalidException) {
            return false
        } catch (_: Exception) {
            return false
        }
        for (section in cfg.sections) {
            val sectionLower = section.lowercase()
            if (sectionLower in UNSAFE_SECTIONS) return false
            if (sectionLower == "core") {
                if (hasUnsafeKey(cfg, section, null, UNSAFE_CORE_KEYS)) return false
                for (sub in cfg.getSubsections(section)) {
                    if (hasUnsafeKey(cfg, section, sub, UNSAFE_CORE_KEYS)) return false
                }
            } else if (sectionLower == "remote") {
                if (hasUnsafeKey(cfg, section, null, UNSAFE_REMOTE_KEYS)) return false
                for (sub in cfg.getSubsections(section)) {
                    if (hasUnsafeKey(cfg, section, sub, UNSAFE_REMOTE_KEYS)) return false
                }
            }
        }
        return true
    }

    private fun hasUnsafeKey(cfg: Config, section: String, subsection: String?, blocked: Set<String>): Boolean =
        cfg.getNames(section, subsection).any { it.lowercase() in blocked }

    /** Проверить файл конфига: не симлинк, разумный размер, безопасное содержимое. */
    fun isConfigFileSafe(file: File): Boolean {
        if (WorkspacePathGuard.isSymlink(file)) return false
        if (!file.isFile) return true
        if (file.length() > MAX_CONFIG_BYTES) return false
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return false
        return isConfigTextSafe(raw)
    }

    /**
     * Проверить ближайший вверх по дереву git-репозиторий для [dir] (не выше [workspaceRoot], если он задан).
     *
     * - Символическая ссылка `.git` отклоняется.
     * - Файл `.git` допускается ТОЛЬКО как валидный linked worktree (см. [isWorktreeSafe]).
     * - Проверяются `.git/config`, `.git/config.worktree`, `.git/objects/info/alternates`,
     *   все `.git/modules/**/config` и отсутствие симлинков внутри `.git/`.
     * - Если `.git` отсутствует вверх по дереву (до [workspaceRoot]), возвращает `true`.
     */
    fun isRepoSafe(dir: File, workspaceRoot: File? = null): Boolean {
        if (WorkspacePathGuard.isSymlink(dir)) return false
        val ceiling = workspaceRoot?.let { runCatching { it.canonicalFile }.getOrNull() }
        if (ceiling != null && !WorkspacePathGuard.contains(ceiling, dir, allowRoot = true)) return false
        var current: File? = dir.absoluteFile
        while (current != null) {
            if (WorkspacePathGuard.isSymlink(current)) return false
            val dotGit = File(current, ".git")
            val exists = Files.exists(dotGit.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
            if (exists) {
                if (WorkspacePathGuard.isSymlink(dotGit)) return false
                if (dotGit.isFile) return isWorktreeSafe(current, workspaceRoot = ceiling)
                if (!dotGit.isDirectory) return false
                return isDotGitDirSafe(dotGit)
            }
            if (ceiling != null) {
                val curCanonical = runCatching { current.canonicalFile }.getOrNull()
                if (curCanonical == ceiling) break
            }
            current = current.parentFile
        }
        return true
    }

    /**
     * Проверить linked git worktree: `.git` должен быть обычным файлом `gitdir: <path>`,
     * указывающим строго внутрь `<main>/.git/worktrees/<id>` без симлинков и выхода из `<main>/.git`
     * (и внутри [workspaceRoot], если он задан), а конфиги самого worktree и главного `.git`
     * должны проходить проверку безопасности.
     *
     * Гостевые пути PRoot вида `/workspace/...` транслируются в хостовый [workspaceRoot].
     */
    fun isWorktreeSafe(dir: File, workspaceRoot: File? = null): Boolean {
        if (WorkspacePathGuard.isSymlink(dir) || !dir.isDirectory) return false
        val ceiling = workspaceRoot?.let { runCatching { it.canonicalFile }.getOrNull() }
        if (ceiling != null && !WorkspacePathGuard.contains(ceiling, dir, allowRoot = false)) return false
        val dotGitFile = File(dir, ".git")
        if (WorkspacePathGuard.isSymlink(dotGitFile) || !dotGitFile.isFile) return false
        if (dotGitFile.length() > 4096L) return false
        val raw = runCatching { dotGitFile.readText(Charsets.UTF_8) }.getOrNull() ?: return false
        val line = raw.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return false
        if (!line.startsWith("gitdir:")) return false
        val rawTarget = line.removePrefix("gitdir:").trim()
        if (rawTarget.isEmpty() || rawTarget.contains('\u0000') || rawTarget.contains('\n') || rawTarget.contains('\r')) return false

        val rawResolved = runCatching {
            val mapped = if (rawTarget.startsWith("/workspace/") && ceiling != null) {
                File(ceiling, rawTarget.removePrefix("/workspace/"))
            } else {
                val rawFile = File(rawTarget)
                if (rawFile.isAbsolute) rawFile else File(dir, rawTarget)
            }
            mapped.toPath().normalize().toFile()
        }.getOrNull() ?: return false

        // Проверяем отсутствие симлинков ДО вызова canonicalFile (иначе canonicalFile разыменует симлинк).
        if (WorkspacePathGuard.isSymlink(rawResolved) || !rawResolved.isDirectory) return false
        val rawWorktrees = rawResolved.parentFile ?: return false
        if (rawWorktrees.name != "worktrees" || WorkspacePathGuard.isSymlink(rawWorktrees)) return false
        val rawMainDotGit = rawWorktrees.parentFile ?: return false
        if (rawMainDotGit.name != ".git" || WorkspacePathGuard.isSymlink(rawMainDotGit) || !rawMainDotGit.isDirectory) return false

        val worktreeGitDir = runCatching { rawResolved.canonicalFile }.getOrNull() ?: return false
        val mainDotGit = runCatching { rawMainDotGit.canonicalFile }.getOrNull() ?: return false
        if (!WorkspacePathGuard.contains(mainDotGit, worktreeGitDir, allowRoot = false)) return false
        if (ceiling != null && !WorkspacePathGuard.contains(ceiling, mainDotGit, allowRoot = false)) return false
        if (ceiling != null && !WorkspacePathGuard.contains(ceiling, rawResolved, allowRoot = false)) return false

        // Если присутствует `commondir`, он должен быть небольшим относительным путём ровно до главного `.git`.
        val commonDirFile = File(worktreeGitDir, "commondir")
        if (Files.exists(commonDirFile.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (WorkspacePathGuard.isSymlink(commonDirFile) || !commonDirFile.isFile) return false
            if (commonDirFile.length() > 4096L) return false
            val relCommon = runCatching { commonDirFile.readText(Charsets.UTF_8).trim() }.getOrNull() ?: return false
            if (relCommon.isEmpty() || relCommon.startsWith("/") || File(relCommon).isAbsolute || relCommon.contains('\u0000')) {
                return false
            }
            val resolvedCommon = runCatching { File(worktreeGitDir, relCommon).canonicalFile }.getOrNull() ?: return false
            if (resolvedCommon != mainDotGit) return false
        }

        if (!checkNoSymlinksInTree(worktreeGitDir, maxDepth = 4, maxEntries = 256)) return false
        if (!isConfigFileSafe(File(worktreeGitDir, "config"))) return false
        if (!isConfigFileSafe(File(worktreeGitDir, "config.worktree"))) return false
        return isDotGitDirSafe(mainDotGit)
    }

    /** Проверить непосредственно папку `.git` внутри [dir] (поддерживает обычный `.git/` и безопасный worktree). */
    fun isDirectRepoSafe(dir: File, workspaceRoot: File? = null): Boolean {
        if (WorkspacePathGuard.isSymlink(dir)) return false
        val dotGit = File(dir, ".git")
        if (WorkspacePathGuard.isSymlink(dotGit)) return false
        if (dotGit.isFile) return isWorktreeSafe(dir, workspaceRoot = workspaceRoot)
        if (!dotGit.isDirectory) return false
        return isDotGitDirSafe(dotGit)
    }

    private fun isDotGitDirSafe(dotGit: File): Boolean {
        if (WorkspacePathGuard.isSymlink(dotGit)) return false
        val alternates = File(dotGit, "objects/info/alternates")
        if (Files.exists(alternates.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false
        if (!checkDotGitSymlinks(dotGit)) return false
        if (!isConfigFileSafe(File(dotGit, "config"))) return false
        if (!isConfigFileSafe(File(dotGit, "config.worktree"))) return false
        val modulesDir = File(dotGit, "modules")
        if (Files.exists(modulesDir.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (WorkspacePathGuard.isSymlink(modulesDir) || !modulesDir.isDirectory) return false
            if (!checkModulesConfigs(modulesDir)) return false
        }
        return true
    }

    /** Проверяет отсутствие любых симлинков внутри `.git/` (пропуская хэш-бакеты objects/00..ff для скорости). */
    private fun checkDotGitSymlinks(dotGit: File): Boolean {
        val topEntries = dotGit.listFiles() ?: return false
        for (entry in topEntries) {
            if (WorkspacePathGuard.isSymlink(entry)) return false
            if (!entry.isDirectory) continue
            when (entry.name) {
                "objects" -> {
                    val objKids = entry.listFiles() ?: continue
                    for (kid in objKids) {
                        if (WorkspacePathGuard.isSymlink(kid)) return false
                        if (kid.name == "info" && kid.isDirectory) {
                            if (!checkNoSymlinksInTree(kid, maxDepth = 3, maxEntries = 256)) return false
                        }
                    }
                }
                "modules" -> Unit // проверяется целиком в checkModulesConfigs
                else -> {
                    if (!checkNoSymlinksInTree(entry, maxDepth = MAX_MODULE_DEPTH, maxEntries = 2000)) return false
                }
            }
        }
        return true
    }

    private fun checkNoSymlinksInTree(root: File, maxDepth: Int, maxEntries: Int): Boolean {
        if (WorkspacePathGuard.isSymlink(root)) return false
        val stack = ArrayDeque<Pair<File, Int>>().apply { add(root to 0) }
        var seen = 0
        while (stack.isNotEmpty()) {
            val (dir, depth) = stack.removeLast()
            if (depth > maxDepth) return false
            val kids = dir.listFiles() ?: continue
            for (kid in kids) {
                if (++seen > maxEntries) return false
                if (WorkspacePathGuard.isSymlink(kid)) return false
                if (kid.isDirectory) stack.add(kid to (depth + 1))
            }
        }
        return true
    }

    private fun checkModulesConfigs(modulesDir: File): Boolean {
        val stack = ArrayDeque<Pair<File, Int>>().apply { add(modulesDir to 0) }
        var checked = 0
        while (stack.isNotEmpty()) {
            val (dir, depth) = stack.removeLast()
            if (depth > MAX_MODULE_DEPTH) return false
            val kids = dir.listFiles() ?: continue
            for (kid in kids) {
                if (WorkspacePathGuard.isSymlink(kid)) return false
                when {
                    kid.isDirectory -> stack.add(kid to (depth + 1))
                    kid.name == "config" || kid.name == "config.worktree" -> {
                        if (++checked > MAX_MODULE_CONFIGS) return false
                        if (!isConfigFileSafe(kid)) return false
                    }
                }
            }
        }
        return true
    }

    /**
     * Допустимый адрес для `git clone`: только `https://`, непустой хост, без учётных данных в URL,
     * без пробелов/управляющих символов и не похожий на флаг командной строки.
     */
    fun isValidCloneUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("-")) return false
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 }) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host ?: return false
        if (host.isBlank() || uri.userInfo != null) return false
        if (uri.port != -1 && uri.port !in 1..65535) return false
        return true
    }

    /** Безопасное имя папки назначения для `git clone`: один сегмент, не флаг `-...`. */
    fun isValidCloneDirName(dirName: String): Boolean =
        WorkspacePathGuard.isSafeSegment(dirName) && !dirName.startsWith("-")
}
