package com.dsh.runtime.host

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Регрессионные тесты блока 6.5.2 (DSH-007..012). */
class BackupRestoreWave65Test {

    private fun tempRoot(): File = Files.createTempDirectory("backup-w65").toFile()

    private fun buildBackupZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("snapshot_meta.txt"))
            zos.write("DSH User Data Snapshot\n".toByteArray())
            zos.closeEntry()
            entries.forEach { (rel, data) ->
                zos.putNextEntry(ZipEntry("dsh_home/$rel"))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun backupFileCannotReplaceExistingNonEmptyDirectory() = runBlocking {
        val root = tempRoot()
        try {
            val layout = RuntimeLayout(root, File(root, "lib"))
            val docDir = File(layout.dshHomeDir, "doc").apply { mkdirs() }
            File(docDir, "important.txt").writeText("keep-me")

            val tool = RuntimeBackupAndDiagnostics(layout)
            val maliciousZip = buildBackupZip(mapOf("doc" to "overwrite".toByteArray()))
            val prepared = tool.prepareRestore(ByteArrayInputStream(maliciousZip))
            assertTrue("DSH-009: replacing directory with file must fail", prepared.isFailure)
            assertEquals("keep-me", File(docDir, "important.txt").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun concurrentPrepareRestoreUsesDistinctStagingDirectories() = runBlocking {
        val root = tempRoot()
        try {
            val layout = RuntimeLayout(root, File(root, "lib"))
            layout.dshHomeDir.mkdirs()
            val tool = RuntimeBackupAndDiagnostics(layout)
            val zip = buildBackupZip(mapOf("a.txt" to "hello".toByteArray()))
            val p1 = tool.prepareRestore(ByteArrayInputStream(zip)).getOrThrow()
            val p2 = tool.prepareRestore(ByteArrayInputStream(zip)).getOrThrow()
            assertNotEquals("DSH-010: distinct staging dirs required", p1.staging.absolutePath, p2.staging.absolutePath)
            assertTrue(p1.staging.isDirectory)
            assertTrue(p2.staging.isDirectory)
            tool.discardRestore(p1)
            assertFalse(p1.staging.exists())
            assertTrue(p2.staging.isDirectory)
            tool.discardRestore(p2)
        } finally {
            root.deleteRecursively()
        }
    }
}
