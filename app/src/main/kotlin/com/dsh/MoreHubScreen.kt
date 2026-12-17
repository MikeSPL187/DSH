package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.bridge.BridgePluginCatalogData
import com.dsh.core.bridge.BridgePluginCatalogSource
import com.dsh.core.data.AgentMemory
import com.dsh.core.data.DshRepository
import com.dsh.core.data.getBookmarks
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCobaltPanel
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshLogoMark
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshScreenTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTopBar2
import com.dsh.core.model.ChatMode
import com.dsh.core.model.HostDescriptor
import com.dsh.feature.settings.ui.StPage
import com.dsh.runtime.host.RuntimePhase
import com.dsh.runtime.host.RuntimeStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Центр управления «Ещё» (макет `04-4` Дизайн-системы 2.0):
 * собирает живые данные рабочего пространства, ветки Git, статуса Host,
 * расширений, памяти и закладок без вымышленных метрик.
 */
@Composable
internal fun MoreHubRoute(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    dshRepository: DshRepository,
    bridgePluginCatalog: BridgePluginCatalogData,
    status: RuntimeStatus,
    activeWorkspace: File,
    activeWorkspaceFolderPath: String,
    workspaceLabel: String,
    onOpenDrawer: () -> Unit,
) {
    val context = LocalContext.current
    val memoryState by AgentMemory.state.collectAsState()
    val bookmarks by remember(dshRepository) { dshRepository.getBookmarks() }.collectAsState(initial = emptyList())
    val gitBranch by produceState<String?>(null, activeWorkspace, activeWorkspaceFolderPath, runtimeUi.filesRevision) {
        value = withContext(Dispatchers.IO) { readGitBranch(File(activeWorkspaceFolderPath), activeWorkspace) }
    }
    val isLocalOrSsh = ui.activeHostId == HostDescriptor.Local().id || ui.activeHostId.startsWith("ssh_")
    val hostConnected = !runtimeUi.hostAuthFailed && (
        if (isLocalOrSsh) status.phase == RuntimePhase.RUNNING && runtimeUi.localHostBound else true
    )
    val hostStatusText = when {
        hostConnected -> stringResource(R.string.more_host_connected)
        ui.chatMode != ChatMode.AGENT && !ui.effectiveCodingMode -> stringResource(R.string.more_host_direct)
        else -> stringResource(R.string.more_host_offline)
    }
    val enabledPluginsCount = if (bridgePluginCatalog.source == BridgePluginCatalogSource.NONE) {
        null
    } else {
        bridgePluginCatalog.bundles.count { it.enabled } +
            runtimeUi.nativePluginItems.count { it.statusLabel == context.getString(R.string.plugin_status_installed) }
    }

    MoreHubContent(
        workspaceLabel = workspaceLabel,
        gitBranch = gitBranch,
        hostStatusText = hostStatusText,
        enabledPluginsCount = enabledPluginsCount,
        memoryFactCount = memoryState.facts.size,
        bookmarkCount = bookmarks.size,
        versionName = BuildConfig.VERSION_NAME,
        onOpenDrawer = onOpenDrawer,
        onOpenExtensions = { ui.activePage = ActivePage.PLUGINS },
        onOpenCommands = { ui.commandPaletteOpen = true },
        onOpenMemory = {
            ui.settingsInitialSection = StPage.Memory
            ui.activePage = ActivePage.SETTINGS
        },
        onOpenBookmarks = {
            ui.showBookmarksInDrawer = true
            onOpenDrawer()
        },
        onOpenSettings = {
            ui.settingsInitialSection = null
            ui.activePage = ActivePage.SETTINGS
        },
    )
}

/** Чистый stateless-экран `04-4` для прод-рендера и Robolectric-тестов. */
@Composable
fun MoreHubContent(
    workspaceLabel: String,
    gitBranch: String?,
    hostStatusText: String,
    enabledPluginsCount: Int?,
    memoryFactCount: Int,
    bookmarkCount: Int,
    versionName: String,
    onOpenDrawer: () -> Unit,
    onOpenExtensions: () -> Unit,
    onOpenCommands: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val statusLine = listOfNotNull(gitBranch?.takeIf { it.isNotBlank() }, hostStatusText.takeIf { it.isNotBlank() })
        .joinToString("   /   ")
    val extensionsSub = if (enabledPluginsCount != null) {
        pluralStringResource(R.plurals.more_extensions_sub, enabledPluginsCount, enabledPluginsCount)
    } else {
        stringResource(R.string.more_host_offline)
    }
    val memorySub = pluralStringResource(R.plurals.more_memory_facts, memoryFactCount, memoryFactCount)
    val bookmarksSub = pluralStringResource(R.plurals.more_bookmarks_count, bookmarkCount, bookmarkCount)

    Column(modifier = modifier.fillMaxSize().background(c.bg)) {
        DshTopBar2(
            leading = {
                DshIconButton(
                    icon = DshGlyphs.PanelLeft,
                    contentDescription = stringResource(R.string.action_more),
                    onClick = onOpenDrawer,
                )
            },
            center = {
                Row(
                    modifier = Modifier
                        .heightIn(min = DshSpace.touch)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .clickable(role = Role.Button, onClick = onOpenDrawer)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = workspaceLabel,
                        style = Dsh.type.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = DshGlyphs.Chev,
                        contentDescription = null,
                        tint = c.muted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            },
            actions = {
                DshIconButton(
                    icon = DshGlyphs.Search,
                    contentDescription = stringResource(R.string.ide_palette_title),
                    onClick = onOpenCommands,
                )
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = DshSpace.screenMargin, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(DshSpace.gap),
        ) {
            DshScreenTitle(title = stringResource(R.string.nav_more))

            DshCobaltPanel {
                Text(
                    text = stringResource(R.string.more_workspace_label).uppercase(),
                    style = Dsh.type.sectionLabel,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = workspaceLabel,
                    style = Dsh.type.bigNumber,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (statusLine.isNotEmpty()) {
                    Text(
                        text = statusLine,
                        style = Dsh.type.footnote,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            DshFlatRows {
                row {
                    DshRow2(
                        title = stringResource(R.string.more_extensions),
                        subtitle = extensionsSub,
                        icon = DshGlyphs.Puzzle,
                        chevron = true,
                        onClick = onOpenExtensions,
                    )
                }
                row {
                    DshRow2(
                        title = stringResource(R.string.more_commands),
                        subtitle = stringResource(R.string.more_commands_sub),
                        icon = DshGlyphs.SquareCode,
                        chevron = true,
                        onClick = onOpenCommands,
                    )
                }
                row {
                    DshRow2(
                        title = stringResource(R.string.more_memory),
                        subtitle = memorySub,
                        icon = DshGlyphs.Book,
                        chevron = true,
                        onClick = onOpenMemory,
                    )
                }
                row {
                    DshRow2(
                        title = stringResource(R.string.more_bookmarks),
                        subtitle = bookmarksSub,
                        icon = DshGlyphs.Bookmark,
                        chevron = true,
                        onClick = onOpenBookmarks,
                    )
                }
                row {
                    DshRow2(
                        title = stringResource(R.string.more_settings),
                        subtitle = stringResource(R.string.more_settings_sub),
                        icon = DshGlyphs.Gear,
                        chevron = true,
                        onClick = onOpenSettings,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DshLogoMark(size = 21.dp, tint = c.accent)
                    Text(
                        text = "DSH Mobile",
                        style = Dsh.type.callout,
                        color = c.muted,
                    )
                }
                Text(
                    text = versionName,
                    style = Dsh.type.code,
                    color = c.muted,
                )
            }
        }
    }
}
