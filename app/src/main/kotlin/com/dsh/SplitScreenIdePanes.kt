package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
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
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshLogoWordmark
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.feature.files.GitStatusResult
import com.dsh.feature.files.MultiFileDiffReviewScreen
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.WorkspaceGit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Верхняя строка 2-pane / 3-pane IDE (`51-1..54-1`): логотип, проект, ветка, Ctrl+K и статус Host. */
@Composable
internal fun IdeTopWorkspaceBar(
    workspaceLabel: String,
    gitBranch: String?,
    hostLive: Boolean,
    onOpenDrawer: () -> Unit,
    onOpenCommandPalette: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    Column(modifier = modifier.fillMaxWidth().background(c.bg).statusBarsPadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DshLogoWordmark(markSize = 23.dp)
                Text("/", style = Dsh.type.body, color = c.muted)
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(max = 160.dp)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .clickable(role = Role.Button, onClick = onOpenDrawer)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = workspaceLabel,
                        style = Dsh.type.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(DshGlyphs.Chev, contentDescription = null, tint = c.muted, modifier = Modifier.size(15.dp))
                }
                if (!gitBranch.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .widthIn(max = 150.dp)
                            .clip(RoundedCornerShape(DshSpace.chipRadius))
                            .background(c.low)
                            .border(1.dp, c.line, RoundedCornerShape(DshSpace.chipRadius))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(DshGlyphs.Git, contentDescription = null, tint = c.soft, modifier = Modifier.size(14.dp))
                        Text(
                            text = gitBranch,
                            style = Dsh.type.code.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(DshSpace.inputRadius))
                    .background(c.low)
                    .border(1.dp, c.line, RoundedCornerShape(DshSpace.inputRadius))
                    .clickable(role = Role.Button, onClick = onOpenCommandPalette)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(DshGlyphs.Search, contentDescription = null, tint = c.muted, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.more_commands),
                    style = Dsh.type.footnote,
                    color = c.muted,
                    maxLines = 1,
                )
                Text(
                    text = "Ctrl + K",
                    style = Dsh.type.sectionLabel,
                    color = c.muted,
                    maxLines = 1,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (hostLive) c.ok else c.muted),
                )
                Text(
                    text = stringResource(if (hostLive) R.string.ide_host_local else R.string.more_host_offline),
                    style = Dsh.type.footnote.copy(fontWeight = FontWeight.Medium),
                    color = c.ink,
                    maxLines = 1,
                )
                DshIconButton(
                    icon = DshGlyphs.Gear,
                    contentDescription = stringResource(R.string.more_settings),
                    onClick = onOpenSettings,
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

/** Панель вкладок правой области IDE в стиле `.tab` Дизайн-системы 2.0 (`51-1..54-1`). */
@Composable
internal fun IdeRightPaneTabBar(
    selected: IdeRightTab,
    hasBrowserTarget: Boolean,
    showExplorerToggle: Boolean,
    explorerCollapsed: Boolean,
    onToggleExplorer: () -> Unit,
    onSelect: (IdeRightTab) -> Unit,
    onPopOutBrowser: () -> Unit,
    applyStatusBarPadding: Boolean = false,
) {
    val c = Dsh.colors
    val labels = listOf(
        stringResource(R.string.ide_tab_files),
        stringResource(R.string.ide_tab_diff),
        stringResource(R.string.ide_tab_terminal),
        stringResource(R.string.ide_tab_canvas),
    )
    val tabs = listOf(IdeRightTab.FILES, IdeRightTab.DIFF_REVIEW, IdeRightTab.TERMINAL, IdeRightTab.BROWSER)
    val selectedIndex = tabs.indexOf(selected).coerceAtLeast(0)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.bg)
            .then(if (applyStatusBarPadding) Modifier.statusBarsPadding() else Modifier)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showExplorerToggle && selected == IdeRightTab.FILES) {
            DshIconButton(
                icon = DshGlyphs.PanelLeft,
                contentDescription = stringResource(R.string.ide_explorer_toggle),
                tint = if (explorerCollapsed) c.muted else c.accent,
                onClick = onToggleExplorer,
            )
            Spacer(Modifier.width(4.dp))
        }
        Box(modifier = Modifier.weight(1f)) {
            DshTabs(
                tabs = labels,
                selectedIndex = selectedIndex,
                onSelect = { idx -> tabs.getOrNull(idx)?.let(onSelect) },
                scrollable = true,
            )
        }
        if (selected == IdeRightTab.BROWSER && hasBrowserTarget) {
            DshIconButton(
                icon = DshGlyphs.ExternalLink,
                contentDescription = stringResource(R.string.ide_open_browser_window),
                onClick = onPopOutBrowser,
            )
        }
    }
}

internal data class ExplorerEntry(
    val file: File,
    val name: String,
    val isDir: Boolean,
    val depth: Int,
)

private val EXPLORER_SKIP_DIRS = setOf(".git", "node_modules", "build", ".gradle", ".idea", "__pycache__")

internal fun collectExplorerEntries(root: File, maxEntries: Int = 160): List<ExplorerEntry> {
    if (!root.isDirectory) return emptyList()
    val out = ArrayList<ExplorerEntry>(64)
    fun walk(dir: File, depth: Int) {
        if (out.size >= maxEntries || depth > 2) return
        val children = dir.listFiles()?.sortedWith(
            compareBy<File> { !it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
        ) ?: return
        for (child in children) {
            if (out.size >= maxEntries) break
            if (child.isDirectory && child.name in EXPLORER_SKIP_DIRS) continue
            if (!WorkspacePathGuard.contains(root, child, allowRoot = false)) continue
            out += ExplorerEntry(child, child.name, child.isDirectory, depth)
            if (child.isDirectory && depth < 1) {
                walk(child, depth + 1)
            }
        }
    }
    walk(root, 0)
    return out
}

/** Колонка проводника `233dp` для 3-pane IDE (`>= 1200dp`, макет `51-1`). */
@Composable
internal fun IdeExplorerTreePane(
    projectDir: File,
    activeFilePath: String?,
    refreshKey: Int,
    onSelectFile: (File) -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val entries by produceState<List<ExplorerEntry>>(emptyList(), projectDir, refreshKey) {
        value = withContext(Dispatchers.IO) { collectExplorerEntries(projectDir) }
    }
    Row(modifier = modifier.width(DshSpace.treeWidth).fillMaxHeight().background(c.bg)) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.ide_explorer_title).uppercase(),
                    style = Dsh.type.sectionLabel,
                    color = c.muted,
                    modifier = Modifier.padding(start = 6.dp),
                )
                DshIconButton(
                    icon = DshGlyphs.PanelLeft,
                    contentDescription = stringResource(R.string.ide_explorer_toggle),
                    tint = c.muted,
                    onClick = onCollapse,
                )
            }
            if (entries.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.ide_explorer_empty),
                        style = Dsh.type.footnote,
                        color = c.muted,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    items(entries, key = { it.file.absolutePath }) { entry ->
                        val isSelected = activeFilePath == entry.file.absolutePath
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 40.dp)
                                .clip(RoundedCornerShape(DshSpace.chipRadius))
                                .background(if (isSelected) c.blueSoft else c.bg)
                                .clickable(role = Role.Button) { onSelectFile(entry.file) }
                                .padding(
                                    start = (8 + entry.depth * 14).dp,
                                    end = 8.dp,
                                    top = 6.dp,
                                    bottom = 6.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (entry.isDir) DshGlyphs.Folder else DshGlyphs.FileText,
                                contentDescription = null,
                                tint = if (isSelected) c.accent else c.soft,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = entry.name,
                                style = Dsh.type.footnote.copy(
                                    fontWeight = if (isSelected || entry.isDir) FontWeight.Medium else FontWeight.Normal,
                                ),
                                color = if (isSelected) c.accent else c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(c.line))
    }
}

@Composable
internal fun IdeEmbeddedDiffReviewPane(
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
    val statusResult by produceState<GitStatusResult?>(null, filesGit, version) {
        value = withContext(Dispatchers.IO) { filesGit.statusResult() }
    }
    val dirtyInfo = (statusResult as? GitStatusResult.Dirty)?.info?.takeIf { it.changes.isNotEmpty() }
    if (dirtyInfo != null) {
        MultiFileDiffReviewScreen(
            info = dirtyInfo,
            root = projectDir,
            git = filesGit,
            version = version,
            onRefresh = { refreshTick += 1; runtimeUi.filesRevision += 1 },
            onSendComments = { prompt -> ui.pendingAutoSend = prompt },
            onToast = { msg -> android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show() },
        )
    } else {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            when (statusResult) {
                null -> DshSpinner(color = Dsh.colors.accent)
                GitStatusResult.UnsafeConfig ->
                    Text(stringResource(com.dsh.feature.files.R.string.fs_git_unsafe), color = Dsh.colors.soft, style = Dsh.type.callout, textAlign = TextAlign.Center)
                GitStatusResult.NotARepo ->
                    Text(stringResource(com.dsh.feature.files.R.string.fs_git_not_repo), color = Dsh.colors.soft, style = Dsh.type.callout, textAlign = TextAlign.Center)
                GitStatusResult.Unavailable ->
                    Text(stringResource(com.dsh.feature.files.R.string.fs_no_git), color = Dsh.colors.soft, style = Dsh.type.callout, textAlign = TextAlign.Center)
                else ->
                    Text(stringResource(com.dsh.feature.files.R.string.fs_no_changes), color = Dsh.colors.soft, style = Dsh.type.callout, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun IdeEmbeddedBrowserPane(
    ui: AppUiState,
    blockedPorts: Set<Int>,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val target = ui.ideBrowserTarget
    if (target != null) {
        val isSvgCanvas by produceState(
            target.canvasKind?.equals("svg", ignoreCase = true) == true,
            target.canvasId,
            target.canvasKind,
        ) {
            val known = target.canvasKind
            val cid = target.canvasId
            value = when {
                known != null -> known.equals("svg", ignoreCase = true)
                cid != null -> withContext(Dispatchers.IO) { CanvasStage.load(context.cacheDir, cid)?.kind == "svg" }
                else -> false
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            BrowserScreen(
                target = target,
                onClose = { ui.ideBrowserTarget = null },
                blockedPorts = blockedPorts,
                isolatedProcess = false,
                skipDevToolsJs = isSvgCanvas,
                onSendToChat = { md -> ui.pendingComposerText = md },
                sideInspector = maxWidth >= 720.dp,
            )
        }
        return
    }

    var urlInput by remember { mutableStateOf("http://127.0.0.1:5173") }
    var urlError by remember { mutableStateOf(false) }
    val latestBlockedPorts by rememberUpdatedState(blockedPorts)
    val addressLabel = stringResource(R.string.br_address)
    fun openAddress() {
        val normalized = BrowserUrls.normalize(urlInput, latestBlockedPorts)
        if (normalized != null) {
            urlError = false
            ui.ideBrowserTarget = BrowserTarget(normalized)
        } else {
            urlError = true
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(DshSpace.screenMargin),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        DshCircleBadge(size = 48.dp, bg = c.blueSoft, ink = c.accent) {
            Icon(DshGlyphs.Globe, contentDescription = null, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.ide_canvas_empty_title), style = Dsh.type.title, color = c.ink, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.ide_canvas_empty_sub), style = Dsh.type.callout, color = c.soft, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = DshSpace.inputHeight)
                    .clip(RoundedCornerShape(DshSpace.inputRadius))
                    .background(c.low)
                    .border(1.dp, if (urlError) c.danger else c.line, RoundedCornerShape(DshSpace.inputRadius))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (urlInput.isEmpty()) {
                    Text(
                        text = "http://127.0.0.1:5173",
                        style = Dsh.type.body,
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it; if (urlError) urlError = false },
                    singleLine = true,
                    textStyle = Dsh.type.body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { openAddress() }),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = addressLabel },
                )
            }
            DshButton(
                text = stringResource(R.string.ide_canvas_go),
                onClick = { openAddress() },
                kind = DshButtonKind.Primary,
            )
        }
        if (urlError) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.br_refused),
                style = Dsh.type.footnote,
                color = c.danger,
                textAlign = TextAlign.Center,
            )
        }
    }
}
