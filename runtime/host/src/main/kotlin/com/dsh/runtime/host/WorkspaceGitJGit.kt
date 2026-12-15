package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File

/**
 * Внутрипроцессный read-only доступ к метаданным Git через JGit [Repository] без запуска `proot + git`
 * (`OPT-11`, `AG-OPT-11`). Всегда вызывается только после `GitConfigGuard.isRepoSafe(projectDir, workspaceRoot)`.
 */
internal object WorkspaceGitJGit {

    data class DiffMeta(
        val hasHead: Boolean,
        val inIndex: Boolean,
        val inHead: Boolean,
    )

    sealed interface UnpushedLookup {
        data class Ready(val value: WorkspaceGit.Unpushed) : UnpushedLookup
        data object NoHead : UnpushedLookup
        data object Fallback : UnpushedLookup
    }

    /** Безопасно разрешить `.git` (каталог или worktree-файл `gitdir:`), не выходя за пределы [workspaceRoot]. */
    private fun resolveSafeGitDir(projectDir: File, workspaceRoot: File): File? {
        val dotGit = File(projectDir, ".git")
        if (WorkspacePathGuard.isSymlink(dotGit)) return null
        if (dotGit.isDirectory) {
            return dotGit.takeIf { WorkspacePathGuard.contains(workspaceRoot, it, allowRoot = false) }
        }
        if (dotGit.isFile && dotGit.length() in 1L..4096L) {
            val line = runCatching { dotGit.readText(Charsets.UTF_8).lineSequence().firstOrNull()?.trim() }.getOrNull()
                ?: return null
            if (!line.startsWith("gitdir:")) return null
            val raw = line.removePrefix("gitdir:").trim()
            if (raw.isEmpty() || '\u0000' in raw) return null
            val candidate = if (raw.startsWith('/')) File(raw) else File(projectDir, raw)
            if (WorkspacePathGuard.isSymlink(candidate)) return null
            if (!candidate.isDirectory) return null
            // JGit 5.13.5 не поддерживает linked worktrees (файл commondir): откатываемся на PRoot git.
            if (File(candidate, "commondir").exists()) return null
            return candidate.takeIf { WorkspacePathGuard.contains(workspaceRoot, it, allowRoot = false) }
        }
        return null
    }

    private inline fun <T> withSafeRepo(projectDir: File, workspaceRoot: File, block: (Repository) -> T): T? {
        val gitDir = resolveSafeGitDir(projectDir, workspaceRoot) ?: return null
        return runCatching {
            // Изолируем JGit SystemReader до открытия репозитория, чтобы не читать системный/пользовательский .gitconfig.
            GitHubPush.isolate()
            FileRepositoryBuilder()
                .setGitDir(gitDir)
                .setWorkTree(projectDir)
                .setMustExist(true)
                .build()
                .use(block)
        }.getOrNull()
    }

    private fun currentBranchName(repo: Repository): String {
        val headRef = repo.exactRef(Constants.HEAD) ?: return ""
        if (!headRef.isSymbolic) return ""
        val target = headRef.target?.name ?: return ""
        return if (target.startsWith(Constants.R_HEADS)) {
            target.removePrefix(Constants.R_HEADS)
        } else {
            Repository.shortenRefName(target)
        }
    }

    fun branches(projectDir: File, workspaceRoot: File): WorkspaceGit.BranchList? =
        withSafeRepo(projectDir, workspaceRoot) { repo ->
            val current = currentBranchName(repo)
            val refs = repo.refDatabase.getRefsByPrefix(Constants.R_HEADS)
            val list = refs.map { it.name.removePrefix(Constants.R_HEADS) }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
            val remoteRefs = repo.refDatabase.getRefsByPrefix(Constants.R_REMOTES)
            val remotes = remoteRefs.map { it.name.removePrefix(Constants.R_REMOTES) }
                .filter { it.isNotEmpty() && it != "HEAD" && !it.endsWith("/HEAD") }
                .distinct()
                .sorted()
            WorkspaceGit.BranchList(current = current, branches = list, remoteBranches = remotes)
        }

    fun diffMetadata(projectDir: File, workspaceRoot: File, path: String): DiffMeta? =
        withSafeRepo(projectDir, workspaceRoot) { repo ->
            val headId = repo.resolve(Constants.HEAD)
            val hasHead = headId != null
            val dirCache = repo.readDirCache()
            val entryIdx = dirCache.findEntry(path)
            val inIndex = if (entryIdx >= 0) {
                true
            } else {
                val ins = -(entryIdx + 1)
                ins < dirCache.entryCount && dirCache.getEntry(ins).pathString == path
            }
            val inHead = if (headId != null) {
                RevWalk(repo).use { walk ->
                    val commit = walk.parseCommit(headId)
                    TreeWalk.forPath(walk.objectReader, path, commit.tree)?.use { true } ?: false
                }
            } else {
                false
            }
            DiffMeta(hasHead = hasHead, inIndex = inIndex, inHead = inHead)
        }

    fun unpushed(projectDir: File, workspaceRoot: File): UnpushedLookup {
        return withSafeRepo(projectDir, workspaceRoot) { repo ->
            val headId = repo.resolve(Constants.HEAD) ?: return@withSafeRepo UnpushedLookup.NoHead
            RevWalk(repo).use { walk ->
                val headCommit = walk.parseCommit(headId)
                val lastSubject = headCommit.shortMessage.orEmpty().trim()
                walk.markStart(headCommit)
                val hasOrigin = "origin" in repo.remoteNames
                if (hasOrigin) {
                    val branch = currentBranchName(repo)
                    val originBranchRef = if (branch.isNotEmpty()) {
                        repo.findRef("refs/remotes/origin/$branch")
                    } else {
                        null
                    }
                    if (originBranchRef?.objectId != null) {
                        runCatching { walk.markUninteresting(walk.parseCommit(originBranchRef.objectId)) }
                    } else {
                        val originRefs = repo.refDatabase.getRefsByPrefix("refs/remotes/origin/")
                        for (ref in originRefs) {
                            val id = ref.objectId ?: continue
                            runCatching { walk.markUninteresting(walk.parseCommit(id)) }
                        }
                    }
                }
                var count = 0
                while (walk.next() != null) {
                    count++
                }
                UnpushedLookup.Ready(WorkspaceGit.Unpushed(count, lastSubject))
            }
        } ?: UnpushedLookup.Fallback
    }
}
