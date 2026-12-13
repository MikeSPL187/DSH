package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.model.ArenaComparisonState
import com.dsh.core.model.ArenaSlotState
import com.dsh.core.model.BookmarkInfo
import com.dsh.core.model.BranchResolvedMessage
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.CitationSource
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.DataTableChartSeries
import com.dsh.core.model.DataTableColumnStat
import com.dsh.core.model.DataTablePayload
import com.dsh.core.model.DeepResearchPhase
import com.dsh.core.model.DeepResearchProgress
import com.dsh.core.model.FtsSearchHit
import com.dsh.core.model.GeneratedImageArtifact
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageRole
import com.dsh.core.model.QuotedReply
import com.dsh.core.model.Wave6CardCodec
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.feature.chat.ArenaComparisonView
import com.dsh.feature.chat.ChatBranchControls
import com.dsh.feature.chat.ChatSearchBar
import com.dsh.feature.chat.ChatWave6Actions
import com.dsh.feature.chat.ChatWave6State
import com.dsh.feature.chat.DataTableView
import com.dsh.feature.chat.DeepResearchCard
import com.dsh.feature.chat.GeneratedImageCard
import com.dsh.feature.chat.ImageMarkupSheet
import com.dsh.feature.chat.ModernChatScreen
import com.dsh.feature.chat.QuotedReplyBanner
import com.dsh.feature.sessions.DrawerSession
import com.dsh.feature.sessions.DrawerWave6Props
import com.dsh.feature.sessions.DshDrawerContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-w360dp-h740dp-xxhdpi")
class Wave6UiRegressionTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val tinyPngBase64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="

    @Test
    @Config(qualifiers = "ru-w360dp-h740dp-xxhdpi")
    fun directAndIncognitoChatHideCodingDockAndRenderQuoteSearchBranches() {
        val m1 = ChatMessage(
            hostId = DIRECT_HOST_ID,
            sessionId = "direct-1",
            messageId = "u1",
            role = MessageRole.USER,
            content = "Сравним варианты?",
            seq = 1L,
            createdAt = 1L,
        )
        val citations = listOf(
            CitationSource(index = 1, url = "https://example.org", domain = "example.org", title = "Spec"),
        )
        val a1 = ChatMessage(
            hostId = DIRECT_HOST_ID,
            sessionId = "direct-1",
            messageId = "a1",
            role = MessageRole.ASSISTANT,
            content = "Первый ответ с источником [1].",
            seq = 2L,
            createdAt = 2L,
            blocks = listOf(
                MessageBlock.Text("Первый ответ с источником [1]."),
                MessageBlock.Card(Wave6CardCodec.CARD_CITATIONS, Wave6CardCodec.encodeCitations(citations)),
            ),
            parentMessageId = "u1",
            branchIndex = 0,
        )
        var selectedWinner: String? = null
        val state = ChatWave6State(
            chatMode = ChatMode.INCOGNITO,
            isCodingMode = false,
            canEscalateToAgent = true,
            activeQuote = QuotedReply("u1", "Вы", "Ключевая цитата"),
            searchOpen = true,
            searchQuery = "ответ",
            branchesByMessageId = mapOf(
                "a1" to BranchResolvedMessage(a1, branchIndex = 0, siblingCount = 2, siblingMessageIds = listOf("a1", "a2"), parentKey = "u1"),
            ),
            deepResearchProgress = DeepResearchProgress(
                phase = DeepResearchPhase.READING,
                queries = listOf("kotlin spec"),
                completedSources = 2,
                totalSources = 5,
            ),
        )

        var phase by mutableIntStateOf(0)
        compose.setContent {
            if (phase == 0) {
                DshTheme(darkTheme = false) {
                    Box(Modifier.requiredSize(360.dp, 740.dp)) {
                        ModernChatScreen(
                            messages = emptyList(),
                            onSendMessage = {},
                            wave6State = state,
                            wave6Actions = ChatWave6Actions(onSelectArenaWinner = { selectedWinner = it }),
                        )
                    }
                }
            } else {
                DshTheme(darkTheme = false) {
                    Box(Modifier.requiredSize(360.dp, 840.dp)) {
                        ModernChatScreen(
                            messages = listOf(m1, a1),
                            onSendMessage = {},
                            wave6State = state.copy(searchOpen = false, activeQuote = null),
                            wave6Actions = ChatWave6Actions(onSelectArenaWinner = { selectedWinner = it }),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        // Инкогнито-баннер, цитата и панель поиска видны; инженерные кнопки строго скрыты Хамелеоном
        compose.onNode(hasText("Инкогнито · только в памяти, на диск не пишется")).assertExists()
        compose.onNode(hasText("Ключевая цитата")).assertExists()
        compose.onNode(hasContentDescription("Поиск в чате") and hasText("ответ")).assertExists()
        compose.onNode(hasText("Терминал")).assertDoesNotExist()
        compose.onNode(hasText("Файлы")).assertDoesNotExist()

        // Сообщения, сноски [1], карусель источников, ветвление и DeepResearchCard без перекрытия по высоте
        compose.runOnIdle { phase = 1 }
        compose.waitForIdle()
        compose.onNode(hasText("Первый ответ с источником", substring = true)).assertExists()
        compose.onNode(hasText("Источники")).assertExists()
        compose.onNode(hasText("example.org", substring = true)).assertExists()
        compose.onNode(hasText("1 / 2")).assertExists()
        compose.onNode(hasText("Изучение источников 2/5")).assertExists()
        assertEquals(null, selectedWinner)
    }

    @Test
    @Config(qualifiers = "ru-w412dp-h915dp-xxhdpi")
    fun arenaDataTableGeneratedImageAndMarkupRenderWithAccessibleTargets() {
        var pickedSlot = ""
        var exportedSize = -1
        ScreenLockState.locked = false

        val arena = ArenaComparisonState(
            prompt = "Compare models",
            slotA = ArenaSlotState("A", "DeepSeek V3", "deepseek", "deepseek-chat", text = "Ответ альфа", finished = true),
            slotB = ArenaSlotState("B", "Claude 4", "anthropic", "claude-sonnet-4-5", text = "Ответ бета", finished = true),
        )
        val table = DataTablePayload(
            title = "metrics.csv",
            columns = listOf("Quarter", "Revenue"),
            rows = listOf(listOf("Q1", "120"), listOf("Q2", "185")),
            totalRows = 2,
            stats = listOf(DataTableColumnStat("Revenue", nonNullCount = 2, distinctCount = 2, min = 120.0, max = 185.0, mean = 152.5)),
            summary = "Summary 2 rows",
            chartSeries = DataTableChartSeries(title = "Revenue", labels = listOf("Q1", "Q2"), values = listOf(120.0, 185.0)),
        )
        val genImage = GeneratedImageArtifact(
            id = "img_1",
            prompt = "Porcelain geometric poster",
            model = "gpt-image-1",
            inMemoryPngBase64 = tinyPngBase64,
            width = 1,
            height = 1,
        )

        var phase by mutableIntStateOf(0)
        compose.setContent {
            if (phase == 0) {
                val base = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.3f)) {
                    DshTheme(darkTheme = true) {
                        Column(Modifier.requiredSize(412.dp, 915.dp).verticalScroll(rememberScrollState())) {
                            ArenaComparisonView(
                                state = arena,
                                onSelectWinner = { pickedSlot = it },
                            )
                            DataTableView(
                                payload = table,
                                needsLinuxPython = true,
                                onInstallLinux = {},
                            )
                            GeneratedImageCard(
                                artifact = genImage,
                                onSaveToGallery = {},
                                onMarkup = {},
                                onEdit = {},
                                onRegenerate = {},
                            )
                        }
                    }
                }
            } else {
                DshTheme(darkTheme = false) {
                    Box(Modifier.requiredSize(412.dp, 915.dp)) {
                        ImageMarkupSheet(
                            sourceBytes = android.util.Base64.decode(tinyPngBase64, android.util.Base64.DEFAULT),
                            onExport = { exportedSize = it.size },
                            onDismiss = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        compose.onAllNodes(hasText("DeepSeek V3")).onFirst().assertExists()
        compose.onNode(hasText("Ответ альфа")).assertExists()
        compose.onAllNodes(hasText("Выбрать лучший")).onFirst().performScrollTo().assertHeightIsAtLeast(40.dp).performClick()
        assertEquals("A", pickedSlot)

        compose.onNode(hasText("metrics.csv")).performScrollTo().assertExists()
        compose.onNode(hasText("График")).performScrollTo().assertExists().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Установить / Запустить Linux")).performScrollTo().assertHeightIsAtLeast(40.dp)

        compose.onNode(hasText("В галерею")).performScrollTo().assertHeightIsAtLeast(40.dp)
        compose.onNode(hasText("Изменить")).performScrollTo().assertHeightIsAtLeast(40.dp)
        assertEquals(-1, exportedSize)

        compose.runOnIdle { phase = 1 }
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            compose.onAllNodes(hasText("Загрузка изображения…")).fetchSemanticsNodes().isEmpty()
        }
        compose.onNode(hasText("Разметка")).assertExists()
        compose.onNode(hasText("Маркер")).assertHeightIsAtLeast(40.dp)
        compose.onNode(hasText("Стрелка")).assertHeightIsAtLeast(40.dp)
        compose.onNode(hasText("Рамка")).assertHeightIsAtLeast(40.dp)
        compose.onNode(hasText("Готово")).assertHeightIsAtLeast(40.dp).performClick()
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            exportedSize > 0
        }
        assert(exportedSize > 0)
    }

    @Test
    @Config(qualifiers = "ru-w360dp-h740dp-xxhdpi")
    fun drawerHidesCodingSectionsInChameleonModeAndShowsFoldersFtsBookmarks() {
        var clickedIncognito = false
        var phase by mutableIntStateOf(0)
        compose.setContent {
            if (phase == 0) {
                DshTheme(darkTheme = false) {
                    Box(Modifier.requiredSize(360.dp, 740.dp)) {
                        DshDrawerContent(
                            hostLive = false,
                            project = "SecretRepo",
                            projectLetter = "S",
                            onProject = {},
                            sessions = listOf(
                                DrawerSession("direct-1", "План на отпуск", "12:30", 100L, folderId = "f1", isDirectChat = true),
                            ),
                            selectedId = "direct-1",
                            onSelect = {},
                            onSessionMenu = {},
                            onNew = {},
                            query = "отпуск",
                            onQuery = {},
                            searchHits = emptyList(),
                            pluginsOn = 3,
                            automationsOn = 2,
                            onPlugins = {},
                            onAutomation = {},
                            userName = "Mike",
                            footerSub = "Готово",
                            onSettings = {},
                            wave6 = DrawerWave6Props(
                                isCodingMode = false,
                                folders = listOf(ChatFolderInfo(id = "f1", name = "Личное")),
                                bookmarks = listOf(
                                    BookmarkInfo(DIRECT_HOST_ID, "direct-1", "m1", "План на отпуск", "Отель забронирован", "ASSISTANT", 1L),
                                ),
                                ftsHits = listOf(
                                    FtsSearchHit(DIRECT_HOST_ID, "direct-1", "m1", "USER", "…план на отпуск в июле…"),
                                ),
                                onNewIncognito = { clickedIncognito = true },
                                incognitoActive = false,
                            ),
                        )
                    }
                }
            } else {
                DshTheme(darkTheme = true) {
                    Column(Modifier.requiredSize(360.dp, 400.dp)) {
                        QuotedReplyBanner(QuotedReply("1", "DSH", "Текст цитаты"), onClear = {})
                        ChatSearchBar("тест", onQueryChange = {}, matchIndex = 0, totalMatches = 3, onPrevMatch = {}, onNextMatch = {}, onClose = {})
                        ChatBranchControls(branchIndex = 1, siblingCount = 3, onPrevBranch = {}, onNextBranch = {})
                        DeepResearchCard(DeepResearchProgress(DeepResearchPhase.DONE, completedSources = 4, totalSources = 4), onCancel = {})
                    }
                }
            }
        }
        compose.waitForIdle()

        // Папки, закладки, FTS4 и Инкогнито-кнопка видны
        compose.onNode(hasText("Личное")).assertExists()
        compose.onNode(hasText("+ Папка")).assertExists()
        compose.onNode(hasText("Избранное")).assertExists()
        compose.onNode(hasText("В сообщениях", ignoreCase = true)).assertExists()
        compose.onNode(hasContentDescription("Новый чат Инкогнито")).assertExists().performClick()
        assertEquals(true, clickedIncognito)

        // Строгий Хамелеон скрыл проект и инженерные пункты
        compose.onNode(hasText("SecretRepo")).assertDoesNotExist()
        compose.onNode(hasText("Плагины")).assertDoesNotExist()
        compose.onNode(hasText("Автоматизация")).assertDoesNotExist()

        // Дополнительно проверим виджеты контролов напрямую (поиск, ветки, deep research, цитата)
        compose.runOnIdle { phase = 1 }
        compose.waitForIdle()
        compose.onNode(hasText("2 / 3")).assertExists()
        compose.onNode(hasText("Исследование готово · 4 ист.")).assertExists()
    }
}
