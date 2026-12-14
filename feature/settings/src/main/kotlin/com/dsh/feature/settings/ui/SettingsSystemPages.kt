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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.*
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

/** Сколько адресов сети агента показывать в каждом списке. */
private const val MAX_NET_ROWS = 8

/** Длинный адрес — с конца: значимая часть домена справа, перенос по буквам нечитаем. */
internal fun shortHost(host: String, max: Int = 16): String {
    if (host.length <= max) return host
    val labels = host.split('.')
    var tail = labels.last()
    for (label in labels.dropLast(1).asReversed()) {
        if (tail.length + label.length + 1 > max - 1) break
        tail = "$label.$tail"
    }
    return "…\u2060" + if (tail.length < max / 2) host.takeLast(max - 1) else tail
}

@Composable
internal fun AgentPage(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    go: (StPage) -> Unit,
    onInstruction: (com.dsh.feature.settings.logic.InstructionScope) -> Unit,
    onLimit: (com.dsh.core.data.AgentLimit) -> Unit,
) {
    val opened = stringResource(R.string.st_clip_on)
    val closed = stringResource(R.string.st_clip_off)
    FsView {
        GLabel(stringResource(R.string.st_edits), top = 4.dp)
        Gl(Modifier.selectableGroup()) {
            row { Rad(stringResource(R.string.st_appr_ask), stringResource(R.string.st_appr_ask_sub), ui.autoApprove == false) { a.setAutoApprove(false) } }
            row { Rad(stringResource(R.string.st_appr_auto), stringResource(R.string.st_appr_auto_sub), ui.autoApprove == true) { a.setAutoApprove(true) } }
            row { RadNever(stringResource(R.string.st_appr_never), stringResource(R.string.st_appr_never_sub)) }
        }
        if (ui.autoApprove == null) SubNote(stringResource(R.string.st_appr_unavailable))
        SubNote(stringResource(R.string.st_linux_uid_note))
        GLabel(stringResource(R.string.st_phone_access))
        Gl {
            row {
                StToggle(
                    stringResource(R.string.st_clipboard), ui.clipboard,
                    { on -> a.setClipboard(on); toast.show(if (on) opened else closed) },
                    DshGlyphs.Copy, Si.c4,
                    sub = stringResource(if (ui.clipboard) R.string.st_clipboard_on_sub else R.string.st_clipboard_sub),
                )
            }
            row {
                StToggle(
                    stringResource(R.string.st_third_party), ui.thirdPartyPlugins,
                    { on -> a.setThirdPartyPlugins(on) },
                    DshGlyphs.Puzzle, Si.c5,
                    sub = stringResource(if (ui.thirdPartyPlugins) R.string.st_third_party_on_sub else R.string.st_third_party_sub),
                )
            }
        }
        GLabel(stringResource(R.string.st_net))
        Gl {
            row {
                StToggle(
                    stringResource(R.string.st_net_full), ui.networkFull,
                    { on -> a.setNetworkFull(on) },
                    DshGlyphs.Globe, Si.c7,
                    sub = stringResource(if (ui.networkFull) R.string.st_net_full_on_sub else R.string.st_net_full_sub),
                )
            }
            if (!ui.networkFull) ui.networkBlocked.take(MAX_NET_ROWS).forEach { host ->
                row {
                    StRow(shortHost(host), icon = DshGlyphs.Slash, tile = Si.c5, sub = stringResource(R.string.st_net_blocked)) {
                        KBtn(stringResource(R.string.st_net_allow), { a.allowNetworkHost(host) }, height = 40.dp, radius = 12.dp, fontSize = 14.sp, horizontal = 14.dp)
                    }
                }
            }
            ui.networkAllowed.take(MAX_NET_ROWS).forEach { host ->
                row {
                    StRow(shortHost(host), icon = DshGlyphs.Check, tile = Si.c3, sub = stringResource(R.string.st_net_allowed)) {
                        KBtn(stringResource(R.string.st_net_remove), { a.removeNetworkHost(host) }, height = 40.dp, radius = 12.dp, fontSize = 14.sp, horizontal = 14.dp)
                    }
                }
            }
        }
        SubNote(stringResource(R.string.st_net_note))
        GLabel(stringResource(R.string.st_sessions))
        Gl {
            row { StRow(stringResource(R.string.st_compress), icon = DshGlyphs.Flow, tile = Si.c1, value = stringResource(R.string.st_compress_auto)) }
            row { StRow(stringResource(R.string.st_workspace), icon = DshGlyphs.Folder, tile = Si.c2, value = stringResource(if (ui.workspaceShared) R.string.st_ws_shared else R.string.st_ws_private), chevron = true, onClick = { go(StPage.Storage) }) }
        }
        GLabel(stringResource(R.string.st_agent_ext_group))
        Gl {
            row { StRow(stringResource(R.string.st_subagents), icon = DshGlyphs.Cpu, tile = Si.c2, value = subagentsCount(ui.subagents), chevron = true, onClick = { go(StPage.Subagents) }) }
            row { StRow(stringResource(R.string.st_hooks), icon = DshGlyphs.Bolt, tile = Si.c4, value = hooksCount(ui.hooks), chevron = true, onClick = { go(StPage.Hooks) }) }
            row { StRow(stringResource(R.string.st_skills), icon = DshGlyphs.Book, tile = Si.c3, value = skillsCount(ui.skills), chevron = true, onClick = { go(StPage.Skills) }) }
        }
        InstructionsGroup(ui.instructions, onInstruction)
        AgentLimitsGroup(ui.limits, onLimit)
        WebSearchPart(ui, a, toast, onLimit) { go(StPage.Models) }
    }
}

/** «Веб-поиск» с откликом без ожидания Host: переключатель сразу встаёт в новое положение, при отказе — обратно. */
@Composable
private fun WebSearchPart(ui: SettingsUi, a: SettingsActions, toast: ToastState, onLimit: (com.dsh.core.data.AgentLimit) -> Unit, onKey: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state = ui.webSearch
    var api by remember(state) { mutableStateOf<Boolean?>(null) }
    var send by remember(state) { mutableStateOf<Boolean?>(null) }
    val apiOn = stringResource(R.string.st_web_api_toast_on)
    val apiOff = stringResource(R.string.st_web_api_toast_off)
    val sendOn = stringResource(R.string.st_web_send_toast_on)
    val sendOff = stringResource(R.string.st_web_send_off)
    val failed = stringResource(R.string.st_web_failed)
    WebSearchGroup(
        state?.copy(useApi = api ?: state.useApi, sendQuestion = send ?: state.sendQuestion),
        ui.limits, ui.keyLast4,
        onApi = { on -> api = on; scope.launch { val ok = runSuspendCatching { a.setWebSearchApi(on) }.getOrDefault(false); if (!ok) api = null; toast.show(if (!ok) failed else if (on) apiOn else apiOff) } },
        onSend = { on -> send = on; scope.launch { val ok = runSuspendCatching { a.setWebSendQuestion(on) }.getOrDefault(false); if (!ok) send = null; toast.show(if (!ok) failed else if (on) sendOn else sendOff) } },
        onOpen = onLimit,
        onKey = onKey,
    )
    DirectWebSearchGroup(ui, a, toast)
    ImageGenProviderGroup(ui, a)
}

internal fun isValidDirectSearchUrl(url: String): Boolean =
    com.dsh.core.model.PublicNetGuard.validateRemoteHttpUrl(url.trim(), allowLoopback = false) != null

@Composable
private fun DirectWebSearchGroup(ui: SettingsUi, a: SettingsActions, toast: ToastState) {
    var provider by remember(ui.directSearchProvider) { mutableStateOf(ui.directSearchProvider) }
    var customUrl by remember(ui.directSearchCustomUrl) { mutableStateOf(ui.directSearchCustomUrl) }
    val saved = stringResource(R.string.w6_st_ds_saved)
    val invalidUrl = stringResource(R.string.w6_st_ds_url_invalid)
    val options = listOf(
        "DEEPSEEK_SEARCH" to R.string.w6_st_ds_deepseek,
        "PERPLEXITY" to R.string.w6_st_ds_perplexity,
        "EXA" to R.string.w6_st_ds_exa,
        "TAVILY" to R.string.w6_st_ds_tavily,
        "CUSTOM_SEARXNG" to R.string.w6_st_ds_searxng,
    )
    GLabel(stringResource(R.string.w6_st_direct_search))
    Gl(Modifier.selectableGroup()) {
        options.forEach { (id, titleRes) ->
            row {
                Rad(stringResource(titleRes), null, provider == id) {
                    provider = id
                    val clean = customUrl.trim()
                    if (id != "CUSTOM_SEARXNG") {
                        a.setDirectWebSearch(id, clean)
                        toast.show(saved)
                    } else if (isValidDirectSearchUrl(clean)) {
                        a.setDirectWebSearch(id, clean)
                        toast.show(saved)
                    }
                }
            }
        }
    }
    if (provider == "CUSTOM_SEARXNG") {
        Spacer(Modifier.height(10.dp))
        Field(
            value = customUrl,
            onChange = { customUrl = it },
            placeholder = stringResource(R.string.w6_st_ds_url_hint),
            keyboard = KeyboardType.Uri,
            trailing = {
                KBtn(
                    text = stringResource(R.string.st_save),
                    onClick = {
                        val clean = customUrl.trim()
                        if (isValidDirectSearchUrl(clean)) {
                            a.setDirectWebSearch(provider, clean)
                            toast.show(saved)
                        } else {
                            toast.show(invalidUrl)
                        }
                    },
                    kind = BtnKind.Primary,
                    height = 40.dp,
                    radius = 11.dp,
                    fontSize = 13.5.sp,
                    horizontal = 12.dp,
                )
            },
        )
    }
    SubNote(stringResource(R.string.w6_st_direct_search_note))
}

@Composable
private fun ImageGenProviderGroup(ui: SettingsUi, a: SettingsActions) {
    val normalized = if (ui.imageGenProvider.equals("GEMINI", ignoreCase = true)) {
        "GEMINI_IMAGEN"
    } else {
        ui.imageGenProvider
    }
    var selected by remember(normalized) { mutableStateOf(normalized) }
    val options = listOf(
        "OPENAI" to stringResource(R.string.w6_st_imggen_openai),
        "GEMINI_IMAGEN" to stringResource(R.string.w6_st_imggen_gemini),
        "OPENROUTER" to stringResource(R.string.w6_st_imggen_openrouter),
    )
    GLabel(stringResource(R.string.w6_st_imggen))
    StChips(
        options = options.map { it.second },
        selected = options.indexOfFirst { it.first == selected }.coerceAtLeast(0),
        onSelect = { idx ->
            val next = options[idx].first
            selected = next
            a.setImageGenProvider(next)
        },
    )
}

@Composable
internal fun HostPage(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    onOpenHost: (String) -> Unit = {},
    onAddHost: () -> Unit = a::pairRemote,
) {
    val scope = rememberCoroutineScope()
    var restarting by remember { mutableStateOf(false) }
    var toggling by remember { mutableStateOf(false) }
    val msgRestarted = stringResource(R.string.st_host_restarted)
    val msgStarted = stringResource(R.string.st_host_started)
    val msgStopped = stringResource(R.string.st_host_stopped_toast)
    val msgFailed = stringResource(R.string.st_host_failed)
    FsView {
        StCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Si.c3), contentAlignment = Alignment.Center) {
                    Icon(DshGlyphs.Server, null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.st_host_local), style = display(18.sp, 23.sp), color = Dsh.colors.t1)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        LiveDot(ui.hostRunning)
                        val t = if (ui.hostRunning) listOfNotNull(stringResource(R.string.st_host_works), ui.hostUptime).joinToString(" · ") else ui.hostStopReason ?: stringResource(R.string.st_host_off)
                        Text(t, style = small(13.sp, 17.sp), color = if (ui.hostRunning) Dsh.colors.ok else Dsh.colors.t3)
                    }
                }
            }
            if (ui.hostRunning && (ui.hostMemory != null || ui.hostCpu != null)) {
                Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ui.hostMemory?.let { Meter(stringResource(R.string.st_host_mem), it, ui.hostMemoryFraction) }
                    ui.hostCpu?.let { Meter(stringResource(R.string.st_host_cpu), "$it%", it / 100f) }
                }
            }
            val hostBusy = restarting || toggling
            val restartLabel = stringResource(if (restarting) R.string.st_host_restarting else R.string.st_host_restart)
            val toggleLabel = stringResource(if (ui.hostRunning) R.string.st_host_stop else R.string.st_host_start)
            AdaptiveButtonPair(
                firstLabel = restartLabel,
                secondLabel = toggleLabel,
                modifier = Modifier.padding(top = 14.dp),
                fontSize = 14.sp,
                horizontalPadding = 8.dp,
                firstHasIcon = true,
                secondHasIcon = true,
                first = { mod ->
                    KBtn(
                        restartLabel,
                        {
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
                        mod, icon = DshGlyphs.Redo, radius = 13.dp, fontSize = 14.sp, horizontal = 8.dp,
                        enabled = ui.hostRunning && !hostBusy, busy = restarting, ink = if (ui.hostRunning) null else Dsh.colors.t3,
                    )
                },
                second = { mod ->
                    KBtn(
                        toggleLabel,
                        {
                            if (hostBusy) return@KBtn
                            toggling = true
                            val run = !ui.hostRunning
                            scope.launch {
                                val ok = try {
                                    runSuspendCatching { a.setHostRunning(run) }.getOrDefault(false)
                                } finally {
                                    toggling = false
                                }
                                toast.show(if (ok) (if (run) msgStarted else msgStopped) else msgFailed)
                            }
                        },
                        mod, icon = if (ui.hostRunning) DshGlyphs.Stop else DshGlyphs.Play, radius = 13.dp, fontSize = 14.sp, horizontal = 8.dp,
                        enabled = !hostBusy, busy = toggling,
                    )
                },
            )
        }
        GLabel(stringResource(R.string.st_battery))
        Gl {
            row {
                Column(Modifier.padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SiTile(DshGlyphs.Moon, Si.c4)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.st_sleep), style = body(15.sp), color = Dsh.colors.t1)
                            Text(stringResource(R.string.st_sleep_sub), style = small(), color = Dsh.colors.t3)
                        }
                    }
                    val opts = listOf(5, 15, 30, 0)
                    val labels = opts.map { if (it == 0) stringResource(R.string.st_never) else stringResource(R.string.st_min, it) }
                    Opts(labels, opts.indexOf(ui.sleepMinutes).coerceAtLeast(0), { a.setSleep(opts[it]) }, Modifier.padding(top = 18.dp, bottom = 4.dp), wide = true)
                }
            }
            row { StToggle(stringResource(R.string.st_keep_bg), ui.keepBg, a::setKeepBg, DshGlyphs.Bolt, Si.c3, sub = stringResource(R.string.st_keep_bg_sub)) }
        }
        if (ui.remoteHostsSupported) {
            RemoteHostsSection(ui, a, toast, onOpenHost = onOpenHost, onAddHost = onAddHost)
        }
        GLabel(stringResource(R.string.st_env))
        Gl {
            row { StRow(ui.distro ?: "Linux", icon = DshGlyphs.Box, tile = Si.c6, value = ui.rootfsUpdated?.let { stringResource(R.string.st_updated, it) }) }
            row { StRow(stringResource(R.string.st_open_term), icon = DshGlyphs.Term, tile = Si.c6, chevron = true, onClick = a::openTerminal) }
            row { StRow(stringResource(R.string.st_host_log), icon = DshGlyphs.File, tile = Si.c6, chevron = true, onClick = a::shareHostLog) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoragePage(ui: SettingsUi, a: SettingsActions, toast: ToastState) {
    val s = ui.storage
    val colors = listOf(Color(0xFF5A4CF0), Color(0xFF2F7DE1), Color(0xFFD97706), Color(0xFF6B7280))
    FsView {
        StCard {
            BigWithNote(s?.let { bytes(it.total) } ?: "…", if (s != null && s.device > 0) stringResource(R.string.st_of_device, bytes(s.device)) else null)
            val parts = s?.let { listOf(it.linux, it.projects, it.cache, it.other) } ?: emptyList()
            val sum = parts.sum().coerceAtLeast(1)
            Row(Modifier.padding(top = 4.dp, bottom = 10.dp).fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).background(Dsh.colors.s3)) {
                parts.forEachIndexed { i, v -> if (v > 0) Box(Modifier.weight(v.toFloat() / sum).fillMaxHeight().background(colors[i])) }
                val rest = 1f - parts.sum().toFloat() / sum
                if (rest > 0.001f) Spacer(Modifier.weight(rest))
            }
            val names = listOf(R.string.st_part_linux, R.string.st_part_projects, R.string.st_part_cache, R.string.st_part_other)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                names.forEachIndexed { i, n ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(9.dp).clip(RoundedCornerShape(3.dp)).background(colors[i]))
                        Text(stringResource(n) + " " + (parts.getOrNull(i)?.let { bytes(it) } ?: "…"), style = small(), color = Dsh.colors.t2)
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
                    if (ui.exportBusy) stringResource(R.string.st_export_preparing) else stringResource(R.string.st_export),
                    icon = DshGlyphs.Share,
                    tile = Si.c3,
                    sub = stringResource(R.string.st_export_sub),
                    chevron = !ui.exportBusy,
                    onClick = if (ui.exportBusy) null else a::exportSessions,
                ) { if (ui.exportBusy) Spinner(Dsh.colors.t3) }
            }
            row {
                StRow(
                    if (ui.restoreBusy) stringResource(R.string.st_restore_preparing) else stringResource(R.string.st_restore),
                    icon = DshGlyphs.Down,
                    tile = Si.c6,
                    chevron = !ui.restoreBusy,
                    onClick = if (ui.restoreBusy) null else a::restoreBackup,
                ) { if (ui.restoreBusy) Spinner(Dsh.colors.t3) }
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
            if (busy) "" else label,
            {
                if (busy) return@KBtn
                busy = true
                scope.launch {
                    val f = try {
                        a.clean(kind)
                    } finally {
                        busy = false
                    }
                    done = true
                    toast.show(resources.getString(R.string.st_freed, formatBytes(f, units)))
                }
            },
            height = 40.dp, radius = 10.dp, fontSize = 13.5.sp, horizontal = 12.dp,
            ink = if (done) Dsh.colors.ok else if ((size ?: 0) > 0) Dsh.colors.accent else Dsh.colors.t3,
            busy = busy, enabled = !done && (size ?: 0) > 0,
        )
    }
}

@Composable
internal fun SecurityPage(ui: SettingsUi, a: SettingsActions, toast: ToastState, go: (StPage) -> Unit) {
    val scope = rememberCoroutineScope()
    val arm = rememberArm()
    var wiping by remember { mutableStateOf(false) }
    FsView {
        if (ui.biometricAvailable) {
            Gl { row { StToggle(stringResource(R.string.st_bio), ui.biometric, a::setBiometric, DshGlyphs.Lock, Si.c1, sub = stringResource(R.string.st_bio_sub)) } }
        }
        if (ui.trusted.isNotEmpty()) {
            GLabel(stringResource(R.string.st_trusted), top = if (ui.biometricAvailable) 16.dp else 4.dp)
            Gl {
                ui.trusted.forEach { t ->
                    row {
                        StRow(
                            t.name,
                            leading = { PlIc(t.letter, t.hue, off = t.blocked, size = 30.dp, radius = 9.dp, fontSize = 13.sp) },
                            sub = if (t.blocked) stringResource(R.string.st_sig_changed) else t.cert,
                            subColor = if (t.blocked) Dsh.colors.danger else Dsh.colors.t3,
                            value = if (t.blocked) null else stringResource(R.string.st_trusted_ok),
                            valueColor = Dsh.colors.ok,
                        ) {
                            if (t.blocked) KBtn(stringResource(R.string.st_open), { a.openPlugin(t.id) }, height = 40.dp, radius = 10.dp, fontSize = 13.5.sp, horizontal = 12.dp, ink = Dsh.colors.accent)
                        }
                    }
                }
            }
        }
        GLabel(stringResource(R.string.st_protection))
        Gl {
            row { StRow(stringResource(R.string.st_api_keys), icon = DshGlyphs.Key, tile = Si.c3, value = stringResource(R.string.st_in_keystore)) }
            if (ui.remoteHostsSupported) row { StRow(stringResource(R.string.st_remotes_short), icon = DshGlyphs.Server, tile = Si.c2, value = stringResource(R.string.st_https_only)) }
            row { StRow(stringResource(R.string.st_clip_short), icon = DshGlyphs.Copy, tile = Si.c4, value = stringResource(if (ui.clipboard) R.string.st_clip_open else R.string.st_clip_closed), chevron = true, onClick = { go(StPage.Agent) }) }
            row { StRow(stringResource(R.string.st_linux_uid_title), icon = DshGlyphs.Shield, tile = Si.c1, value = stringResource(R.string.st_linux_uid_val), sub = stringResource(R.string.st_linux_uid_sub)) }
        }
        SubNote(stringResource(R.string.st_linux_uid_note))
        Gl(Modifier.padding(top = 12.dp)) {
            row {
                StRow(
                    stringResource(if (arm.armed) R.string.st_wipe_arm else R.string.st_wipe),
                    icon = DshGlyphs.Trash, tile = Si.c5, titleColor = Dsh.colors.danger,
                    onClick = { if (!wiping) arm.tap { wiping = true; scope.launch { a.wipeAll(); wiping = false } } },
                ) { if (wiping) Spinner(Dsh.colors.danger) }
            }
        }
    }
}

@Composable
internal fun NotifPage(ui: SettingsUi, a: SettingsActions) {
    FsView {
        Gl {
            row { StToggle(stringResource(R.string.st_n_done), ui.notifDone, a::setNotifDone, DshGlyphs.Check, Si.c3, sub = stringResource(R.string.st_n_done_sub)) }
            row { StToggle(stringResource(R.string.st_n_ask), ui.notifAsk, a::setNotifAsk, DshGlyphs.Shield, Si.c4, sub = stringResource(R.string.st_n_ask_sub)) }
        }
        GLabel(stringResource(R.string.st_n_auto))
        val keys = listOf("always", "err", "never")
        StChips(listOf(stringResource(R.string.st_always), stringResource(R.string.st_on_error), stringResource(R.string.st_never)), keys.indexOf(ui.notifAuto), { a.setNotifAuto(keys[it]) })
        SubNote(stringResource(R.string.st_n_auto_note))
        Gl(Modifier.padding(top = 12.dp)) { row { StRow(stringResource(R.string.st_n_system), icon = DshGlyphs.Gear, tile = Si.c6, chevron = true, onClick = a::openSystemNotifications) } }
    }
}

@Composable
internal fun AboutPage(ui: SettingsUi, a: SettingsActions, toast: ToastState) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var checkFailed by remember { mutableStateOf(false) }
    var update by remember(ui.updateAvailable) { mutableStateOf(ui.updateAvailable) }
    val latest = stringResource(R.string.st_latest_toast)
    FsView {
        Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(64.dp).shadow(12.dp, RoundedCornerShape(20.dp), ambientColor = Dsh.colors.accent, spotColor = Dsh.colors.accent).clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(Dsh.colors.accent2, Dsh.colors.accent))),
                contentAlignment = Alignment.Center,
            ) { Icon(DshGlyphs.get("dsh"), null, tint = Color.White, modifier = Modifier.size(30.dp)) }
            VersionFooter(ui, build = true, top = 12)
            ui.sourceRevision?.let { revision ->
                Text(stringResource(R.string.st_source_revision) + ": " + revision, style = small(11.5.sp), color = Dsh.colors.t3, textAlign = TextAlign.Center)
            }
        }
        Spacer(Modifier.height(10.dp))
        Gl {
            row {
                StRow(
                    stringResource(R.string.st_check_updates), icon = DshGlyphs.Redo, tile = Si.c3,
                    value = when {
                        checking -> null
                        update != null -> stringResource(R.string.st_update_to, update!!)
                        checkFailed -> stringResource(R.string.st_update_failed_short)
                        else -> stringResource(R.string.st_up_to_date)
                    },
                    valueColor = when {
                        update != null -> Dsh.colors.accent
                        checkFailed -> Dsh.colors.warn
                        else -> Dsh.colors.t3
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
                ) { if (checking) Spinner(Dsh.colors.t3) }
            }
            row { StRow(stringResource(R.string.st_report), icon = DshGlyphs.Bug, tile = Si.c5, sub = stringResource(R.string.st_report_sub), chevron = true, onClick = a::reportProblem) }
            row { StRow(stringResource(R.string.st_whats_new), icon = DshGlyphs.Book, tile = Si.c2, chevron = true, onClick = a::whatsNew) }
            row { StRow(stringResource(R.string.st_licenses), icon = DshGlyphs.File, tile = Si.c6, chevron = true, onClick = a::licenses) }
        }
        SubNote(stringResource(R.string.st_about_note), top = 12.dp)
    }
}
