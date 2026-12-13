package com.dsh.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class WorkspacePathGuardTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun safeSegmentsRejectTraversalAndControlChars() {
        assertTrue(WorkspacePathGuard.isSafeSegment("my-project_1.0"))
        assertFalse(WorkspacePathGuard.isSafeSegment(""))
        assertFalse(WorkspacePathGuard.isSafeSegment("."))
        assertFalse(WorkspacePathGuard.isSafeSegment(".."))
        assertFalse(WorkspacePathGuard.isSafeSegment("a/b"))
        assertFalse(WorkspacePathGuard.isSafeSegment("a\\b"))
        assertFalse(WorkspacePathGuard.isSafeSegment("a\u0000b"))
        assertFalse(WorkspacePathGuard.isSafeSegment("a\nb"))
    }

    @Test
    fun resolveInsideAcceptsNormalPathsAndBlocksEscape() {
        val root = tmp.newFolder("ws")
        val sub = File(root, "src/main").apply { mkdirs() }
        val target = File(sub, "App.kt").apply { writeText("fun main() {}") }

        val resolved = WorkspacePathGuard.resolveInside(root, "src/main/App.kt")
        assertNotNull(resolved)
        assertEquals(target.canonicalPath, resolved!!.canonicalPath)

        assertNull(WorkspacePathGuard.resolveInside(root, "../outside.txt"))
        assertNull(WorkspacePathGuard.resolveInside(root, "src/../../etc/passwd"))
        assertNull(WorkspacePathGuard.resolveInside(root, "/etc/passwd"))
        assertNull(WorkspacePathGuard.resolveInside(root, "src\\main\\App.kt"))
        assertNull(WorkspacePathGuard.resolveInside(root, ""))
        assertNotNull(WorkspacePathGuard.resolveInside(root, "", allowRoot = true))
    }

    @Test
    fun symlinksInsideWorkspaceAreRejected() {
        val root = tmp.newFolder("ws2")
        val outside = tmp.newFolder("outside")
        val secret = File(outside, "secret.txt").apply { writeText("top-secret") }
        val linkDir = File(root, "escape-dir")
        val linkFile = File(root, "escape-file")
        Files.createSymbolicLink(linkDir.toPath(), outside.toPath())
        Files.createSymbolicLink(linkFile.toPath(), secret.toPath())

        assertTrue(WorkspacePathGuard.isSymlink(linkDir))
        assertTrue(WorkspacePathGuard.isSymlink(linkFile))
        assertFalse(WorkspacePathGuard.contains(root, linkDir))
        assertFalse(WorkspacePathGuard.contains(root, File(linkDir, "secret.txt")))
        assertFalse(WorkspacePathGuard.contains(root, linkFile))
        assertNull(WorkspacePathGuard.resolveInside(root, "escape-dir/secret.txt"))
        assertNull(WorkspacePathGuard.resolveInside(root, "escape-file"))
        assertFalse(WorkspacePathGuard.isSafeTarget(linkFile, root))
    }

    @Test
    fun internalSymlinkInsideWorkspaceIsAlsoRejected() {
        val root = tmp.newFolder("ws3")
        val realDir = File(root, "real").apply { mkdirs() }
        val realFile = File(realDir, "a.txt").apply { writeText("ok") }
        val innerLink = File(root, "loop")
        Files.createSymbolicLink(innerLink.toPath(), realDir.toPath())

        assertTrue(WorkspacePathGuard.contains(root, realFile))
        assertFalse(WorkspacePathGuard.contains(root, innerLink))
        assertFalse(WorkspacePathGuard.contains(root, File(innerLink, "a.txt")))
        assertNull(WorkspacePathGuard.resolveInside(root, "loop/a.txt"))
    }

    @Test
    fun listSafeChildrenCapturesSingleLstatMetadataRejectsSymlinksAndPreservesSortKeys() {
        val root = tmp.newFolder("ws4")
        val outside = tmp.newFolder("outside4")
        val secret = File(outside, "secret.txt").apply { writeText("secret") }
        File(root, "BetaDir").mkdir()
        File(root, "alphaDir").mkdir()
        File(root, ".hiddenDir").mkdir()
        File(root, "Яблоко.txt").apply { writeText("ru") }
        File(root, "арбуз.txt").apply { writeText("ru2") }
        File(root, ".env").apply { writeText("K=V") }
        File(root, "Note.md").apply { writeText("hello") }
        Files.createSymbolicLink(File(root, "link-file").toPath(), secret.toPath())
        Files.createSymbolicLink(File(root, "link-dir").toPath(), outside.toPath())

        val stats = WorkspacePathGuard.listSafeChildren(root, root)
        val sorted = stats.sortedWith(compareBy<SafeChildStat>({ !it.isDirectory }, { it.isHidden }, { it.lowerName }))
        assertEquals(
            listOf("alphaDir", "BetaDir", ".hiddenDir", "Note.md", "арбуз.txt", "Яблоко.txt", ".env"),
            sorted.map { it.file.name },
        )
        assertTrue(sorted.first { it.file.name == "alphaDir" }.isDirectory)
        assertFalse(sorted.first { it.file.name == "Note.md" }.isDirectory)
        assertEquals(5L, sorted.first { it.file.name == "Note.md" }.size)
        assertTrue(sorted.first { it.file.name == ".env" }.isHidden)
        assertEquals(7, WorkspacePathGuard.countSafeChildren(root, root))

        // Symlink directory itself must return empty / null.
        assertTrue(WorkspacePathGuard.listSafeChildren(root, File(root, "link-dir")).isEmpty())
        assertNull(WorkspacePathGuard.countSafeChildren(root, File(root, "link-dir")))
        // Escaping directory outside root returns empty / null.
        assertTrue(WorkspacePathGuard.listSafeChildren(root, outside).isEmpty())
        assertNull(WorkspacePathGuard.countSafeChildren(root, outside))
    }
}
