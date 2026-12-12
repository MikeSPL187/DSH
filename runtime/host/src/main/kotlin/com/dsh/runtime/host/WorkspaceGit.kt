package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Git рабочей папки для экрана «Файлы»: тот же `git` из Linux, которым пользуется агент.
 *
 * Команды выполняются через proot с привязкой корня рабочих папок к `/workspace`,
 * как у Host. Проект — подпапка корня; Host сам делает в ней `git init`.
 *
 * @param layout каталоги среды выполнения.
 * @param workspaceRoot корень рабочих папок на устройстве (привязывается к `/workspace`).
 */
class WorkspaceGit(private val layout: RuntimeLayout, private val workspaceRoot: File) {

    /** Одно изменённое место: путь от корня проекта, вид и сколько строк добавлено/удалено. */
    data class Change(
        val path: String,
        val kind: Kind,
        val added: Int,
        val deleted: Int,
        val binary: Boolean = false,
        val staged: Boolean = false,
        val oldPath: String? = null,
    )

    internal data class PorcelainEntry(
        val path: String,
        val oldPath: String?,
        val x: Char,
        val y: Char,
        val kind: Kind,
    )

    internal enum class RevertStrategy {
        RENAME_RESTORE_OLD,
        UNSTAGE_AND_DELETE_OR_RESTORE,
        RESTORE_FROM_HEAD,
        FAIL,
    }

    internal data class RevertPlan(
        val strategy: RevertStrategy,
        val targetPath: String,
        val oldPath: String? = null,
        val restoreTargetFromHead: Boolean = false,
    )

    enum class Kind { MODIFIED, ADDED, DELETED, RENAMED }

    /** Ветка и незакоммиченные изменения. */
    data class Status(val branch: String, val changes: List<Change>)

    /** Запись `git worktree list --porcelain`. */
    data class WorktreeInfo(
        val path: String,
        val branch: String,
        val head: String,
        val bare: Boolean = false,
        val detached: Boolean = false,
        val main: Boolean = false,
    )

    /** Текущая ветка и список локальных веток репозитория. */
    data class BranchList(val current: String, val branches: List<String>)

    /** Строка диффа: заголовок блока, строка с номером или маркер `\ No newline at end of file`. */
    sealed interface DiffLine {
        data class Hunk(val text: String) : DiffLine
        /** [sign] — `' '`, `'+'` или `'-'`; [number] — номер строки (для `-` — в старой версии). */
        data class Line(val sign: Char, val number: Int, val text: String) : DiffLine
        /** Отсутствие `\n` в конце файла на стороне [side] (`'+'`, `'-'` или `' '`). */
        data class NoNewline(val side: Char) : DiffLine
    }

    /** Доступен ли git: Linux установлен. */
    fun available(): Boolean = layout.prootBinary.isFile && File(layout.rootfsDir, "usr/bin/git").exists()

    /** Ветка и изменения проекта [project]; null — git недоступен или это не репозиторий. */
    suspend fun status(project: String): Status? = withContext(Dispatchers.IO) {
        if (!available()) return@withContext null
        val porcelain = git(project, "status", "--porcelain=v1", "-z", "-uall") ?: return@withContext null
        val branch = git(project, "symbolic-ref", "--short", "HEAD")?.trim()?.ifEmpty { null }
            ?: git(project, "rev-parse", "--short", "HEAD")?.trim().orEmpty()
        val hasHead = git(project, "rev-parse", "--verify", "-q", "HEAD") != null
        val numstat = if (hasHead) parseNumstat(git(project, "diff", "--no-ext-diff", "--no-textconv", "--numstat", "-z", "HEAD").orEmpty()) else emptyMap()
        val projectDir = resolveProjectDir(project) ?: return@withContext null
        val stagedPaths = parseStagedPaths(porcelain)
        val changes = parsePorcelainEntries(porcelain).map { entry ->
            val path = entry.path
            val kind = entry.kind
            val stat = numstat[path]
            val isStaged = path in stagedPaths
            when {
                stat != null -> Change(path, kind, stat.first, stat.second, binary = stat.first < 0, staged = isStaged, oldPath = entry.oldPath)
                kind == Kind.ADDED -> Change(path, kind, WorkspacePathGuard.resolveInside(projectDir, path)?.let(::countLines) ?: 0, 0, staged = isStaged, oldPath = entry.oldPath)
                else -> Change(path, kind, 0, 0, staged = isStaged, oldPath = entry.oldPath)
            }
        }
        Status(branch, changes)
    }

    /** Дифф файла [path] против последнего коммита; новый файл — все строки добавлены. */
    suspend fun diff(project: String, path: String): List<DiffLine> = withContext(Dispatchers.IO) {
        val hasHead = git(project, "rev-parse", "--verify", "-q", "HEAD") != null
        val tracked = hasHead && git(project, "ls-files", "--error-unmatch", "--", path) != null
        if (!tracked) {
            val projectDir = resolveProjectDir(project) ?: return@withContext emptyList()
            val file = WorkspacePathGuard.resolveInside(projectDir, path) ?: return@withContext emptyList()
            val raw = runCatching { file.readText() }.getOrNull() ?: return@withContext emptyList()
            if (raw.isEmpty()) return@withContext listOf(DiffLine.Hunk("@@ -0,0 +0,0 @@"))
            val hasTrailingNewline = raw.endsWith('\n')
            val logical = (if (hasTrailingNewline) raw.dropLast(1) else raw).split('\n').take(MAX_LINES)
            val rows = mutableListOf<DiffLine>(DiffLine.Hunk("@@ -0,0 +1,${logical.size} @@"))
            logical.forEachIndexed { i, t -> rows += DiffLine.Line('+', i + 1, t) }
            if (!hasTrailingNewline) rows += DiffLine.NoNewline('+')
            return@withContext rows
        }
        parseUnified(git(project, "diff", "--no-ext-diff", "--no-textconv", "--no-color", "-U3", "HEAD", "--", path).orEmpty())
    }

    /**
     * Отменить изменение файла: вернуть версию из коммита, новый/скопированный/intent-to-add файл — удалить,
     * переименованный (`R`) — сначала восстановить исходный путь из `HEAD`, затем убрать новый путь без потери данных.
     */
    suspend fun revert(project: String, change: Change): Boolean = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext false
        val target = WorkspacePathGuard.resolveInside(projectDir, change.path, allowRoot = false) ?: return@withContext false
        val hasHead = git(project, "rev-parse", "--verify", "-q", "HEAD") != null
        val porcelain = git(project, "status", "--porcelain=v1", "-z", "-uall").orEmpty()
        val live = parsePorcelainEntries(porcelain).firstOrNull { it.path == change.path }
        val pathInHead = hasHead && git(project, "cat-file", "-e", "HEAD:${change.path}") != null
        val plan = planRevert(change, live, hasHead, pathInHead)

        when (plan.strategy) {
            RevertStrategy.FAIL -> false
            RevertStrategy.RENAME_RESTORE_OLD -> {
                val oldPath = plan.oldPath ?: return@withContext false
                if (WorkspacePathGuard.resolveInside(projectDir, oldPath, allowRoot = false) == null) return@withContext false
                // Сначала сбрасываем индекс и восстанавливаем старый путь из HEAD, чтобы не потерять данные.
                git(project, "reset", "HEAD", "--", oldPath, plan.targetPath)
                if (git(project, "checkout", "HEAD", "--", oldPath) == null) return@withContext false
                if (plan.restoreTargetFromHead) {
                    git(project, "checkout", "HEAD", "--", plan.targetPath) != null
                } else {
                    !target.exists() || SafeFiles.deleteTree(target)
                }
            }
            RevertStrategy.UNSTAGE_AND_DELETE_OR_RESTORE -> {
                if (hasHead) {
                    if (git(project, "reset", "HEAD", "--", plan.targetPath) == null) {
                        git(project, "rm", "-q", "--cached", "--ignore-unmatch", "--", plan.targetPath)
                    }
                } else {
                    git(project, "rm", "-q", "--cached", "--ignore-unmatch", "--", plan.targetPath)
                }
                if (plan.restoreTargetFromHead) {
                    git(project, "checkout", "HEAD", "--", plan.targetPath) != null
                } else {
                    !target.exists() || SafeFiles.deleteTree(target)
                }
            }
            RevertStrategy.RESTORE_FROM_HEAD -> {
                git(project, "reset", "HEAD", "--", plan.targetPath)
                git(project, "checkout", "HEAD", "--", plan.targetPath) != null
            }
        }
    }

    /** Автор коммитов (`user.name`, `user.email` проекта или общий); null — не задан. */
    suspend fun identity(project: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        val name = git(project, "config", "user.name")?.trim().orEmpty()
        val email = git(project, "config", "user.email")?.trim().orEmpty()
        if (name.isEmpty() || email.isEmpty()) null else name to email
    }

    /** Запомнить автора для всех проектов (`git config --global` в Linux DSH). */
    suspend fun setIdentity(project: String, name: String, email: String): Boolean = withContext(Dispatchers.IO) {
        git(project, "config", "--global", "user.name", name) != null && git(project, "config", "--global", "user.email", email) != null
    }

    /** Индексировать один файл (`git add -- <path>`). */
    suspend fun stage(project: String, path: String): Boolean = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext false
        if (WorkspacePathGuard.resolveInside(projectDir, path, allowRoot = false) == null) return@withContext false
        git(project, "add", "--", path) != null
    }

    /** Убрать файл из индекса (`git reset HEAD -- <path>` или `git rm --cached`). */
    suspend fun unstage(project: String, path: String): Boolean = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext false
        if (WorkspacePathGuard.resolveInside(projectDir, path, allowRoot = false) == null) return@withContext false
        val hasHead = git(project, "rev-parse", "--verify", "-q", "HEAD") != null
        if (hasHead) {
            git(project, "reset", "HEAD", "--", path) != null
        } else {
            git(project, "rm", "--cached", "-q", "--ignore-unmatch", "--", path) != null
        }
    }

    /** Индексировать отдельный ханк в unified-diff формате (`git apply --cached --unidiff-zero -`). */
    suspend fun stageHunk(project: String, patchText: String): Boolean = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext false
        if (!available() || !isSafeRepoDir(projectDir) || patchText.isBlank()) return@withContext false
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        val (code, _) = runWithStdin(
            base + listOf("apply", "--cached", "--unidiff-zero", "-"),
            patchText.toByteArray(Charsets.UTF_8),
        )
        code == 0
    }

    /**
     * Закоммитить изменения проекта (`stagedOnly = false` -> `git add -A`, `stagedOnly = true` -> только индекс);
     * хуки и подпись выключены [HARDENING]. Успех — короткий хэш нового коммита.
     */
    suspend fun commit(project: String, message: String, stagedOnly: Boolean = false): Result<String> = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext Result.failure(IllegalStateException("git"))
        if (!available() || !isSafeRepoDir(projectDir)) return@withContext Result.failure(IllegalStateException("git"))
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        if (!stagedOnly) {
            val add = run(base + listOf("add", "-A"))
            if (add.first != 0) return@withContext Result.failure(IllegalStateException(lastLine(add.second, "git add")))
        }
        val done = run(base + listOf("commit", "--no-verify", "-m", message), timeoutSec = 60)
        if (done.first != 0) return@withContext Result.failure(IllegalStateException(lastLine(done.second, "git commit")))
        Result.success(git(project, "rev-parse", "--short", "HEAD")?.trim().orEmpty())
    }

    /** Список локальных веток и текущая ветка. */
    suspend fun branches(project: String): BranchList? = withContext(Dispatchers.IO) {
        if (!available()) return@withContext null
        val current = git(project, "symbolic-ref", "--short", "HEAD")?.trim().orEmpty()
        val raw = git(project, "branch", "--format=%(refname:short)") ?: return@withContext null
        val list = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        BranchList(current = current, branches = list)
    }

    /** Переключиться на локальную ветку [branch]. */
    suspend fun checkout(project: String, branch: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext Result.failure(IllegalStateException("git"))
        if (!GitHubPush.validBranch(branch)) return@withContext Result.failure(IllegalArgumentException("bad branch name"))
        val projectDir = resolveProjectDir(project) ?: return@withContext Result.failure(IllegalArgumentException("invalid project"))
        if (!isSafeRepoDir(projectDir)) return@withContext Result.failure(IllegalStateException("unsafe git config"))
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        val (code, out) = run(base + listOf("switch", branch))
        if (code != 0) Result.failure(IllegalStateException(lastLine(out, "git switch"))) else Result.success(Unit)
    }

    /** Создать и активировать новую ветку [branch] от [startPoint] (или HEAD). */
    suspend fun createBranch(project: String, branch: String, startPoint: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext Result.failure(IllegalStateException("git"))
        if (!GitHubPush.validBranch(branch)) return@withContext Result.failure(IllegalArgumentException("bad branch name"))
        if (startPoint != null && !GitHubPush.validBranch(startPoint) && !HASH.matches(startPoint) && startPoint != "HEAD") {
            return@withContext Result.failure(IllegalArgumentException("bad start point"))
        }
        val projectDir = resolveProjectDir(project) ?: return@withContext Result.failure(IllegalArgumentException("invalid project"))
        if (!isSafeRepoDir(projectDir)) return@withContext Result.failure(IllegalStateException("unsafe git config"))
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        val cmd = if (startPoint.isNullOrBlank()) listOf("checkout", "-b", branch) else listOf("checkout", "-b", branch, startPoint)
        val (code, out) = run(base + cmd)
        if (code != 0) Result.failure(IllegalStateException(lastLine(out, "git checkout -b"))) else Result.success(Unit)
    }

    /** Список всех worktrees проекта (`git worktree list --porcelain`). */
    suspend fun listWorktrees(project: String): List<WorktreeInfo> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext emptyList()
        val raw = git(project, "worktree", "list", "--porcelain") ?: return@withContext emptyList()
        parseWorktreePorcelain(raw)
    }

    /** Создать worktree в `<project>/.agents/worktrees/<name>` с новой веткой [name]. */
    suspend fun createWorktree(project: String, name: String, from: String = "HEAD"): Result<WorktreeInfo> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext Result.failure(IllegalStateException("git"))
        if (!GitHubPush.validBranch(name)) return@withContext Result.failure(IllegalArgumentException("bad worktree branch name"))
        if (from != "HEAD" && !GitHubPush.validBranch(from) && !HASH.matches(from)) {
            return@withContext Result.failure(IllegalArgumentException("bad worktree start point"))
        }
        val projectDir = resolveProjectDir(project) ?: return@withContext Result.failure(IllegalArgumentException("invalid project"))
        if (!isSafeRepoDir(projectDir)) return@withContext Result.failure(IllegalStateException("unsafe git config"))
        val safeRel = ".agents/worktrees/$name"
        if (WorkspacePathGuard.resolveInside(projectDir, safeRel, allowRoot = false) == null) {
            return@withContext Result.failure(IllegalArgumentException("unsafe worktree path"))
        }
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        val targetPath = "/workspace/$project/$safeRel"
        val (code, out) = run(
            base + listOf(
                "-c", "filter.lfs.clean=",
                "-c", "filter.lfs.smudge=",
                "-c", "filter.lfs.process=",
                "-c", "filter.lfs.required=false",
                "worktree", "add", "--no-checkout", "-b", name, targetPath, from,
            ),
            timeoutSec = 60,
        )
        if (code != 0) return@withContext Result.failure(IllegalStateException(lastLine(out, "git worktree add")))
        val wtBase = listOf(GIT) + HARDENING + listOf(
            "-c", "core.quotepath=off",
            "-c", "filter.lfs.clean=",
            "-c", "filter.lfs.smudge=",
            "-c", "filter.lfs.process=",
            "-c", "filter.lfs.required=false",
            "-C", targetPath,
        )
        val (coCode, coOut) = run(wtBase + listOf("checkout", "--", "."), timeoutSec = 60)
        if (coCode != 0) {
            run(base + listOf("worktree", "remove", "--force", "--", targetPath), timeoutSec = 30)
            return@withContext Result.failure(IllegalStateException(lastLine(coOut, "git worktree checkout")))
        }
        val created = listWorktrees(project).firstOrNull { it.path == targetPath || it.branch == name }
            ?: WorktreeInfo(path = targetPath, branch = name, head = git(project, "rev-parse", "HEAD")?.trim().orEmpty())
        Result.success(created)
    }

    /** Удалить linked worktree по пути [path] (главный репозиторий защищён от удаления). */
    suspend fun removeWorktree(project: String, path: String, force: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext Result.failure(IllegalStateException("git"))
        val projectDir = resolveProjectDir(project) ?: return@withContext Result.failure(IllegalArgumentException("invalid project"))
        if (!isSafeRepoDir(projectDir)) return@withContext Result.failure(IllegalStateException("unsafe git config"))
        val existing = listWorktrees(project)
        val match = existing.firstOrNull { it.path == path }
            ?: return@withContext Result.failure(IllegalArgumentException("worktree not found"))
        if (match.main) return@withContext Result.failure(IllegalArgumentException("cannot remove main worktree"))
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        val cmd = if (force) listOf("worktree", "remove", "--force", "--", path) else listOf("worktree", "remove", "--", path)
        val (code, out) = run(base + cmd, timeoutSec = 60)
        if (code != 0) Result.failure(IllegalStateException(lastLine(out, "git worktree remove"))) else Result.success(Unit)
    }

    /** Коммиты, которых нет ни на одном удалённом репозитории, и тема последнего; null — git недоступен. */
    suspend fun unpushed(project: String): Unpushed? = withContext(Dispatchers.IO) {
        if (!available() || git(project, "rev-parse", "--verify", "-q", "HEAD") == null) return@withContext null
        val count = git(project, "rev-list", "--count", "HEAD", "--not", "--remotes")?.trim()?.toIntOrNull() ?: return@withContext null
        Unpushed(count, git(project, "log", "-1", "--format=%s")?.trim().orEmpty())
    }

    /** Неотправленные коммиты: сколько и тема последнего коммита. */
    data class Unpushed(val count: Int, val lastSubject: String)

    /**
     * Коммит истории: полный и короткий хэш, автор, время (мс), тема и тело (без темы).
     * [pushed]: есть ли он на удалённом репозитории; null — удалённых нет, отправлять некуда.
     */
    data class Commit(val hash: String, val short: String, val author: String, val time: Long, val subject: String, val body: String, val pushed: Boolean? = null)

    /** Файл коммита: путь (новый), прежний путь при переименовании, вид и строки (-1 — двоичный). */
    data class CommitFile(val path: String, val oldPath: String?, val kind: Kind, val added: Int, val deleted: Int)

    /** История текущей ветки, новые первыми: [limit] коммитов после [skip]; пусто — коммитов нет; null — git недоступен. */
    suspend fun log(project: String, skip: Int, limit: Int): List<Commit>? = withContext(Dispatchers.IO) {
        if (!available()) return@withContext null
        if (git(project, "rev-parse", "--verify", "-q", "HEAD") == null) return@withContext emptyList()
        val raw = git(project, "log", "--no-color", "-z", "--format=%H%x1f%h%x1f%an%x1f%at%x1f%B", "--skip=${skip.coerceAtLeast(0)}", "-n", "${limit.coerceIn(1, 200)}", "HEAD")
            ?: return@withContext null
        val hasRemote = git(project, "remote")?.isNotBlank() == true
        val unpushed = if (hasRemote) git(project, "rev-list", "-n", "1000", "HEAD", "--not", "--remotes").orEmpty().lines().map { it.trim() }.toSet() else emptySet()
        parseLog(raw).map { it.copy(pushed = if (hasRemote) it.hash !in unpushed else null) }
    }

    /** Файлы коммита [hash] против первого родителя (у первого коммита — против пустого дерева). */
    suspend fun commitFiles(project: String, hash: String): List<CommitFile>? = withContext(Dispatchers.IO) {
        if (!available() || !HASH.matches(hash)) return@withContext null
        val base = parentOf(project, hash) ?: return@withContext null
        val kinds = git(project, "diff-tree", "-r", "-M", "-z", "--no-commit-id", "--name-status", base, hash) ?: return@withContext null
        val stats = parseNumstat(git(project, "diff-tree", "-r", "-M", "-z", "--no-commit-id", "--numstat", base, hash).orEmpty())
        parseNameStatus(kinds).map { (path, old, kind) ->
            val st = stats[path]
            CommitFile(path, old, kind, st?.first ?: 0, st?.second ?: 0)
        }
    }

    /** Разница файла [file] в коммите [hash]. */
    suspend fun commitDiff(project: String, hash: String, file: CommitFile): List<DiffLine> = withContext(Dispatchers.IO) {
        if (!available() || !HASH.matches(hash)) return@withContext emptyList()
        val base = parentOf(project, hash) ?: return@withContext emptyList()
        val paths = listOfNotNull(file.oldPath, file.path)
        parseUnified(git(project, *(listOf("diff", "--no-ext-diff", "--no-textconv", "--no-color", "-U3", "-M", base, hash, "--") + paths).toTypedArray()).orEmpty())
    }

    /** Первый родитель коммита или пустое дерево у первого коммита; null — коммита нет. */
    private fun parentOf(project: String, hash: String): String? {
        val line = git(project, "rev-list", "--parents", "-n", "1", hash)?.trim() ?: return null
        return line.split(' ').getOrNull(1) ?: EMPTY_TREE
    }

    private fun lastLine(out: String, fallback: String) = out.lines().lastOrNull { it.isNotBlank() }?.trim() ?: fallback

    /** `git clone` в новую папку [dir] внутри проекта. */
    suspend fun clone(project: String, url: String, dir: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext Result.failure(IllegalStateException("git"))
        val projectDir = resolveProjectDir(project)
            ?: return@withContext Result.failure(IllegalArgumentException("invalid project"))
        if (!isSafeRepoDir(projectDir)) {
            return@withContext Result.failure(IllegalStateException("unsafe git config"))
        }
        val trimmedUrl = url.trim()
        val trimmedDir = dir.trim()
        if (!GitConfigGuard.isValidCloneUrl(trimmedUrl)) {
            return@withContext Result.failure(IllegalArgumentException("only https:// clone URLs without credentials are allowed"))
        }
        if (!GitConfigGuard.isValidCloneDirName(trimmedDir)) {
            return@withContext Result.failure(IllegalArgumentException("invalid target directory name"))
        }
        val out = run(
            listOf(GIT) + HARDENING + listOf(
                "-c", "protocol.file.allow=never",
                "-c", "protocol.ssh.allow=never",
                "-c", "protocol.git.allow=never",
                "-C", "/workspace/$project",
                "clone", "--depth", "50", "--", trimmedUrl, trimmedDir,
            ),
            timeoutSec = 600,
        )
        if (out.first != 0) return@withContext Result.failure(IllegalStateException(out.second.lines().lastOrNull { it.isNotBlank() } ?: "git clone"))
        // Чужой код в проекте: новые чаты — «Только чтение», пока пользователь не выберет другие права (G-50).
        ClonedProjects.add(layout, project)
        Result.success(Unit)
    }

    private fun resolveProjectDir(project: String): File? {
        if (!WorkspacePathGuard.isSafeSegment(project)) return null
        return WorkspacePathGuard.resolveInside(workspaceRoot, project)
    }

    private fun isSafeRepoDir(projectDir: File): Boolean = GitConfigGuard.isRepoSafe(projectDir, workspaceRoot)

    private fun git(project: String, vararg args: String): String? {
        val projectDir = resolveProjectDir(project) ?: return null
        if (!isSafeRepoDir(projectDir)) return null
        val (code, out) = run(listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project") + args)
        return if (code == 0) out else null
    }

    private fun run(argv: List<String>, timeoutSec: Long = 30): Pair<Int, String> =
        runWithStdin(argv, null, timeoutSec)

    private fun runWithStdin(argv: List<String>, stdinBytes: ByteArray?, timeoutSec: Long = 30): Pair<Int, String> = runCatching {
        val exec = ProotCommandBuilder.buildExec(
            layout = layout,
            argv = argv,
            workspacePath = workspaceRoot.absolutePath,
            customEnv = mapOf("GIT_CEILING_DIRECTORIES" to "/workspace"),
        )
        val process = ProcessBuilder(exec.command).apply {
            environment().putAll(exec.environment)
            redirectErrorStream(true)
        }.start()
        val captured = ByteArrayOutputStream()
        val reader = Thread({
            runCatching {
                process.inputStream.use { input ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val remaining = MAX_GIT_OUTPUT_BYTES - captured.size()
                        if (remaining > 0) captured.write(buf, 0, minOf(n, remaining))
                    }
                }
            }
        }, "dsh-git-drain").apply { isDaemon = true; start() }
        val writer = if (stdinBytes != null) {
            Thread({
                runCatching {
                    process.outputStream.use { it.write(stdinBytes); it.flush() }
                }
            }, "dsh-git-stdin").apply { isDaemon = true; start() }
        } else {
            runCatching { process.outputStream.close() }
            null
        }
        try {
            if (!process.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                writer?.join(500)
                reader.join(1_000)
                return@runCatching -1 to captured.toString(Charsets.UTF_8.name())
            }
            writer?.join(1_000)
            reader.join(2_000)
            process.exitValue() to captured.toString(Charsets.UTF_8.name())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }.getOrDefault(-1 to "")

    private fun countLines(file: File): Int = runCatching {
        if (!file.isFile || file.length() > 2_000_000) 0 else file.bufferedReader().useLines { it.count() }
    }.getOrDefault(0)

    companion object {
        private const val GIT = "/usr/bin/git"

        /**
         * Настройки поверх конфига репозитория. `safe.directory=*` нужен: в proot владелец папок —
         * uid приложения, и git иначе отказывается работать. Но тогда git доверяет `.git/config` и хукам
         * проекта, а их мог положить кто угодно (архив проекта, общая папка «Документы»). Всё, чем git
         * сам запускает программы при status/diff/checkout/clone, здесь выключено.
         */
        internal val HARDENING = listOf(
            "-c", "safe.directory=*",
            "-c", "core.fsmonitor=false",
            "-c", "core.hooksPath=/dev/null",
            "-c", "core.pager=cat",
            "-c", "core.editor=true",
            "-c", "core.sshCommand=ssh",
            "-c", "commit.gpgSign=false",
            "-c", "protocol.ext.allow=never",
        )

        /**
         * Можно ли запускать git в [dir]: проверка ближайшей `.git` вверх по дереву через JGit [Config],
         * включая `.git/config.worktree`, `.git/modules/**/config` и запрет симлинков `.git`.
         */
        internal fun repoConfigSafe(dir: File, workspaceRoot: File? = null): Boolean =
            GitConfigGuard.isRepoSafe(dir, workspaceRoot)
        private const val MAX_LINES = 2_000
        private const val MAX_GIT_OUTPUT_BYTES = 4 * 1024 * 1024

        /** Хэш коммита: только шестнадцатеричные знаки — в git не уйдёт ничего похожего на флаг. */
        private val HASH = Regex("^[0-9a-f]{7,40}$")

        /** Хэш пустого дерева git: база разницы для первого коммита. */
        private const val EMPTY_TREE = "4b825dc642cb6eb9a060e54bf8d69288fbee4904"

        /** Разбор `log -z --format=%H%x1f%h%x1f%an%x1f%at%x1f%B`: тема — первая строка сообщения, тело — остальное. */
        fun parseLog(raw: String): List<Commit> = raw.split('\u0000').mapNotNull { rec ->
            val f = rec.trimStart('\n').split('\u001f', limit = 5)
            if (f.size < 5 || f[0].isBlank()) return@mapNotNull null
            val msg = f[4].trimEnd()
            val subject = msg.substringBefore('\n').trim()
            val body = if ('\n' in msg) msg.substringAfter('\n').trim('\n', ' ') else ""
            Commit(f[0].trim(), f[1].trim(), f[2], (f[3].trim().toLongOrNull() ?: 0L) * 1000, subject, body)
        }

        /** Разбор `diff-tree --name-status -z`: (путь, прежний путь, вид); у R/C следом идут старый и новый путь. */
        fun parseNameStatus(raw: String): List<Triple<String, String?, Kind>> {
            val parts = raw.split('\u0000')
            val out = mutableListOf<Triple<String, String?, Kind>>()
            var i = 0
            while (i < parts.size) {
                val st = parts[i]
                if (st.isEmpty() || i + 1 >= parts.size) { i++; continue }
                when (st[0]) {
                    'R', 'C' -> {
                        if (i + 2 >= parts.size) break
                        out += Triple(parts[i + 2], parts[i + 1], if (st[0] == 'R') Kind.RENAMED else Kind.ADDED)
                        i += 3
                    }
                    else -> {
                        val kind = when (st[0]) { 'A' -> Kind.ADDED; 'D' -> Kind.DELETED; else -> Kind.MODIFIED }
                        out += Triple(parts[i + 1], null, kind)
                        i += 2
                    }
                }
            }
            return out
        }

        /** Полный разбор `status --porcelain=v1 -z`, включая `oldPath` для `R`/`C` и intent-to-add (` A`). */
        internal fun parsePorcelainEntries(raw: String): List<PorcelainEntry> {
            val parts = raw.split('\u0000')
            val out = mutableListOf<PorcelainEntry>()
            var i = 0
            while (i < parts.size) {
                val entry = parts[i]
                if (entry.length < 4) { i++; continue }
                val x = entry[0]
                val y = entry[1]
                val path = entry.substring(3)
                val oldPath = if ((x == 'R' || x == 'C') && i + 1 < parts.size) parts[i + 1] else null
                val kind = when {
                    x == 'R' -> Kind.RENAMED
                    x == '?' || x == 'A' || y == 'A' || x == 'C' -> Kind.ADDED
                    x == 'D' || y == 'D' -> Kind.DELETED
                    else -> Kind.MODIFIED
                }
                out += PorcelainEntry(path = path, oldPath = oldPath, x = x, y = y, kind = kind)
                // У переименования/копирования следом идёт старый путь.
                i += if (x == 'R' || x == 'C') 2 else 1
            }
            return out
        }

        /** Спланировать безопасный откат изменения (`R`, `C`, `intent-to-add`, `A`, `M`, `D`). */
        internal fun planRevert(
            change: Change,
            live: PorcelainEntry?,
            hasHead: Boolean,
            pathInHead: Boolean,
        ): RevertPlan {
            val isRename = live?.x == 'R' || change.kind == Kind.RENAMED
            if (isRename) {
                val oldPath = live?.oldPath?.takeIf { it.isNotBlank() } ?: change.oldPath?.takeIf { it.isNotBlank() }
                if (!hasHead || oldPath == null) {
                    return RevertPlan(RevertStrategy.FAIL, change.path)
                }
                return RevertPlan(
                    strategy = RevertStrategy.RENAME_RESTORE_OLD,
                    targetPath = change.path,
                    oldPath = oldPath,
                    restoreTargetFromHead = pathInHead,
                )
            }
            val isCopied = live?.x == 'C'
            val isIntentToAdd = live != null && live.x == ' ' && live.y == 'A'
            val isAdded = live?.x == '?' || live?.x == 'A' || change.kind == Kind.ADDED
            if (isCopied || isIntentToAdd || isAdded) {
                return RevertPlan(
                    strategy = RevertStrategy.UNSTAGE_AND_DELETE_OR_RESTORE,
                    targetPath = change.path,
                    restoreTargetFromHead = pathInHead,
                )
            }
            if (!hasHead) {
                return RevertPlan(RevertStrategy.FAIL, change.path)
            }
            return RevertPlan(
                strategy = RevertStrategy.RESTORE_FROM_HEAD,
                targetPath = change.path,
                restoreTargetFromHead = true,
            )
        }

        /** Разбор `status --porcelain=v1 -z`: путь и вид изменения. */
        fun parsePorcelain(raw: String): List<Pair<String, Kind>> =
            parsePorcelainEntries(raw).map { it.path to it.kind }

        /** Разбор `diff --numstat -z`: путь → (добавлено, удалено); двоичные — (-1, -1). */
        fun parseNumstat(raw: String): Map<String, Pair<Int, Int>> {
            val parts = raw.split('\u0000')
            val out = mutableMapOf<String, Pair<Int, Int>>()
            var i = 0
            while (i < parts.size) {
                val cols = parts[i].split('\t')
                if (cols.size < 3) { i++; continue }
                val added = cols[0].toIntOrNull() ?: -1
                val deleted = cols[1].toIntOrNull() ?: -1
                if (cols[2].isEmpty() && i + 2 < parts.size) {
                    // Переименование: «a\td\t\0старый\0новый\0».
                    out[parts[i + 2]] = added to deleted
                    i += 3
                } else {
                    out[cols[2]] = added to deleted
                    i++
                }
            }
            return out
        }

        /** Выделить пути, которые имеют изменения в индексе (первый символ porcelain X != ' ' и X != '?'). */
        fun parseStagedPaths(raw: String): Set<String> {
            val parts = raw.split('\u0000')
            val out = LinkedHashSet<String>()
            var i = 0
            while (i < parts.size) {
                val entry = parts[i]
                if (entry.length < 4) { i++; continue }
                val x = entry[0]
                val path = entry.substring(3)
                if (x != ' ' && x != '?' && x != '!') out += path
                i += if (x == 'R' || x == 'C') 2 else 1
            }
            return out
        }

        /** Разбор `git worktree list --porcelain` в список [WorktreeInfo]. */
        fun parseWorktreePorcelain(raw: String): List<WorktreeInfo> {
            val blocks = raw.replace("\r\n", "\n").split("\n\n").filter { it.isNotBlank() }
            val result = mutableListOf<WorktreeInfo>()
            blocks.forEachIndexed { idx, block ->
                var path = ""
                var head = ""
                var branch = ""
                var bare = false
                var detached = false
                for (line in block.lines()) {
                    when {
                        line.startsWith("worktree ") -> path = line.removePrefix("worktree ").trim()
                        line.startsWith("HEAD ") -> head = line.removePrefix("HEAD ").trim()
                        line.startsWith("branch ") -> branch = line.removePrefix("branch ").trim().removePrefix("refs/heads/")
                        line == "bare" -> bare = true
                        line == "detached" -> detached = true
                    }
                }
                if (path.isNotEmpty()) {
                    result += WorktreeInfo(
                        path = path,
                        branch = branch.ifEmpty { if (detached) head.take(7) else "" },
                        head = head,
                        bare = bare,
                        detached = detached,
                        main = idx == 0,
                    )
                }
            }
            return result
        }

        /** Собрать валидный unified-патч одного ханка для `git apply --cached --unidiff-zero -`. */
        fun buildHunkPatch(path: String, hunk: List<DiffLine>): String {
            val header = hunk.firstOrNull() as? DiffLine.Hunk ?: return ""
            return buildString {
                append("--- a/").append(path).append('\n')
                append("+++ b/").append(path).append('\n')
                append(header.text).append('\n')
                for (row in hunk.drop(1)) {
                    when (row) {
                        is DiffLine.Line -> append(row.sign).append(row.text).append('\n')
                        is DiffLine.NoNewline -> append("\\ No newline at end of file\n")
                        is DiffLine.Hunk -> Unit
                    }
                }
            }
        }

        /** Разбор единого диффа в строки с номерами и маркерами отсутствия финального перевода строки. */
        fun parseUnified(raw: String): List<DiffLine> {
            val out = mutableListOf<DiffLine>()
            var old = 0
            var new = 0
            var inHunk = false
            var lastSign = ' '
            val header = Regex("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*")
            for (line in raw.lines()) {
                val m = header.matchEntire(line)
                when {
                    m != null -> {
                        old = m.groupValues[1].toInt()
                        new = m.groupValues[2].toInt()
                        inHunk = true
                        lastSign = ' '
                        out += DiffLine.Hunk(line)
                    }
                    !inHunk -> Unit
                    line.startsWith("+") -> { lastSign = '+'; out += DiffLine.Line('+', new++, line.substring(1)) }
                    line.startsWith("-") -> { lastSign = '-'; out += DiffLine.Line('-', old++, line.substring(1)) }
                    line.startsWith(" ") -> { lastSign = ' '; out += DiffLine.Line(' ', new, line.substring(1)); old++; new++ }
                    line.startsWith("\\") -> out += DiffLine.NoNewline(lastSign)
                }
            }
            return out.take(MAX_LINES)
        }
    }
}
