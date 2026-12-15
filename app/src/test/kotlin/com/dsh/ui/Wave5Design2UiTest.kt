package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import com.dsh.AppUiState
import com.dsh.BackgroundTaskItem
import com.dsh.BackgroundTaskKind
import com.dsh.BackgroundTasksPane
import com.dsh.DevToolsLevel
import com.dsh.DevToolsMiniPanel
import com.dsh.DevToolsState
import com.dsh.InspectedElement
import com.dsh.PendingPluginLaunch
import com.dsh.PendingTaskAction
import com.dsh.PluginChangeNoticeDialog
import com.dsh.PluginLaunchConfirmSheet
import com.dsh.PluginPanesSheet
import com.dsh.R
import com.dsh.TermStatus
import com.dsh.TermTab
import com.dsh.TerminalScreen
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.model.AppSettings
import com.dsh.core.model.SurfaceItem
import com.dsh.core.model.SurfaceKind
import com.dsh.plugin.nativehost.NativeRightPaneTab
import com.dsh.plugin.surface.PluginOverlayContainer
import com.dsh.terminal.TermModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ru-w412dp-h915dp-xxhdpi")
class Wave5Design2UiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @After
    fun tearDown() {
        ScreenLockState.locked = false
    }

    @Test
    fun terminalManualHiddenInputUsesProtectedTextFieldAndSubmitsSecret() {
        val secrets = mutableListOf<String>()
        compose.setContent {
            DshTheme(darkTheme = false) {
                TerminalScreen(
                    tabs = listOf(TermTab("t1", "zsh", false)),
                    activeId = "t1",
                    model = TermModel("t1"),
                    status = TermStatus.Ready,
                    subtitle = "~/workspace",
                    connected = true,
                    writable = true,
                    history = listOf("git status"),
                    fontSize = 13f,
                    toast = rememberToast(),
                    onBack = {},
                    onFont = {},
                    onClear = {},
                    onSelectTab = {},
                    onAddTab = {},
                    onCloseTab = {},
                    onRun = {},
                    onRunSecret = { secrets += it },
                    onStdin = {},
                    onRaw = {},
                    onExplain = {},
                    onCopy = {},
                    onRetryStatus = {},
                    onResize = { _, _ -> },
                )
            }
        }
        compose.waitForIdle()
        val lockToggleDesc = compose.activity.getString(R.string.tm_secret_mode_toggle)
        val bannerText = compose.activity.getString(R.string.tm_secret_banner)
        val showPwdDesc = compose.activity.getString(R.string.tm_secret_show)

        compose.onNode(hasContentDescription(lockToggleDesc)).performClick()
        compose.waitForIdle()

        compose.onNode(hasText(bannerText)).assertExists()
        compose.onNode(hasText("git status")).assertDoesNotExist()

        val field = compose.onNode(hasSetTextAction())
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        field.performTextInput("top-secret-token")
        compose.waitForIdle()

        // Even after toggling visual reveal, TalkBack editableText MUST remain masked bullets.
        compose.onNode(hasContentDescription(showPwdDesc)).performClick()
        compose.waitForIdle()
        val node = field.fetchSemanticsNode()
        assertEquals("•".repeat("top-secret-token".length), node.config[SemanticsProperties.EditableText].text)

        field.performImeAction()
        compose.waitForIdle()

        assertEquals(listOf("top-secret-token"), secrets)
        compose.onNode(hasText(bannerText)).assertDoesNotExist()
    }

    @Test
    fun terminalSettingsAndCloseTabSheetsWork() {
        var fontSet by mutableFloatStateOf(13f)
        var wrapSet by mutableStateOf(true)
        var keysSet by mutableStateOf(true)
        var closedTabId: String? = null
        compose.setContent {
            DshTheme(darkTheme = true) {
                TerminalScreen(
                    tabs = listOf(TermTab("t1", "zsh", false), TermTab("t2", "bash", false)),
                    activeId = "t1",
                    model = TermModel("t1"),
                    status = TermStatus.Ready,
                    subtitle = "~/app",
                    connected = true,
                    writable = true,
                    history = listOf("ls -la"),
                    fontSize = fontSet,
                    wordWrap = wrapSet,
                    onWordWrapChange = { wrapSet = it },
                    showKeysRow = keysSet,
                    onShowKeysRowChange = { keysSet = it },
                    onFontChange = { fontSet = it },
                    toast = rememberToast(),
                    onBack = {},
                    onFont = {},
                    onClear = {},
                    onSelectTab = {},
                    onAddTab = {},
                    onCloseTab = { closedTabId = it },
                    onRun = {},
                    onStdin = {},
                    onRaw = {},
                    onExplain = {},
                    onCopy = {},
                    onRetryStatus = {},
                    onResize = { _, _ -> },
                )
            }
        }
        compose.waitForIdle()

        // 22-4 Terminal settings sheet
        compose.onNode(hasContentDescription(compose.activity.getString(R.string.tm_settings_title))).performClick()
        compose.waitForIdle()
        compose.onNode(hasContentDescription(compose.activity.getString(R.string.tm_settings_font_inc))).performClick()
        compose.onNode(hasText(compose.activity.getString(R.string.tm_settings_word_wrap))).performClick()
        compose.onNode(hasText(compose.activity.getString(R.string.tm_settings_keys_row))).performClick()
        compose.waitForIdle()
        assertEquals(14f, fontSet, 0.01f)
        assertEquals(false, wrapSet)
        assertEquals(false, keysSet)

        compose.onNode(hasContentDescription(compose.activity.getString(com.dsh.core.designsystem.R.string.ds_close))).performClick()
        compose.waitForIdle()

        // 59-1 Close tab confirmation sheet
        compose.onNode(hasContentDescription(compose.activity.getString(R.string.tm_tab_close))).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(compose.activity.getString(R.string.tm_close_tab_title))).assertExists()
        compose.onNode(hasText(compose.activity.getString(R.string.tm_tab_close))).performClick()
        compose.waitForIdle()
        assertEquals("t1", closedTabId)
    }

    @Test
    fun devToolsMiniPanelSwitchesTabsShowsComputedStylesAndSendsToChat() {
        val state = DevToolsState().apply {
            inspectedElement = InspectedElement(
                selector = "main > h1.hero",
                tag = "h1",
                outerHtml = "<h1 class=\"hero\">DSH 2.0</h1>",
                x = 0f,
                y = 0f,
                width = 320f,
                height = 48f,
                viewportWidth = 390f,
                viewportHeight = 844f,
                fontSize = "32px",
                color = "rgb(19, 21, 27)",
            )
            record(DevToolsLevel.ERROR, "TypeError: undefined", "app.js", 42)
            panelOpen = true
        }
        var sentMarkdown: String? = null
        compose.setContent {
            DshTheme {
                DevToolsMiniPanel(
                    pageUrl = "http://127.0.0.1:5173",
                    state = state,
                    onSendToChat = { sentMarkdown = it },
                    onClose = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("main > h1.hero")).assertExists()

        compose.onNode(hasText(compose.activity.getString(R.string.dt_tab_styles))).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("32px")).assertExists()
        compose.onNode(hasText("rgb(19, 21, 27)")).assertExists()

        compose.onNode(hasText(compose.activity.getString(R.string.dt_send_to_chat))).performClick()
        compose.waitForIdle()
        assertTrue(sentMarkdown?.contains("### DevTools Mini") == true)
        assertTrue(sentMarkdown?.contains("main > h1.hero") == true)
    }

    @Test
    fun backgroundTasksPaneFiltersAndDispatchesActions() {
        var openedUrl: String? = null
        var openedPendingId: String? = null
        var notifOpened = false
        val items = listOf(
            BackgroundTaskItem(
                id = "dev1",
                kind = BackgroundTaskKind.DEV_SERVER,
                title = "Vite dev server",
                subtitle = "shell",
                active = true,
                devServerUrl = "http://localhost:5173",
            ),
            BackgroundTaskItem(
                id = "done1",
                kind = BackgroundTaskKind.SHELL_JOB,
                title = "Finished build",
                subtitle = "build",
                active = false,
                elapsedText = "01:12",
            ),
        )
        val pending = listOf(
            PendingTaskAction("ap1", "git push", "Запрос на запуск команды", "s1"),
        )
        compose.setContent {
            DshTheme {
                BackgroundTasksPane(
                    items = items,
                    pendingActions = pending,
                    onOpenSession = {},
                    onOpenUrl = { openedUrl = it },
                    onOpenJobOutput = {},
                    onKillJob = {},
                    onOpenPendingAction = { openedPendingId = it.id },
                    onOpenNotificationSettings = { notifOpened = true },
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Vite dev server")).assertExists()
        compose.onNode(hasText(compose.activity.getString(R.string.bg_tasks_open_arrow))).performClick()
        compose.onNode(hasText("git push")).performClick()
        compose.onNode(hasText(compose.activity.getString(R.string.bg_tasks_notif_settings))).performClick()
        compose.waitForIdle()

        assertEquals("http://localhost:5173", openedUrl)
        assertEquals("ap1", openedPendingId)
        assertTrue(notifOpened)

        compose.onNode(hasText(compose.activity.getString(R.string.bg_tasks_done))).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Finished build")).assertExists()
    }

    @Test
    fun pluginChangeNoticeDialogHandlesNormalAndErrorModes() {
        val ui = AppUiState(AppSettings(), compose.activity.cacheDir, false).apply {
            pluginChangeTitle = "Terminal"
            pluginChangeNotice = listOf("Restart required")
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            DshTheme {
                PluginChangeNoticeDialog(ui = ui, scope = scope)
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText(compose.activity.getString(R.string.restart_needed_title))).assertExists()
        compose.onNode(hasText("Terminal")).assertExists()

        compose.runOnIdle { ui.pluginRestartError = "Host exited with code 1" }
        compose.waitForIdle()
        compose.onNode(hasText(compose.activity.getString(R.string.restart_failed_title))).assertExists()
        compose.onNode(hasText("Host exited with code 1")).assertExists()
        compose.onNode(hasText(compose.activity.getString(R.string.restart_retry))).assertExists()
    }

    @Test
    fun pluginLaunchConfirmSheetDisplaysDetailsAndConfirms() {
        var confirmed = false
        compose.setContent {
            DshTheme {
                PluginLaunchConfirmSheet(
                    pending = PendingPluginLaunch("p1", "Custom Tool", "v1.2 · Community", "Adds extra commands"),
                    onConfirm = { confirmed = true },
                    onDismiss = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Custom Tool")).assertExists()
        compose.onNode(hasText("Adds extra commands")).assertExists()
        compose.onNode(hasText(compose.activity.getString(R.string.plugin_launch_open))).performClick()
        compose.waitForIdle()
        assertTrue(confirmed)
    }

    @Test
    fun screenLockSuppressesPluginOverlayAndPluginPanesSheet() {
        ScreenLockState.locked = true
        compose.setContent {
            DshTheme {
                PluginOverlayContainer(
                    item = SurfaceItem("demo.plugin", "overlay", title = "Secret Overlay", kind = SurfaceKind.OVERLAY),
                    hostPort = 0,
                    onClose = {},
                )
                PluginPanesSheet(
                    tabs = listOf(NativeRightPaneTab("k1", "Secret Pane") { Text("Pane body") }),
                    entries = emptyList(),
                    onDismiss = {},
                )
            }
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText("Secret Overlay")).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasText("Secret Pane")).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasText("Pane body")).fetchSemanticsNodes().isEmpty())
    }
}
