package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshLogoWordmark
import com.dsh.core.designsystem.DshRibbonArt
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.PlIc
import com.dsh.core.designsystem.kit.Rad
import com.dsh.core.designsystem.kit.Spinner
import com.dsh.core.designsystem.kit.StChips
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.StToggle
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.rememberArm
import com.dsh.core.designsystem.kit.small
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

/** Страница «Хранилище и резервные копии» (`37-1`, `37-2`) — только палитра Дизайн-системы 2.0. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoragePage(ui: SettingsUi, a: SettingsActions, toast: ToastState) {
    val c = Dsh.colors
    val s = ui.storage
    val colors = listOf(c.accent, c.ok, c.warn, c.muted)
    FsView {
        DshBox {
            BigWithNote(
                big = s?.let { bytes(it.total) } ?: "…",
                note = if (s != null && s.device > 0) stringResource(R.string.st_of_device, bytes(s.device)) else null,
            )
            val parts = s?.let { listOf(it.linux, it.projects, it.cache, it.other) } ?: emptyList()
            val sum = parts.sum().coerceAtLeast(1)
            Row(
                modifier = Modifier
                    .padding(top = 4.dp, bottom = 8.dp)
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(c.line),
            ) {
                parts.forEachIndexed { i, v ->
                    if (v > 0) Box(Modifier.weight(v.toFloat() / sum).fillMaxHeight().background(colors[i]))
                }
                val rest = 1f - parts.sum().toFloat() / sum
                if (rest > 0.001f) Spacer(Modifier.weight(rest))
            }
            val names = listOf(R.string.st_part_linux, R.string.st_part_projects, R.string.st_part_cache, R.string.st_part_other)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                names.forEachIndexed { i, n ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(9.dp).clip(RoundedCornerShape(3.dp)).background(colors[i]))
                        Text(stringResource(n) + " " + (parts.getOrNull(i)?.let { bytes(it) } ?: "…"), style = Dsh.type.footnote, color = c.soft)
                    }
                }
            }
        }
        GLabel(stringResource(R.string.st_free))
        Gl {
            row { CleanRow(stringResource(R.string.st_cache), stringResource(R.string.st_cache_sub), s?.cache, "cache", a, toast) }
            row { CleanRow(stringResource(R.string.st_logs), stringResource(R.string.st_logs_sub), s?.logs, "logs", a, toast) }
            row { CleanRow(stringResource(R.string.st_checkpoints), stringResource(R.string.st_checkpoints_sub), s?.checkpoints, "checkpoints", a, toast) }
        }
        GLabel(stringResource(R.string.st_workspace))
        Gl(Modifier.selectableGroup()) {
            row { Rad(stringResource(R.string.st_ws_private), stringResource(R.string.st_ws_private_sub), !ui.workspaceShared) { a.setWorkspaceShared(false) } }
            row { Rad(stringResource(R.string.st_ws_shared), stringResource(R.string.st_ws_shared_sub), ui.workspaceShared) { a.setWorkspaceShared(true) } }
        }
        GLabel(stringResource(R.string.st_backup))
        Gl {
            row {
                StRow(
                    title = if (ui.exportBusy) stringResource(R.string.st_export_preparing) else stringResource(R.string.st_export),
                    icon = DshGlyphs.Share,
                    sub = stringResource(R.string.st_export_sub),
                    chevron = !ui.exportBusy,
                    onClick = if (ui.exportBusy) null else a::exportSessions,
                ) { if (ui.exportBusy) Spinner(c.muted) }
            }
            row {
                StRow(
                    title = if (ui.restoreBusy) stringResource(R.string.st_restore_preparing) else stringResource(R.string.st_restore),
                    icon = DshGlyphs.Down,
                    chevron = !ui.restoreBusy,
                    onClick = if (ui.restoreBusy) null else a::restoreBackup,
                ) { if (ui.restoreBusy) Spinner(c.muted) }
            }
        }
    }
}

@Composable
private fun CleanRow(title: String, sub: String, size: Long?, kind: String, a: SettingsActions, toast: ToastState) {
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    val units = stringArrayResource(R.array.st_units)
    StRow(title, sub = sub) {
        val label = when {
            done -> stringResource(R.string.st_done)
            size == null -> "…"
            else -> bytes(size)
        }
        KBtn(
            text = if (busy) "" else label,
            onClick = {
                if (busy) return@KBtn
                busy = true
                scope.launch {
                    val freed = try {
                        a.clean(kind)
                    } finally {
                        busy = false
                    }
                    done = true
                    toast.show(resources.getString(R.string.st_freed, formatBytes(freed, units)))
                }
            },
            height = 40.dp,
            radius = 10.dp,
            fontSize = 13.5.sp,
            horizontal = 12.dp,
            ink = if (done) Dsh.colors.ok else if ((size ?: 0) > 0) Dsh.colors.accent else Dsh.colors.muted,
            busy = busy,
            enabled = !done && (size ?: 0) > 0,
        )
    }
}

/** Страница «Безопасность» (`28-3`). */
@Composable
internal fun SecurityPage(ui: SettingsUi, a: SettingsActions, @Suppress("UNUSED_PARAMETER") toast: ToastState, go: (StPage) -> Unit) {
    val scope = rememberCoroutineScope()
    val arm = rememberArm()
    var wiping by remember { mutableStateOf(false) }
    FsView {
        if (ui.biometricAvailable) {
            Gl {
                row {
                    StToggle(
                        title = stringResource(R.string.st_bio),
                        checked = ui.biometric,
                        onChange = a::setBiometric,
                        icon = DshGlyphs.Fingerprint,
                        sub = stringResource(R.string.st_bio_sub),
                    )
                }
            }
        }
        if (ui.trusted.isNotEmpty()) {
            GLabel(stringResource(R.string.st_trusted), top = if (ui.biometricAvailable) 16.dp else 4.dp)
            Gl {
                ui.trusted.forEach { t ->
                    row {
                        StRow(
                            title = t.name,
                            leading = { PlIc(t.letter, t.hue, off = t.blocked, size = 30.dp, radius = 9.dp, fontSize = 13.sp) },
                            sub = if (t.blocked) stringResource(R.string.st_sig_changed) else t.cert,
                            subColor = if (t.blocked) Dsh.colors.danger else Dsh.colors.muted,
                            value = if (t.blocked) null else stringResource(R.string.st_trusted_ok),
                            valueColor = Dsh.colors.ok,
                        ) {
                            if (t.blocked) {
                                KBtn(
                                    text = stringResource(R.string.st_open),
                                    onClick = { a.openPlugin(t.id) },
                                    height = 40.dp,
                                    radius = 10.dp,
                                    fontSize = 13.5.sp,
                                    horizontal = 12.dp,
                                    ink = Dsh.colors.accent,
                                )
                            }
                        }
                    }
                }
            }
        }
        GLabel(stringResource(R.string.st_protection))
        Gl {
            row { StRow(stringResource(R.string.st_api_keys), icon = DshGlyphs.Key, value = stringResource(R.string.st_in_keystore)) }
            if (ui.remoteHostsSupported) {
                row { StRow(stringResource(R.string.st_remotes_short), icon = DshGlyphs.Server, value = stringResource(R.string.st_https_only)) }
            }
            row {
                StRow(
                    title = stringResource(R.string.st_clip_short),
                    icon = DshGlyphs.Copy,
                    value = stringResource(if (ui.clipboard) R.string.st_clip_open else R.string.st_clip_closed),
                    chevron = true,
                    onClick = { go(StPage.Agent) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_linux_uid_title),
                    icon = DshGlyphs.Shield,
                    value = stringResource(R.string.st_linux_uid_val),
                    sub = stringResource(R.string.st_linux_uid_sub),
                )
            }
        }
        SubNote(stringResource(R.string.st_linux_uid_note))
        Gl(Modifier.padding(top = 12.dp)) {
            row {
                StRow(
                    title = stringResource(if (arm.armed) R.string.st_wipe_arm else R.string.st_wipe),
                    icon = DshGlyphs.Trash,
                    titleColor = Dsh.colors.danger,
                    onClick = { if (!wiping) arm.tap { wiping = true; scope.launch { try { a.wipeAll() } finally { wiping = false } } } },
                ) { if (wiping) Spinner(Dsh.colors.danger) }
            }
        }
    }
}

/** Страница «Уведомления» (`28-4`). */
@Composable
internal fun NotifPage(ui: SettingsUi, a: SettingsActions) {
    FsView {
        Gl {
            row { StToggle(stringResource(R.string.st_n_done), ui.notifDone, a::setNotifDone, DshGlyphs.Check, sub = stringResource(R.string.st_n_done_sub)) }
            row { StToggle(stringResource(R.string.st_n_ask), ui.notifAsk, a::setNotifAsk, DshGlyphs.Shield, sub = stringResource(R.string.st_n_ask_sub)) }
        }
        GLabel(stringResource(R.string.st_n_auto))
        val keys = listOf("always", "err", "never")
        StChips(
            options = listOf(stringResource(R.string.st_always), stringResource(R.string.st_on_error), stringResource(R.string.st_never)),
            selected = keys.indexOf(ui.notifAuto),
            onSelect = { a.setNotifAuto(keys[it]) },
        )
        SubNote(stringResource(R.string.st_n_auto_note))
        Gl(Modifier.padding(top = 12.dp)) {
            row { StRow(stringResource(R.string.st_n_system), icon = DshGlyphs.Gear, chevron = true, onClick = a::openSystemNotifications) }
        }
    }
}

/** Страница «О приложении» (`37-4`) с фирменной 3D-лентой `DshRibbonArt` и логотипом `DshLogoWordmark`. */
@Composable
internal fun AboutPage(ui: SettingsUi, a: SettingsActions, toast: ToastState) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var checkFailed by remember { mutableStateOf(false) }
    var update by remember(ui.updateAvailable) { mutableStateOf(ui.updateAvailable) }
    val latest = stringResource(R.string.st_latest_toast)
    FsView {
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshRibbonArt(size = 112.dp)
            DshLogoWordmark(markSize = 28.dp)
            VersionFooter(ui, build = true, top = 2)
            ui.sourceRevision?.let { revision ->
                Text(
                    text = stringResource(R.string.st_source_revision) + ": " + revision,
                    style = small(11.5.sp),
                    color = Dsh.colors.muted,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Gl {
            row {
                StRow(
                    title = stringResource(R.string.st_check_updates),
                    icon = DshGlyphs.Refresh,
                    value = when {
                        checking -> null
                        update != null -> stringResource(R.string.st_update_to, update!!)
                        checkFailed -> stringResource(R.string.st_update_failed_short)
                        else -> stringResource(R.string.st_up_to_date)
                    },
                    valueColor = when {
                        update != null -> Dsh.colors.accent
                        checkFailed -> Dsh.colors.warn
                        else -> Dsh.colors.muted
                    },
                    onClick = {
                        if (checking) return@StRow
                        checking = true
                        checkFailed = false
                        scope.launch {
                            val res = try {
                                runSuspendCatching { a.checkUpdates() }.getOrNull()
                            } finally {
                                checking = false
                            }
                            val err = com.dsh.feature.settings.UpdateCenter.error.value
                            if (err != null) {
                                checkFailed = true
                                toast.show(err)
                            } else {
                                update = res
                                if (res == null) toast.show(latest)
                            }
                        }
                    },
                ) { if (checking) Spinner(Dsh.colors.muted) }
            }
            row { StRow(stringResource(R.string.st_report), icon = DshGlyphs.Bug, sub = stringResource(R.string.st_report_sub), chevron = true, onClick = a::reportProblem) }
            row { StRow(stringResource(R.string.st_whats_new), icon = DshGlyphs.Book, chevron = true, onClick = a::whatsNew) }
            row { StRow(stringResource(R.string.st_licenses), icon = DshGlyphs.File, chevron = true, onClick = a::licenses) }
        }
        SubNote(stringResource(R.string.st_about_note), top = 12.dp)
    }
}
