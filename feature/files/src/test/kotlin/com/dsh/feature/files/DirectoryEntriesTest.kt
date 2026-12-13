package com.dsh.feature.files

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectoryEntriesTest {
    @Test fun listingPreservesSortOrderAndCapturesMetadataBeforeFilesChange() {
        val root = Files.createTempDirectory("directory-entries").toFile()
        try {
            java.io.File(root, ".git").mkdir()
            java.io.File(root, "folder").mkdir()
            val file = java.io.File(root, "a.txt").apply { writeText("abc") }
            val entries = directoryEntries(root, root)
            assertEquals(listOf("folder", "a.txt"), entries.map { it.relativePath })
            assertTrue(entries[0].directory)
            assertEquals(3L, entries[1].size)
            file.writeText("changed")
            assertEquals(3L, entries[1].size)
            assertEquals(7L, directoryEntries(root, root)[1].size)
        } finally { root.deleteRecursively() }
    }

    @Test fun dirChangeCountsHandlesSiblingPrefixesWithoutFalsePositives() {
        val changed = mapOf(
            "src/a.kt" to GitChange("src/a.kt", ChangeKind.MODIFIED, 1, 0),
            "src/sub/b.kt" to GitChange("src/sub/b.kt", ChangeKind.ADDED, 2, 0),
            "src2/c.kt" to GitChange("src2/c.kt", ChangeKind.MODIFIED, 1, 1),
            "README.md" to GitChange("README.md", ChangeKind.MODIFIED, 1, 0),
        )
        val counts = buildDirChangeCounts(changed)
        assertEquals(2, counts["src"])
        assertEquals(1, counts["src/sub"])
        assertEquals(1, counts["src2"])
        assertEquals(null, counts["README.md"])
    }

    @Test fun topRecentFilesSelectsTop4WithoutFullSortAndCountVisibleChildrenSkipsDotGit() {
        val root = Files.createTempDirectory("recent-top4").toFile()
        try {
            java.io.File(root, ".git").mkdir()
            val files = (1..10).map { i ->
                java.io.File(root, "f$i.txt").apply {
                    writeText("v$i")
                    setLastModified(1_000_000L + i * 1_000L)
                }
            }
            val top = topRecentFiles(root, files, limit = 4)
            assertEquals(listOf("f10.txt", "f9.txt", "f8.txt", "f7.txt"), top.map { it.relativePath })
            assertEquals(10, countVisibleChildren(root, root))
        } finally { root.deleteRecursively() }
    }
}
