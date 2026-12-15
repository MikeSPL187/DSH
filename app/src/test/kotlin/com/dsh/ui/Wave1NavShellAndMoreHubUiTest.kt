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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import android.os.Looper
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-w390dp-h844dp-xxhdpi")
class Wave1NavShellAndMoreHubUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun resetLockState() {
        ScreenLockState.locked = false
    }

    private fun advanceAndIdle(millis: Long = 500L) {
        compose.mainClock.advanceTimeBy(millis)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun withManualClock(block: () -> Unit) {
        compose.mainClock.autoAdvance = false
        try {
            block()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun moreHubRendersLiveWorkspaceAndDispatchesAllActions() {
        val clicks = mutableListOf<String>()
        withManualClock {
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
            advanceAndIdle()
            compose.onNodeWithText("Ещё").assertIsDisplayed()
            compose.onNodeWithText("feat/search   /   Host подключён").assertIsDisplayed()
            compose.onNodeWithText("2.1.2").assertExists()

            compose.onNodeWithText("Расширения").performScrollTo().performClick()
            advanceAndIdle(200L)
            compose.onNodeWithText("Команды").performScrollTo().performClick()
            advanceAndIdle(200L)
            compose.onNodeWithText("Память").performScrollTo().performClick()
            advanceAndIdle(200L)
            compose.onNodeWithText("Закладки").performScrollTo().performClick()
            advanceAndIdle(200L)
            compose.onNodeWithText("Настройки").performScrollTo().performClick()
            advanceAndIdle(200L)

            assertEquals(listOf("ext", "cmd", "mem", "bm", "set"), clicks)
        }
    }

    @Test
    fun commandPaletteShowsEmptyStateAndClearsSearch() {
        val dir = createTempDirectory("dsh_wave1_palette").toFile()
        try {
            val ui = AppUiState(AppSettings(showCodingView = true), dir, true)
            withManualClock {
                compose.setContent {
                    DshTheme(darkTheme = true) {
                        IdeCommandPaletteDialog(
                            ui = ui,
                            sessions = emptyList(),
                            directSessions = emptyList(),
                            terminalSupported = true,
                            onDismiss = {},
                        )
                    }
                }
                advanceAndIdle(600L)
                compose.onNode(hasSetTextAction()).performTextInput("несуществующая-команда-xyz")
                advanceAndIdle(400L)
                compose.onNodeWithText("Попробуйте часть названия.").assertIsDisplayed()
                compose.onNodeWithText("Очистить поиск").performClick()
                advanceAndIdle(400L)
                compose.onNodeWithText("Настройки").assertIsDisplayed()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bridgeUpdateAndAccountBonusAndIdeTopBarRenderInDS20() {
        var updated = false
        withManualClock {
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
            advanceAndIdle(600L)
            compose.onNodeWithText("Клиент Host").assertIsDisplayed()
            compose.onNodeWithText("Обновить").performClick()
            advanceAndIdle(200L)
            assertTrue(updated)
        }
    }

    @Test
    fun accountBonusDialogAcknowledgesCleanly() {
        var acked = false
        withManualClock {
            compose.setContent {
                DshTheme {
                    AccountBonusDialogContent(
                        bonuses = listOf(AccountBonusInfo("ord-1", "Бонус зачислен", "Баланс обновится в разделе «Модели и ключи».")),
                        onAcknowledge = { acked = true },
                    )
                }
            }
            advanceAndIdle(600L)
            compose.onNodeWithText("Бонус зачислен").assertIsDisplayed()
            compose.onNodeWithText("Понятно").performClick()
            advanceAndIdle(200L)
            assertTrue(acked)
        }
    }

    @Test
    @Config(qualifiers = "ru-w1280dp-h800dp-xxhdpi")
    fun ideTopWorkspaceBarShowsBranchCtrlKAndLocalHost() {
        var paletteOpened = false
        withManualClock {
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
            advanceAndIdle()
            compose.onNodeWithText("main").assertIsDisplayed()
            compose.onNodeWithText("Локальный Host").assertIsDisplayed()
            compose.onNodeWithText("Ctrl + K").performClick()
            advanceAndIdle(200L)
            assertTrue(paletteOpened)
        }
    }

    @Test
    fun mainAppShellPreservesChildStateAcrossCompactToRailRotation() {
        val dir = createTempDirectory("dsh_wave1_shell").toFile()
        try {
            val ui = AppUiState(AppSettings(), dir, true).apply { activePage = ActivePage.MORE }
            val runtimeUi = AppRuntimeUiState(false, 0f to "")
            var landscape by mutableStateOf(false)
            withManualClock {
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
                advanceAndIdle()
                compose.onNodeWithText("inc").performClick()
                advanceAndIdle(200L)
                compose.onNodeWithText("state-1").assertIsDisplayed()

                compose.runOnUiThread { landscape = true }
                advanceAndIdle()
                compose.onNodeWithText("state-1").assertIsDisplayed()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
