package com.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dsh.core.bridge.BridgeRegistry
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.SBar
import kotlinx.coroutines.flow.SharedFlow

/**
 * Страница интерфейса плагина (`49-2`): запускает полный веб-интерфейс плагина в Host WebView.
 */
@Composable
fun PluginComponentPane(
    componentId: String,
    title: String,
    registry: BridgeRegistry?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    refreshEvents: SharedFlow<String>? = null,
    hostPort: Int = 0,
    hostToken: String? = null,
    hostPortProvider: (() -> Int)? = null,
    nativeFallbackReason: String? = null,
    showHeader: Boolean = true,
    reloadTrigger: Int = 0,
) {
    var webReloadKey by remember { mutableIntStateOf(0) }
    var webLoading by remember { mutableStateOf(true) }
    var webFailed by remember { mutableStateOf<String?>(null) }

    val availablePort: Int = hostPort.takeIf { it > 0 }
        ?: hostPortProvider?.invoke()?.takeIf { it > 0 }
        ?: 0
    var livePortValue by remember { mutableIntStateOf(availablePort) }

    fun triggerReload() {
        val latestPort = hostPortProvider?.invoke()?.takeIf { it > 0 } ?: hostPort.takeIf { it > 0 } ?: livePortValue
        if (latestPort > 0 && latestPort != livePortValue) {
            livePortValue = latestPort
        }
        webFailed = null
        webLoading = true
        webReloadKey += 1
    }

    LaunchedEffect(availablePort) {
        if (availablePort > 0 && livePortValue != availablePort) {
            livePortValue = availablePort
            webFailed = null
            webLoading = true
            webReloadKey += 1
        }
    }

    LaunchedEffect(reloadTrigger) {
        if (reloadTrigger > 0) triggerReload()
    }

    LaunchedEffect(refreshEvents, componentId) {
        refreshEvents?.collect { refreshed ->
            if (refreshed == componentId) {
                webFailed = null
                webLoading = true
                webReloadKey += 1
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        val c = Dsh.colors
        if (showHeader) {
            SBar(
                title = title,
                subtitle = stringResource(
                    when {
                        registry == null -> R.string.pcp_bridge_disconnected
                        webFailed != null -> R.string.pcp_full_ui_failed
                        else -> R.string.pcp_full_ui_web
                    },
                ),
                onBack = onBack,
                backDescription = stringResource(R.string.pcp_back),
            ) {
                DshIconButton(
                    icon = DshGlyphs.Redo,
                    contentDescription = stringResource(R.string.pcp_refresh),
                    tint = c.soft,
                    onClick = { triggerReload() },
                )
            }
        }
        if (nativeFallbackReason != null) {
            DshNote(
                text = nativeFallbackReason,
                kind = DshNoteKind.Warn,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            if (registry == null) {
                FsEmpty(
                    stringResource(R.string.pcp_ui_unavailable),
                    stringResource(R.string.pcp_bridge_retry),
                )
            } else {
                PluginWebIsland(
                    port = livePortValue.takeIf { it > 0 } ?: availablePort,
                    token = hostToken,
                    reloadKey = webReloadKey,
                    focusSettingsLabels = remember(componentId, title) {
                        listOf(title, componentId.substringAfter('#'))
                            .filter { it.isNotBlank() }
                            .distinct()
                    },
                    focusSectionId = componentId.substringAfter('#').takeIf { it.isNotBlank() },
                    modifier = Modifier.fillMaxSize(),
                    onLoadingChanged = { webLoading = it },
                    onFailed = { message -> webFailed = message },
                )
                if (webLoading && webFailed == null) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        DshSpinner(c.accent, 28.dp)
                    }
                }
                webFailed?.let { reason ->
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(16.dp)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        DshNote(
                            text = "${stringResource(R.string.pcp_full_ui_start_failed)}\n${reason.take(320)}",
                            kind = DshNoteKind.Danger,
                        )
                        DshButton(
                            text = stringResource(R.string.pcp_retry),
                            onClick = { triggerReload() },
                            kind = DshButtonKind.Primary,
                            icon = DshGlyphs.Redo,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}
