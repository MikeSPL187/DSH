package com.dsh

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dsh.core.bridge.BridgePluginCatalogData
import com.dsh.core.data.DshRepository
import com.dsh.core.model.PluginSlotEntry
import com.dsh.feature.settings.ui.StPage
import com.dsh.plugin.surface.PluginOverlayContainer
import com.dsh.plugin.surface.SurfaceSheet
import com.dsh.runtime.host.RuntimeStatus
import kotlinx.serialization.json.JsonObject

/**
 * Оверлеи и модальные окна поверх корневого [MainAppHost]: листы/окна плагинов,
 * подсказка компаньона, страница плагина, окна входа, боковые панели плагинов и вывод задач.
 */
@Composable
internal fun BoxScope.MainAppHostOverlays(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    dshRepository: DshRepository,
    dshApplication: DshApplication,
    hostAccount: HostAccount,
    status: RuntimeStatus,
    bridgePluginCatalog: BridgePluginCatalogData,
    pluginSlotEntries: List<PluginSlotEntry>,
    slotPluginRpc: suspend (String, JsonObject) -> Result<String>,
    rightPanePluginTabs: List<com.dsh.plugin.nativehost.NativeRightPaneTab>,
    rightPaneGuideEntries: List<com.dsh.plugin.nativehost.NativeGuideEntry>,
    pluginPanesOpen: Boolean,
    onDismissPluginPanes: () -> Unit,
    openUrl: (String) -> Unit,
    bottomNavVisible: Boolean = false,
) {
    // Лист поверхности плагина.
    ui.activeSheetSurface?.let { item ->
        SurfaceSheet(
            item = item,
            hostPort = status.port ?: 0,
            token = status.token,
            onDismissRequest = { ui.activeSheetSurface = null },
        )
    }

    // Плавающее окно плагина (одно на плагин).
    ui.activeOverlaySurface?.let { item ->
        PluginOverlayContainer(
            item = item,
            hostPort = status.port ?: 0,
            token = status.token,
            onClose = { ui.activeOverlaySurface = null },
        )
    }

    // Обратная связь: у только что поставленного JS-плагина есть нативный компаньон — подсказка установить его.
    ui.nativeCompanionAvailable?.let { companion ->
        val bottomPad = if (bottomNavVisible) 80.dp else 16.dp
        CompanionAvailableCard(
            companion = companion,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = bottomPad)
                .fillMaxWidth(),
            onGoInstall = {
                companion.storeUrl?.let(openUrl)
                ui.nativeCompanionAvailable = null
                ui.activePage = ActivePage.PLUGINS
            },
            onIgnore = { ui.nativeCompanionAvailable = null },
        )
    }
    PluginIslandOverlays()
    // Нативный плагин, ждущий доверия, лист поверх чата не открывает (G-06).
    ui.pluginUiOpen?.let { id ->
        PluginUiPage(
            id = id,
            title = bridgePluginCatalog.bundles.firstOrNull { it.name == id }?.title
                ?: runtimeUi.nativePluginItems.firstOrNull { "apk:" + it.pluginId == id }?.name ?: id,
            slotEntries = pluginSlotEntries,
            registry = dshRepository.plugins.bridge(),
            refresh = dshRepository.plugins.pluginComponentRefreshFlow,
            hostPort = status.port ?: dshApplication.localHostPort,
            hostToken = status.token ?: dshApplication.localHostToken,
            hostPortProvider = { dshApplication.localHostPort.takeIf { it > 0 } ?: (status.port ?: 0) },
            pluginRpc = slotPluginRpc,
            onBack = { ui.pluginUiOpen = null },
        )
    }
    SignInDialogs(
        showSignIn = ui.showSignInDialog,
        onDismissSignIn = { ui.showSignInDialog = false },
        onAddKey = {
            ui.showSignInDialog = false
            ui.settingsInitialSection = StPage.Models
            ui.activePage = ActivePage.SETTINGS
        },
        onSignIn = {
            ui.showSignInDialog = false
            hostAccount.signIn()
        },
    )
    if (pluginPanesOpen) {
        PluginPanesSheet(
            tabs = rightPanePluginTabs,
            entries = rightPaneGuideEntries,
            onDismiss = onDismissPluginPanes,
            onManagePlugins = {
                onDismissPluginPanes()
                ui.activePage = ActivePage.PLUGINS
            },
        )
    }
    ui.pendingPluginLaunch?.let { pending ->
        PluginLaunchConfirmSheet(
            pending = pending,
            onConfirm = {
                ui.pendingPluginLaunch = null
                ui.pluginUiOpen = pending.id
            },
            onDismiss = { ui.pendingPluginLaunch = null },
        )
    }
}
