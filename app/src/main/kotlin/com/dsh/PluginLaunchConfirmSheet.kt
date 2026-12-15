package com.dsh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshDialogButton
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshRow2

internal data class PendingPluginLaunch(
    val id: String,
    val name: String,
    val authorVersion: String,
    val description: String,
)

/**
 * Лист подтверждения запуска стороннего плагина (`49-4` «Запуск плагина») в Дизайн-системе 2.0.
 * Защищён от показа поверх экрана блокировки внутри [DshDialog].
 */
@Composable
internal fun PluginLaunchConfirmSheet(
    pending: PendingPluginLaunch,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    DshDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.plugin_launch_title, pending.name),
        closeLabel = stringResource(R.string.action_close),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DshRow2(
                    title = pending.name,
                    subtitle = pending.authorVersion.ifBlank { null },
                    icon = DshGlyphs.Puzzle,
                )
                if (pending.description.isNotBlank()) {
                    Text(
                        text = pending.description,
                        style = Dsh.type.body,
                        color = c.soft,
                    )
                }
            }
        },
        footer = {
            DshDialogButton(
                text = stringResource(R.string.action_cancel),
                primary = false,
                enabled = true,
                onClick = onDismiss,
            )
            DshDialogButton(
                text = stringResource(R.string.plugin_launch_open),
                primary = true,
                enabled = true,
                onClick = onConfirm,
            )
        },
    )
}
