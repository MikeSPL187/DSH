package com.dsh.feature.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WorkspaceManagerTest {

    @Test
    fun testWorkspaceResolution() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "dsh_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()

        val publicDocs = File(tempDir, "shared_documents/DSH-Workspace")
        val manager = WorkspaceManager(
            preferredPublicDir = publicDocs,
            appPrivateDir = File(tempDir, "private_app")
        )

        val externalWs = manager.resolveActiveWorkspace(WorkspaceStorageType.REAL_EXTERNAL)
        assertTrue(externalWs.exists())
        assertEquals("DSH-Workspace", externalWs.name)

        val safWs = manager.resolveActiveWorkspace(WorkspaceStorageType.SAF_MIRROR)
        assertTrue(safWs.exists())
        assertEquals("saf_mirror", safWs.name)

        val testFile = File(externalWs, "output.txt")
        testFile.writeText("Agent generation result in shared directory")

        val list = manager.listFiles(externalWs)
        assertEquals(1, list.size)
        assertEquals("output.txt", list[0].name)
        assertTrue(!list[0].isDirectory)
        assertTrue(list[0].sizeBytes > 0)

        tempDir.deleteRecursively()
    }

    @Test
    fun testFiltersSymlinksAndGitDirectory() {
        val tempDir = java.nio.file.Files.createTempDirectory("dsh_ws_filter_test").toFile()
        try {
            val ws = File(tempDir, "workspace").apply { mkdirs() }
            val outside = File(tempDir, "outside").apply { mkdirs(); File(this, "secret.txt").writeText("secret") }
            File(ws, ".git").apply { mkdirs(); File(this, "HEAD").writeText("ref: refs/heads/main") }
            File(ws, "src").apply { mkdirs() }
            File(ws, "README.md").writeText("hello")
            java.nio.file.Files.createSymbolicLink(File(ws, "link_dir").toPath(), outside.toPath())
            java.nio.file.Files.createSymbolicLink(File(ws, "link_file").toPath(), File(outside, "secret.txt").toPath())

            val manager = WorkspaceManager(
                preferredPublicDir = ws,
                appPrivateDir = File(tempDir, "private_app"),
            )
            val listedNames = manager.listFiles(ws).map { it.name }.toSet()
            assertEquals(setOf("src", "README.md"), listedNames)

            val rootDirs = File(tempDir, "projects").apply { mkdirs() }
            File(rootDirs, "projA").mkdirs()
            File(rootDirs, ".git").mkdirs()
            java.nio.file.Files.createSymbolicLink(File(rootDirs, "symProj").toPath(), outside.toPath())
            val dirNames = manager.listWorkspaceDirectories(rootDirs).map { it.name }
            assertEquals(listOf("projA"), dirNames)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
