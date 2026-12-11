package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceGitWorktreeTest {

    @Test
    fun `parseWorktreePorcelain parses main, linked and detached worktrees`() {
        val raw = """
            worktree /workspace/DSH
            HEAD 1111111111111111111111111111111111111111
            branch refs/heads/main

            worktree /workspace/DSH/.agents/worktrees/wave5
            HEAD 2222222222222222222222222222222222222222
            branch refs/heads/wave5/tier1

            worktree /workspace/DSH/.agents/worktrees/detached-1
            HEAD 3333333333333333333333333333333333333333
            detached
        """.trimIndent()

        val list = WorkspaceGit.parseWorktreePorcelain(raw)
        assertEquals(3, list.size)

        assertTrue(list[0].main)
        assertEquals("/workspace/DSH", list[0].path)
        assertEquals("main", list[0].branch)

        assertFalse(list[1].main)
        assertEquals("wave5/tier1", list[1].branch)
        assertFalse(list[1].detached)

        assertFalse(list[2].main)
        assertTrue(list[2].detached)
        assertEquals("3333333", list[2].branch)
    }

    @Test
    fun `parseStagedPaths extracts only staged entries and skips untracked`() {
        val porcelain = "M  src/A.kt\u0000 M src/B.kt\u0000AM src/C.kt\u0000?? src/New.kt\u0000R  src/NewName.kt\u0000src/OldName.kt\u0000"
        val staged = WorkspaceGit.parseStagedPaths(porcelain)
        assertEquals(setOf("src/A.kt", "src/C.kt", "src/NewName.kt"), staged)
    }

    @Test
    fun `buildHunkPatch creates valid unified diff header and lines`() {
        val hunk = listOf(
            WorkspaceGit.DiffLine.Hunk("@@ -1,2 +1,2 @@"),
            WorkspaceGit.DiffLine.Line(' ', 1, "val a = 1"),
            WorkspaceGit.DiffLine.Line('-', 2, "val b = 2"),
            WorkspaceGit.DiffLine.Line('+', 2, "val b = 3"),
        )
        val patch = WorkspaceGit.buildHunkPatch("src/App.kt", hunk)
        assertTrue(patch.startsWith("--- a/src/App.kt\n+++ b/src/App.kt\n@@ -1,2 +1,2 @@\n"))
        assertTrue(patch.contains("-val b = 2\n+val b = 3\n"))
    }
}
