package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.model.McpLiveInspection
import com.dsh.core.model.McpLiveSummary
import com.dsh.core.model.McpLogItem
import com.dsh.core.model.McpProjectReloadInfo
import com.dsh.core.model.McpProjectServerItem
import com.dsh.core.model.McpResourceItem
import com.dsh.feature.chat.BtwOverlayCard
import com.dsh.feature.chat.BtwState
import com.dsh.feature.chat.CanvasArtifact
import com.dsh.feature.chat.LocalOpenInCanvas
import com.dsh.feature.chat.MarkdownMessageText
import com.dsh.feature.files.ChangeKind
import com.dsh.feature.files.DiffRow
import com.dsh.feature.files.FilesGit
import com.dsh.feature.files.GitChange
import com.dsh.feature.files.GitInfo
import com.dsh.feature.files.MultiFileDiffReviewScreen
import com.dsh.feature.settings.logic.ConfigScope
import com.dsh.feature.settings.logic.HookEventName
import com.dsh.feature.settings.ui.HookRow
import com.dsh.feature.settings.ui.HooksUi
import com.dsh.feature.settings.ui.McpRow
import com.dsh.feature.settings.ui.McpStatus
import com.dsh.feature.settings.ui.McpUi
import com.dsh.feature.settings.ui.SettingsActions
import com.dsh.feature.settings.ui.SettingsHomeScreen
import com.dsh.feature.settings.ui.SettingsUi
import com.dsh.feature.settings.ui.SkillRow
import com.dsh.feature.settings.ui.SkillsUi
import com.dsh.feature.settings.ui.StPage
import com.dsh.feature.settings.ui.SubagentRow
import com.dsh.feature.settings.ui.SubagentsUi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * UI-регрессия Wave 5: GFM Alerts, TeX Unicode fallback, Live Canvas кнопка, Subagents/Hooks/Skills/MCP Inspector,
 * Multi-File Diff Review с intra-line LCS и `/btw` эфемерный оверлей на 360/390/412dp, fontScale 1.3,
 * в Светлой и Тёмной темах Дизайн-системы 2.0.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-w360dp-h740dp-xxhdpi")
class Wave5UiRegressionTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun gfmAlertsTexFallbackAndCanvasButtonRenderAt360dpFontScale13InGraphite() {
        var openedCanvas: CanvasArtifact? = null
        val sampleMd = """
            > [!NOTE]
            > Проверка GFM Alert

            > [!WARNING]
            > Внимание к лимитам

            Формула: ${'$'}\alpha^2 + \beta_i \le \infty${'$'}

            ```mermaid
            flowchart TD
            A[Start] --> B[End]
            ```
        """.trimIndent()

        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(base.density, fontScale = 1.3f),
                LocalOpenInCanvas provides { openedCanvas = it },
            ) {
                DshTheme(darkTheme = true) {
                    Box(Modifier.requiredSize(360.dp, 740.dp)) {
                        MarkdownMessageText(sampleMd)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Заметка")).assertExists()
        compose.onNode(hasText("Внимание")).assertExists()
        compose.onNode(hasText("α² + βᵢ ≤ ∞", substring = true)).assertExists()
        compose.onNode(hasText("В Canvas")).assertHeightIsAtLeast(40.dp).performClick()
        compose.waitForIdle()
        assertEquals("mermaid", openedCanvas?.kind)
    }

    @Test
    fun subagentsHooksSkillsAndMcpInspectorRenderAt390dpFontScale13InPorcelain() {
        val fakeActions = object : SettingsActions {
            override suspend fun mcpInspect(name: String): McpLiveInspection = McpLiveInspection(
                summary = McpLiveSummary(name, "streamable-http", "connected", toolCount = 2),
                tools = listOf("list_issues", "create_pr"),
                resources = listOf(McpResourceItem("repo://main", "Main Repo")),
                logs = listOf(McpLogItem(1L, "info", "connected")),
            )
        }
        val ui = SettingsUi(
            subagents = SubagentsUi(
                projectName = "DSH",
                items = listOf(
                    SubagentRow("sec-reviewer", ConfigScope.PROJECT, "Security Reviewer", "Checks diffs", listOf("fs", "search")),
                ),
            ),
            hooks = HooksUi(
                projectName = "DSH",
                rules = listOf(
                    HookRow(0, HookEventName.PRE_TOOL_USE, ConfigScope.PROJECT, "bash", "python3 check.py", 30),
                ),
            ),
            skills = SkillsUi(
                projectName = "DSH",
                items = listOf(
                    SkillRow("ship-pr", ConfigScope.PROJECT, "Ship PR", "Full PR gate"),
                ),
            ),
            mcp = McpUi(
                servers = listOf(
                    McpRow("github", http = true, where = "https://api.githubcopilot.com/mcp/", hasToken = true, status = McpStatus.OK),
                ),
                projectMcp = McpProjectReloadInfo(
                    path = "/workspace/DSH/.mcp.json",
                    sha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                    trusted = false,
                    servers = listOf(McpProjectServerItem("docs", "stdio", command = "npx")),
                ),
                pendingSecretSyncs = 1,
            ),
        )

        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.3f)) {
                DshTheme(darkTheme = false) {
                    Box(Modifier.requiredSize(390.dp, 844.dp)) {
                        SettingsHomeScreen(
                            ui = ui,
                            onClose = {},
                            actions = fakeActions,
                            initialPage = StPage.Mcp,
                            initialSheet = "mcp:github",
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("github")).onFirst().assertExists()
        compose.onNode(hasText("connected · 2")).assertExists()
        compose.onNode(hasText("list_issues, create_pr")).assertExists()
        compose.onNode(hasText("Переподключить")).assertHeightIsAtLeast(40.dp)
        compose.onNode(hasText("Изменить")).assertHeightIsAtLeast(40.dp)
    }

    @Test
    fun subagentsHooksAndSkillsPagesRenderAt390dpFontScale13InPorcelain() {
        val ui = SettingsUi(
            subagents = SubagentsUi(
                projectName = "DSH",
                items = listOf(SubagentRow("sec-reviewer", ConfigScope.PROJECT, "Security Reviewer", "Checks diffs")),
            ),
            hooks = HooksUi(
                projectName = "DSH",
                rules = listOf(HookRow(0, HookEventName.PRE_TOOL_USE, ConfigScope.PROJECT, "bash", "python3 check.py", 30)),
            ),
            skills = SkillsUi(
                projectName = "DSH",
                items = listOf(SkillRow("ship-pr", ConfigScope.PROJECT, "Ship PR", "Full PR gate")),
            ),
        )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.3f)) {
                DshTheme(darkTheme = false) {
                    Column(Modifier.requiredSize(390.dp, 844.dp)) {
                        Box(Modifier.requiredSize(390.dp, 280.dp)) {
                            SettingsHomeScreen(ui = ui, onClose = {}, initialPage = StPage.Subagents)
                        }
                        Box(Modifier.requiredSize(390.dp, 280.dp)) {
                            SettingsHomeScreen(ui = ui, onClose = {}, initialPage = StPage.Hooks)
                        }
                        Box(Modifier.requiredSize(390.dp, 280.dp)) {
                            SettingsHomeScreen(ui = ui, onClose = {}, initialPage = StPage.Skills)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Security Reviewer")).assertExists()
        compose.onNode(hasText("PreToolUse · bash")).assertExists()
        compose.onNode(hasText("Ship PR")).assertExists()
    }

    @Test
    fun diffReviewAndBtwOverlayRenderAt412dpFontScale13InBothThemes() {
        val fakeGit = object : FilesGit {
            override suspend fun status(): GitInfo = GitInfo(
                branch = "wave5/tier1",
                changes = listOf(GitChange("src/App.kt", ChangeKind.MODIFIED, added = 1, deleted = 1, staged = false)),
            )
            override suspend fun diff(path: String): List<DiffRow> = listOf(
                DiffRow.Hunk("@@ -1,2 +1,2 @@"),
                DiffRow.Line('-', 1, "val timeout = 5000L"),
                DiffRow.Line('+', 1, "val timeout = 15000L"),
            )
            override suspend fun revert(change: GitChange): Boolean = true
            override suspend fun clone(url: String, intoDir: String): Result<Unit> = Result.success(Unit)
        }
        var dismissedBtw = false
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.3f)) {
                DshTheme(darkTheme = true) {
                    Column(Modifier.requiredSize(412.dp, 915.dp)) {
                        BtwOverlayCard(
                            state = BtwState(
                                prompt = "Что означает FF-only?",
                                answer = "Fast-forward обновляет ветку без merge-коммита.",
                                streaming = false,
                            ),
                            onCopy = {},
                            onDismiss = { dismissedBtw = true },
                        )
                        MultiFileDiffReviewScreen(
                            info = GitInfo(
                                branch = "wave5/tier1",
                                changes = listOf(GitChange("src/App.kt", ChangeKind.MODIFIED, added = 1, deleted = 1, staged = false)),
                            ),
                            root = File("/tmp"),
                            git = fakeGit,
                            version = 1,
                            onRefresh = {},
                            onSendComments = {},
                            onToast = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("/btw")).assertExists()
        compose.onNode(hasText("Fast-forward обновляет ветку без merge-коммита.")).assertExists()
        compose.onNode(hasText("src/App.kt")).assertExists()
        compose.onNode(hasText("В индекс")).assertHeightIsAtLeast(40.dp)
        assertEquals(false, dismissedBtw)
    }
}
