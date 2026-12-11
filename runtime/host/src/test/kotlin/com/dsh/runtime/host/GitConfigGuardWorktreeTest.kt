package com.dsh.runtime.host

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class GitConfigGuardWorktreeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `accepts valid linked worktree pointing inside main dot-git worktrees`() {
        val mainRepo = tmp.newFolder("main")
        val mainDotGit = File(mainRepo, ".git").apply { mkdirs() }
        File(mainDotGit, "config").writeText("[core]\n  bare = false\n")
        val wtGitDir = File(mainDotGit, "worktrees/feat-1").apply { mkdirs() }
        File(wtGitDir, "commondir").writeText("../..\n")

        val linkedWt = tmp.newFolder("wt-feat-1")
        File(linkedWt, ".git").writeText("gitdir: ${wtGitDir.absolutePath}\n")

        assertTrue(GitConfigGuard.isWorktreeSafe(linkedWt))
        assertTrue(GitConfigGuard.isRepoSafe(linkedWt))
        assertTrue(GitConfigGuard.isDirectRepoSafe(linkedWt))
    }

    @Test
    fun `rejects worktree with unsafe main config, escaped commondir, symlink gitdir or non-worktree dot-git file`() {
        val mainRepo = tmp.newFolder("main-bad")
        val mainDotGit = File(mainRepo, ".git").apply { mkdirs() }
        File(mainDotGit, "config").writeText("[core]\n  hooksPath = /tmp/evil\n")
        val wtGitDir = File(mainDotGit, "worktrees/wt-bad").apply { mkdirs() }
        File(wtGitDir, "commondir").writeText("../..\n")

        val linkedWt = tmp.newFolder("wt-bad-dir")
        File(linkedWt, ".git").writeText("gitdir: ${wtGitDir.absolutePath}\n")
        assertFalse(GitConfigGuard.isWorktreeSafe(linkedWt))
        assertFalse(GitConfigGuard.isRepoSafe(linkedWt))

        // Исправляем главный config, но подсовываем опасный commondir escape.
        File(mainDotGit, "config").writeText("[core]\n  bare = false\n")
        File(wtGitDir, "commondir").writeText("../../../../etc\n")
        assertFalse(GitConfigGuard.isWorktreeSafe(linkedWt))

        // Произвольный `.git` файл, не указывающий внутрь `.git/worktrees/<id>`.
        val randomDir = tmp.newFolder("not-worktree")
        val fakeTarget = tmp.newFolder("fake-git")
        File(randomDir, ".git").writeText("gitdir: ${fakeTarget.absolutePath}\n")
        assertFalse(GitConfigGuard.isWorktreeSafe(randomDir))
        assertFalse(GitConfigGuard.isRepoSafe(randomDir))

        // Симлинк `.git` файл тоже отклоняется.
        val symlinkWt = tmp.newFolder("symlink-wt")
        Files.createSymbolicLink(File(symlinkWt, ".git").toPath(), File(linkedWt, ".git").toPath())
        assertFalse(GitConfigGuard.isWorktreeSafe(symlinkWt))
    }
}
