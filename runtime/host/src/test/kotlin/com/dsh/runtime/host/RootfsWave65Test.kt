package com.dsh.runtime.host

import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

/** Регрессионные тесты блока 6.5.1 (DSH-001..005, DSH-087, DSH-088, DSH-090). */
class RootfsWave65Test {

    private fun tempRoot(): File = Files.createTempDirectory("rootfs-w65").toFile()

    private fun archive(
        file: File,
        marker: String,
        extraEntries: Map<String, String> = emptyMap(),
    ): File {
        FileOutputStream(file).use { out ->
            GzipCompressorOutputStream(out).use { gz ->
                TarArchiveOutputStream(gz).use { tar ->
                    fun put(name: String, content: String, mode: Int = 0b110_100_100) {
                        val bytes = content.toByteArray()
                        tar.putArchiveEntry(TarArchiveEntry(name).apply { size = bytes.size.toLong(); this.mode = mode })
                        tar.write(bytes)
                        tar.closeArchiveEntry()
                    }
                    put("etc/os-release", "ID=debian\n")
                    put("usr/bin/env", "#!/bin/sh\n", 0b111_101_101)
                    put("usr/local/bin/node", "#!/bin/sh\n", 0b111_101_101)
                    put("usr/bin/git", "#!/bin/sh\n", 0b111_101_101)
                    put("etc/image", marker)
                    extraEntries.forEach { (k, v) -> put(k, v) }
                }
            }
        }
        return file
    }

    @Test
    fun rollbackRestoresPreviousMarkerAndPreservesAgentsAndScopedModules() = runBlocking {
        val root = tempRoot()
        try {
            val layout = RuntimeLayout(baseDir = root, nativeLibraryDir = File(root, "lib"))
            val installer = RootfsInstaller(layout)
            val m1 = RootfsManifest(runtimeVersion = "2.0.4-dsh0.2.1-rc.2-bridge2.0.8", releaseTag = "rootfs-v2.0.4")
            assertTrue(installer.installFromArchive(m1, archive(File(root, "v1.tar.gz"), "v1"), null) {}.isSuccess)
            // DSH-090: реальный releaseTag из манифеста сохранён в маркере
            assertEquals("rootfs-v2.0.4", installer.readMarker()?.releaseTag)

            // DSH-004: пользовательские файлы в root/.agents
            File(layout.agentsHomeDir, "AGENTS.md").apply { parentFile!!.mkdirs(); writeText("Custom user rule") }
            File(layout.agentsHomeDir, "notes.txt").writeText("keep-me")
            // DSH-005: scoped-пакет @deepseek-ai/user-plugin при совпадении @deepseek-ai в новом образе
            File(layout.dshHomeDir, "profiles/web/node_modules/@deepseek-ai/core/index.js")
                .apply { parentFile!!.mkdirs(); writeText("old-core") }
            File(layout.dshHomeDir, "profiles/web/node_modules/@deepseek-ai/user-plugin/index.js")
                .apply { parentFile!!.mkdirs(); writeText("user-plugin") }

            val m2 = RootfsManifest(runtimeVersion = "2.0.5-dsh0.2.1-rc.2-bridge2.0.9", releaseTag = "rootfs-v2.0.5")
            val v2Archive = archive(
                File(root, "v2.tar.gz"),
                "v2",
                extraEntries = mapOf("root/.dsh/profiles/web/node_modules/@deepseek-ai/core/index.js" to "new-core"),
            )
            assertTrue(installer.installFromArchive(m2, v2Archive, null) {}.isSuccess)
            assertEquals("rootfs-v2.0.5", installer.readMarker()?.releaseTag)
            assertEquals("Custom user rule", File(layout.agentsHomeDir, "AGENTS.md").readText())
            assertEquals("keep-me", File(layout.agentsHomeDir, "notes.txt").readText())
            assertEquals("new-core", File(layout.dshHomeDir, "profiles/web/node_modules/@deepseek-ai/core/index.js").readText())
            assertEquals("user-plugin", File(layout.dshHomeDir, "profiles/web/node_modules/@deepseek-ai/user-plugin/index.js").readText())

            // DSH-001: имитация прерывания между записью внешнего маркера v3 и удалением журнала
            val previous = File(root, "rootfs.previous")
            assertTrue(layout.rootfsDir.renameTo(previous))
            File(layout.rootfsDir, "etc").mkdirs()
            File(layout.rootfsDir, "etc/image").writeText("v3-partial")
            File(layout.runtimeMetaDir, "rootfs-install.pending").writeText("2.0.6")
            RootfsNaming.markerFile(layout.baseDir).writeText(
                """{"runtimeVersion":"2.0.6","baseDistro":"Debian","installedAt":1,"archiveBytes":1,"releaseTag":"rootfs-v2.0.6"}"""
            )
            assertTrue(installer.recoverInterruptedInstall())
            assertEquals("2.0.5-dsh0.2.1-rc.2-bridge2.0.9", installer.installedVersion())
            assertEquals("v2", File(layout.rootfsDir, "etc/image").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun gitBaselineNeverTouchesWorktreeFileOrDamagedGitDir() {
        val root = tempRoot()
        try {
            val emptyProject = File(root, "empty").apply { mkdirs() }
            assertTrue(shouldInitializeWorkspaceGit(emptyProject))

            val worktreeProject = File(root, "wt").apply { mkdirs() }
            File(worktreeProject, ".git").writeText("gitdir: /some/repo/.git/worktrees/wt\n")
            assertFalse(shouldInitializeWorkspaceGit(worktreeProject))

            val damagedProject = File(root, "damaged").apply { mkdirs() }
            File(damagedProject, ".git").mkdirs()
            File(damagedProject, ".git/HEAD").writeText("ref: refs/heads/main\n")
            assertFalse(shouldInitializeWorkspaceGit(damagedProject))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun createdProjectsRemoveClearsDeletedProjectRegistration() {
        val root = tempRoot()
        try {
            val layout = RuntimeLayout(baseDir = root, nativeLibraryDir = File(root, "lib"))
            CreatedProjects.add(layout, "demo")
            assertTrue("demo" in CreatedProjects.names(layout))
            CreatedProjects.remove(layout, "demo")
            assertFalse("demo" in CreatedProjects.names(layout))
            assertTrue(CreatedProjects.DEFAULT in CreatedProjects.names(layout))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun postCommitOrphanPreviousCleanedAndSymlinkedDeepseekScopeMigrated() = runBlocking {
        val root = tempRoot()
        try {
            val layout = RuntimeLayout(baseDir = root, nativeLibraryDir = File(root, "lib"))
            val installer = RootfsInstaller(layout)
            val v1 = archive(
                File(root, "v1-sym.tar.gz"),
                "v1",
                extraEntries = mapOf(
                    "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/core/index.js" to "core-v1",
                    "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/custom/index.js" to "custom-user",
                ),
            )
            assertTrue(installer.installFromArchive(RootfsManifest(runtimeVersion = "2.1.0"), v1, null) {}.isSuccess)
            // Создаём симлинк @deepseek-ai как делает ensureProfilePresetLink на реальном устройстве (DSH-005).
            val profileDir = File(layout.dshHomeDir, "profiles/web").apply { mkdirs() }
            ensureProfilePresetLink(profileDir)
            assertTrue(Files.isSymbolicLink(File(profileDir, "node_modules/@deepseek-ai").toPath()))

            val v2 = archive(
                File(root, "v2-sym.tar.gz"),
                "v2",
                extraEntries = mapOf(
                    "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/core/index.js" to "core-v2",
                ),
            )
            assertTrue(installer.installFromArchive(RootfsManifest(runtimeVersion = "2.1.1"), v2, null) {}.isSuccess)
            val newScope = File(layout.rootfsDir, "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai")
            assertEquals("core-v2", File(newScope, "core/index.js").readText())
            assertEquals("custom-user", File(newScope, "custom/index.js").readText())

            // DSH-002: post-commit orphan rootfs.previous (без journal) с read-only директорией должен очиститься и не блокировать обновления.
            val orphanPrev = File(root, "rootfs.previous")
            val roDir = File(orphanPrev, "ro").apply { mkdirs() }
            File(roDir, "f.txt").writeText("old")
            roDir.setWritable(false, false)
            assertTrue(installer.recoverInterruptedInstall())
            assertFalse(orphanPrev.exists())
        } finally {
            root.walkBottomUp().forEach { runCatching { it.setWritable(true, false) } }
            root.deleteRecursively()
        }
    }
}
