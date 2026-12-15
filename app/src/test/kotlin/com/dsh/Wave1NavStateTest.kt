package com.dsh

import androidx.compose.ui.unit.dp
import com.dsh.core.model.AppSettings
import com.dsh.core.model.ChatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class Wave1NavStateTest {

    @Test
    fun navTabAndActivePageMappingRoundTripsCleanly() {
        assertEquals(NavTab.CHATS, ActivePage.CHAT.toNavTab())
        assertEquals(NavTab.FILES, ActivePage.FILES.toNavTab())
        assertEquals(NavTab.TERMINAL, ActivePage.TERMINAL.toNavTab())
        assertEquals(NavTab.TASKS, ActivePage.AUTOMATION.toNavTab())
        assertEquals(NavTab.MORE, ActivePage.MORE.toNavTab())
        assertEquals(NavTab.MORE, ActivePage.PLUGINS.toNavTab())
        assertEquals(NavTab.MORE, ActivePage.SETTINGS.toNavTab())

        assertEquals(ActivePage.CHAT, NavTab.CHATS.toDefaultPage())
        assertEquals(ActivePage.FILES, NavTab.FILES.toDefaultPage())
        assertEquals(ActivePage.TERMINAL, NavTab.TERMINAL.toDefaultPage())
        assertEquals(ActivePage.AUTOMATION, NavTab.TASKS.toDefaultPage())
        assertEquals(ActivePage.MORE, NavTab.MORE.toDefaultPage())

        assertTrue(ActivePage.MORE.isTopLevelTab())
        assertFalse(ActivePage.SETTINGS.isTopLevelTab())
        assertFalse(ActivePage.PLUGINS.isTopLevelTab())
    }

    @Test
    fun selectNavTabRoutesCorrectlyInSinglePaneAndIdeSplit() {
        val dir = createTempDirectory("dsh_wave1_nav").toFile()
        try {
            val ui = AppUiState(AppSettings(showCodingView = true), dir, true)
            ui.chatMode = ChatMode.AGENT
            ui.escalatedToAgent = true

            // Single-pane mode switches activePage directly
            ui.selectNavTab(NavTab.FILES)
            assertEquals(ActivePage.FILES, ui.activePage)
            assertEquals(NavTab.FILES, ui.activeNavTab)

            ui.selectNavTab(NavTab.MORE)
            assertEquals(ActivePage.MORE, ui.activePage)
            ui.activePage = ActivePage.SETTINGS
            assertEquals(ActivePage.MORE, ui.settingsReturnPage)
            ui.closeSettings()
            assertEquals(ActivePage.MORE, ui.activePage)

            ui.activePage = ActivePage.PLUGINS
            assertEquals(ActivePage.MORE, ui.pluginsReturnPage)
            ui.closePlugins()
            assertEquals(ActivePage.MORE, ui.activePage)

            // 2-pane/3-pane IDE mode keeps CHAT mounted on left and switches right tool pane
            ui.ideSplitActive = true
            ui.selectNavTab(NavTab.TERMINAL)
            assertEquals(ActivePage.CHAT, ui.activePage)
            assertEquals(IdeRightTab.TERMINAL, ui.ideRightTab)
            assertEquals(NavTab.TERMINAL, ui.activeNavTab)

            ui.selectNavTab(NavTab.FILES)
            assertEquals(ActivePage.CHAT, ui.activePage)
            assertEquals(IdeRightTab.FILES, ui.ideRightTab)
            assertEquals(NavTab.FILES, ui.activeNavTab)

            // Direct mode MORE never forces Linux runtime
            ui.chatMode = ChatMode.DIRECT
            ui.escalatedToAgent = false
            ui.activePage = ActivePage.MORE
            assertFalse(ui.requiresLinuxRuntime)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun listSaverRoundTrips12FieldsAndRestoresLegacy9FieldState() {
        val dir = createTempDirectory("dsh_wave1_saver").toFile()
        try {
            val ui = AppUiState(AppSettings(), dir, true).apply {
                activePage = ActivePage.MORE
                activePage = ActivePage.SETTINGS
                ideRightTab = IdeRightTab.DIFF_REVIEW
                activeHostId = "remote-1"
                selectedSessionId = "s-42"
            }
            val saved = saveAppUiStateToList(ui)
            assertEquals(12, saved.size)

            val restored = restoreAppUiStateFromList(saved, AppSettings(), dir, true)
            assertEquals(ActivePage.SETTINGS, restored.activePage)
            assertEquals(ActivePage.MORE, restored.settingsReturnPage)
            assertEquals(NavTab.MORE, restored.activeNavTab)
            assertEquals(IdeRightTab.DIFF_REVIEW, restored.ideRightTab)
            assertEquals("remote-1", restored.activeHostId)
            assertEquals("s-42", restored.selectedSessionId)

            // Legacy 9-element list from pre-Wave-1 savedInstanceState
            val legacy9 = listOf("FILES", "local-host", "", "", dir.absolutePath, "p1", "CHAT", "AGENT", "")
            val fromLegacy = restoreAppUiStateFromList(legacy9, AppSettings(), dir, true)
            assertEquals(ActivePage.FILES, fromLegacy.activePage)
            assertEquals(NavTab.FILES, fromLegacy.activeNavTab)
            assertEquals(IdeRightTab.FILES, fromLegacy.ideRightTab)
            assertEquals(ActivePage.CHAT, fromLegacy.settingsReturnPage)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun resolveWindowClassFollowsDS20BreakpointsAndHeightGuard() {
        assertEquals(DshWindowClass.COMPACT, resolveWindowClass(360.dp, 740.dp))
        assertEquals(DshWindowClass.COMPACT, resolveWindowClass(599.dp, 900.dp))
        assertEquals(DshWindowClass.RAIL, resolveWindowClass(600.dp, 800.dp))
        assertEquals(DshWindowClass.RAIL, resolveWindowClass(839.dp, 800.dp))
        // Wide phone landscape (< 480dp height) stays single-pane RAIL instead of cramped 2-pane
        assertEquals(DshWindowClass.RAIL, resolveWindowClass(900.dp, 412.dp))
        assertEquals(DshWindowClass.IDE_TWO_PANE, resolveWindowClass(840.dp, 600.dp))
        assertEquals(DshWindowClass.IDE_TWO_PANE, resolveWindowClass(1199.dp, 800.dp))
        assertEquals(DshWindowClass.IDE_THREE_PANE, resolveWindowClass(1200.dp, 800.dp))
    }

    @Test
    fun readGitBranchHandlesStandardRepoWorktreeAndMissingGit() {
        val dir = createTempDirectory("dsh_wave1_git").toFile()
        try {
            assertNull(readGitBranch(dir))

            val standard = File(dir, "std").apply { mkdirs() }
            File(standard, ".git").mkdirs()
            File(standard, ".git/HEAD").writeText("ref: refs/heads/feat/search\n")
            assertEquals("feat/search", readGitBranch(standard))

            val wtGitDir = File(dir, "wt-meta").apply { mkdirs() }
            File(wtGitDir, "HEAD").writeText("ref: refs/heads/main\n")
            val wt = File(dir, "wt").apply { mkdirs() }
            File(wt, ".git").writeText("gitdir: ${wtGitDir.absolutePath}\n")
            // Valid when both worktree and gitdir live inside workspaceRoot
            assertEquals("main", readGitBranch(wt, workspaceRoot = dir))
            // Rejected when gitdir escapes projectDir/workspaceRoot
            assertNull(readGitBranch(wt, workspaceRoot = wt))

            // Oversized .git file (> 4KB) is rejected safely
            val huge = File(dir, "huge").apply { mkdirs() }
            File(huge, ".git").writeText("gitdir: " + "a".repeat(5000))
            assertNull(readGitBranch(huge, workspaceRoot = dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun collectExplorerEntriesSkipsIgnoredDirsSymlinksAndSortsDirectoriesFirst() {
        val dir = createTempDirectory("dsh_wave1_exp").toFile()
        val outside = createTempDirectory("dsh_wave1_outside").toFile()
        try {
            File(outside, "secret.txt").writeText("top-secret")
            File(dir, ".git").mkdirs()
            File(dir, "node_modules").mkdirs()
            File(dir, "src/components").mkdirs()
            File(dir, "src/App.kt").writeText("fun main() {}")
            File(dir, "README.md").writeText("# Atlas")
            runCatching {
                java.nio.file.Files.createSymbolicLink(File(dir, "escape").toPath(), outside.toPath())
            }

            val entries = collectExplorerEntries(dir)
            assertFalse(entries.any { it.name == ".git" || it.name == "node_modules" })
            assertFalse(entries.any { it.name == "escape" || it.name == "secret.txt" })
            assertEquals("src", entries.first().name)
            assertTrue(entries.first().isDir)
            assertTrue(entries.any { it.name == "App.kt" && it.depth == 1 })
            assertTrue(entries.any { it.name == "README.md" && it.depth == 0 })
        } finally {
            dir.deleteRecursively()
            outside.deleteRecursively()
        }
    }
}
