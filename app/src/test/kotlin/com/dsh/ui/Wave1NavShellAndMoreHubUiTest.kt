package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.dsh.AccountBonusDialogContent
import com.dsh.ActivePage
import com.dsh.AppRuntimeUiState
import com.dsh.AppUiState
import com.dsh.BridgeUpdateDialogContent
import com.dsh.IdeCommandPaletteDialog
import com.dsh.IdeTopWorkspaceBar
import com.dsh.MainAppShell
import com.dsh.MoreHubContent
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.model.AccountBonusInfo
import com.dsh.core.model.AppSettings
import com.dsh.core.model.ChatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ru-w390dp-h844dp-xxhdpi")
class Wave1NavShellAndMoreHubUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun resetLockState() {
        ScreenLockState.locked = false
    }

    @Test
    fun moreHubRendersLiveWorkspaceAndDispatchesAllActions() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            DshTheme {
                MoreHubContent(
                    workspaceLabel = "Atlas",
                    gitBranch = "feat/search",
                    hostStatusText = "Host подключён",
                    enabledPluginsCount = 3,
                    memoryFactCount = 12,
                    bookmarkCount = 7,
                    versionName = "2.1.2",
                    onOpenDrawer = { clicks += "drawer" },
                    onOpenExtensions = { clicks += "ext" },
                    onOpenCommands = { clicks += "cmd" },
                    onOpenMemory = { clicks += "mem" },
                    onOpenBookmarks = { clicks += "bm" },
                    onOpenSettings = { clicks += "set" },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Ещё").assertIsDisplayed()
        compose.onNodeWithText("feat/search   /   Host подключён").assertIsDisplayed()
        compose.onNodeWithText("2.1.2").assertExists()

        compose.onNodeWithText("Расширения").performScrollTo().performClick()
        compose.onNodeWithText("Команды").performScrollTo().performClick()
        compose.onNodeWithText("Память").performScrollTo().performClick()
        compose.onNodeWithText("Закладки").performScrollTo().performClick()
        compose.onNodeWithText("Настройки").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(listOf("ext", "cmd", "mem", "bm", "set"), clicks)
    }

    @Test
    fun commandPaletteShowsEmptyStateAndClearsSearch() {
        val dir = createTempDirectory("dsh_wave1_palette").toFile()
        var dismissed = false
        try {
            val ui = AppUiState(AppSettings(showCodingView = true), dir, true).apply {
                chatMode = ChatMode.AGENT
            }
            assertTrue(ui.effectiveCodingMode)
            compose.setContent {
                DshTheme(darkTheme = true) {
                    IdeCommandPaletteDialog(
                        ui = ui,
                        sessions = emptyList(),
                        directSessions = emptyList(),
                        terminalSupported = true,
                        onDismiss = { dismissed = true },
                    )
                }
            }
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).performTextInput("несуществующая-команда-xyz")
            compose.waitForIdle()
            compose.onNodeWithText("Попробуйте часть названия.").assertIsDisplayed()
            compose.onNodeWithText("Очистить поиск").assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Попробуйте часть названия.").assertDoesNotExist()
            compose.onNodeWithText("Новый чат").assertIsDisplayed()
            compose.onNodeWithText("Открыть браузер").assertExists()
            compose.onNodeWithText("Настройки").assertExists()

            compose.onNode(hasSetTextAction()).performTextInput("браузер")
            compose.waitForIdle()
            compose.onNodeWithText("Открыть браузер").assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals("http://127.0.0.1:5173", ui.browser?.url)
            assertTrue(dismissed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bridgeUpdateAndAccountBonusAndIdeTopBarRenderInDS20() {
        var updated = false
        compose.setContent {
            DshTheme {
                BridgeUpdateDialogContent(
                    installedVersion = "7",
                    latestVersion = "8",
                    busy = false,
                    status = null,
                    error = null,
                    onDismiss = {},
                    onUpdate = { updated = true },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Клиент Host").assertIsDisplayed()
        compose.onNodeWithText("Обновить").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertTrue(updated)
    }

    @Test
    fun accountBonusDialogAcknowledgesCleanly() {
        var acked = false
        compose.setContent {
            DshTheme {
                AccountBonusDialogContent(
                    bonuses = listOf(AccountBonusInfo("ord-1", "Бонус зачислен", "Баланс обновится в разделе «Модели и ключи».")),
                    onAcknowledge = { acked = true },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Бонус зачислен").assertIsDisplayed()
        compose.onNodeWithText("Понятно").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertTrue(acked)
    }

    @Test
    @Config(qualifiers = "ru-w1280dp-h800dp-xxhdpi")
    fun ideTopWorkspaceBarShowsBranchCtrlKAndLocalHost() {
        var paletteOpened = false
        compose.setContent {
            DshTheme {
                IdeTopWorkspaceBar(
                    workspaceLabel = "Atlas",
                    gitBranch = "main",
                    hostLive = true,
                    onOpenDrawer = {},
                    onOpenCommandPalette = { paletteOpened = true },
                    onOpenSettings = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("main").assertIsDisplayed()
        compose.onNodeWithText("Локальный Host").assertIsDisplayed()
        compose.onNodeWithText("Ctrl + K").performClick()
        compose.waitForIdle()
        assertTrue(paletteOpened)
    }

    @Test
    @Config(qualifiers = "ru-w840dp-h840dp-xxhdpi")
    fun mainAppShellPreservesChildStateAcrossCompactToRailRotation() {
        val dir = createTempDirectory("dsh_wave1_shell").toFile()
        try {
            val ui = AppUiState(AppSettings(), dir, true).apply { activePage = ActivePage.MORE }
            val runtimeUi = AppRuntimeUiState(false, 0f to "")
            var landscape by mutableStateOf(false)
            compose.setContent {
                DshTheme {
                    Box(Modifier.requiredSize(if (landscape) 800.dp else 390.dp, if (landscape) 412.dp else 800.dp)) {
                        MainAppShell(
                            ui = ui,
                            runtimeUi = runtimeUi,
                            activeWorkspace = dir,
                            activeWorkspaceFolderPath = dir.absolutePath,
                            workspaceLabel = "Atlas",
                            hostLive = true,
                            hasActiveMessages = false,
                            unreadChatsCount = 0,
                            activeTasksCount = 0,
                            moreBadgeCount = 0,
                            drawerOrSheetOpen = false,
                            onOpenDrawer = {},
                            onBottomNavVisibleChanged = {},
                        ) { _, _ ->
                            var counter by remember { mutableIntStateOf(0) }
                            Text("state-$counter")
                            androidx.compose.material3.TextButton(onClick = { counter += 1 }) {
                                Text("inc")
                            }
                        }
                    }
                }
            }
            compose.waitForIdle()
            compose.onNodeWithText("inc").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("state-1").assertIsDisplayed()

            compose.runOnIdle { landscape = true }
            compose.waitForIdle()
            compose.onNodeWithText("state-1").assertIsDisplayed()
        } finally {
            dir.deleteRecursively()
        }
    }
}
