package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.model.ChatMode
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.runtime.host.RuntimeLayout
import java.io.File

/** Вкладки правой панели адаптивного Split-Screen IDE (`>= 840.dp && effectiveCodingMode`). */
enum class IdeRightTab {
    FILES,
    DIFF_REVIEW,
    TERMINAL,
    BROWSER,
}

enum class IdeShortcutAction {
    COMMAND_PALETTE,
    TOGGLE_TERMINAL,
    SEARCH,
}

/**
 * Проверка блокировки горячих клавиш: учитывает [LocalScreenLocked], глобальный [ScreenLockState]
 * и биометрический замок ([DshUserPrefs.biometric] && [BiometricLock.locked]).
 */
internal fun isShortcutBlocked(localScreenLocked: Boolean): Boolean =
    localScreenLocked ||
        ScreenLockState.locked ||
        (DshUserPrefs.biometric && BiometricLock.isLockedNow())

/** Распознавание глобальных комбинаций аппаратной клавиатуры (`Ctrl+K`, `Ctrl+\``, `Ctrl+F`). */
internal fun matchIdeGlobalShortcut(event: KeyEvent, localScreenLocked: Boolean): IdeShortcutAction? {
    if (isShortcutBlocked(localScreenLocked)) return null
    if (event.type != KeyEventType.KeyDown) return null
    val primaryMod = event.isCtrlPressed || event.isMetaPressed
    if (!primaryMod || event.isAltPressed || event.isShiftPressed) return null
    return when (event.key) {
        Key.K -> IdeShortcutAction.COMMAND_PALETTE
        Key.Grave -> IdeShortcutAction.TOGGLE_TERMINAL
        Key.F -> IdeShortcutAction.SEARCH
        else -> null
    }
}

/**
 * Корневой перехватчик горячих клавиш аппаратной клавиатуры:
 * - `Ctrl+K`: палитра быстрого перехода / поиска сессий и разделов;
 * - `Ctrl+\``: переключение Терминала (в Split-Screen IDE или отдельной страницей, когда активен режим кода);
 * - `Ctrl+F`: поиск в чате или по файлам проекта (если активна страница/панель Файлов).
 */
@Composable
internal fun IdeHardwareShortcutsBox(
    ui: AppUiState,
    rightPaneFocused: Boolean,
    terminalSupported: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val localLocked = LocalScreenLocked.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                val action = matchIdeGlobalShortcut(event, localLocked) ?: return@onPreviewKeyEvent false
                when (action) {
                    IdeShortcutAction.COMMAND_PALETTE -> {
                        ui.commandPaletteOpen = !ui.commandPaletteOpen
                        true
                    }
                    IdeShortcutAction.TOGGLE_TERMINAL -> {
                        if (!ui.effectiveCodingMode || !terminalSupported) return@onPreviewKeyEvent false
                        if (ui.ideSplitActive) {
                            ui.ideRightTab = if (ui.ideRightTab == IdeRightTab.TERMINAL) IdeRightTab.FILES else IdeRightTab.TERMINAL
                            ui.selectNavTab(if (ui.ideRightTab == IdeRightTab.TERMINAL) NavTab.TERMINAL else NavTab.FILES)
                        } else {
                            ui.activePage = if (ui.activePage == ActivePage.TERMINAL) ActivePage.CHAT else ActivePage.TERMINAL
                        }
                        true
                    }
                    IdeShortcutAction.SEARCH -> {
                        val searchInFiles = ui.activePage == ActivePage.FILES ||
                            (ui.ideSplitActive && ui.ideRightTab == IdeRightTab.FILES && rightPaneFocused)
                        if (searchInFiles && ui.effectiveCodingMode) {
                            ui.filesOpenSearchTick += 1
                        } else {
                            ui.activePage = ActivePage.CHAT
                            ui.chatSearchOpen = true
                        }
                        true
                    }
                }
            },
    ) {
        content()
    }
}

/**
 * Адаптивный IDE-хост Дизайн-системы 2.0 (`840–1199dp` 2-pane, `>= 1200dp` 3-pane с деревом файлов `233dp`).
 * Каждая одновременно смонтированная панель получает собственный ключ `SaveableStateProvider("pane:...")`
 * и обёртку [PageContentSlot].
 */
@Composable
internal fun AdaptiveIdeWorkspaceHost(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    pageState: SaveableStateHolder,
    layout: RuntimeLayout,
    activeWorkspace: File,
    activeWorkspaceFolderPath: String,
    blockedPorts: Set<Int>,
    terminalSupported: Boolean,
    windowClass: DshWindowClass,
    onRightPaneFocusChanged: (Boolean) -> Unit,
    chatContent: @Composable () -> Unit,
    filesContent: @Composable () -> Unit,
    terminalContent: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val canSplit = (windowClass == DshWindowClass.IDE_TWO_PANE || windowClass == DshWindowClass.IDE_THREE_PANE) &&
            maxHeight >= 480.dp &&
            ui.effectiveCodingMode &&
            (ui.activePage == ActivePage.CHAT || ui.activePage == ActivePage.FILES || ui.activePage == ActivePage.TERMINAL)
        val threePane = canSplit && windowClass == DshWindowClass.IDE_THREE_PANE

        SideEffect {
            ui.ideSplitActive = canSplit
            ui.ideThreePaneActive = threePane
        }
        DisposableEffect(Unit) {
            onDispose {
                ui.ideSplitActive = false
                ui.ideThreePaneActive = false
            }
        }

        LaunchedEffect(canSplit, ui.activePage) {
            if (!canSplit) {
                ui.restoreNavTab(ui.activePage.toNavTab())
                return@LaunchedEffect
            }
            when (ui.activePage) {
                ActivePage.FILES -> ui.selectNavTab(NavTab.FILES)
                ActivePage.TERMINAL -> ui.selectNavTab(NavTab.TERMINAL)
                else -> Unit
            }
        }

        if (!canSplit) {
            pageState.SaveableStateProvider(ui.activePage.paneKey()) {
                when (ui.activePage) {
                    ActivePage.FILES -> PageContentSlot { filesContent() }
                    ActivePage.TERMINAL -> PageContentSlot { terminalContent() }
                    else -> PageContentSlot { chatContent() }
                }
            }
            return@BoxWithConstraints
        }

        val c = Dsh.colors
        val context = LocalContext.current
        val density = LocalDensity.current
        val dividerWidth = 24.dp
        val availableWidth = (maxWidth - dividerWidth).coerceAtLeast(360.dp)
        val totalPx = with(density) { availableWidth.toPx().coerceAtLeast(1f) }
        var liveRatio by remember(DshUserPrefs.ideSplitRatio) {
            mutableFloatStateOf(DshUserPrefs.ideSplitRatio.coerceIn(0.30f, 0.70f))
        }
        val minChatWidth = minOf(360.dp, availableWidth * 0.45f)
        val maxChatWidth = (availableWidth * 0.65f).coerceAtLeast(minChatWidth)
        val leftWidth = (availableWidth * liveRatio).coerceIn(minChatWidth, maxChatWidth)
        val dividerDesc = stringResource(R.string.ide_divider_desc)
        val projectDir = remember(activeWorkspaceFolderPath) { File(activeWorkspaceFolderPath) }
        var selectedExplorerPath by remember(activeWorkspaceFolderPath) { mutableStateOf<String?>(null) }

        Row(modifier = Modifier.fillMaxSize().background(c.bg)) {
            Box(
                modifier = Modifier
                    .width(leftWidth)
                    .fillMaxHeight()
                    .consumeWindowInsets(WindowInsets.statusBars),
            ) {
                pageState.SaveableStateProvider("pane:chat") {
                    PageContentSlot { chatContent() }
                }
            }

            Box(
                modifier = Modifier
                    .width(dividerWidth)
                    .fillMaxHeight()
                    .semantics { contentDescription = dividerDesc }
                    .draggable(
                        orientation = Orientation.Horizontal,
                        state = rememberDraggableState { dx ->
                            liveRatio = (liveRatio + dx / totalPx).coerceIn(0.30f, 0.70f)
                        },
                        onDragStopped = { DshUserPrefs.ideSplitRatio = liveRatio },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(c.line))
                Box(
                    modifier = Modifier
                        .size(width = 4.dp, height = 40.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(c.muted.copy(alpha = 0.45f)),
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(c.bg)
                    .onFocusChanged { onRightPaneFocusChanged(it.hasFocus) },
            ) {
                IdeRightPaneTabBar(
                    selected = ui.ideRightTab,
                    hasBrowserTarget = ui.ideBrowserTarget != null,
                    showExplorerToggle = threePane,
                    explorerCollapsed = ui.ideExplorerCollapsed,
                    onToggleExplorer = { ui.ideExplorerCollapsed = !ui.ideExplorerCollapsed },
                    onSelect = { tab ->
                        ui.ideRightTab = tab
                        when (tab) {
                            IdeRightTab.FILES -> ui.restoreNavTab(NavTab.FILES)
                            IdeRightTab.TERMINAL -> ui.restoreNavTab(NavTab.TERMINAL)
                            else -> Unit
                        }
                    },
                    onPopOutBrowser = {
                        val target = ui.ideBrowserTarget ?: return@IdeRightPaneTabBar
                        val protect = DshUserPrefs.biometric ||
                            ui.chatMode == ChatMode.INCOGNITO ||
                            IncognitoStore.isActiveWithData()
                        runCatching { BrowserActivity.launch(context, target, blockedPorts, protect) }
                    },
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .consumeWindowInsets(WindowInsets.statusBars),
                ) {
                    when (ui.ideRightTab) {
                        IdeRightTab.FILES -> {
                            val showExplorer = threePane && !ui.ideExplorerCollapsed
                            if (showExplorer) {
                                Row(modifier = Modifier.fillMaxSize()) {
                                    pageState.SaveableStateProvider("pane:explorer") {
                                        PageContentSlot {
                                            IdeExplorerTreePane(
                                                projectDir = projectDir,
                                                activeFilePath = selectedExplorerPath,
                                                refreshKey = runtimeUi.filesRevision,
                                                onSelectFile = { picked ->
                                                    selectedExplorerPath = picked.absolutePath
                                                    ui.filesDir = picked
                                                },
                                                onCollapse = { ui.ideExplorerCollapsed = true },
                                            )
                                        }
                                    }
                                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                        pageState.SaveableStateProvider("pane:files") {
                                            PageContentSlot { filesContent() }
                                        }
                                    }
                                }
                            } else {
                                pageState.SaveableStateProvider("pane:files") {
                                    PageContentSlot { filesContent() }
                                }
                            }
                        }
                        IdeRightTab.DIFF_REVIEW -> pageState.SaveableStateProvider("pane:diff") {
                            PageContentSlot {
                                IdeEmbeddedDiffReviewPane(
                                    ui = ui,
                                    runtimeUi = runtimeUi,
                                    layout = layout,
                                    activeWorkspace = activeWorkspace,
                                    activeWorkspaceFolderPath = activeWorkspaceFolderPath,
                                )
                            }
                        }
                        IdeRightTab.TERMINAL -> pageState.SaveableStateProvider("pane:terminal") {
                            PageContentSlot { terminalContent() }
                        }
                        IdeRightTab.BROWSER -> pageState.SaveableStateProvider("pane:browser") {
                            PageContentSlot {
                                IdeEmbeddedBrowserPane(
                                    ui = ui,
                                    blockedPorts = blockedPorts,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
