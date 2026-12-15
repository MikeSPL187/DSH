package com.dsh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshDialogButton
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.feature.settings.R as SettingsR
import com.dsh.runtime.host.HostRuntimeHolder
import com.dsh.runtime.host.UpdateAssessment
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Окно обновления bridge-плагина при запуске (`60-4`).
 *
 * Показывается только если bridge-плагин отстаёт: он — вторая сторона протокола клиента и Host,
 * и расхождение версий ломает всё, что идёт через мост.
 */
@Composable
internal fun BridgeUpdatePrompt() {
    val scope = rememberCoroutineScope()
    var assessment by remember { mutableStateOf<UpdateAssessment?>(null) }
    var dismissedVersion by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        repeat(24) {
            val manager = HostRuntimeHolder.manager
            if (manager != null) {
                val result = runCatching { manager.assessUpdates() }.getOrNull()
                if (result != null) {
                    assessment = result
                    return@LaunchedEffect
                }
            }
            delay(5_000)
        }
    }

    val current = assessment ?: return
    if (!current.pluginOutdated) return
    if (dismissedVersion == current.latestPlugin) return

    BridgeUpdateDialogContent(
        installedVersion = current.installedPlugin ?: "?",
        latestVersion = current.latestPlugin ?: "?",
        busy = busy,
        status = status,
        error = error,
        onDismiss = { dismissedVersion = current.latestPlugin },
        onUpdate = {
            scope.launch {
                busy = true
                error = null
                val manager = HostRuntimeHolder.manager
                val target = current.latestPlugin
                if (manager == null || target == null) {
                    error = "Host is not ready"
                    busy = false
                    return@launch
                }
                val result = manager.updateBridgePlugin(target) { _, step -> status = step }
                result.fold(
                    onSuccess = { version ->
                        status = version
                        HostRuntimeHolder.restartHost?.invoke()
                        delay(1_500)
                        dismissedVersion = current.latestPlugin
                    },
                    onFailure = { failure ->
                        error = failure.message
                    },
                )
                busy = false
            }
        },
    )
}

/** Stateless лист обновления bridge-плагина (`60-4`) для прод-вызова и UI-тестов. */
@Composable
internal fun BridgeUpdateDialogContent(
    installedVersion: String,
    latestVersion: String,
    busy: Boolean,
    status: String?,
    error: String?,
    onDismiss: () -> Unit,
    onUpdate: () -> Unit,
) {
    val c = Dsh.colors
    DshDialog(
        onDismiss = onDismiss,
        title = stringResource(SettingsR.string.agent_update_plugin_popup_title),
        closeLabel = stringResource(SettingsR.string.agent_update_plugin_popup_later),
        description = stringResource(SettingsR.string.agent_update_plugin_popup_desc),
        content = {
            DshBox {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                        Icon(DshGlyphs.Plug, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    Column {
                        Text(
                            text = stringResource(R.string.bridge_update_host_client),
                            style = Dsh.type.itemTitle,
                            color = c.ink,
                        )
                        Text(
                            text = stringResource(SettingsR.string.agent_update_plugin_versions, installedVersion, latestVersion),
                            style = Dsh.type.footnote,
                            color = c.muted,
                        )
                    }
                }
            }
            status?.let {
                Spacer(Modifier.height(10.dp))
                DshNote(text = it, kind = DshNoteKind.Info)
            }
            error?.let {
                Spacer(Modifier.height(10.dp))
                DshNote(text = it, kind = DshNoteKind.Danger)
            }
        },
        footer = {
            DshDialogButton(
                text = stringResource(SettingsR.string.agent_update_plugin_popup_later),
                primary = false,
                enabled = !busy,
                onClick = onDismiss,
            )
            DshDialogButton(
                text = stringResource(SettingsR.string.agent_update_action_update_plugin),
                primary = true,
                enabled = !busy,
                onClick = onUpdate,
            )
        },
    )
}
