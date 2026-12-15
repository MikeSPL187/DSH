package com.dsh.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.DshHeadlessModal
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.model.BookmarkInfo
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.feature.sessions.AttachFileToChatSheetBody
import com.dsh.feature.sessions.AttachableWorkspaceFile
import com.dsh.feature.sessions.BookmarksSheetBody
import com.dsh.feature.sessions.BusyProjectSheetBody
import com.dsh.feature.sessions.ContinueWorkCardKind
import com.dsh.feature.sessions.ContinueWorkCardState
import com.dsh.feature.sessions.ContinueWorkScreen
import com.dsh.feature.sessions.CreateProjectSheetBody
import com.dsh.feature.sessions.DefaultProjectGuardSheetBody
import com.dsh.feature.sessions.DrawerHostItem
import com.dsh.feature.sessions.DrawerSession
import com.dsh.feature.sessions.DrawerWave6Props
import com.dsh.feature.sessions.DshDrawerContent
import com.dsh.feature.sessions.FolderDetailSheetBody
import com.dsh.feature.sessions.HostSwitcherSheetBody
import com.dsh.feature.sessions.MoveChatToFolderSheetBody
import com.dsh.feature.sessions.ProjectSettingsSheetBody
import com.dsh.feature.sessions.ResumeSessionSheetBody
import com.dsh.feature.sessions.ResumeSessionState
import com.dsh.feature.sessions.ReviewResultFile
import com.dsh.feature.sessions.ReviewResultScreen
import com.dsh.feature.sessions.ReviewResultSummary
import com.dsh.feature.sessions.WorkspaceFolder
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
@Config(sdk = [34], qualifiers = "ru-w390dp-h844dp-xxhdpi")
class Wave2SessionsUiTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun drawerShowsSingleBookmarksTabAndEmptyState() {
        var newClicked = false
        compose.setContent {
            DshTheme(darkTheme = false) {
                Box(Modifier.requiredSize(360.dp, 740.dp)) {
                    DshDrawerContent(
                        hostLive = true,
                        project = "Atlas",
                        projectLetter = "A",
                        onProject = {},
                        sessions = emptyList(),
                        selectedId = null,
                        onSelect = {},
                        onSessionMenu = {},
                        onNew = { newClicked = true },
                        query = "",
                        onQuery = {},
                        searchHits = emptyList(),
                        pluginsOn = 2,
                        automationsOn = 1,
                        onPlugins = {},
                        onAutomation = {},
                        userName = "Михаил",
                        footerSub = "Готово",
                        onSettings = {},
                        wave6 = DrawerWave6Props(
                            folders = listOf(ChatFolderInfo("f1", "Интерфейс")),
                        ),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("Избранное")).assertCountEquals(1)
        compose.onNode(hasText("Интерфейс")).assertExists()
        compose.onNode(hasText("Здесь будут ваши чаты")).assertExists()
        compose.onNode(hasText("Новый чат")).performClick()
        assertTrue(newClicked)
    }

    @Test
    fun continueWorkAndReviewResultRenderInDarkTheme() {
        var actionFired = false
        var commitFired = false
        var phase by mutableIntStateOf(0)
        compose.setContent {
            DshTheme(darkTheme = true) {
                Box(Modifier.requiredSize(390.dp, 844.dp)) {
                    if (phase == 0) {
                        ContinueWorkScreen(
                            featured = ContinueWorkCardState(
                                kind = ContinueWorkCardKind.REVIEW_CHANGES,
                                projectName = "Atlas",
                                title = "Поиск в каталоге",
                                subtitle = "Агент ждёт проверки 2 файлов.",
                                timeText = "09:41",
                                changedFilesCount = 2,
                            ),
                            recentProjects = listOf(
                                WorkspaceFolder("w1", "Orbit", "/ws/Orbit", branch = "main"),
                            ),
                            displayProjectName = { it },
                            projectTimeLabel = { "вчера" },
                            onFeaturedAction = { actionFired = true },
                            onOpenProject = {},
                            onNewChat = {},
                            onOpenSearch = {},
                            onOpenSettings = {},
                        )
                    } else {
                        ReviewResultScreen(
                            summary = ReviewResultSummary(
                                projectName = "Atlas",
                                branch = "feat/search",
                                files = listOf(ReviewResultFile("src/Search.tsx", "Search.tsx", "src", 42, 8)),
                                totalAdded = 42,
                                totalDeleted = 8,
                            ),
                            onBack = {},
                            onOpenFile = {},
                            onCreateCommit = { commitFired = true },
                            onBackToChat = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("С возвращением")).assertExists()
        compose.onNode(hasText("Orbit")).assertExists()
        compose.onNode(hasText("Проверить изменения")).performClick()
        assertTrue(actionFired)

        compose.runOnIdle { phase = 1 }
        compose.waitForIdle()
        compose.onNode(hasText("Правки приняты")).assertExists()
        compose.onNode(hasText("Search.tsx")).assertExists()
        compose.onNode(hasText("Создать коммит")).performClick()
        assertTrue(commitFired)
    }

    @Test
    fun wave2ProjectAndSessionSheetsWireInteractions() {
        var attachedNames = emptyList<String>()
        var checkClicked = false
        var goToTaskClicked = false
        var settingsOpened = false
        var phase by mutableIntStateOf(0)
        compose.setContent {
            DshTheme(darkTheme = false) {
                Column(Modifier.requiredSize(390.dp, 844.dp).verticalScroll(rememberScrollState())) {
                    when (phase) {
                        0 -> AttachFileToChatSheetBody(
                            files = listOf(
                                AttachableWorkspaceFile("Search.tsx", "Atlas/src/Search.tsx", "src", 120L, "/ws/Atlas/src/Search.tsx", isCode = true),
                            ),
                            loading = false,
                            onAttach = { attachedNames = it.map { f -> f.name } },
                            onDismiss = {},
                        )
                        1 -> ResumeSessionSheetBody(
                            state = ResumeSessionState("local-host", "s1", "Поиск в каталоге", "pnpm test"),
                            onLater = {},
                            onCheck = { checkClicked = true },
                        )
                        2 -> BusyProjectSheetBody(
                            projectName = "Atlas",
                            runningTaskTitle = "Поиск в каталоге",
                            onGoToTask = { goToTaskClicked = true },
                            onClose = {},
                        )
                        else -> HostSwitcherSheetBody(
                            hosts = listOf(
                                DrawerHostItem("local-host", "Этот телефон", null, "Локальный Linux", online = true),
                                DrawerHostItem("ws", "Рабочая станция", null, "SSH", online = false, authRequired = true),
                            ),
                            selectedId = "local-host",
                            onSelect = {},
                            onManageHosts = { settingsOpened = true },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Search.tsx")).performClick()
        compose.onNode(hasText("Прикрепить")).performClick()
        assertEquals(listOf("Search.tsx"), attachedNames)

        compose.runOnIdle { phase = 1 }
        compose.waitForIdle()
        compose.onNode(hasText("Проверить")).performClick()
        assertTrue(checkClicked)

        compose.runOnIdle { phase = 2 }
        compose.waitForIdle()
        compose.onNode(hasText("К задаче")).performClick()
        assertTrue(goToTaskClicked)

        compose.runOnIdle { phase = 3 }
        compose.waitForIdle()
        compose.onNode(hasText("К настройкам Host")).performClick()
        assertTrue(settingsOpened)
    }

    @Test
    fun bookmarksFolderDetailAndProjectSettingsRenderCleanly() {
        var folderChatPicked = ""
        var phase by mutableIntStateOf(0)
        compose.setContent {
            DshTheme(darkTheme = false) {
                Column(Modifier.requiredSize(390.dp, 844.dp).verticalScroll(rememberScrollState())) {
                    when (phase) {
                        0 -> BookmarksSheetBody(
                            bookmarks = listOf(
                                BookmarkInfo(DIRECT_HOST_ID, "s1", "m1", "Проверка сборки", "pnpm test && pnpm build", "ASSISTANT", System.currentTimeMillis()),
                            ),
                            onOpenBookmark = {},
                            onRemoveBookmark = {},
                        )
                        1 -> FolderDetailSheetBody(
                            folder = ChatFolderInfo("f1", "Интерфейс"),
                            sessions = listOf(DrawerSession("s1", "Тёмная тема", "09:41", 10L, folderId = "f1", messageCount = 12)),
                            onSelectSession = { folderChatPicked = it },
                            onNewChatInFolder = {},
                            onEditFolder = {},
                            onDismiss = {},
                        )
                        2 -> CreateProjectSheetBody(
                            name = "Atlas Studio",
                            onNameChange = {},
                            placeholder = "Имя",
                            nameConflict = false,
                            conflictMessage = "",
                            sharedStorage = false,
                            initGit = true,
                            onInitGitChange = {},
                            onCreate = {},
                            onDismiss = {},
                        )
                        3 -> ProjectSettingsSheetBody(
                            projectTitle = "Atlas",
                            onOpenFolder = {},
                            onRename = {},
                            onOpenInstructions = {},
                            onOpenMemory = {},
                            onArchiveChats = {},
                            onDelete = {},
                            onDismiss = {},
                        )
                        4 -> MoveChatToFolderSheetBody(
                            session = DrawerSession("s1", "Поиск в каталоге", "09:41", 10L),
                            projectName = "Atlas",
                            folders = listOf(ChatFolderInfo("f1", "Интерфейс")),
                            onCreateFolder = {},
                            onMove = {},
                            onDismiss = {},
                        )
                        else -> DefaultProjectGuardSheetBody(
                            title = "Переименовать проект",
                            projectLabel = "По умолчанию",
                            onClose = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Проверка сборки")).assertExists()

        compose.runOnIdle { phase = 1 }
        compose.waitForIdle()
        compose.onNode(hasText("Тёмная тема")).performClick()
        assertEquals("s1", folderChatPicked)

        compose.runOnIdle { phase = 2 }
        compose.waitForIdle()
        compose.onNode(hasText("Создать Git-репозиторий")).assertExists()

        compose.runOnIdle { phase = 3 }
        compose.waitForIdle()
        compose.onNode(hasText("Открыть папку проекта")).assertExists()

        compose.runOnIdle { phase = 4 }
        compose.waitForIdle()
        compose.onNode(hasText("Переместить сюда")).assertExists()

        compose.runOnIdle { phase = 5 }
        compose.waitForIdle()
        compose.onNode(hasText("Системный проект")).assertExists()
    }

    @Test
    fun wave2HeadlessModalIsSuppressedWhenScreenLocked() {
        ScreenLockState.locked = true
        try {
            compose.setContent {
                DshTheme(darkTheme = false) {
                    DshHeadlessModal(onDismiss = {}) {
                        ResumeSessionSheetBody(
                            state = ResumeSessionState("local-host", "s1", "Секретный чат", "ls"),
                            onLater = {},
                            onCheck = {},
                        )
                    }
                }
            }
            compose.waitForIdle()
            compose.onNode(hasText("Секретный чат")).assertDoesNotExist()
            compose.onNode(hasText("Продолжить сессию?")).assertDoesNotExist()
        } finally {
            ScreenLockState.locked = false
        }
    }
}
