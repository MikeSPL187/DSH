package com.dsh

import com.dsh.feature.files.ChangeKind
import com.dsh.feature.files.GitChange
import com.dsh.feature.files.GitInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory

class Wave2SessionsAppLogicTest {

    @Test
    fun wave2ActivePagesMapToChatsTabAndDistinctPaneKeys() {
        assertEquals(NavTab.CHATS, ActivePage.CONTINUE_WORK.toNavTab())
        assertEquals(NavTab.CHATS, ActivePage.REVIEW_RESULT.toNavTab())
        assertFalse(ActivePage.CONTINUE_WORK.isTopLevelTab())
        assertFalse(ActivePage.REVIEW_RESULT.isTopLevelTab())
        assertEquals("pane:continue_work", ActivePage.CONTINUE_WORK.paneKey())
        assertEquals("pane:review_result", ActivePage.REVIEW_RESULT.paneKey())
    }

    @Test
    fun scanAttachableProjectFilesSkipsIgnoredDirsAndBlocksSymlinkEscape() {
        val root = createTempDirectory("dsh_w2_ws").toFile()
        val outside = createTempDirectory("dsh_w2_out").toFile()
        try {
            val project = File(root, "Atlas").apply { mkdirs() }
            File(project, ".git").mkdirs()
            File(project, ".git/HEAD").writeText("ref: refs/heads/main")
            File(project, "node_modules/pkg").mkdirs()
            File(project, "node_modules/pkg/index.js").writeText("module.exports = {}")
            File(project, "src/components").mkdirs()
            File(project, "src/components/Search.tsx").writeText("export const Search = () => null;")
            File(project, "README.md").writeText("# Atlas")
            val secret = File(outside, "secret.env").apply { writeText("API_KEY=123") }
            runCatching { Files.createSymbolicLink(File(project, "leak.env").toPath(), secret.toPath()) }

            val found = scanAttachableProjectFiles(project, root)
            assertEquals(listOf("Search.tsx", "README.md"), found.map { it.name })
            assertTrue(found.first { it.name == "Search.tsx" }.isCode)
            assertFalse(found.first { it.name == "README.md" }.isCode)
            assertEquals("Atlas/src/components/Search.tsx", found.first { it.name == "Search.tsx" }.relativePath)
            assertFalse(found.any { it.name == "leak.env" || it.name == "HEAD" || it.name == "index.js" })

            // Symlinked projectDir escaping workspaceRoot must be rejected completely
            val escapedLink = File(root, "Escaped")
            if (runCatching { Files.createSymbolicLink(escapedLink.toPath(), outside.toPath()) }.isSuccess) {
                assertTrue(scanAttachableProjectFiles(escapedLink, root).isEmpty())
            }

            // Symlinked workspaceRoot parent alias (like /sdcard vs /storage/emulated/0) keeps clean relative paths
            val aliasParent = createTempDirectory("dsh_w2_alias").toFile()
            try {
                val rootAlias = File(aliasParent, "ws-link")
                if (runCatching { Files.createSymbolicLink(rootAlias.toPath(), root.toPath()) }.isSuccess) {
                    val viaAlias = scanAttachableProjectFiles(File(rootAlias, "Atlas"), rootAlias)
                    assertEquals("Atlas/src/components/Search.tsx", viaAlias.first { it.name == "Search.tsx" }.relativePath)
                    assertEquals("src / components", viaAlias.first { it.name == "Search.tsx" }.directoryDisplay)
                }
            } finally {
                aliasParent.deleteRecursively()
            }
        } finally {
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    @Test
    fun workspaceOpsCreateRespectsInitGitFlag() = runBlocking {
        val root = createTempDirectory("dsh_w2_ops").toFile()
        try {
            val recorded = mutableListOf<String>()
            val ops = WorkspaceOps(
                root = root,
                host = object : WorkspaceHost {
                    override suspend fun create(path: String) = true
                    override suspend fun rename(workspaceId: String, title: String) = true
                    override suspend fun delete(workspaceId: String) = true
                    override suspend fun renameSession(sessionId: String, title: String) = true
                },
                created = object : CreatedProjectsLog {
                    override fun add(name: String) { recorded += name }
                    override fun rename(from: String, to: String) {}
                },
                hostIdOf = { null },
            )

            assertTrue(ops.create("WithGit", initGit = true).isSuccess)
            assertTrue(ops.create("NoGit", initGit = false).isSuccess)
            assertEquals(listOf("WithGit"), recorded)
            assertTrue(File(root, "WithGit").isDirectory)
            assertTrue(File(root, "NoGit").isDirectory)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun buildReviewResultSummaryAggregatesFilesAndLineTotals() {
        val info = GitInfo(
            branch = "feat/search",
            changes = listOf(
                GitChange("src/components/Search.tsx", ChangeKind.MODIFIED, added = 30, deleted = 5),
                GitChange("src/hooks/useSearch.ts", ChangeKind.ADDED, added = 12, deleted = 3),
            ),
        )
        val summary = buildReviewResultSummary("Atlas", info)
        assertEquals("Atlas", summary.projectName)
        assertEquals("feat/search", summary.branch)
        assertEquals(2, summary.files.size)
        assertEquals("Search.tsx", summary.files[0].name)
        assertEquals("src/components", summary.files[0].dir)
        assertEquals(42, summary.totalAdded)
        assertEquals(8, summary.totalDeleted)
    }
}
