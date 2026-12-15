package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceGitParseTest {

    @Test
    fun porcelainKindsAndRename() {
        val raw = " M gradle/libs.versions.toml\u0000?? scripts/backup.sh\u0000D  old.txt\u0000R  new.kt\u0000old.kt\u0000A  added.md\u0000"
        val out = WorkspaceGit.parsePorcelain(raw)
        assertEquals(
            listOf(
                "gradle/libs.versions.toml" to WorkspaceGit.Kind.MODIFIED,
                "scripts/backup.sh" to WorkspaceGit.Kind.ADDED,
                "old.txt" to WorkspaceGit.Kind.DELETED,
                "new.kt" to WorkspaceGit.Kind.RENAMED,
                "added.md" to WorkspaceGit.Kind.ADDED,
            ),
            out,
        )
    }

    @Test
    fun numstatCountsBinaryAndRename() {
        val raw = "1\t1\tgradle/libs.versions.toml\u0000-\t-\tlogo.png\u00002\t0\t\u0000old.kt\u0000new.kt\u0000"
        val out = WorkspaceGit.parseNumstat(raw)
        assertEquals(1 to 1, out["gradle/libs.versions.toml"])
        assertEquals(-1 to -1, out["logo.png"])
        assertEquals(2 to 0, out["new.kt"])
    }

    @Test
    fun unifiedDiffNumbersLines() {
        val raw = """
            diff --git a/x b/x
            --- a/x
            +++ b/x
            @@ -3,3 +3,3 @@ [versions]
             compose-bom = "1"
            -kotlin = "2.0.0"
            +kotlin = "2.0.21"
             room = "2"
            \ No newline at end of file
        """.trimIndent()
        val out = WorkspaceGit.parseUnified(raw)
        assertEquals(WorkspaceGit.DiffLine.Hunk("@@ -3,3 +3,3 @@ [versions]"), out[0])
        assertEquals(WorkspaceGit.DiffLine.Line(' ', 3, "compose-bom = \"1\""), out[1])
        assertEquals(WorkspaceGit.DiffLine.Line('-', 4, "kotlin = \"2.0.0\""), out[2])
        assertEquals(WorkspaceGit.DiffLine.Line('+', 4, "kotlin = \"2.0.21\""), out[3])
        assertEquals(WorkspaceGit.DiffLine.Line(' ', 5, "room = \"2\""), out[4])
        assertEquals(WorkspaceGit.DiffLine.NoNewline(' '), out[5])
        assertEquals(6, out.size)
    }

    @Test
    fun logSplitsSubjectAndBody() {
        val raw = "a".repeat(40) + "\u001faaaaaaa\u001fМихаил\u001f1700000000\u001fТема коммита\n\nТело первая строка\nвторая\n\u0000" +
            "\n" + "b".repeat(40) + "\u001fbbbbbbb\u001fDSH\u001f1700000100\u001fТолько тема\n\u0000"
        val out = WorkspaceGit.parseLog(raw)
        assertEquals(2, out.size)
        assertEquals("Тема коммита", out[0].subject)
        assertEquals("Тело первая строка\nвторая", out[0].body)
        assertEquals(1_700_000_000_000L, out[0].time)
        assertEquals("aaaaaaa", out[0].short)
        assertEquals("Только тема", out[1].subject)
        assertEquals("", out[1].body)
        assertEquals("b".repeat(40), out[1].hash)
    }

    @Test
    fun nameStatusKindsAndRename() {
        val raw = "M\u0000a.kt\u0000A\u0000new.md\u0000D\u0000gone.sh\u0000R087\u0000old.kt\u0000moved.kt\u0000"
        val out = WorkspaceGit.parseNameStatus(raw)
        assertEquals(
            listOf(
                Triple("a.kt", null, WorkspaceGit.Kind.MODIFIED),
                Triple("new.md", null, WorkspaceGit.Kind.ADDED),
                Triple("gone.sh", null, WorkspaceGit.Kind.DELETED),
                Triple("moved.kt", "old.kt", WorkspaceGit.Kind.RENAMED),
            ),
            out,
        )
    }

    @Test
    fun porcelainAndRevertPlanHandleRenameCopyAndIntentToAdd() {
        val raw = "R  moved.kt\u0000orig.kt\u0000C  copy.kt\u0000src.kt\u0000 A intent.kt\u0000"
        val entries = WorkspaceGit.parsePorcelainEntries(raw)
        assertEquals(3, entries.size)
        assertEquals(WorkspaceGit.Kind.RENAMED, entries[0].kind)
        assertEquals("orig.kt", entries[0].oldPath)
        assertEquals(WorkspaceGit.Kind.ADDED, entries[1].kind)
        assertEquals("src.kt", entries[1].oldPath)
        assertEquals(WorkspaceGit.Kind.ADDED, entries[2].kind)
        assertEquals(' ', entries[2].x)
        assertEquals('A', entries[2].y)

        val renamePlan = WorkspaceGit.planRevert(
            change = WorkspaceGit.Change("moved.kt", WorkspaceGit.Kind.RENAMED, 0, 0),
            live = entries[0],
            hasHead = true,
            pathInHead = false,
        )
        assertEquals(WorkspaceGit.RevertStrategy.RENAME_RESTORE_OLD, renamePlan.strategy)
        assertEquals("orig.kt", renamePlan.oldPath)
        assertEquals(false, renamePlan.restoreTargetFromHead)

        val copyPlan = WorkspaceGit.planRevert(
            change = WorkspaceGit.Change("copy.kt", WorkspaceGit.Kind.ADDED, 0, 0),
            live = entries[1],
            hasHead = true,
            pathInHead = false,
        )
        assertEquals(WorkspaceGit.RevertStrategy.UNSTAGE_AND_DELETE_OR_RESTORE, copyPlan.strategy)

        val intentPlan = WorkspaceGit.planRevert(
            change = WorkspaceGit.Change("intent.kt", WorkspaceGit.Kind.MODIFIED, 0, 0),
            live = entries[2],
            hasHead = true,
            pathInHead = false,
        )
        assertEquals(WorkspaceGit.RevertStrategy.UNSTAGE_AND_DELETE_OR_RESTORE, intentPlan.strategy)
    }

    @Test
    fun porcelainV2ParsesBranchUnbornRenameIntentToAddAndUntracked() {
        val raw = listOf(
            "# branch.oid 1234567890abcdef1234567890abcdef12345678",
            "# branch.head main",
            "1 .M N... 100644 100644 100644 aaaa bbbb src/App.kt",
            "1 .A N... 000000 100644 100644 0000 cccc intent.kt",
            "2 R. N... 100644 100644 100644 dddd eeee R100 new name.kt",
            "old name.kt",
            "? untracked.txt",
        ).joinToString("\u0000") + "\u0000"
        val status = WorkspaceGitParsers.parsePorcelainV2Status(raw)
        assertEquals("main", status.branch)
        assertEquals(true, status.hasHead)
        assertEquals(true, status.hasTrackedChanges)
        assertEquals(4, status.entries.size)
        assertEquals(WorkspaceGit.Kind.MODIFIED, status.entries[0].kind)
        assertEquals("src/App.kt", status.entries[0].path)
        assertEquals(WorkspaceGit.Kind.ADDED, status.entries[1].kind)
        assertEquals(' ', status.entries[1].x)
        assertEquals('A', status.entries[1].y)
        assertEquals(WorkspaceGit.Kind.RENAMED, status.entries[2].kind)
        assertEquals("new name.kt", status.entries[2].path)
        assertEquals("old name.kt", status.entries[2].oldPath)
        assertEquals(setOf("new name.kt"), status.stagedPaths)
        assertEquals("untracked.txt", status.entries[3].path)

        val unborn = WorkspaceGitParsers.parsePorcelainV2Status(
            "# branch.oid (initial)\u0000# branch.head main\u0000? fresh.txt\u0000",
        )
        assertEquals("main", unborn.branch)
        assertEquals(false, unborn.hasHead)
        assertEquals(false, unborn.hasTrackedChanges)
    }

    @Test
    fun readUntrackedFileDiffDetectsBinaryAndCapsSingleLineLength() {
        val dir = java.nio.file.Files.createTempDirectory("dsh-git-untracked").toFile()
        try {
            val bin = java.io.File(dir, "blob.bin")
            bin.writeBytes(byteArrayOf(0x50, 0x4B, 0x00, 0x01, 0x02))
            val binDiff = WorkspaceGitParsers.readUntrackedFileDiff(bin)
            assertEquals(listOf(WorkspaceGit.DiffLine.Hunk("Binary file")), binDiff)
            assertEquals(0, WorkspaceGitParsers.countTextLines(bin))

            val longFile = java.io.File(dir, "long.min.js")
            longFile.writeText("a".repeat(5_000) + "\nok\n")
            val longDiff = WorkspaceGitParsers.readUntrackedFileDiff(longFile)
            val firstLine = longDiff[1] as WorkspaceGit.DiffLine.Line
            assertEquals(WorkspaceGitParsers.MAX_SINGLE_LINE_CHARS + 1, firstLine.text.length)
            assertEquals('…', firstLine.text.last())
            assertEquals(2, WorkspaceGitParsers.countTextLines(longFile))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsePorcelainV2UnmergedPopulatesConflictedAndExcludesStaged() {
        val raw = listOf(
            "# branch.oid 1234567890abcdef1234567890abcdef12345678",
            "# branch.head feat/merge",
            "1 M. N... 100644 100644 100644 aaaaaaa bbbbbbb staged.kt",
            "u UU N... 100644 100644 100644 100644 aaaaaaa bbbbbbb ccccccc conflict.kt",
            "? untracked.txt",
        ).joinToString("\u0000") + "\u0000"

        val parsed = WorkspaceGitParsers.parsePorcelainV2Status(raw)
        assertEquals("feat/merge", parsed.branch)
        assertTrue(parsed.hasHead)
        assertTrue("staged.kt" in parsed.stagedPaths)
        assertTrue("conflict.kt" in parsed.conflictedPaths)
        assertFalse("Unmerged conflict must not be marked staged", "conflict.kt" in parsed.stagedPaths)
        assertEquals(3, parsed.entries.size)
    }

    @Test
    fun parseRemoteBranchesFiltersHeadAndDeduplicates() {
        val raw = """
            origin/HEAD
            origin/main
            origin/feat/search
            origin/main
            HEAD
            upstream/HEAD
            upstream/dev
        """.trimIndent()
        assertEquals(
            listOf("origin/feat/search", "origin/main", "upstream/dev"),
            WorkspaceGit.parseRemoteBranches(raw),
        )
    }

    @Test
    fun isRemovableWorktreePathRejectsPathsOutsideProject() {
        val base = kotlin.io.path.createTempDirectory("dsh_wt_guard").toFile()
        try {
            val projectDir = java.io.File(base, "demo").apply { mkdirs() }
            java.io.File(projectDir, ".agents/worktrees/feat").mkdirs()
            java.io.File(base, "other").mkdirs()
            assertTrue(WorkspaceGit.isRemovableWorktreePath("demo", projectDir, "/workspace/demo/.agents/worktrees/feat"))
            assertFalse(WorkspaceGit.isRemovableWorktreePath("demo", projectDir, "/workspace/other"))
            assertFalse(WorkspaceGit.isRemovableWorktreePath("demo", projectDir, "/workspace/other/.agents/worktrees/feat"))
            assertFalse(WorkspaceGit.isRemovableWorktreePath("demo", projectDir, "/workspace/demo/../other"))
            assertFalse(WorkspaceGit.isRemovableWorktreePath("demo", projectDir, "/workspace/demo"))
            assertFalse(WorkspaceGit.isRemovableWorktreePath("demo", projectDir, "/workspace/demo/"))
        } finally {
            base.deleteRecursively()
        }
    }
}
