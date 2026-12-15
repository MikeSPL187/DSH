package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Git рабочей папки для экрана «Файлы»: тот же `git` из Linux, которым пользуется агент.
 * Отделяет `stderr` от `stdout` и отслеживает усечение вывода > 4 MiB (DSH-032).
 */
class WorkspaceGit(private val layout: RuntimeLayout, private val workspaceRoot: File) {

    data class Change(
        val path: String,
        val kind: Kind,
        val added: Int,
        val deleted: Int,
        val binary: Boolean = false,
        val staged: Boolean = false,
        val oldPath: String? = null,
        val conflicted: Boolean = false,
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

    data class Status(val branch: String, val changes: List<Change>)

    /** Типизированный итог `status` без маскировки ошибок под «Нет изменений» (DSH-164). */
    sealed interface StatusResult {
        data class Ready(val status: Status) : StatusResult
        object NotARepo : StatusResult
        object Unavailable : StatusResult
        object UnsafeConfig : StatusResult
    }

    /** Область сравнения диффа для корректного `stageHunk`/`unstageHunk` (DSH-031). */
    enum class DiffScope { HEAD_TO_WORKTREE, INDEX_TO_WORKTREE, HEAD_TO_INDEX }

    data class WorktreeInfo(
        val path: String,
        val branch: String,
        val head: String,
        val bare: Boolean = false,
        val detached: Boolean = false,
        val main: Boolean = false,
        val dirtyCount: Int = -1,
    )

    data class BranchList(
        val current: String,
        val branches: List<String>,
        val remoteBranches: List<String> = emptyList(),
    )

    sealed interface DiffLine {
        data class Hunk(val text: String) : DiffLine
        data class Line(val sign: Char, val number: Int, val text: String) : DiffLine
        data class NoNewline(val side: Char) : DiffLine
    }

    internal data class ExecResult(
        val code: Int,
        val stdout: String,
        val stderr: String,
        val truncated: Boolean,
    )

    fun available(): Boolean = layout.prootBinary.isFile && File(layout.rootfsDir, "usr/bin/git").exists()

    /** Типизированный статус Git с различением `Unavailable`, `UnsafeConfig`, `NotARepo` и `Ready` (DSH-164, OPT-11). */
    suspend fun statusDetailed(project: String): StatusResult = withContext(Dispatchers.IO) {
        if (!available()) return@withContext StatusResult.Unavailable
        val projectDir = resolveProjectDir(project) ?: return@withContext StatusResult.Unavailable
        if (!isSafeRepoDir(projectDir)) return@withContext StatusResult.UnsafeConfig
        val exec = runGitExec(project, listOf("status", "--porcelain=v2", "--branch", "-z", "-uall"))
        if (exec.truncated) return@withContext StatusResult.Unavailable
        if (exec.code != 0) {
            return@withContext if (exec.stderr.contains("not a git repository", ignoreCase = true)) {
                StatusResult.NotARepo
            } else {
                StatusResult.Unavailable
            }
        }
        val parsed = WorkspaceGitParsers.parsePorcelainV2Status(exec.stdout)
        val numstat = if (parsed.hasHead && parsed.hasTrackedChanges) {
            parseNumstat(git(project, "diff", "--no-ext-diff", "--no-textconv", "--numstat", "-z", "HEAD").orEmpty())
        } else {
            emptyMap()
        }
        val changes = parsed.entries.map { entry ->
            val path = entry.path
            val kind = entry.kind
            val stat = numstat[path]
            val isStaged = path in parsed.stagedPaths
            val isConflicted = path in parsed.conflictedPaths
            when {
                stat != null -> Change(path, kind, stat.first, stat.second, binary = stat.first < 0, staged = isStaged, oldPath = entry.oldPath, conflicted = isConflicted)
                kind == Kind.ADDED -> {
                    val file = WorkspacePathGuard.resolveInside(projectDir, path)
                    if (file != null && WorkspaceGitParsers.isBinaryFile(file)) {
                        Change(path, kind, -1, -1, binary = true, staged = isStaged, oldPath = entry.oldPath, conflicted = isConflicted)
                    } else {
                        Change(path, kind, file?.let(::countLines) ?: 0, 0, staged = isStaged, oldPath = entry.oldPath, conflicted = isConflicted)
                    }
                }
                else -> Change(path, kind, 0, 0, staged = isStaged, oldPath = entry.oldPath, conflicted = isConflicted)
            }
        }
        StatusResult.Ready(Status(parsed.branch, changes))
    }

    suspend fun status(project: String): Status? = (statusDetailed(project) as? StatusResult.Ready)?.status

    /**
     * Дифф файла [path] в области [scope] (`HEAD_TO_WORKTREE`, `INDEX_TO_WORKTREE`, `HEAD_TO_INDEX`) (DSH-031).
     * Поддерживает проиндексированные удаления (`git rm`, DSH-028) и потоковое чтение новых файлов с лимитом байт (DSH-029).
     */
    suspend fun diff(project: String, path: String, scope: DiffScope = DiffScope.HEAD_TO_WORKTREE): List<DiffLine> = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext emptyList()
        if (!isSafeRepoDir(projectDir)) return@withContext emptyList()
        val meta = WorkspaceGitJGit.diffMetadata(projectDir, workspaceRoot, path)
        val hasHead = meta?.hasHead ?: (git(project, "rev-parse", "--verify", "-q", "HEAD") != null)
        val inIndex = meta?.inIndex ?: (git(project, "ls-files", "--error-unmatch", "--", path) != null)
        val inHead = meta?.inHead ?: (hasHead && git(project, "cat-file", "-e", "HEAD:$path") != null)
        when (scope) {
            DiffScope.HEAD_TO_INDEX -> {
                if (!hasHead && !inIndex) return@withContext emptyList()
                val args = if (hasHead) {
                    arrayOf("diff", "--no-ext-diff", "--no-textconv", "--no-color", "-U3", "--cached", "HEAD", "--", path)
                } else {
                    arrayOf("diff", "--no-ext-diff", "--no-textconv", "--no-color", "-U3", "--cached", "--", path)
                }
                parseUnified(git(project, *args).orEmpty())
            }
            DiffScope.INDEX_TO_WORKTREE -> {
                if (!inIndex) {
                    if (inHead) return@withContext emptyList()
                    val file = WorkspacePathGuard.resolveInside(projectDir, path) ?: return@withContext emptyList()
                    return@withContext WorkspaceGitParsers.readUntrackedFileDiff(file)
                }
                parseUnified(git(project, "diff", "--no-ext-diff", "--no-textconv", "--no-color", "-U3", "--", path).orEmpty())
            }
            DiffScope.HEAD_TO_WORKTREE -> {
                val tracked = hasHead && (inIndex || inHead)
                if (!tracked) {
                    val file = WorkspacePathGuard.resolveInside(projectDir, path) ?: return@withContext emptyList()
                    return@withContext WorkspaceGitParsers.readUntrackedFileDiff(file)
                }
                parseUnified(git(project, "diff", "--no-ext-diff", "--no-textconv", "--no-color", "-U3", "HEAD", "--", path).orEmpty())
            }
        }
    }

    /**
     * Отменить изменение файла; проверяет успех снятия с индекса перед удалением рабочей копии (DSH-026).
     */
    suspend fun revert(project: String, change: Change): Boolean = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext false
        val target = WorkspacePathGuard.resolveInside(projectDir, change.path, allowRoot = false) ?: return@withContext false
        val hasHead = git(project, "rev-parse", "--verify", "-q", "HEAD") != null
        val porcelain = git(project, "status", "--porcelain=v1", "-z", "-uall") ?: return@withContext false
        val live = parsePorcelainEntries(porcelain).firstOrNull { it.path == change.path }
        val pathInHead = hasHead && git(project, "cat-file", "-e", "HEAD:${change.path}") != null
        val plan = planRevert(change, live, hasHead, pathInHead)

        when (plan.strategy) {
            RevertStrategy.FAIL -> false
            RevertStrategy.RENAME_RESTORE_OLD -> {
                val oldPath = plan.oldPath ?: return@withContext false
                if (WorkspacePathGuard.resolveInside(projectDir, oldPath, allowRoot = false) == null) return@withContext false
                if (git(project, "reset", "HEAD", "--", oldPath, plan.targetPath) == null) return@withContext false
                if (git(project, "checkout", "HEAD", "--", oldPath) == null) return@withContext false
                if (plan.restoreTargetFromHead) {
                    git(project, "checkout", "HEAD", "--", plan.targetPath) != null
                } else {
                    !target.exists() || SafeFiles.deleteTree(target)
                }
            }
            RevertStrategy.UNSTAGE_AND_DELETE_OR_RESTORE -> {
                val isUntracked = live?.x == '?' && live.y == '?'
                if (!isUntracked) {
                    val unstaged = if (hasHead) {
                        if (plan.restoreTargetFromHead) {
                            // Не используем rm --cached для файла из HEAD: иначе при ошибке reset HEAD поставим в индекс удаление (DSH-026).
                            git(project, "reset", "HEAD", "--", plan.targetPath) != null
                        } else {
                            git(project, "reset", "HEAD", "--", plan.targetPath) != null ||
                                git(project, "rm", "-f", "-q", "--cached", "--ignore-unmatch", "--", plan.targetPath) != null
                        }
                    } else {
                        // В unborn repo с модификацией рабочей копии (`AM`) `git rm --cached` требует `-f` (DSH-026).
                        git(project, "rm", "-f", "-q", "--cached", "--ignore-unmatch", "--", plan.targetPath) != null
                    }
                    // При отказе Git не удаляем рабочую копию файла (DSH-026).
                    if (!unstaged) return@withContext false
                }
                if (plan.restoreTargetFromHead) {
                    git(project, "checkout", "HEAD", "--", plan.targetPath) != null
                } else {
                    !target.exists() || SafeFiles.deleteTree(target)
                }
            }
            RevertStrategy.RESTORE_FROM_HEAD -> {
                if (git(project, "reset", "HEAD", "--", plan.targetPath) == null) return@withContext false
                git(project, "checkout", "HEAD", "--", plan.targetPath) != null
            }
        }
    }

    suspend fun identity(project: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        val name = git(project, "config", "user.name")?.trim().orEmpty()
        val email = git(project, "config", "user.email")?.trim().orEmpty()
        if (name.isEmpty() || email.isEmpty()) null else name to email
    }

    /**
     * Запомнить автора: обновляет `--global`, а при наличии локального переопределения в `.git/config`
     * также синхронизирует `--local`, чтобы фактический автор коммита совпадал с формой (DSH-035).
     */
    suspend fun setIdentity(project: String, name: String, email: String): Boolean = withContext(Dispatchers.IO) {
        val globalOk = git(project, "config", "--global", "user.name", name) != null &&
            git(project, "config", "--global", "user.email", email) != null
        if (!globalOk) return@withContext false
        val hasLocalName = git(project, "config", "--local", "--get", "user.name") != null
        val hasLocalEmail = git(project, "config", "--local", "--get", "user.email") != null
        if (hasLocalName && git(project, "config", "--local", "user.name", name) == null) return@withContext false
        if (hasLocalEmail && git(project, "config", "--local", "user.email", email) == null) return@withContext false
        true
    }

    suspend fun stage(project: String, path: String): Boolean = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext false
        if (WorkspacePathGuard.resolveInside(projectDir, path, allowRoot = false) == null) return@withContext false
        git(project, "add", "--", path) != null
    }

    /** Убрать файл из индекса; для переименования (`R`) снимает с индекса и [oldPath], и [path] (DSH-027). */
    suspend fun unstage(project: String, path: String, oldPath: String? = null): Boolean = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext false
        if (WorkspacePathGuard.resolveInside(projectDir, path, allowRoot = false) == null) return@withContext false
        val safeOld = oldPath?.takeIf { it.isNotBlank() && it != path }
        if (safeOld != null && WorkspacePathGuard.resolveInside(projectDir, safeOld, allowRoot = false) == null) {
            return@withContext false
        }
        val paths = if (safeOld != null) listOf(safeOld, path) else listOf(path)
        val hasHead = git(project, "rev-parse", "--verify", "-q", "HEAD") != null
        if (hasHead) {
            git(project, *(listOf("reset", "HEAD", "--") + paths).toTypedArray()) != null
        } else {
            git(project, *(listOf("rm", "-f", "--cached", "-q", "--ignore-unmatch", "--") + paths).toTypedArray()) != null
        }
    }

    suspend fun stageHunk(project: String, patchText: String): Boolean = applyHunkToIndex(project, patchText, reverse = false)

    /** Снять отдельный ханк из индекса (`git apply --cached --reverse --unidiff-zero -`) (DSH-031). */
    suspend fun unstageHunk(project: String, patchText: String): Boolean = applyHunkToIndex(project, patchText, reverse = true)

    private suspend fun applyHunkToIndex(project: String, patchText: String, reverse: Boolean): Boolean = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext false
        if (!available() || !isSafeRepoDir(projectDir) || patchText.isBlank()) return@withContext false
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        val applyArgs = if (reverse) listOf("apply", "--cached", "--reverse", "--unidiff-zero", "-")
        else listOf("apply", "--cached", "--unidiff-zero", "-")
        val res = runWithStdin(base + applyArgs, patchText.toByteArray(Charsets.UTF_8))
        res.code == 0 && !res.truncated
    }

    suspend fun commit(project: String, message: String, stagedOnly: Boolean = false): Result<String> = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext Result.failure(IllegalStateException("git"))
        if (!available() || !isSafeRepoDir(projectDir)) return@withContext Result.failure(IllegalStateException("git"))
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        if (!stagedOnly) {
            val add = run(base + listOf("add", "-A"))
            if (add.code != 0) return@withContext Result.failure(IllegalStateException(lastLine(add.stderr.ifBlank { add.stdout }, "git add")))
        }
        val done = run(base + listOf("commit", "--no-verify", "-m", message), timeoutSec = 60)
        if (done.code != 0) return@withContext Result.failure(IllegalStateException(lastLine(done.stderr.ifBlank { done.stdout }, "git commit")))
        Result.success(git(project, "rev-parse", "--short", "HEAD")?.trim().orEmpty())
    }

    suspend fun branches(project: String): BranchList? = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext null
        if (!isSafeRepoDir(projectDir)) return@withContext null
        WorkspaceGitJGit.branches(projectDir, workspaceRoot)?.let { return@withContext it }
        if (!available()) return@withContext null
        val current = git(project, "symbolic-ref", "--short", "HEAD")?.trim().orEmpty()
        val raw = git(project, "branch", "--format=%(refname:short)") ?: return@withContext null
        val list = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val remotesRaw = git(project, "branch", "-r", "--format=%(refname:short)").orEmpty()
        BranchList(current = current, branches = list, remoteBranches = WorkspaceGitParsers.parseRemoteBranches(remotesRaw))
    }

    suspend fun checkout(project: String, branch: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext Result.failure(IllegalStateException("git"))
        if (!GitHubPush.validBranch(branch)) return@withContext Result.failure(IllegalArgumentException("bad branch name"))
        val projectDir = resolveProjectDir(project) ?: return@withContext Result.failure(IllegalArgumentException("invalid project"))
        if (!isSafeRepoDir(projectDir)) return@withContext Result.failure(IllegalStateException("unsafe git config"))
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        val isRemoteTrack = '/' in branch && branches(project)?.let { branch !in it.branches && branch in it.remoteBranches } == true
        val switchArgs = if (isRemoteTrack) listOf("switch", "--track", branch) else listOf("switch", branch)
        val res = run(base + switchArgs)
        if (res.code != 0) Result.failure(IllegalStateException(lastLine(res.stderr.ifBlank { res.stdout }, "git switch"))) else Result.success(Unit)
    }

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
        val res = run(base + cmd)
        if (res.code != 0) Result.failure(IllegalStateException(lastLine(res.stderr.ifBlank { res.stdout }, "git checkout -b"))) else Result.success(Unit)
    }

    private fun listWorktreesBasic(project: String): List<WorktreeInfo> {
        if (!available()) return emptyList()
        val raw = git(project, "worktree", "list", "--porcelain") ?: return emptyList()
        return parseWorktreePorcelain(raw)
    }

    suspend fun listWorktrees(project: String): List<WorktreeInfo> = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext emptyList()
        val items = listWorktreesBasic(project)
        if (items.size > 8) return@withContext items
        val prefix = "/workspace/$project/"
        items.map { wt ->
            if (wt.main || !wt.path.startsWith(prefix)) return@map wt
            val rel = wt.path.removePrefix(prefix)
            val wtFile = WorkspacePathGuard.resolveInside(projectDir, rel, allowRoot = false) ?: return@map wt
            if (!wtFile.isDirectory || !GitConfigGuard.isDirectRepoSafe(wtFile, workspaceRoot)) return@map wt
            val res = run(listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", wt.path, "status", "--porcelain=v1"), timeoutSec = 5)
            val dirty = if (res.code == 0 && !res.truncated) res.stdout.lineSequence().count { it.isNotBlank() } else -1
            wt.copy(dirtyCount = dirty)
        }
    }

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
        val addRes = run(
            base + listOf(
                "-c", "filter.lfs.clean=", "-c", "filter.lfs.smudge=", "-c", "filter.lfs.process=", "-c", "filter.lfs.required=false",
                "worktree", "add", "--no-checkout", "-b", name, targetPath, from,
            ),
            timeoutSec = 60,
        )
        if (addRes.code != 0) return@withContext Result.failure(IllegalStateException(lastLine(addRes.stderr.ifBlank { addRes.stdout }, "git worktree add")))
        val wtBase = listOf(GIT) + HARDENING + listOf(
            "-c", "core.quotepath=off",
            "-c", "filter.lfs.clean=", "-c", "filter.lfs.smudge=", "-c", "filter.lfs.process=", "-c", "filter.lfs.required=false",
            "-C", targetPath,
        )
        val coRes = run(wtBase + listOf("checkout", "--", "."), timeoutSec = 60)
        if (coRes.code != 0) {
            run(base + listOf("worktree", "remove", "--force", "--", targetPath), timeoutSec = 30)
            return@withContext Result.failure(IllegalStateException(lastLine(coRes.stderr.ifBlank { coRes.stdout }, "git worktree checkout")))
        }
        val created = listWorktreesBasic(project).firstOrNull { it.path == targetPath || it.branch == name }
            ?: WorktreeInfo(path = targetPath, branch = name, head = git(project, "rev-parse", "HEAD")?.trim().orEmpty())
        Result.success(created)
    }

    suspend fun removeWorktree(project: String, path: String, force: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext Result.failure(IllegalStateException("git"))
        val projectDir = resolveProjectDir(project) ?: return@withContext Result.failure(IllegalArgumentException("invalid project"))
        if (!isSafeRepoDir(projectDir)) return@withContext Result.failure(IllegalStateException("unsafe git config"))
        if (!isRemovableWorktreePath(project, projectDir, path)) {
            return@withContext Result.failure(IllegalArgumentException("worktree path outside project"))
        }
        val existing = listWorktreesBasic(project)
        val match = existing.firstOrNull { it.path == path }
            ?: return@withContext Result.failure(IllegalArgumentException("worktree not found"))
        if (match.main) return@withContext Result.failure(IllegalArgumentException("cannot remove main worktree"))
        val base = listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project")
        val cmd = if (force) listOf("worktree", "remove", "--force", "--", path) else listOf("worktree", "remove", "--", path)
        val res = run(base + cmd, timeoutSec = 60)
        if (res.code != 0) Result.failure(IllegalStateException(lastLine(res.stderr.ifBlank { res.stdout }, "git worktree remove"))) else Result.success(Unit)
    }

    /**
     * Сформировать rev-list аргументы относительно целевой ветки `origin/<branch>` (а не всех `--remotes`),
     * чтобы коммиты на стороннем remote `other` не скрывали отправку в `origin` (DSH-165).
     */
    private fun originComparisonArgs(project: String): List<String>? {
        val remotes = git(project, "remote")?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if ("origin" !in remotes) return null
        val branch = git(project, "symbolic-ref", "--short", "HEAD")?.trim().orEmpty()
        return if (branch.isNotEmpty() && git(project, "rev-parse", "--verify", "-q", "refs/remotes/origin/$branch") != null) {
            listOf("HEAD", "--not", "refs/remotes/origin/$branch")
        } else {
            listOf("HEAD", "--not", "--remotes=origin")
        }
    }

    /** Неотправленные в `origin/<branch>` коммиты и тема последнего (DSH-165, OPT-11). */
    suspend fun unpushed(project: String): Unpushed? = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir(project) ?: return@withContext null
        if (!isSafeRepoDir(projectDir)) return@withContext null
        when (val fast = WorkspaceGitJGit.unpushed(projectDir, workspaceRoot)) {
            is WorkspaceGitJGit.UnpushedLookup.Ready -> return@withContext fast.value
            WorkspaceGitJGit.UnpushedLookup.NoHead -> return@withContext null
            WorkspaceGitJGit.UnpushedLookup.Fallback -> Unit
        }
        if (!available() || git(project, "rev-parse", "--verify", "-q", "HEAD") == null) return@withContext null
        val revArgs = originComparisonArgs(project) ?: listOf("HEAD")
        val count = git(project, *(listOf("rev-list", "--count") + revArgs).toTypedArray())?.trim()?.toIntOrNull()
            ?: return@withContext null
        Unpushed(count, git(project, "log", "-1", "--format=%s")?.trim().orEmpty())
    }

    data class Unpushed(val count: Int, val lastSubject: String)

    data class Commit(val hash: String, val short: String, val author: String, val time: Long, val subject: String, val body: String, val pushed: Boolean? = null)

    data class CommitFile(val path: String, val oldPath: String?, val kind: Kind, val added: Int, val deleted: Int)

    /**
     * История текущей ветки: флаг `pushed` вычисляется относительно `origin/<branch>` без лимита `-n 1000`
     * и без ложного `pushed = true` при ошибке `rev-list` (DSH-034, DSH-165).
     */
    suspend fun log(project: String, skip: Int, limit: Int): List<Commit>? = withContext(Dispatchers.IO) {
        if (!available()) return@withContext null
        if (git(project, "rev-parse", "--verify", "-q", "HEAD") == null) return@withContext emptyList()
        val raw = git(project, "log", "--no-color", "-z", "--format=%H%x1f%h%x1f%an%x1f%at%x1f%B", "--skip=${skip.coerceAtLeast(0)}", "-n", "${limit.coerceIn(1, 200)}", "HEAD")
            ?: return@withContext null
        val revArgs = originComparisonArgs(project)
        val unpushedHashes: Set<String>? = if (revArgs != null) {
            val exec = runGitExec(project, listOf("rev-list") + revArgs)
            if (exec.code == 0 && !exec.truncated) {
                exec.stdout.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            } else null
        } else null
        parseLog(raw).map { commit ->
            commit.copy(pushed = unpushedHashes?.let { commit.hash !in it })
        }
    }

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

    suspend fun commitDiff(project: String, hash: String, file: CommitFile): List<DiffLine> = withContext(Dispatchers.IO) {
        if (!available() || !HASH.matches(hash)) return@withContext emptyList()
        val base = parentOf(project, hash) ?: return@withContext emptyList()
        val paths = listOfNotNull(file.oldPath, file.path)
        parseUnified(git(project, *(listOf("diff", "--no-ext-diff", "--no-textconv", "--no-color", "-U3", "-M", base, hash, "--") + paths).toTypedArray()).orEmpty())
    }

    private fun parentOf(project: String, hash: String): String? {
        val line = git(project, "rev-list", "--parents", "-n", "1", hash)?.trim() ?: return null
        return line.split(' ').getOrNull(1) ?: EMPTY_TREE
    }

    private fun lastLine(out: String, fallback: String) = out.lines().lastOrNull { it.isNotBlank() }?.trim() ?: fallback

    suspend fun clone(project: String, url: String, dir: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext Result.failure(IllegalStateException("git"))
        val projectDir = resolveProjectDir(project)
            ?: return@withContext Result.failure(IllegalArgumentException("invalid project"))
        if (!isSafeRepoDir(projectDir)) return@withContext Result.failure(IllegalStateException("unsafe git config"))
        val trimmedUrl = url.trim()
        val trimmedDir = dir.trim()
        if (!GitConfigGuard.isValidCloneUrl(trimmedUrl)) {
            return@withContext Result.failure(IllegalArgumentException("only https:// clone URLs without credentials are allowed"))
        }
        if (!GitConfigGuard.isValidCloneDirName(trimmedDir)) {
            return@withContext Result.failure(IllegalArgumentException("invalid target directory name"))
        }
        val res = run(
            listOf(GIT) + HARDENING + listOf(
                "-c", "protocol.file.allow=never",
                "-c", "protocol.ssh.allow=never",
                "-c", "protocol.git.allow=never",
                "-C", "/workspace/$project",
                "clone", "--depth", "50", "--", trimmedUrl, trimmedDir,
            ),
            timeoutSec = 600,
        )
        if (res.code != 0) return@withContext Result.failure(IllegalStateException(lastLine(res.stderr.ifBlank { res.stdout }, "git clone")))
        ClonedProjects.add(layout, project)
        Result.success(Unit)
    }

    private fun resolveProjectDir(project: String): File? {
        if (!WorkspacePathGuard.isSafeSegment(project)) return null
        return WorkspacePathGuard.resolveInside(workspaceRoot, project)
    }

    private fun isSafeRepoDir(projectDir: File): Boolean = GitConfigGuard.isRepoSafe(projectDir, workspaceRoot)

    private fun runGitExec(project: String, args: List<String>, timeoutSec: Long = 30): ExecResult {
        val projectDir = resolveProjectDir(project) ?: return ExecResult(-1, "", "invalid project", false)
        if (!isSafeRepoDir(projectDir)) return ExecResult(-1, "", "unsafe git config", false)
        return run(listOf(GIT) + HARDENING + listOf("-c", "core.quotepath=off", "-C", "/workspace/$project") + args, timeoutSec)
    }

    private fun git(project: String, vararg args: String): String? {
        val res = runGitExec(project, args.toList())
        // Обрезанный вывод > MAX_GIT_OUTPUT_BYTES никогда не возвращается как полный (DSH-032).
        return if (res.code == 0 && !res.truncated) res.stdout else null
    }

    private fun run(argv: List<String>, timeoutSec: Long = 30): ExecResult =
        runWithStdin(argv, null, timeoutSec)

    /** Отделяет `stderr` от `stdout` и фиксирует `truncated` при превышении [MAX_GIT_OUTPUT_BYTES] (DSH-032). */
    private fun runWithStdin(argv: List<String>, stdinBytes: ByteArray?, timeoutSec: Long = 30): ExecResult = runCatching {
        val exec = ProotCommandBuilder.buildExec(
            layout = layout,
            argv = argv,
            workspacePath = workspaceRoot.absolutePath,
            customEnv = mapOf("GIT_CEILING_DIRECTORIES" to "/workspace"),
        )
        val process = ProcessBuilder(exec.command).apply {
            environment().putAll(exec.environment)
            redirectErrorStream(false)
        }.start()
        val stdoutBuf = ByteArrayOutputStream()
        val stderrBuf = ByteArrayOutputStream()
        val truncated = AtomicBoolean(false)
        val stdoutReader = Thread({
            runCatching {
                process.inputStream.use { input ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val remaining = MAX_GIT_OUTPUT_BYTES - stdoutBuf.size()
                        if (remaining > 0) {
                            val take = minOf(n, remaining)
                            stdoutBuf.write(buf, 0, take)
                            if (take < n) truncated.set(true)
                        } else {
                            truncated.set(true)
                        }
                    }
                }
            }
        }, "dsh-git-stdout").apply { isDaemon = true; start() }
        val stderrReader = Thread({
            runCatching {
                process.errorStream.use { input ->
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val remaining = MAX_GIT_STDERR_BYTES - stderrBuf.size()
                        if (remaining > 0) stderrBuf.write(buf, 0, minOf(n, remaining))
                    }
                }
            }
        }, "dsh-git-stderr").apply { isDaemon = true; start() }
        val writer = if (stdinBytes != null) {
            Thread({
                runCatching { process.outputStream.use { it.write(stdinBytes); it.flush() } }
            }, "dsh-git-stdin").apply { isDaemon = true; start() }
        } else {
            runCatching { process.outputStream.close() }
            null
        }
        try {
            if (!process.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                writer?.join(500)
                stdoutReader.join(1_000)
                stderrReader.join(500)
                return@runCatching ExecResult(-1, stdoutBuf.toString(Charsets.UTF_8.name()), stderrBuf.toString(Charsets.UTF_8.name()), truncated.get())
            }
            writer?.join(1_000)
            stdoutReader.join(2_000)
            stderrReader.join(1_000)
            ExecResult(process.exitValue(), stdoutBuf.toString(Charsets.UTF_8.name()), stderrBuf.toString(Charsets.UTF_8.name()), truncated.get())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }.getOrDefault(ExecResult(-1, "", "", false))

    private fun countLines(file: File): Int = WorkspaceGitParsers.countTextLines(file)

    companion object {
        private const val GIT = "/usr/bin/git"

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

        internal fun repoConfigSafe(dir: File, workspaceRoot: File? = null): Boolean =
            GitConfigGuard.isRepoSafe(dir, workspaceRoot)

        internal fun isRemovableWorktreePath(project: String, projectDir: File, path: String): Boolean {
            val prefix = "/workspace/$project/"
            if (!path.startsWith(prefix)) return false
            val rel = path.removePrefix(prefix)
            return WorkspacePathGuard.resolveInside(projectDir, rel, allowRoot = false) != null
        }

        private const val MAX_GIT_OUTPUT_BYTES = 4 * 1024 * 1024
        private const val MAX_GIT_STDERR_BYTES = 256 * 1024
        private val HASH = Regex("^[0-9a-f]{7,40}$")
        private const val EMPTY_TREE = "4b825dc642cb6eb9a060e54bf8d69288fbee4904"

        fun parseLog(raw: String): List<Commit> = WorkspaceGitParsers.parseLog(raw)
        fun parseNameStatus(raw: String): List<Triple<String, String?, Kind>> = WorkspaceGitParsers.parseNameStatus(raw)
        internal fun parsePorcelainEntries(raw: String): List<PorcelainEntry> = WorkspaceGitParsers.parsePorcelainEntries(raw)
        internal fun planRevert(change: Change, live: PorcelainEntry?, hasHead: Boolean, pathInHead: Boolean): RevertPlan =
            WorkspaceGitParsers.planRevert(change, live, hasHead, pathInHead)
        fun parsePorcelain(raw: String): List<Pair<String, Kind>> = parsePorcelainEntries(raw).map { it.path to it.kind }
        fun parseNumstat(raw: String): Map<String, Pair<Int, Int>> = WorkspaceGitParsers.parseNumstat(raw)
        fun parseStagedPaths(raw: String): Set<String> = WorkspaceGitParsers.parseStagedPaths(raw)
        fun parseWorktreePorcelain(raw: String): List<WorktreeInfo> = WorkspaceGitParsers.parseWorktreePorcelain(raw)
        fun parseRemoteBranches(raw: String): List<String> = WorkspaceGitParsers.parseRemoteBranches(raw)
        fun buildHunkPatch(path: String, hunk: List<DiffLine>): String = WorkspaceGitParsers.buildHunkPatch(path, hunk)
        fun parseUnified(raw: String): List<DiffLine> = WorkspaceGitParsers.parseUnified(raw)
    }
}
