package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.feature.settings.logic.AutoFreq
import com.dsh.feature.settings.logic.AutoRun
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.ui.AutoProject
import com.dsh.feature.settings.ui.AutomationActions
import com.dsh.feature.settings.ui.AutomationHomeScreen
import com.dsh.feature.settings.ui.ExpensesPeriodUi
import com.dsh.feature.settings.ui.ExpensesProviderUi
import com.dsh.feature.settings.ui.ExpensesSessionUi
import com.dsh.feature.settings.ui.ExpensesUi
import com.dsh.feature.settings.ui.HostRunningJobUi
import com.dsh.feature.settings.ui.PluginCall
import com.dsh.feature.settings.ui.PluginUi
import com.dsh.feature.settings.ui.PluginsActions
import com.dsh.feature.settings.ui.PluginsHomeScreen
import com.dsh.feature.settings.ui.SettingsActions
import com.dsh.feature.settings.ui.SettingsHomeScreen
import com.dsh.feature.settings.ui.SettingsUi
import com.dsh.feature.settings.ui.StPage
import com.dsh.feature.settings.ui.ToolCallUi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ru-w412dp-h915dp-xxhdpi")
class Wave6Design2SettingsUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setup() {
        ScreenLockState.locked = false
    }

    @After
    fun tearDown() {
        ScreenLockState.locked = false
    }

    @Test
    fun appearancePageRendersStrictlyThreeThemesWithoutAmoledOrLegacyNames() {
        var pickedTheme = ""
        var devMode: Boolean? = null
        compose.setContent {
            DshTheme {
                SettingsHomeScreen(
                    ui = SettingsUi(theme = "light"),
                    onClose = {},
                    initialPage = StPage.Look,
                    actions = object : SettingsActions {
                        override fun setTheme(value: String) { pickedTheme = value }
                        override fun setDeveloperMode(on: Boolean) { devMode = on }
                    },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Светлая").assertIsDisplayed()
        compose.onNodeWithText("Тёмная").assertIsDisplayed()
        compose.onNodeWithText("Системная").assertIsDisplayed()
        compose.onNode(hasText("AMOLED", substring = true, ignoreCase = true)).assertDoesNotExist()
        compose.onNode(hasText("Фарфор", substring = true, ignoreCase = true)).assertDoesNotExist()
        compose.onNode(hasText("Графит", substring = true, ignoreCase = true)).assertDoesNotExist()

        compose.onNodeWithText("Тёмная").performClick()
        compose.onNodeWithText("Режим разработчика").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("dark", pickedTheme)
        assertEquals(true, devMode)
    }

    @Test
    fun accessibilityPageUpdatesPrefsAndOpensKeyboardShortcutsSheet() {
        var scale = 100
        var hc = false
        var rm = false
        var announce = true
        compose.setContent {
            DshTheme {
                SettingsHomeScreen(
                    ui = SettingsUi(textScalePercent = 100, highContrast = false, reducedMotion = false, announceSummaries = true),
                    onClose = {},
                    initialPage = StPage.Accessibility,
                    actions = object : SettingsActions {
                        override fun setTextScalePercent(percent: Int) { scale = percent }
                        override fun setHighContrast(on: Boolean) { hc = on }
                        override fun setReducedMotion(on: Boolean) { rm = on }
                        override fun setAnnounceSummaries(on: Boolean) { announce = on }
                    },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Высокий контраст").performScrollTo().performClick()
        compose.onNodeWithText("Уменьшить движение").performScrollTo().performClick()
        compose.onNodeWithText("Озвучивать сводки").performScrollTo().performClick()
        compose.onNodeWithText("Навигация с клавиатуры").performScrollTo().performClick()
        compose.waitForIdle()

        assertTrue(hc)
        assertTrue(rm)
        assertFalse(announce)
        assertEquals(100, scale)
        compose.onNodeWithText("Горячие клавиши").assertIsDisplayed()
        compose.onNodeWithText("Ctrl + K").assertExists()
    }

    @Test
    fun expensesPageSwitchesTodayWeekAndMonthTabs() {
        val expenses = ExpensesUi(
            today = ExpensesPeriodUi(
                totalLabel = "≈ $0.42 USD",
                tokensLabel = "12.0K",
                requests = 3,
                providers = listOf(ExpensesProviderUi("DeepSeek", "≈ $0.42 USD", "12.0K tok", 1f)),
                sessions = listOf(ExpensesSessionUi("s1", "Refactor UI", "3 req · 12:15", "≈ $0.42 USD", "12.0K tok")),
            ),
            week = ExpensesPeriodUi(
                totalLabel = "≈ $2.15 USD",
                tokensLabel = "64.0K",
                requests = 14,
                providers = listOf(ExpensesProviderUi("DeepSeek", "≈ $2.15 USD", "64.0K tok", 1f)),
            ),
            month = ExpensesPeriodUi(
                totalLabel = "≈ $8.90 USD",
                tokensLabel = "250.0K",
                requests = 52,
                providers = listOf(ExpensesProviderUi("DeepSeek", "≈ $8.90 USD", "250.0K tok", 1f)),
            ),
        )
        compose.setContent {
            DshTheme {
                SettingsHomeScreen(ui = SettingsUi(expenses = expenses), onClose = {}, initialPage = StPage.Expenses)
            }
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("≈ $0.42 USD")).onFirst().assertIsDisplayed()
        compose.onNodeWithText("Refactor UI").assertExists()

        compose.onNodeWithText("Неделя").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasText("≈ $2.15 USD")).onFirst().assertIsDisplayed()

        compose.onNodeWithText("Месяц").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasText("≈ $8.90 USD")).onFirst().assertIsDisplayed()
    }

    @Test
    fun settingsInstantSearchNavigatesToAccessibilityAndToolsPageOpensToolLog() {
        compose.setContent {
            DshTheme {
                SettingsHomeScreen(
                    ui = SettingsUi(
                        hostRunning = true,
                        toolLogCount = 1,
                        recentToolCalls = listOf(ToolCallUi("git_status", "Host", 25L, true, "14:10", "clean")),
                    ),
                    onClose = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("инструменты")
        compose.waitForIdle()
        compose.onNodeWithText("Инструменты").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Журнал вызовов инструментов").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("git_status").assertIsDisplayed()
    }

    @Test
    fun hostStopConfirmationSheetListsRunningJobsAndConfirmsStop() {
        var stopped = false
        compose.setContent {
            DshTheme {
                SettingsHomeScreen(
                    ui = SettingsUi(
                        hostRunning = true,
                        automationsOn = 2,
                        runningHostJobs = listOf(HostRunningJobUi("j1", "vite dev", "localhost:5173")),
                    ),
                    onClose = {},
                    initialPage = StPage.Host,
                    actions = object : SettingsActions {
                        override suspend fun setHostRunning(run: Boolean): Boolean {
                            if (!run) stopped = true
                            return true
                        }
                    },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Остановить").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Остановить Host?").assertIsDisplayed()
        compose.onNodeWithText("vite dev").assertExists()
        assertFalse(stopped)

        compose.onNodeWithText("Отмена").performClick()
        compose.waitForIdle()
        assertFalse(stopped)

        compose.onNodeWithText("Остановить").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Остановить Host?").assertIsDisplayed()
        // Фоновый экран скрыт через dshHideBehindOverlay, поэтому в дереве семантики остаётся кнопка листа:
        compose.onNodeWithText("Остановить").performClick()
        compose.waitForIdle()
        assertTrue(stopped)
    }

    @Test
    fun automationPreservesPickedProjectAndModelAcrossScheduleAndTimeChanges() {
        var items by mutableStateOf(
            listOf(
                Automation(
                    id = "au-1",
                    name = "Утренняя сводка",
                    freq = AutoFreq.Daily,
                    time = "09:00",
                    project = "/proj/a",
                    model = "DeepSeek",
                    prompt = "Сводка",
                ),
            ),
        )
        var lastSaved: Automation? = null
        val actions = object : AutomationActions {
            override fun updateExisting(a: Automation): Boolean {
                lastSaved = a
                items = items.map { if (it.id == a.id) a else it }
                return true
            }
        }
        compose.setContent {
            DshTheme {
                AutomationHomeScreen(
                    items = items,
                    onClose = {},
                    actions = actions,
                    projects = listOf(AutoProject("ProjA", "/proj/a"), AutoProject("ProjB", "/proj/b")),
                    models = listOf("DeepSeek", "Claude"),
                    now = 1_700_000_000_000L,
                    initialEdit = "au-1",
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Проект") and hasStateDescription("ProjA")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("ProjB").performClick()
        compose.waitForIdle()

        compose.onNode(hasText("Модель") and hasStateDescription("DeepSeek")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Claude").performClick()
        compose.onNodeWithText("Готово").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Повторять").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Будни").performClick()
        compose.onNodeWithText("Готово").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("09:00").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("18:00").performClick()
        compose.onNodeWithText("Готово").performClick()
        compose.waitForIdle()

        assertEquals("/proj/b", lastSaved?.project)
        assertEquals("Claude", lastSaved?.model)
        assertEquals(AutoFreq.Work, lastSaved?.freq)
        assertEquals("18:00", lastSaved?.time)
    }

    @Test
    fun pluginsUpdateBlockedAndCallDetailSheetsWork() {
        var updatedId: String? = null
        var fixedCall: PluginCall? = null
        val call = PluginCall("git.push", "14:20", "120 ms", "err", "remote rejected")
        val plugins = listOf(
            PluginUi(
                id = "git-ext",
                name = "Git Helper",
                letter = "G",
                hue = 210f,
                native = false,
                version = "1.0.0",
                on = true,
                update = "1.1.0",
                changelog = "Faster status polling",
                log = listOf(call),
            ),
            PluginUi(
                id = "bad-ext",
                name = "Broken Ext",
                letter = "B",
                hue = 10f,
                native = true,
                version = "0.2.0",
                on = false,
                blocked = true,
                compatible = false,
                compat = "Requires newer host API",
            ),
        )
        val actions = object : PluginsActions {
            override suspend fun update(id: String): Boolean {
                updatedId = id
                return true
            }

            override fun fixWithAgent(id: String, call: PluginCall?) {
                fixedCall = call
            }
        }
        compose.setContent {
            DshTheme {
                PluginsHomeScreen(
                    plugins = plugins,
                    catalog = emptyList(),
                    onClose = {},
                    actions = actions,
                    initialSheet = "update:git-ext",
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Faster status polling").assertIsDisplayed()
        compose.onNodeWithText("Обновить").performClick()
        compose.waitForIdle()
        assertEquals("git-ext", updatedId)

        // Вкладка журнала вызовов -> детальный лист вызова (27-3)
        compose.onNodeWithText("Журнал").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Git Helper · git.push").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("remote rejected").assertExists()
        compose.onNodeWithText("Разобрать ошибку с агентом").performClick()
        compose.waitForIdle()
        assertEquals("git.push", fixedCall?.tool)
    }

    @Test
    fun pluginBlockedSheetReinstallOpensAddSheet() {
        val blocked = PluginUi(
            id = "bad-ext",
            name = "Broken Ext",
            letter = "B",
            hue = 10f,
            native = true,
            version = "0.2.0",
            on = false,
            blocked = true,
            compatible = false,
            compat = "Incompatible manifest",
        )
        compose.setContent {
            DshTheme {
                PluginsHomeScreen(
                    plugins = listOf(blocked),
                    catalog = emptyList(),
                    onClose = {},
                    initialSheet = "blocked:bad-ext",
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Incompatible manifest").assertIsDisplayed()
        compose.onNodeWithText("Переустановить").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Создать с агентом").assertIsDisplayed()
    }

    @Test
    fun automationRunDetailSheetOpensFromHistoryTab() {
        val run = AutoRun(
            at = 1_700_000_000_000L,
            status = "err",
            durationMs = 4_200L,
            result = "Tests failed on module app",
            sessionId = "sess-42",
        )
        var openedSession: String? = null
        val auto = Automation(
            id = "au-hist",
            name = "Ночной прогон",
            prompt = "Запусти тесты",
            history = listOf(run),
        )
        compose.setContent {
            DshTheme {
                AutomationHomeScreen(
                    items = listOf(auto),
                    onClose = {},
                    actions = object : AutomationActions {
                        override fun openSession(sessionId: String) {
                            openedSession = sessionId
                        }
                    },
                    now = 1_700_000_010_000L,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("История").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Ночной прогон", substring = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Tests failed on module app").assertIsDisplayed()
        compose.onNodeWithText("Открыть сессию").performClick()
        compose.waitForIdle()
        assertEquals("sess-42", openedSession)
    }
}
