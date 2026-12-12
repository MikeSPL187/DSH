package com.dsh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Регрессионные тесты блока 6.5.2 (DSH-054, DSH-100). */
class SessionExportWave65Test {

    @Test
    fun pruneOldArchivesNeverDeletesExcludedFileEvenWithBackwardClock() {
        val dir = Files.createTempDirectory("prune-w65").toFile()
        try {
            val future1 = File(dir, "a.zip").apply { writeText("1"); setLastModified(2_000_000_000_000L) }
            val future2 = File(dir, "b.zip").apply { writeText("2"); setLastModified(2_000_000_001_000L) }
            val future3 = File(dir, "c.zip").apply { writeText("3"); setLastModified(2_000_000_002_000L) }
            val current = File(dir, "current.zip").apply { writeText("cur"); setLastModified(1_000_000_000_000L) }

            pruneOldArchives(dir, keep = 3, exclude = current)

            assertTrue("DSH-100: newly created file must never be pruned", current.isFile)
            assertTrue(future3.isFile)
            assertTrue(future2.isFile)
            assertFalse(future1.isFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun shareMarkdownCreatesUniqueFilesAndKeepsRecentShares() {
        val dir = Files.createTempDirectory("share-w65").toFile()
        try {
            val f1 = writeUniqueSharedMarkdown(dir, "session.md", "first")
            val f2 = writeUniqueSharedMarkdown(dir, "session.md", "second")
            assertNotEquals("DSH-054: unique filename per export", f1.name, f2.name)
            pruneSharedMarkdownFiles(dir, keep = 10, maxAgeMs = 60_000L, nowMs = System.currentTimeMillis(), exclude = f2)
            assertTrue("DSH-054: previous recent export remains readable", f1.isFile)
            assertTrue(f2.isFile)

            // Expired file is pruned
            f1.setLastModified(1_000L)
            pruneSharedMarkdownFiles(dir, keep = 10, maxAgeMs = 60_000L, nowMs = System.currentTimeMillis(), exclude = f2)
            assertFalse(f1.isFile)
            assertEquals("second", f2.readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
