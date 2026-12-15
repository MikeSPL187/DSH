package com.dsh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.core.bridge.BridgeNativeCompanion
import com.dsh.core.model.AppSettings
import com.dsh.core.model.ChameleonPolicy
import com.dsh.core.model.ChatMode
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.QuotedReply
import com.dsh.core.model.SurfaceItem

/**
 * Чисто интерфейсное состояние главного экрана: окна, плавающие панели, вкладки и навигация.
 *
 * Это не данные, а то, какое окно открыто и какая панель текущая. Собранные здесь,
 * они не требуют от [MainAppHost] захвата на каждое состояние, а страницы получают
 * держатель вместо длинного списка колбэков.
 */
class AppUiState(
    initialSettings: AppSettings,
    initialWorkspace: java.io.File,
    initialAllFilesAccess: Boolean,
) {
    // Навигация и выбор сессии
    var pluginsReturnPage by mutableStateOf(ActivePage.CHAT)
    var settingsReturnPage by mutableStateOf(ActivePage.CHAT)
    private var navTabState by mutableStateOf(NavTab.CHATS)
    val activeNavTab: NavTab get() = navTabState

    private var page by mutableStateOf(ActivePage.CHAT)
    var activePage: ActivePage
        get() = page
        set(value) {
            if (value == ActivePage.PLUGINS && page != value) pluginsReturnPage = page
            if (value == ActivePage.SETTINGS && page != value) settingsReturnPage = page
            page = value
            navTabState = value.toNavTab()
        }

    fun closePlugins() {
        activePage = pluginsReturnPage
    }

    fun closeSettings() {
        activePage = settingsReturnPage
    }

    fun selectNavTab(tab: NavTab) {
        if (ideSplitActive && effectiveCodingMode &&
            (tab == NavTab.CHATS || tab == NavTab.FILES || tab == NavTab.TERMINAL)
        ) {
            when (tab) {
                NavTab.CHATS -> {
                    page = ActivePage.CHAT
                    navTabState = NavTab.CHATS
                }
                NavTab.FILES -> {
                    ideRightTab = IdeRightTab.FILES
                    page = ActivePage.CHAT
                    navTabState = NavTab.FILES
                }
                NavTab.TERMINAL -> {
                    ideRightTab = IdeRightTab.TERMINAL
                    page = ActivePage.CHAT
                    navTabState = NavTab.TERMINAL
                }
                else -> Unit
            }
            return
        }
        activePage = tab.toDefaultPage()
    }

    private val sessionLock = Any()
    var activeHostId by mutableStateOf("local-host")
    var pendingChatId by mutableStateOf(java.util.UUID.randomUUID().toString())
    private var sessionIdState by mutableStateOf<String?>(null)
    var selectedSessionId: String?
        get() = sessionIdState
        set(value) {
            synchronized(sessionLock) {
                val changed = value == null || value != sessionIdState
                sessionIdState = value
                // Сбрасываем pendingChatId при любом переходе (включая ручной переход в существующий чат, DSH-171).
                if (changed) {
                    pendingChatId = java.util.UUID.randomUUID().toString()
                }
            }
        }

    /** Атомарный снимок пары (selectedSessionId, pendingChatId) против гонки между dispatch() и фоновым createSession(). */
    internal fun captureSessionTarget(): Pair<String?, String> = synchronized(sessionLock) {
        sessionIdState to pendingChatId
    }

    /** Привязать созданную сессию только если пользователь не успел переключиться в другой чат (DSH-171). */
    internal fun bindPendingSession(conversationId: String, sessionId: String): Boolean = synchronized(sessionLock) {
        if (sessionIdState == null && pendingChatId == conversationId) {
            selectedSessionId = sessionId
            true
        } else {
            false
        }
    }

    /** A sender can finish session creation after the Activity owning its UI state was destroyed. */
    internal fun resumePendingConversation(journal: ChatRunJournal): Boolean {
        if (selectedSessionId != null) return false
        val bound = journal.sessionForConversation(activeHostId, pendingChatId) ?: return false
        selectedSessionId = bound
        return true
    }

    var currentAppSettings by mutableStateOf(initialSettings)
    var settingsInitialSection by mutableStateOf<com.dsh.feature.settings.ui.StPage?>(null)
    var settingsInitialInstructionScope by mutableStateOf<com.dsh.feature.settings.logic.InstructionScope?>(null)
    var hasAllFilesAccess by mutableStateOf(initialAllFilesAccess)
    var filesDir by mutableStateOf(initialWorkspace)

    var showSignInDialog by mutableStateOf(false)
    var signInPending by mutableStateOf(false)
    var signInOpenedUrl by mutableStateOf<String?>(null)

    var activeSheetSurface by mutableStateOf<SurfaceItem?>(null)
    var activeOverlaySurface by mutableStateOf<SurfaceItem?>(null)
    var nativeCompanionAvailable by mutableStateOf<BridgeNativeCompanion?>(null)

    var pluginChangeNotice by mutableStateOf<List<String>?>(null)
    var pluginChangeTitle by mutableStateOf<String?>(null)
    var pluginRestartRunning by mutableStateOf(false)
    var pluginRestartError by mutableStateOf<String?>(null)
    var pendingPluginLaunch by mutableStateOf<PendingPluginLaunch?>(null)

    /** Боковая панель чата: открыта ли, текущая вкладка и файл для просмотра. */
    var sessionInspectorOpen by mutableStateOf(false)
    var pendingAgentPreset by mutableStateOf<String?>(null)

    /** Права, выбранные до первого сообщения (сессии ещё нет): применяются к новой сессии (G-23). */
    var pendingPermissionPreset by mutableStateOf<String?>(null)

    /** Запрос, который чат отправит сам, как только откроется (новая сессия). */
    var pendingAutoSend by mutableStateOf<String?>(null)

    /** Текст, который нужно подставить в поле ввода нового чата («Спросить», «Создать с агентом»). */
    var pendingComposerText by mutableStateOf<String?>(null)

    /** План на проверке, экран которого человек закрыл «Назад» (id события): в чате — карточка «Проверить». */
    var hiddenPlanReview by mutableStateOf<String?>(null)

    /** Открыт разговор субагента из листа «Субагенты»: родитель для «К сессии», сообщений и «Стоп». */
    var subagentView by mutableStateOf<com.dsh.feature.chat.SubagentView?>(null)

    /** Открыт встроенный браузер (страница dev-сервера, сайт или HTML рабочей папки); поверх текущей страницы. */
    var browser by mutableStateOf<BrowserTarget?>(null)

    /** Открытый экран плагина («Открыть» в карточке плагина): id плагина. */
    var pluginUiOpen by mutableStateOf<String?>(null)

    /** Режим Wave 6: Direct SSE («Общение»), Инкогнито (RAM) или Агент (Linux/Host). */
    var chatMode by mutableStateOf(ChatMode.DIRECT)
    var isCodingWorkspace by mutableStateOf(false)
    var escalatedToAgent by mutableStateOf(false)
    var selectedFolderId by mutableStateOf<String?>(null)
    var showBookmarksInDrawer by mutableStateOf(false)
    var pendingVoiceRecord by mutableStateOf(false)
    var pendingCameraCapture by mutableStateOf(false)
    var needsLinuxDataInterpreter by mutableStateOf(false)
    var chatSearchOpen by mutableStateOf(false)
    var chatSearchQuery by mutableStateOf("")
    var chatOutlineOpenTick by mutableIntStateOf(0)
    var activeDirectQuote by mutableStateOf<QuotedReply?>(null)
    var showIncognitoEscalateConfirm by mutableStateOf(false)
    var pendingScrollToMessageId by mutableStateOf<String?>(null)

    /** Состояние адаптивного Split-Screen IDE (`>= 840.dp` 2-pane, `>= 1200.dp` 3-pane) и палитры `Ctrl+K`. */
    var ideSplitActive by mutableStateOf(false)
    var ideThreePaneActive by mutableStateOf(false)
    var ideExplorerCollapsed by mutableStateOf(false)
    var ideRightTab by mutableStateOf(IdeRightTab.FILES)
    var ideBrowserTarget by mutableStateOf<BrowserTarget?>(null)
    var commandPaletteOpen by mutableStateOf(false)
    var filesOpenDiffReviewTick by mutableIntStateOf(0)
    var filesOpenSearchTick by mutableIntStateOf(0)
    var filesOpenCommitTick by mutableIntStateOf(0)
    var filesOpenCloneTick by mutableIntStateOf(0)

    val effectiveChatHostId: String
        get() = when (chatMode) {
            ChatMode.DIRECT -> DIRECT_HOST_ID
            ChatMode.INCOGNITO -> INCOGNITO_HOST_ID
            ChatMode.AGENT -> activeHostId
        }

    val requiresLinuxRuntime: Boolean
        get() = chatMode == ChatMode.AGENT ||
            activePage == ActivePage.TERMINAL ||
            activePage == ActivePage.FILES ||
            activePage == ActivePage.PLUGINS ||
            activePage == ActivePage.AUTOMATION

    val effectiveCodingMode: Boolean
        get() = ChameleonPolicy.isCodingMode(
            showCodingView = currentAppSettings.showCodingView || escalatedToAgent,
            chatMode = chatMode,
            isCodingWorkspace = isCodingWorkspace,
        )

    internal fun restoreNavTab(tab: NavTab) {
        navTabState = tab
    }
}

internal fun saveAppUiStateToList(state: AppUiState): List<String> {
    val safeMode = if (state.chatMode == ChatMode.INCOGNITO) ChatMode.DIRECT else state.chatMode
    return listOf(
        state.activePage.name,
        state.activeHostId,
        state.selectedSessionId.orEmpty(),
        state.settingsInitialSection?.name.orEmpty(),
        state.filesDir.absolutePath,
        state.pendingChatId,
        state.pluginsReturnPage.name,
        safeMode.name,
        state.selectedFolderId.orEmpty(),
        state.activeNavTab.name,
        state.ideRightTab.name,
        state.settingsReturnPage.name,
    )
}

internal fun restoreAppUiStateFromList(
    saved: List<String>,
    initialSettings: AppSettings,
    initialWorkspace: java.io.File,
    initialAllFilesAccess: Boolean,
): AppUiState = AppUiState(initialSettings, initialWorkspace, initialAllFilesAccess).apply {
    activePage = saved.getOrNull(0)?.let { runCatching { ActivePage.valueOf(it) }.getOrNull() } ?: ActivePage.CHAT
    saved.getOrNull(1)?.let { activeHostId = it }
    selectedSessionId = saved.getOrNull(2)?.ifBlank { null }
    settingsInitialSection = saved.getOrNull(3)?.let {
        runCatching { com.dsh.feature.settings.ui.StPage.valueOf(it) }.getOrNull()
    }
    saved.getOrNull(4)?.takeIf { it.isNotBlank() }?.let { filesDir = java.io.File(it) }
    saved.getOrNull(5)?.takeIf { it.isNotBlank() }?.let { pendingChatId = it }
    saved.getOrNull(6)?.let {
        pluginsReturnPage = runCatching { ActivePage.valueOf(it) }.getOrDefault(ActivePage.CHAT)
    }
    saved.getOrNull(7)?.let { rawMode ->
        val parsed = runCatching { ChatMode.valueOf(rawMode) }.getOrDefault(ChatMode.DIRECT)
        chatMode = if (parsed == ChatMode.INCOGNITO) ChatMode.DIRECT else parsed
    }
    saved.getOrNull(8)?.takeIf { it.isNotBlank() }?.let { selectedFolderId = it }
    saved.getOrNull(9)?.let { rawTab ->
        runCatching { NavTab.valueOf(rawTab) }.getOrNull()?.let { restoreNavTab(it) }
    }
    saved.getOrNull(10)?.let { rawRight ->
        ideRightTab = runCatching { IdeRightTab.valueOf(rawRight) }.getOrDefault(IdeRightTab.FILES)
    }
    saved.getOrNull(11)?.let { rawReturn ->
        settingsReturnPage = runCatching { ActivePage.valueOf(rawReturn) }.getOrDefault(ActivePage.CHAT)
    }
}

/** Создать состояние; начальные значения — из сохранённых настроек, рабочей папки и разрешений. */
@Composable
fun rememberAppUiState(
    initialSettings: AppSettings,
    initialWorkspace: java.io.File,
    initialAllFilesAccess: Boolean,
): AppUiState = androidx.compose.runtime.saveable.rememberSaveable(
    saver = androidx.compose.runtime.saveable.listSaver(
        save = { state: AppUiState -> saveAppUiStateToList(state) },
        restore = { saved -> restoreAppUiStateFromList(saved, initialSettings, initialWorkspace, initialAllFilesAccess) },
    ),
) { AppUiState(initialSettings, initialWorkspace, initialAllFilesAccess) }
