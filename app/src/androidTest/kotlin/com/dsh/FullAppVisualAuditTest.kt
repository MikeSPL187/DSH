package com.dsh

import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshSheetScaffold
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.model.ChatMode
import com.dsh.core.model.GeneratedImageArtifact
import com.dsh.feature.chat.ArenaComparisonView
import com.dsh.feature.chat.BtwOverlayCard
import com.dsh.feature.chat.ChatResume
import com.dsh.feature.chat.ChatWave6State
import com.dsh.feature.chat.DataTableView
import com.dsh.feature.chat.DeepResearchCard
import com.dsh.feature.chat.GeneratedImageCard
import com.dsh.feature.chat.ImageMarkupSheet
import com.dsh.feature.chat.MarkdownMessageText
import com.dsh.feature.chat.ModernChatScreen
import com.dsh.feature.chat.PlanReviewScreen
import com.dsh.feature.files.BranchesAndWorktreesSheet
import com.dsh.feature.files.FilesScreen
import com.dsh.feature.files.MultiFileDiffReviewScreen
import com.dsh.feature.runtime.HostStartScreen
import com.dsh.feature.runtime.KeyCheck
import com.dsh.feature.runtime.LinuxInstall
import com.dsh.feature.runtime.OnboardingScreen
import com.dsh.feature.runtime.StorageAccessScreen
import com.dsh.feature.sessions.BookmarksSheetBody
import com.dsh.feature.sessions.DrawerWave6Props
import com.dsh.feature.sessions.DshDrawerContent
import com.dsh.feature.settings.ui.AutomationHomeScreen
import com.dsh.feature.settings.ui.PluginsHomeScreen
import com.dsh.feature.settings.ui.SettingsHomeScreen
import com.dsh.feature.settings.ui.StPage
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Полный визуальный аудит ВСЕХ экранов, листов и режимов DSH на реальном KVM-эмуляторе Android.
 * Снимает реальные системные скриншоты (`cache/qa-audit-*.png`) при ширине 360dp в русской локали
 * (тёмная и светлая темы 2.0) для живой визуальной приёмки каждого экрана.
 */
class FullAppVisualAuditTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private data class AuditScreen(
        val name: String,
        val dark: Boolean = true,
        val fontScale: Float = 1f,
        val content: @Composable () -> Unit,
    )

    private fun runSweep(screens: List<AuditScreen>) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val cacheDir = instrumentation.targetContext.cacheDir
        val report = File(cacheDir, "qa-audit-report.txt")
        var current by mutableStateOf(screens.first())

        compose.setContent {
            val s = current
            val baseCtx = LocalContext.current
            val config = remember(s.dark) {
                Configuration(baseCtx.resources.configuration).apply { setLocale(Locale.forLanguageTag("ru")) }
            }
            val localized = remember(baseCtx, config) { baseCtx.createConfigurationContext(config) }
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, s.fontScale),
            ) {
                DshTheme(darkTheme = s.dark) {
                    androidx.compose.runtime.SideEffect {
                        androidx.core.view.WindowCompat.getInsetsController(
                            compose.activity.window,
                            compose.activity.window.decorView,
                        ).apply {
                            isAppearanceLightStatusBars = !s.dark
                            isAppearanceLightNavigationBars = !s.dark
                        }
                    }
                    Box(Modifier.width(360.dp).fillMaxSize().background(Dsh.colors.bg)) {
                        key(s.name, s.dark, s.fontScale) { s.content() }
                    }
                }
            }
        }

        screens.forEach { screen ->
            compose.runOnIdle { current = screen }
            compose.waitForIdle()
            instrumentation.waitForIdleSync()
            compose.activityRule.scenario.onActivity { it.window.decorView.postInvalidateOnAnimation() }
            compose.waitForIdle()
            android.os.SystemClock.sleep(500)
            val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
                "Failed to capture screenshot for ${screen.name}"
            }
            File(cacheDir, "qa-audit-${screen.name}.png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
            report.appendText("PASS ${screen.name} dark=${screen.dark} scale=${screen.fontScale}\n")
        }
    }

    @Test
    fun auditOnboardingAndChatScreens() {
        val samplePng = FullAppVisualAuditFixtures.samplePngBytes()
        val sampleB64 = Base64.encodeToString(samplePng, Base64.NO_WRAP)
        val (mdMessages, mdBranches) = FullAppVisualAuditFixtures.demoMarkdownMessages()
        val agentMessages = FullAppVisualAuditFixtures.demoAgentMessages()
        val sampleImage = GeneratedImageArtifact(
            id = "img1",
            prompt = "Минималистичный футуристичный мобильный терминал",
            model = "gpt-image-1",
            inMemoryPngBase64 = sampleB64,
            width = 240,
            height = 160,
        )

        runSweep(
            listOf(
                AuditScreen("01_onboarding_welcome_dark") {
                    OnboardingScreen(
                        install = LinuxInstall(),
                        sharedAccessGranted = false,
                        checkKey = { _, _, _ -> KeyCheck.Ok() },
                        onWhereKey = {}, onChoosePrivate = {}, onRequestShared = {}, onRetryInstall = {},
                        notify = true, onNotifyChange = {}, language = "ru", onLanguage = {},
                        onFinish = {}, onSkipLinux = {},
                    )
                },
                AuditScreen("02_storage_access_dark") {
                    StorageAccessScreen(onAllow = {}, onPrivate = {}, onCancel = {})
                },
                AuditScreen("03_host_start_failed_dark") {
                    HostStartScreen(
                        status = "",
                        failed = true,
                        detail = "Локальный Host не ответил за 90 с",
                        logTail = listOf("[host] starting bridge on 127.0.0.1:7461", "Error: EADDRINUSE"),
                        onRetry = {},
                        onCopyReport = {},
                        onContinue = {},
                    )
                },
                AuditScreen("04_chat_home_direct_dark") {
                    ModernChatScreen(
                        messages = emptyList(),
                        onSendMessage = {},
                        topBar = { sc, ctx -> ModernTopAppBar(title = "", workspace = "DSH-Workspace", scrolled = sc, context = ctx, onMenuClick = {}) },
                        userName = "Михаил",
                        resume = ChatResume("s1", "Релиз DSH v2.1.1 и QA", 2, 4),
                        selectedModel = "DeepSeek-V4.1-Flash",
                        selectedModelId = "deepseek-flash",
                        selectedProviderId = "deepseek-official",
                        availableModels = listOf("DeepSeek-V4.1-Flash", "DeepSeek-V4-Pro"),
                        modelGroups = FullAppVisualAuditFixtures.demoModelGroups,
                        wave6State = ChatWave6State(chatMode = ChatMode.DIRECT, isCodingMode = false),
                    )
                },
                AuditScreen("05_chat_home_direct_light", dark = false) {
                    ModernChatScreen(
                        messages = emptyList(),
                        onSendMessage = {},
                        topBar = { sc, ctx -> ModernTopAppBar(title = "", workspace = "DSH-Workspace", scrolled = sc, context = ctx, onMenuClick = {}) },
                        userName = "Михаил",
                        selectedModel = "DeepSeek-V4.1-Flash",
                        availableModels = listOf("DeepSeek-V4.1-Flash"),
                        wave6State = ChatWave6State(chatMode = ChatMode.DIRECT, isCodingMode = false),
                    )
                },
                AuditScreen("06_chat_incognito_dark") {
                    ModernChatScreen(
                        messages = mdMessages,
                        onSendMessage = {},
                        topBar = { sc, ctx -> ModernTopAppBar(title = "Инкогнито", workspace = "", scrolled = sc, context = ctx, onMenuClick = {}) },
                        selectedModel = "DeepSeek-V4.1-Flash",
                        availableModels = listOf("DeepSeek-V4.1-Flash"),
                        wave6State = ChatWave6State(chatMode = ChatMode.INCOGNITO, isCodingMode = false, incognitoHasData = true),
                    )
                },
                AuditScreen("07_chat_thread_markdown_dark") {
                    ModernChatScreen(
                        messages = mdMessages,
                        onSendMessage = {},
                        topBar = { sc, ctx -> ModernTopAppBar(title = "Разбор Markdown и цитат", workspace = "DSH-Workspace", scrolled = sc, context = ctx, onMenuClick = {}) },
                        selectedModel = "DeepSeek-V4.1-Flash",
                        availableModels = listOf("DeepSeek-V4.1-Flash"),
                        wave6State = ChatWave6State(
                            chatMode = ChatMode.DIRECT,
                            isCodingMode = false,
                            activeQuote = FullAppVisualAuditFixtures.demoQuote,
                            branchesByMessageId = mdBranches,
                            citationsByMessageId = FullAppVisualAuditFixtures.demoCitations,
                            bookmarkedMessageIds = setOf("a1"),
                        ),
                    )
                },
                AuditScreen("08_chat_agent_danger_dark") {
                    ModernChatScreen(
                        messages = agentMessages,
                        onSendMessage = {},
                        isThinking = true,
                        isSending = true,
                        approval = FullAppVisualAuditFixtures.demoDangerApproval,
                        topBar = { sc, ctx -> ModernTopAppBar(title = "Сборка проекта", workspace = "DSH-Workspace", scrolled = sc, context = ctx, onMenuClick = {}) },
                        filesBadge = 2,
                        onOpenTerminal = {},
                        selectedModel = "DeepSeek-V4-Pro",
                        availableModels = listOf("DeepSeek-V4-Pro"),
                    )
                },
                AuditScreen("09_chat_voice_bar_dark") {
                    ModernChatScreen(
                        messages = mdMessages.take(1),
                        onSendMessage = {},
                        topBar = { sc, ctx -> ModernTopAppBar(title = "Голосовой ввод", workspace = "DSH-Workspace", scrolled = sc, context = ctx, onMenuClick = {}) },
                        voiceEnabled = true,
                        voiceRecording = true,
                        voiceSeconds = 12,
                        voiceLevel = 0.65f,
                        selectedModel = "DeepSeek-V4.1-Flash",
                        availableModels = listOf("DeepSeek-V4.1-Flash"),
                    )
                },
                AuditScreen("10_chat_plan_review_dark") {
                    PlanReviewScreen(FullAppVisualAuditFixtures.demoPlanReview, "Релиз DSH v2.1.1", {}, {}, {})
                },
                AuditScreen("11_chat_model_sheet_dark") {
                    ModernChatScreen(
                        messages = emptyList(),
                        onSendMessage = {},
                        initialSheet = "model",
                        modelGroups = FullAppVisualAuditFixtures.demoModelGroups,
                        reasoningOptions = FullAppVisualAuditFixtures.demoReasoningOptions,
                        selectedReasoningId = "high",
                        selectedModel = "DeepSeek-V4.1-Flash",
                        selectedModelId = "deepseek-flash",
                        selectedProviderId = "deepseek-official",
                        availableModels = listOf("DeepSeek-V4.1-Flash"),
                    )
                },
                AuditScreen("12_chat_plus_sheet_dark") {
                    ModernChatScreen(
                        messages = mdMessages,
                        onSendMessage = {},
                        initialSheet = "plus",
                        selectedModel = "DeepSeek-V4.1-Flash",
                        availableModels = listOf("DeepSeek-V4.1-Flash"),
                    )
                },
                AuditScreen("13_chat_arena_dark") {
                    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp)) {
                        ArenaComparisonView(
                            state = FullAppVisualAuditFixtures.demoArenaState,
                            onSelectWinner = {},
                            onPickSecondModel = {},
                        )
                    }
                },
                AuditScreen("14_chat_deep_research_btw_dark") {
                    Column(
                        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DeepResearchCard(progress = FullAppVisualAuditFixtures.demoDeepResearch, onCancel = {})
                        BtwOverlayCard(state = FullAppVisualAuditFixtures.demoBtwState, onCopy = {}, onDismiss = {})
                    }
                },
                AuditScreen("15_chat_datatable_genimg_dark") {
                    Column(
                        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DataTableView(payload = FullAppVisualAuditFixtures.demoDataTable, needsLinuxPython = true, onInstallLinux = {})
                        GeneratedImageCard(artifact = sampleImage, onSaveToGallery = {}, onMarkup = {}, onEdit = {}, onRegenerate = {})
                    }
                },
                AuditScreen("16_chat_image_markup_dark") {
                    ImageMarkupSheet(sourceBytes = samplePng, onExport = {}, onDismiss = {})
                },
            ),
        )
    }

    @Test
    fun auditDrawerAndFilesScreens() {
        val cacheDir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val projectRoot = FullAppVisualAuditFixtures.demoProject(cacheDir)
        val sessions = FullAppVisualAuditFixtures.demoDrawerSessions()
        val gitInfo = com.dsh.feature.files.GitInfo(
            "main",
            listOf(
                com.dsh.feature.files.GitChange("gradle/libs.versions.toml", com.dsh.feature.files.ChangeKind.MODIFIED, 2, 1),
                com.dsh.feature.files.GitChange("scripts/backup.sh", com.dsh.feature.files.ChangeKind.ADDED, 14, 0),
            ),
        )

        runSweep(
            listOf(
                AuditScreen("17_drawer_sessions_dark") {
                    DshDrawerContent(
                        hostLive = true, project = "DSH-Workspace", projectLetter = "D", onProject = {},
                        sessions = sessions, selectedId = "s1", onSelect = {}, onSessionMenu = {}, onNew = {},
                        query = "", onQuery = {}, searchHits = emptyList(), pluginsOn = 3, automationsOn = 2,
                        onPlugins = {}, onAutomation = {}, userName = "Михаил", footerSub = "Настройки · свой ключ DeepSeek",
                        onSettings = {},
                        wave6 = DrawerWave6Props(
                            isCodingMode = true,
                            folders = FullAppVisualAuditFixtures.demoFolders,
                            bookmarks = FullAppVisualAuditFixtures.demoBookmarks,
                            onNewIncognito = {},
                        ),
                    )
                },
                AuditScreen("18_drawer_fts_search_dark") {
                    DshDrawerContent(
                        hostLive = true, project = "DSH-Workspace", projectLetter = "D", onProject = {},
                        sessions = sessions, selectedId = "s1", onSelect = {}, onSessionMenu = {}, onNew = {},
                        query = "Compose", onQuery = {}, searchHits = emptyList(), pluginsOn = 3, automationsOn = 2,
                        onPlugins = {}, onAutomation = {}, userName = "Михаил", footerSub = "Настройки · свой ключ DeepSeek",
                        onSettings = {},
                        wave6 = DrawerWave6Props(
                            isCodingMode = true,
                            ftsHits = FullAppVisualAuditFixtures.demoFtsHits,
                        ),
                    )
                },
                AuditScreen("19_bookmarks_sheet_dark") {
                    DshSheetScaffold(
                        sheet = { BookmarksSheetBody(FullAppVisualAuditFixtures.demoBookmarks, {}, {}) },
                        onDismiss = {},
                    ) { Box(Modifier.fillMaxSize().background(Dsh.colors.bg)) }
                },
                AuditScreen("20_files_tree_dark") {
                    FilesScreen(
                        root = projectRoot, rootLabel = "DSH-Workspace", refreshKey = 0,
                        git = FullAppVisualAuditFixtures.demoGit, onClose = {}, onAttach = {}, onAsk = {}, onReview = {},
                        commitMessage = null, onShare = {}, onImport = {}, onToast = {},
                        markdown = { MarkdownMessageText(it) }, onOpenInBrowser = {}, gitHub = FullAppVisualAuditFixtures.demoGitHub,
                    )
                },
                AuditScreen("21_files_tree_light", dark = false) {
                    FilesScreen(
                        root = projectRoot, rootLabel = "DSH-Workspace", refreshKey = 0,
                        git = FullAppVisualAuditFixtures.demoGit, onClose = {}, onAttach = {}, onAsk = {}, onReview = {},
                        commitMessage = null, onShare = {}, onImport = {}, onToast = {},
                        markdown = { MarkdownMessageText(it) }, onOpenInBrowser = {}, gitHub = FullAppVisualAuditFixtures.demoGitHub,
                    )
                },
                AuditScreen("22_files_changes_git_dark") {
                    FilesScreen(
                        root = projectRoot, rootLabel = "DSH-Workspace", refreshKey = 0, initialTab = 1,
                        git = FullAppVisualAuditFixtures.demoGit, onClose = {}, onAttach = {}, onAsk = {}, onReview = {},
                        commitMessage = null, onShare = {}, onImport = {}, onToast = {},
                        markdown = { MarkdownMessageText(it) }, onOpenInBrowser = {}, gitHub = FullAppVisualAuditFixtures.demoGitHub,
                    )
                },
                AuditScreen("23_files_diff_review_dark") {
                    Column(Modifier.fillMaxSize().statusBarsPadding()) {
                        MultiFileDiffReviewScreen(
                            info = gitInfo,
                            root = projectRoot,
                            git = FullAppVisualAuditFixtures.demoGit,
                            version = 1,
                            onRefresh = {},
                            onSendComments = {},
                            onToast = {},
                        )
                    }
                },
                AuditScreen("24_files_branches_sheet_dark") {
                    DshSheetScaffold(
                        sheet = {
                            BranchesAndWorktreesSheet(
                                git = FullAppVisualAuditFixtures.demoGit,
                                onChanged = {},
                                onToast = {},
                                onDismiss = {},
                            )
                        },
                        onDismiss = {},
                    ) { Box(Modifier.fillMaxSize().background(Dsh.colors.bg)) }
                },
            ),
        )
    }

    @Test
    fun auditTerminalBrowserPluginsAndAutomations() {
        val tabs = listOf(TermTab("bash", "bash", false), TermTab("gradle", "gradle test", true))
        val history = listOf("git status", "./gradlew :app:assembleDebug", "adb devices")
        runSweep(
            listOf(
                AuditScreen("25_terminal_main_dark") {
                    val model = remember { FullAppVisualAuditFixtures.demoTermModel() }
                    TerminalScreen(
                        tabs = tabs, activeId = "bash", model = model, status = TermStatus.Ready,
                        subtitle = "Debian 13 · ~/workspace", connected = true, writable = true,
                        history = history, fontSize = 12.5f, toast = rememberToast(), onBack = {},
                        onFont = {}, onClear = {}, onSelectTab = {}, onAddTab = {}, onCloseTab = {},
                        onRun = {}, onStdin = {}, onRaw = {}, onExplain = {}, onCopy = {}, onRetryStatus = {}, onResize = { _, _ -> },
                    )
                },
                AuditScreen("26_terminal_unavailable_dark") {
                    TerminalUnavailableScreen(onBack = {}, onEnable = { true })
                },
                AuditScreen("27_browser_devtools_dark") {
                    val dtState = remember { FullAppVisualAuditFixtures.demoDevToolsState() }
                    Column(Modifier.fillMaxSize().statusBarsPadding(), verticalArrangement = Arrangement.Bottom) {
                        DevToolsMiniPanel(
                            pageUrl = "http://127.0.0.1:8080/index.html",
                            state = dtState,
                            onSendToChat = {},
                            onClose = {},
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                AuditScreen("28_plugins_list_dark") {
                    PluginsHomeScreen(FullAppVisualAuditFixtures.demoPlugins, FullAppVisualAuditFixtures.demoCatalog, onClose = {})
                },
                AuditScreen("29_plugins_detail_dark") {
                    PluginsHomeScreen(FullAppVisualAuditFixtures.demoPlugins, FullAppVisualAuditFixtures.demoCatalog, onClose = {}, initialPlugin = "arch")
                },
                AuditScreen("30_plugins_trust_dark") {
                    PluginsHomeScreen(FullAppVisualAuditFixtures.demoPlugins, FullAppVisualAuditFixtures.demoCatalog, onClose = {}, trust = FullAppVisualAuditFixtures.demoTrust)
                },
                AuditScreen("31_automations_list_dark") {
                    AutomationHomeScreen(
                        FullAppVisualAuditFixtures.demoAutomations,
                        onClose = {},
                        projects = FullAppVisualAuditFixtures.demoAutoProjects,
                        now = System.currentTimeMillis(),
                    )
                },
                AuditScreen("32_automations_edit_dark") {
                    AutomationHomeScreen(
                        FullAppVisualAuditFixtures.demoAutomations,
                        onClose = {},
                        projects = FullAppVisualAuditFixtures.demoAutoProjects,
                        now = System.currentTimeMillis(),
                        initialEdit = "arch",
                    )
                },
            ),
        )
    }

    @Test
    fun auditAllSettingsPages() {
        val st = FullAppVisualAuditFixtures.demoSettingsUi
        val screens = buildList {
            add(AuditScreen("33_settings_root_dark") { SettingsHomeScreen(st, onClose = {}, initialPage = StPage.Root) })
            add(AuditScreen("34_settings_root_light", dark = false) { SettingsHomeScreen(st.copy(theme = "light"), onClose = {}, initialPage = StPage.Root) })
            val pages = listOf(
                StPage.Models to "35_settings_models_dark",
                StPage.ProvAdd to "36_settings_provadd_dark",
                StPage.Look to "37_settings_look_dark",
                StPage.Agent to "38_settings_agent_dark",
                StPage.Mcp to "39_settings_mcp_dark",
                StPage.McpAdd to "40_settings_mcpadd_dark",
                StPage.Lsp to "41_settings_lsp_dark",
                StPage.Subagents to "42_settings_subagents_dark",
                StPage.Hooks to "43_settings_hooks_dark",
                StPage.Skills to "44_settings_skills_dark",
                StPage.Memory to "45_settings_memory_dark",
                StPage.Instructions to "46_settings_instructions_dark",
                StPage.Host to "47_settings_host_dark",
                StPage.HostAdd to "48_settings_hostadd_dark",
                StPage.GitHub to "49_settings_github_dark",
                StPage.Storage to "50_settings_storage_dark",
                StPage.Security to "51_settings_security_dark",
                StPage.Notif to "52_settings_notif_dark",
                StPage.About to "53_settings_about_dark",
                StPage.Tools to "54_settings_tools_dark",
                StPage.Expenses to "55_settings_expenses_dark",
                StPage.Accessibility to "56_settings_accessibility_dark",
            )
            pages.forEach { (page, name) ->
                add(AuditScreen(name) { SettingsHomeScreen(st, onClose = {}, initialPage = page) })
            }
        }
        runSweep(screens)
    }
}
