package com.dsh

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBottomNav
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshLogoMark
import com.dsh.core.designsystem.DshNavItem
import com.dsh.core.designsystem.DshNavRail
import com.dsh.core.designsystem.DshSpace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 4-уровневая адаптивная сетка Дизайн-системы 2.0 (`<600dp`, `600–839dp`, `840–1199dp`, `>=1200dp`). */
enum class DshWindowClass {
    COMPACT,
    RAIL,
    IDE_TWO_PANE,
    IDE_THREE_PANE,
}

internal fun resolveWindowClass(maxWidth: Dp, maxHeight: Dp): DshWindowClass = when {
    maxWidth >= DshSpace.breakpointThreePane && maxHeight >= 480.dp -> DshWindowClass.IDE_THREE_PANE
    maxWidth >= DshSpace.breakpointTwoPane && maxHeight >= 480.dp -> DshWindowClass.IDE_TWO_PANE
    maxWidth >= DshSpace.breakpointRail -> DshWindowClass.RAIL
    else -> DshWindowClass.COMPACT
}

@Composable
internal fun rememberPrimaryNavItems(
    unreadChatsCount: Int,
    activeTasksCount: Int,
    moreBadgeCount: Int,
): List<DshNavItem> = listOf(
    DshNavItem(
        id = NavTab.CHATS.name,
        label = stringResource(R.string.nav_chats),
        icon = DshGlyphs.Chats,
        badgeCount = unreadChatsCount,
    ),
    DshNavItem(
        id = NavTab.FILES.name,
        label = stringResource(R.string.nav_files),
        icon = DshGlyphs.FileStack,
    ),
    DshNavItem(
        id = NavTab.TERMINAL.name,
        label = stringResource(R.string.nav_terminal),
        icon = DshGlyphs.Term,
    ),
    DshNavItem(
        id = NavTab.TASKS.name,
        label = stringResource(R.string.nav_tasks),
        icon = DshGlyphs.Bolt,
        badgeCount = activeTasksCount,
    ),
    DshNavItem(
        id = NavTab.MORE.name,
        label = stringResource(R.string.nav_more),
        icon = DshGlyphs.LayoutGrid,
        badgeCount = moreBadgeCount,
    ),
)

/**
 * Адаптивная навигационная оболочка Дизайн-системы 2.0:
 * - `< 600dp`: 5-вкладочная `DshBottomNav` с `consumeWindowInsets(innerPadding)`;
 * - `600–839dp` (или широкие низкие `< 480dp`): боковая `DshNavRail` `68dp`;
 * - `840–1199dp` и `>= 1200dp` в режиме разработки: `IdeTopWorkspaceBar` + `DshNavRail` + 2/3-pane IDE.
 */
@Composable
internal fun MainAppShell(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    activeWorkspace: File,
    activeWorkspaceFolderPath: String,
    workspaceLabel: String,
    hostLive: Boolean,
    hasActiveMessages: Boolean,
    unreadChatsCount: Int,
    activeTasksCount: Int,
    moreBadgeCount: Int,
    drawerOrSheetOpen: Boolean,
    onOpenDrawer: () -> Unit,
    onBottomNavVisibleChanged: (Boolean) -> Unit,
    content: @Composable (windowClass: DshWindowClass, hasPrimaryNavChrome: Boolean) -> Unit,
) {
    val context = LocalContext.current
    BackHandler(enabled = !drawerOrSheetOpen && ui.activePage != ActivePage.CHAT) {
        when (ui.activePage) {
            ActivePage.FILES -> {
                ui.filesDir = activeWorkspace
                ui.activePage = ActivePage.CHAT
            }
            ActivePage.PLUGINS -> ui.closePlugins()
            ActivePage.SETTINGS -> ui.closeSettings()
            ActivePage.TERMINAL, ActivePage.AUTOMATION, ActivePage.MORE -> ui.activePage = ActivePage.CHAT
            ActivePage.CHAT -> Unit
        }
    }
    LaunchedEffect(Unit) {
        if (AppLanguage.consumeReturnToLook(context)) {
            ui.settingsInitialSection = com.dsh.feature.settings.ui.StPage.Look
            ui.activePage = ActivePage.SETTINGS
        }
    }
    val pageFocus = LocalFocusManager.current
    val pageKeyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(ui.activePage) {
        if (ui.activePage == ActivePage.CHAT) return@LaunchedEffect
        pageFocus.clearFocus(force = true)
        pageKeyboard?.hide()
    }

    val navItems = rememberPrimaryNavItems(
        unreadChatsCount = unreadChatsCount,
        activeTasksCount = activeTasksCount,
        moreBadgeCount = moreBadgeCount,
    )
    val onSelectTab: (String) -> Unit = { id ->
        runCatching { NavTab.valueOf(id) }.getOrNull()?.let { tab ->
            ui.selectNavTab(tab)
        }
    }
    val gitBranch by produceState<String?>(null, activeWorkspace, activeWorkspaceFolderPath, runtimeUi.filesRevision) {
        value = withContext(Dispatchers.IO) { readGitBranch(File(activeWorkspaceFolderPath), activeWorkspace) }
    }
    val showRootfsBanner = runtimeUi.rootfsUpdateAvailable &&
        !runtimeUi.rootfsUpdateBannerDismissed &&
        !runtimeUi.forceRootfsInstall &&
        runtimeUi.rootfsReady == true
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val imeVisible by remember(density, imeInsets) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Dsh.colors.bg)) {
        val windowClass = resolveWindowClass(maxWidth, maxHeight)
        val isIdeChrome = (windowClass == DshWindowClass.IDE_TWO_PANE || windowClass == DshWindowClass.IDE_THREE_PANE) &&
            ui.effectiveCodingMode &&
            (ui.activePage == ActivePage.CHAT || ui.activePage == ActivePage.FILES || ui.activePage == ActivePage.TERMINAL)
        val selectedNavId = (if (isIdeChrome) ui.activeNavTab else ui.activePage.toNavTab()).name
        val showBottomNav = windowClass == DshWindowClass.COMPACT &&
            ui.activePage.isTopLevelTab() &&
            !(ui.activePage == ActivePage.CHAT && hasActiveMessages) &&
            !imeVisible
        val showRail = windowClass != DshWindowClass.COMPACT
        val padContentNavBars = !showBottomNav && ui.activePage != ActivePage.CHAT && !isIdeChrome

        SideEffect { onBottomNavVisibleChanged(showBottomNav) }

        val bannerSlot: @Composable (Boolean) -> Unit = { padStatusBar ->
            if (showRootfsBanner) {
                RootfsUpdateBanner(
                    installed = runtimeUi.installedRootfsVersion.orEmpty(),
                    available = runtimeUi.availableRootfsVersion.orEmpty(),
                    onUpdate = { runtimeUi.showRootfsUpdatePrompt = true },
                    onDismiss = { runtimeUi.rootfsUpdateBannerDismissed = true },
                    modifier = Modifier
                        .background(Dsh.colors.bg)
                        .then(if (padStatusBar) Modifier.statusBarsPadding() else Modifier),
                )
            }
        }

        if (showRail) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (isIdeChrome) {
                    IdeTopWorkspaceBar(
                        workspaceLabel = workspaceLabel,
                        gitBranch = gitBranch,
                        hostLive = hostLive,
                        onOpenDrawer = onOpenDrawer,
                        onOpenCommandPalette = { ui.commandPaletteOpen = true },
                        onOpenSettings = {
                            ui.settingsInitialSection = null
                            ui.activePage = ActivePage.SETTINGS
                        },
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(if (isIdeChrome) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier),
                ) {
                    DshNavRail(
                        items = navItems,
                        selectedId = selectedNavId,
                        onSelect = onSelectTab,
                        header = {
                            DshIconButton(
                                icon = DshGlyphs.PanelLeft,
                                contentDescription = stringResource(R.string.action_more),
                                onClick = onOpenDrawer,
                            )
                        },
                        footer = {
                            DshLogoMark(size = 24.dp, tint = Dsh.colors.accent)
                        },
                    )
                    Column(modifier = Modifier.weight(1f).fillMaxSize()) {
                        bannerSlot(!isIdeChrome)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .then(if (padContentNavBars) Modifier.navigationBarsPadding() else Modifier)
                                .then(
                                    if (showRootfsBanner && !isIdeChrome) {
                                        Modifier.consumeWindowInsets(WindowInsets.statusBars)
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            content(windowClass, true)
                        }
                    }
                }
            }
        } else {
            Scaffold(
                containerColor = Dsh.colors.bg,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (showBottomNav) {
                        DshBottomNav(
                            items = navItems,
                            selectedId = selectedNavId,
                            onSelect = onSelectTab,
                        )
                    }
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding),
                ) {
                    bannerSlot(true)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .then(if (padContentNavBars) Modifier.navigationBarsPadding() else Modifier)
                            .then(
                                if (showRootfsBanner) {
                                    Modifier.consumeWindowInsets(WindowInsets.statusBars)
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        content(windowClass, showBottomNav)
                    }
                }
            }
        }
    }
}
