package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.dsh.AccountBonusDialogContent
import com.dsh.AppUiState
import com.dsh.BridgeUpdateDialogContent
import com.dsh.IdeCommandPaletteDialog
import com.dsh.IdeTopWorkspaceBar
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
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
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
        compose.onNodeWithText("Ещё").assertIsDisplayed()
        compose.onNodeWithText("feat/search   /   Host подключён").assertIsDisplayed()
        compose.onNodeWithText("2.1.2").assertExists()

        compose.onNodeWithText("Расширения").performScrollTo().performClick()
        compose.onNodeWithText("Команды").performScrollTo().performClick()
        compose.onNodeWithText("Память").performScrollTo().performClick()
        compose.onNodeWithText("Закладки").performScrollTo().performClick()
        compose.onNodeWithText("Настройки").performScrollTo().performClick()

        assertEquals(listOf("ext", "cmd", "mem", "bm", "set"), clicks)
    }

    @Test
    fun commandPaletteShowsEmptyStateAndClearsSearch() {
        val ui = AppUiState(AppSettings(showCodingView = true), File("/tmp"), true)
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
        compose.onNode(hasSetTextAction()).performTextInput("несуществующая-команда-xyz")
        compose.onNodeWithText("Попробуйте часть названия.").assertIsDisplayed()
        compose.onNodeWithText("Очистить поиск").performClick()
        compose.onNodeWithText("Настройки").assertIsDisplayed()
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
        compose.onNodeWithText("Клиент Host").assertIsDisplayed()
        compose.onNodeWithText("Обновить").performClick()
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
        compose.onNodeWithText("Бонус зачислен").assertIsDisplayed()
        compose.onNodeWithText("Понятно").performClick()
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
        compose.onNodeWithText("main").assertIsDisplayed()
        compose.onNodeWithText("Локальный Host").assertIsDisplayed()
        compose.onNodeWithText("Ctrl + K").performClick()
        assertTrue(paletteOpened)
    }
}
