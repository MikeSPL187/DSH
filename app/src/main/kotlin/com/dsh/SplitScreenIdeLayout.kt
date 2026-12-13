package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.ChatMode
import com.dsh.core.model.SessionInfo
import com.dsh.feature.files.GitInfo
import com.dsh.feature.files.MultiFileDiffReviewScreen
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.WorkspaceGit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Вкладки правой панели адаптивного Split-Screen IDE (`>= 600.dp && effectiveCodingMode`). */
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
        (DshUserPrefs.biometric && BiometricLock.locked)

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
 * (`Ctrl+Enter` обрабатывается непосредственно в `ChatComposerBar` перед вставкой перевода строки).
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
 * Адаптивный двухпанельный Split-Screen IDE для планшетов, складных экранов, альбомного режима и DeX (`>= 600.dp`).
 * Строго скрыт в режимах Direct/Incognito (`!ui.effectiveCodingMode`, «Хамелеон»).
 */
@Composable
internal fun AdaptiveIdeWorkspaceHost(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    layout: RuntimeLayout,
    activeWorkspace: File,
    activeWorkspaceFolderPath: String,
    blockedPorts: Set<Int>,
    terminalSupported: Boolean,
    onRightPaneFocusChanged: (Boolean) -> Unit,
    chatContent: @Composable () -> Unit,
    filesContent: @Composable () -> Unit,
    terminalContent: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val canSplit = maxWidth >= 600.dp &&
            ui.effectiveCodingMode &&
            (ui.activePage == ActivePage.CHAT || ui.activePage == ActivePage.FILES || ui.activePage == ActivePage.TERMINAL)

        SideEffect { ui.ideSplitActive = canSplit }

        LaunchedEffect(canSplit, ui.activePage) {
            if (!canSplit) return@LaunchedEffect
            when (ui.activePage) {
                ActivePage.FILES -> {
                    ui.ideRightTab = IdeRightTab.FILES
                    ui.activePage = ActivePage.CHAT
                }
                ActivePage.TERMINAL -> {
                    ui.ideRightTab = IdeRightTab.TERMINAL
                    ui.activePage = ActivePage.CHAT
                }
                else -> Unit
            }
        }

        if (!canSplit) {
            when (ui.activePage) {
                ActivePage.FILES -> filesContent()
                ActivePage.TERMINAL -> terminalContent()
                else -> chatContent()
            }
            return@BoxWithConstraints
        }

        val c = Dsh.colors
        val context = LocalContext.current
        val density = LocalDensity.current
        val dividerWidth = 12.dp
        val availableWidth = (maxWidth - dividerWidth).coerceAtLeast(320.dp)
        val totalPx = with(density) { availableWidth.toPx().coerceAtLeast(1f) }
        var liveRatio by remember(DshUserPrefs.ideSplitRatio) {
            mutableFloatStateOf(DshUserPrefs.ideSplitRatio.coerceIn(0.30f, 0.70f))
        }
        val leftWidth = (availableWidth * liveRatio).coerceIn(availableWidth * 0.30f, availableWidth * 0.70f)
        val dividerDesc = stringResource(R.string.ide_divider_desc)

        Row(modifier = Modifier.fillMaxSize().background(c.bg)) {
            Box(modifier = Modifier.width(leftWidth).fillMaxHeight()) {
                chatContent()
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
                        onDragStopped = {
                            DshUserPrefs.ideSplitRatio = liveRatio
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(c.line))
                Box(
                    modifier = Modifier
                        .size(width = 4.dp, height = 40.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(c.t3.copy(alpha = 0.45f)),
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
                    onSelect = { ui.ideRightTab = it },
                    onPopOutBrowser = {
                        val target = ui.ideBrowserTarget ?: return@IdeRightPaneTabBar
                        val protect = DshUserPrefs.biometric ||
                            ui.chatMode == ChatMode.INCOGNITO ||
                            IncognitoStore.isActiveWithData()
                        runCatching { BrowserActivity.launch(context, target, blockedPorts, protect) }
                    },
                )

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (ui.ideRightTab) {
                        IdeRightTab.FILES -> filesContent()
                        IdeRightTab.DIFF_REVIEW -> IdeEmbeddedDiffReviewPane(
                            ui = ui,
                            runtimeUi = runtimeUi,
                            layout = layout,
                            activeWorkspace = activeWorkspace,
                            activeWorkspaceFolderPath = activeWorkspaceFolderPath,
                        )
                        IdeRightTab.TERMINAL -> terminalContent()
                        IdeRightTab.BROWSER -> IdeEmbeddedBrowserPane(
                            ui = ui,
                            blockedPorts = blockedPorts,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IdeRightPaneTabBar(
    selected: IdeRightTab,
    hasBrowserTarget: Boolean,
    onSelect: (IdeRightTab) -> Unit,
    onPopOutBrowser: () -> Unit,
) {
    val c = Dsh.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .background(c.s1)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IdeTabPill(stringResource(R.string.ide_tab_files), DshGlyphs.Folder, selected == IdeRightTab.FILES) {
                onSelect(IdeRightTab.FILES)
            }
            IdeTabPill(stringResource(R.string.ide_tab_diff), DshGlyphs.Eye, selected == IdeRightTab.DIFF_REVIEW) {
                onSelect(IdeRightTab.DIFF_REVIEW)
            }
            IdeTabPill(stringResource(R.string.ide_tab_terminal), DshGlyphs.Term, selected == IdeRightTab.TERMINAL) {
                onSelect(IdeRightTab.TERMINAL)
            }
            IdeTabPill(stringResource(R.string.ide_tab_canvas), DshGlyphs.Globe, selected == IdeRightTab.BROWSER) {
                onSelect(IdeRightTab.BROWSER)
            }
        }
        if (selected == IdeRightTab.BROWSER && hasBrowserTarget) {
            DshIconButton(
                icon = DshGlyphs.Share,
                contentDescription = stringResource(R.string.ide_open_browser_window),
                modifier = Modifier.size(40.dp),
                onClick = onPopOutBrowser,
            )
        }
    }
}

@Composable
private fun IdeTabPill(
    label: String,
    icon: ImageVector,
    active: Boolean,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(if (active) c.accentSoft else c.s2)
            .border(1.dp, if (active) c.accent.copy(alpha = 0.45f) else c.line, shape)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (active) c.accent else c.t2, modifier = Modifier.size(16.dp))
        Text(
            text = label,
            color = if (active) c.accent else c.t1,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun IdeEmbeddedDiffReviewPane(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    layout: RuntimeLayout,
    activeWorkspace: File,
    activeWorkspaceFolderPath: String,
) {
    val context = LocalContext.current
    val projectDir = remember(activeWorkspaceFolderPath) { File(activeWorkspaceFolderPath) }
    val filesGit = remember(activeWorkspace, runtimeUi.activeWorkspaceName, activeWorkspaceFolderPath) {
        WorkspaceFilesGit(WorkspaceGit(layout, activeWorkspace), runtimeUi.activeWorkspaceName, projectDir)
    }
    var refreshTick by remember { mutableIntStateOf(0) }
    val version = runtimeUi.filesRevision + refreshTick
    val statusResult by produceState<com.dsh.feature.files.GitStatusResult?>(null, filesGit, version) {
        value = withContext(Dispatchers.IO) {
            filesGit.statusResult()
        }
    }
    val gitInfo = when (val st = statusResult) {
        is com.dsh.feature.files.GitStatusResult.Clean -> st.info
        is com.dsh.feature.files.GitStatusResult.Dirty -> st.info
        else -> null
    }
    if (gitInfo != null) {
        MultiFileDiffReviewScreen(
            info = gitInfo,
            root = projectDir,
            git = filesGit,
            version = version,
            onRefresh = { refreshTick += 1; runtimeUi.filesRevision += 1 },
            onSendComments = { prompt ->
                ui.pendingAutoSend = prompt
            },
            onToast = { msg -> android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show() },
        )
    } else {
        val emptyMsg = when (statusResult) {
            com.dsh.feature.files.GitStatusResult.UnsafeConfig -> stringResource(com.dsh.feature.files.R.string.fs_git_unsafe)
            com.dsh.feature.files.GitStatusResult.NotARepo -> stringResource(com.dsh.feature.files.R.string.fs_git_not_repo)
            com.dsh.feature.files.GitStatusResult.Unavailable -> stringResource(com.dsh.feature.files.R.string.fs_no_git)
            null -> null
            else -> stringResource(com.dsh.feature.files.R.string.fs_no_changes)
        }
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            if (emptyMsg != null) {
                Text(emptyMsg, color = Dsh.colors.t2, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun IdeEmbeddedBrowserPane(
    ui: AppUiState,
    blockedPorts: Set<Int>,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val target = ui.ideBrowserTarget
    if (target != null) {
        val isSvgCanvas by produceState(false, target.canvasId) {
            val cid = target.canvasId
            value = if (cid != null) {
                withContext(Dispatchers.IO) { CanvasStage.load(context.cacheDir, cid)?.kind == "svg" }
            } else false
        }
        BrowserScreen(
            target = target,
            onClose = { ui.ideBrowserTarget = null },
            blockedPorts = blockedPorts,
            isolatedProcess = false,
            skipDevToolsJs = isSvgCanvas,
            onSendToChat = { md -> ui.pendingComposerText = md },
        )
        return
    }

    var urlInput by remember { mutableStateOf("http://127.0.0.1:5173") }
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(DshGlyphs.Globe, contentDescription = null, tint = c.accent, modifier = Modifier.size(36.dp))
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.ide_canvas_empty_title), style = Dsh.type.title, color = c.t1, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.ide_canvas_empty_sub), style = Dsh.type.callout, color = c.t2, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.s2)
                    .border(1.dp, c.line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    singleLine = true,
                    textStyle = Dsh.type.body.copy(color = c.t1),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        BrowserUrls.normalize(urlInput, blockedPorts)?.let { ui.ideBrowserTarget = BrowserTarget(it) }
                    }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            KBtn(
                text = "Go",
                onClick = {
                    BrowserUrls.normalize(urlInput, blockedPorts)?.let { ui.ideBrowserTarget = BrowserTarget(it) }
                },
                kind = BtnKind.Primary,
                height = 42.dp,
                radius = 12.dp,
            )
        }
    }
}

/** Модальная палитра быстрого перехода `Ctrl+K` (сессии, Новый чат, Файлы, Diff Review, Терминал, Настройки). */
@Composable
internal fun IdeCommandPaletteDialog(
    ui: AppUiState,
    sessions: List<SessionInfo>,
    directSessions: List<SessionInfo>,
    terminalSupported: Boolean,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    var query by remember { mutableStateOf("") }
    val newChatLabel = stringResource(R.string.widget_new_chat)
    val filesLabel = stringResource(R.string.ide_tab_files)
    val diffLabel = stringResource(R.string.ide_tab_diff)
    val termLabel = stringResource(R.string.ide_tab_terminal)
    val settingsLabel = stringResource(com.dsh.feature.settings.R.string.st_title)

    data class PaletteEntry(val id: String, val title: String, val sub: String, val icon: ImageVector, val onPick: () -> Unit)

    val entries = remember(query, sessions, directSessions, ui.effectiveCodingMode, ui.ideSplitActive, terminalSupported) {
        val list = mutableListOf<PaletteEntry>()
        list += PaletteEntry("cmd:new", newChatLabel, "Chat", DshGlyphs.New) {
            ui.selectedSessionId = null
            ui.activePage = ActivePage.CHAT
        }
        if (ui.effectiveCodingMode) {
            list += PaletteEntry("cmd:files", filesLabel, "Workspace", DshGlyphs.Folder) {
                if (ui.ideSplitActive) ui.ideRightTab = IdeRightTab.FILES else ui.activePage = ActivePage.FILES
            }
            list += PaletteEntry("cmd:diff", diffLabel, "Git", DshGlyphs.Eye) {
                if (ui.ideSplitActive) {
                    ui.ideRightTab = IdeRightTab.DIFF_REVIEW
                } else {
                    ui.filesOpenDiffReviewTick += 1
                    ui.activePage = ActivePage.FILES
                }
            }
            if (terminalSupported) {
                list += PaletteEntry("cmd:term", termLabel, "Ctrl+`", DshGlyphs.Term) {
                    if (ui.ideSplitActive) ui.ideRightTab = IdeRightTab.TERMINAL else ui.activePage = ActivePage.TERMINAL
                }
            }
        }
        list += PaletteEntry("cmd:settings", settingsLabel, "App", DshGlyphs.Gear) {
            ui.activePage = ActivePage.SETTINGS
        }
        directSessions.take(20).forEach { s ->
            list += PaletteEntry("direct:${s.sessionId}", s.title.ifBlank { s.sessionId }, "Direct", DshGlyphs.Msg) {
                ui.chatMode = ChatMode.DIRECT
                ui.selectedSessionId = s.sessionId
                ui.activePage = ActivePage.CHAT
            }
        }
        sessions.take(30).forEach { s ->
            list += PaletteEntry("agent:${s.sessionId}", s.title.ifBlank { s.sessionId }, "Agent", DshGlyphs.Code) {
                ui.chatMode = ChatMode.AGENT
                ui.selectedSessionId = s.sessionId
                ui.activePage = ActivePage.CHAT
            }
        }
        val q = query.trim()
        if (q.isEmpty()) list else list.filter { it.title.contains(q, ignoreCase = true) || it.sub.contains(q, ignoreCase = true) }
    }

    DshDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.ide_palette_title),
        closeLabel = stringResource(R.string.action_cancel),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.s2)
                    .border(1.dp, c.line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Search, contentDescription = null, tint = c.t3, modifier = Modifier.size(16.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(stringResource(R.string.ide_palette_hint), color = c.t3, fontSize = 14.sp)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = Dsh.type.body.copy(color = c.t1),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(entries, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                item.onPick()
                                onDismiss()
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(item.icon, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
                        Text(
                            text = item.title,
                            color = c.t1,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(text = item.sub, color = c.t3, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
