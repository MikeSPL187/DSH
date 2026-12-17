package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.*
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

/** Красная карточка `.pl-alert`. */
@Composable
internal fun AlertCard(
    title: String,
    sub: String,
    modifier: Modifier = Modifier,
    top: Boolean = false,
    subColor: Color = Dsh.colors.danger,
    extra: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier.fillMaxWidth().clip(shape).background(c.dangerSoft).border(1.dp, c.danger.copy(alpha = 0.25f), shape).padding(15.dp),
        verticalAlignment = if (top) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Gic(DshGlyphs.Shield, Tone.Red)
        Column(Modifier.weight(1f)) {
            Text(title, style = body(15.sp, 19.5.sp, FontWeight.Medium), color = c.t1)
            Text(sub, style = small(13.sp, if (top) 19.sp else 17.sp), color = subColor, modifier = Modifier.padding(top = 2.dp))
            extra?.invoke()
        }
        trailing?.invoke()
    }
}

/** Карточка плагина: шапка, быстрые действия, статистика, инструменты, настройки, доступ, подпись и управление. */
@Composable
internal fun PluginDetail(
    p: PluginUi,
    a: PluginsActions,
    toast: ToastState,
    onLog: () -> Unit,
    onReinstall: () -> Unit,
    onRequestUpdate: (() -> Unit)? = null,
    onOpenBlocked: (() -> Unit)? = null,
    extra: (@Composable (String) -> Unit)? = null,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val arm = rememberArm()
    var toggling by remember(p.id) { mutableStateOf(false) }
    var updating by remember(p.id) { mutableStateOf(false) }
    var restarting by remember(p.id) { mutableStateOf(false) }
    val onMsg = stringResource(R.string.pl_turned_on, p.name)
    val offMsg = stringResource(R.string.pl_turned_off, p.name)
    val removed = stringResource(R.string.pl_removed, p.name)
    val updatedMsg = stringResource(R.string.pl_updated, p.name, p.update ?: "")
    val restartedMsg = stringResource(R.string.pl_restarted)
    val failedMsg = stringResource(R.string.pl_failed)
    val pendingDialogMsg = stringResource(R.string.pl_uninstall_confirm_android)
    val latestPlugin by rememberUpdatedState(p)
    val latestActions by rememberUpdatedState(a)
    val latestRemoved by rememberUpdatedState(removed)
    val latestPendingDialogMsg by rememberUpdatedState(pendingDialogMsg)
    val latestFailedMsg by rememberUpdatedState(failedMsg)
    fun launchUninstall() {
        val pluginId = latestPlugin.id
        val actions = latestActions
        val removedText = latestRemoved
        val pendingText = latestPendingDialogMsg
        val failedText = latestFailedMsg
        scope.launch {
            toast.show(
                when (actions.uninstallOutcome(pluginId)) {
                    UninstallOutcome.REMOVED -> removedText
                    UninstallOutcome.PENDING_SYSTEM_DIALOG -> pendingText
                    UninstallOutcome.FAILED -> failedText
                },
            )
        }
    }
    FsView {
        Row(
            Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PlIc(p.letter, p.hue, big = true, off = !p.on || p.blocked)
            Column(Modifier.weight(1f)) {
                Text(p.name, style = display(21.sp, 26.sp), color = c.t1, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val kind = stringResource(if (p.native) R.string.pl_kind_native else R.string.pl_kind_host)
                Text(
                    listOfNotNull(p.by, kind, p.size?.replace(' ', '\u00A0')).joinToString(" · "),
                    style = small(13.sp, 17.sp),
                    color = c.t3,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (!p.blocked) {
                Tsw(
                    p.on,
                    { on ->
                        if (toggling) return@Tsw
                        toggling = true
                        scope.launch {
                            val ok = try {
                                a.toggle(p.id, on)
                            } finally {
                                toggling = false
                            }
                            toast.show(if (!ok) failedMsg else if (on) onMsg else offMsg)
                        }
                    },
                    stringResource(R.string.pl_enable, p.name),
                    enabled = !toggling,
                )
            }
        }
        if (p.description.isNotBlank()) {
            Text(p.description, style = body(14.5.sp, 21.75.sp), color = c.t2, modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 12.dp))
        }
        if (p.blocked) {
            AlertCard(
                stringResource(R.string.pl_sig_changed),
                stringResource(R.string.pl_sig_changed_text, p.trustedAt ?: "—"),
                Modifier.padding(top = 14.dp).then(if (onOpenBlocked != null) Modifier.rowClick(onClick = onOpenBlocked) else Modifier),
                top = true,
                subColor = c.t2,
                extra = {
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KBtn(
                            stringResource(R.string.pl_delete_short),
                            { launchUninstall() },
                            Modifier.weight(0.85f),
                            kind = BtnKind.Surface,
                            height = 42.dp,
                            radius = 12.dp,
                            fontSize = 13.5.sp,
                            ink = c.danger,
                            horizontal = 8.dp,
                        )
                        KBtn(
                            stringResource(R.string.pl_reinstall),
                            onReinstall,
                            Modifier.weight(1.35f),
                            kind = BtnKind.Surface,
                            height = 42.dp,
                            radius = 12.dp,
                            fontSize = 13.5.sp,
                            horizontal = 8.dp,
                        )
                    }
                },
            )
        } else {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (p.hasUi) Quick(DshGlyphs.Play, stringResource(R.string.pl_q_open), Modifier.weight(1f)) { a.open(p.id) }
                Quick(DshGlyphs.Spark, stringResource(R.string.pl_q_ask), Modifier.weight(1f)) { a.ask(p.id) }
                Quick(DshGlyphs.Clock, stringResource(R.string.pl_q_log), Modifier.weight(1f), onClick = onLog)
                if (!p.hasUi && p.hasSource) Quick(DshGlyphs.Code, stringResource(R.string.pl_q_code), Modifier.weight(1f)) { a.openSource(p.id) }
            }
            StatRow(
                listOf(
                    Triple(p.calls.toString(), pluralStringResource(R.plurals.pl_calls_week, p.calls), false),
                    Triple(p.errors.toString(), pluralStringResource(R.plurals.pl_errors_word, p.errors), p.errors > 0),
                    Triple(p.last?.first ?: "—", p.last?.let { stringResource(R.string.pl_last, it.second) } ?: stringResource(R.string.pl_never_called), false),
                ),
                Modifier.padding(top = 10.dp),
                valueSize = 18.sp,
                padV = 11.dp,
            )
        }
        if (p.update != null) {
            val shape = RoundedCornerShape(18.dp)
            Row(
                Modifier.padding(top = 14.dp).fillMaxWidth().clip(shape).background(c.s1).border(1.dp, mix(c.accent, 0.3f, c.line), shape)
                    .padding(start = 15.dp, end = 15.dp, top = 13.dp, bottom = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.pl_update_n, p.update), style = body(14.sp, 19.6.sp, FontWeight.SemiBold), color = c.t1)
                    if (!p.changelog.isNullOrBlank()) Text(p.changelog, style = small(12.5.sp, 17.5.sp), color = c.t2)
                }
                KBtn(
                    if (updating) "" else stringResource(R.string.pl_update),
                    {
                        if (onRequestUpdate != null) {
                            onRequestUpdate()
                        } else {
                            updating = true
                            scope.launch { val ok = a.update(p.id); updating = false; toast.show(if (ok) updatedMsg else failedMsg) }
                        }
                    },
                    kind = BtnKind.Primary,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 14.sp,
                    horizontal = 16.dp,
                    busy = updating,
                )
            }
        }
        GLabel(stringResource(R.string.pl_tools))
        if (p.tools.isEmpty()) {
            Gl { row { Gr(stringResource(R.string.pl_tools_none), sub = stringResource(R.string.pl_tools_none_sub)) } }
        } else {
            Gl {
                p.tools.forEach { t ->
                    row {
                        Gr(minHeight = 56.dp, center = {
                            Text(t.name, style = mono(13.5.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!t.description.isNullOrBlank()) Text(t.description, style = small(), color = c.t3)
                        }) { ModeChip(t, enabled = !p.blocked) { a.setToolMode(p.id, t.name, it) } }
                    }
                }
            }
            SubNote(stringResource(R.string.pl_modes_note))
        }
        if (p.settings.isNotEmpty()) {
            GLabel(stringResource(R.string.pl_settings))
            Gl {
                p.settings.forEach { s ->
                    row {
                        if (s.toggle != null) {
                            Gr(s.name, onClick = { a.setSettingToggle(p.id, s.key, !s.toggle) }) {
                                Box(Modifier.padding(start = 0.dp)) {
                                    com.dsh.core.designsystem.DshSwitch(s.toggle, { a.setSettingToggle(p.id, s.key, it) }, contentDescription = s.name)
                                }
                            }
                        } else if (s.options.size > 2 || s.options.sumOf { it.length } > 14) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(s.name, style = body(15.sp), color = c.t1)
                                Opts(s.options, s.selected, { k -> a.setSetting(p.id, s.key, k) }, wide = true)
                            }
                        } else {
                            Gr(s.name) { Opts(s.options, s.selected, { k -> a.setSetting(p.id, s.key, k) }) }
                        }
                    }
                }
            }
        }
        if (extra != null && !p.blocked) extra(p.id)
        if (p.perms.isNotEmpty()) {
            GLabel(stringResource(R.string.pl_access))
            Gl {
                p.perms.forEach { perm ->
                    row {
                        Gr(
                            perm.name,
                            sub = perm.note,
                            leading = { Gic(DshGlyphs.get(perm.icon), if (perm.granted) Tone.Ok else Tone.Plain) },
                            value = perm.value,
                        )
                    }
                }
            }
        }
        if (p.native && p.pkg != null) {
            GLabel(stringResource(R.string.pl_signature))
            Gl {
                row { Gr(stringResource(R.string.pl_package), value = p.pkg) }
                p.cert?.let { cert ->
                    row {
                        Gr(
                            stringResource(if (p.blocked) R.string.pl_cert_new else R.string.pl_cert),
                            value = cert,
                            valueColor = if (p.blocked) c.danger else c.t2,
                        )
                    }
                }
                if (p.blocked) p.certWas?.let { was -> row { Gr(stringResource(R.string.pl_cert_was), value = was) } }
                else p.trustedAt?.let { t -> row { Gr(stringResource(R.string.pl_trusted_at), value = t) } }
            }
        }
        GLabel(stringResource(R.string.pl_about))
        Gl {
            row { Gr(stringResource(R.string.pl_version), value = p.version) }
            if (p.compat != null) row {
                Gr(
                    stringResource(if (p.compatible) R.string.pl_compatible else R.string.pl_incompatible),
                    sub = p.compat,
                    leading = { Gic(if (p.compatible) DshGlyphs.Check else DshGlyphs.Alert, if (p.compatible) Tone.Ok else Tone.Warn) },
                )
            }
        }
        if (!p.native && !p.blocked && p.hasSource) {
            val sourcesLabel = stringResource(R.string.pl_sources)
            val restartLabel = stringResource(if (restarting) R.string.pl_restarting else R.string.pl_restart)
            AdaptiveButtonPair(
                firstLabel = sourcesLabel,
                secondLabel = restartLabel,
                modifier = Modifier.padding(top = 20.dp),
                firstWeight = 0.9f,
                secondWeight = 1.2f,
                fontSize = 13.5.sp,
                horizontalPadding = 8.dp,
                firstHasIcon = true,
                secondHasIcon = true,
                spacing = 8.dp,
                first = { mod ->
                    KBtn(
                        sourcesLabel,
                        { a.openSource(p.id) },
                        mod,
                        kind = BtnKind.Surface,
                        icon = DshGlyphs.Folder,
                        height = 46.dp,
                        fontSize = 13.5.sp,
                        horizontal = 8.dp,
                    )
                },
                second = { mod ->
                    KBtn(
                        restartLabel,
                        { restarting = true; scope.launch { val ok = a.restart(p.id); restarting = false; toast.show(if (ok) restartedMsg else failedMsg) } },
                        mod,
                        kind = BtnKind.Surface,
                        icon = DshGlyphs.Redo,
                        height = 46.dp,
                        fontSize = 13.5.sp,
                        busy = restarting,
                        horizontal = 8.dp,
                    )
                },
            )
        }
        if (p.removable) {
            KBtn(
                stringResource(if (arm.armed) R.string.pl_delete_arm else R.string.pl_delete),
                { arm.tap { launchUninstall() } },
                Modifier.fillMaxWidth().padding(top = if (!p.native && !p.blocked && p.hasSource) 8.dp else 20.dp),
                kind = BtnKind.Surface,
                icon = DshGlyphs.Trash,
                height = 48.dp,
                radius = 15.dp,
                ink = c.danger,
            )
        }
    }
}
