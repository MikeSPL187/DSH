package com.dsh.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.LiveDot
import com.dsh.core.designsystem.kit.Meter
import com.dsh.core.designsystem.kit.Opts
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.StToggle
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

/**
 * Страница «Host» (`34-1`, `34-4`, триггер `50-4` подтверждения остановки):
 * при нажатии «Остановить» открывает [HostStopConfirmSheet] (`50-4`) со списком активных задач.
 */
@Composable
internal fun HostPage(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    onOpenHost: (String) -> Unit = {},
    onAddHost: () -> Unit = a::pairRemote,
    onRequestStopHost: () -> Unit = {},
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var restarting by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    val msgRestarted = stringResource(R.string.st_host_restarted)
    val msgStarted = stringResource(R.string.st_host_started)
    val msgFailed = stringResource(R.string.st_host_failed)

    FsView {
        DshBox {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DshCircleBadge(
                    size = 42.dp,
                    bg = if (ui.hostRunning) c.greenSoft else c.blueSoft,
                    ink = if (ui.hostRunning) c.ok else c.accent,
                ) {
                    Icon(DshGlyphs.Server, null, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.st_host_local), style = Dsh.type.itemTitle, color = c.ink)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LiveDot(ui.hostRunning)
                        val statusText = if (ui.hostRunning) {
                            listOfNotNull(stringResource(R.string.st_host_works), ui.hostUptime).joinToString(" · ")
                        } else {
                            ui.hostStopReason ?: stringResource(R.string.st_host_off)
                        }
                        Text(statusText, style = Dsh.type.footnote, color = if (ui.hostRunning) c.ok else c.muted)
                    }
                }
            }
            if (ui.hostRunning && (ui.hostMemory != null || ui.hostCpu != null)) {
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ui.hostMemory?.let { Meter(stringResource(R.string.st_host_mem), it, ui.hostMemoryFraction) }
                    ui.hostCpu?.let { Meter(stringResource(R.string.st_host_cpu), "$it%", it / 100f) }
                }
            }
            val hostBusy = restarting || starting
            val restartLabel = stringResource(if (restarting) R.string.st_host_restarting else R.string.st_host_restart)
            val toggleLabel = stringResource(if (ui.hostRunning) R.string.st_host_stop else R.string.st_host_start)
            AdaptiveButtonPair(
                firstLabel = restartLabel,
                secondLabel = toggleLabel,
                modifier = Modifier.padding(top = 6.dp),
                fontSize = 14.sp,
                horizontalPadding = 8.dp,
                firstHasIcon = true,
                secondHasIcon = true,
                first = { mod ->
                    KBtn(
                        text = restartLabel,
                        onClick = {
                            if (hostBusy) return@KBtn
                            restarting = true
                            scope.launch {
                                val ok = try {
                                    runSuspendCatching { a.restartHost() }.getOrDefault(false)
                                } finally {
                                    restarting = false
                                }
                                toast.show(if (ok) msgRestarted else msgFailed)
                            }
                        },
                        modifier = mod,
                        icon = DshGlyphs.Redo,
                        fontSize = 14.sp,
                        horizontal = 8.dp,
                        enabled = ui.hostRunning && !hostBusy,
                        busy = restarting,
                        ink = if (ui.hostRunning) null else c.muted,
                    )
                },
                second = { mod ->
                    KBtn(
                        text = toggleLabel,
                        onClick = {
                            if (hostBusy) return@KBtn
                            if (ui.hostRunning) {
                                onRequestStopHost()
                            } else {
                                starting = true
                                scope.launch {
                                    val ok = try {
                                        runSuspendCatching { a.setHostRunning(true) }.getOrDefault(false)
                                    } finally {
                                        starting = false
                                    }
                                    toast.show(if (ok) msgStarted else msgFailed)
                                }
                            }
                        },
                        modifier = mod,
                        icon = if (ui.hostRunning) DshGlyphs.Stop else DshGlyphs.Play,
                        fontSize = 14.sp,
                        horizontal = 8.dp,
                        enabled = !hostBusy,
                        busy = starting,
                    )
                },
            )
        }

        GLabel(stringResource(R.string.st_battery))
        Gl {
            row {
                Column(Modifier.padding(vertical = 12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(DshGlyphs.Moon, null, tint = c.soft, modifier = Modifier.size(21.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.st_sleep), style = Dsh.type.rowTitle, color = c.ink)
                            Text(stringResource(R.string.st_sleep_sub), style = Dsh.type.footnote, color = c.muted)
                        }
                    }
                    val opts = listOf(5, 15, 30, 0)
                    val labels = opts.map { if (it == 0) stringResource(R.string.st_never) else stringResource(R.string.st_min, it) }
                    Opts(
                        options = labels,
                        selected = opts.indexOf(ui.sleepMinutes).coerceAtLeast(0),
                        onSelect = { a.setSleep(opts[it]) },
                        modifier = Modifier.padding(top = 14.dp),
                        wide = true,
                    )
                }
            }
            row {
                StToggle(
                    title = stringResource(R.string.st_keep_bg),
                    checked = ui.keepBg,
                    onChange = a::setKeepBg,
                    icon = DshGlyphs.Bolt,
                    sub = stringResource(R.string.st_keep_bg_sub),
                )
            }
        }

        if (ui.remoteHostsSupported) {
            RemoteHostsSection(ui, a, toast, onOpenHost = onOpenHost, onAddHost = onAddHost)
        }

        GLabel(stringResource(R.string.st_env))
        Gl {
            row {
                StRow(
                    title = ui.distro ?: "Linux",
                    icon = DshGlyphs.Box,
                    value = ui.rootfsUpdated?.let { stringResource(R.string.st_updated, it) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_open_term),
                    icon = DshGlyphs.Term,
                    chevron = true,
                    onClick = a::openTerminal,
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_host_log),
                    icon = DshGlyphs.File,
                    chevron = true,
                    onClick = a::shareHostLog,
                )
            }
        }
    }
}
