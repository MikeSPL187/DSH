package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.Si
import com.dsh.core.designsystem.kit.SiTile
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.StToggle
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.rowClick
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import com.dsh.runtime.host.LspServerInstaller
import com.dsh.runtime.host.LspServers
import com.dsh.runtime.host.McpServers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Область корутин, переживающая закрытие шита/страницы LSP, чтобы долгие установки не отменялись. */
private val lspInstallScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
private val lspActiveInstallIds = MutableStateFlow<Set<String>>(emptySet())

/** Строка списка LSP-серверов в настройках. */
@Immutable
data class LspRow(
    val id: String,
    val name: String,
    val command: String,
    val args: List<String> = emptyList(),
    val extensions: List<String> = emptyList(),
    val enabled: Boolean = true,
    val installed: Boolean = false,
    val builtin: Boolean = false,
    val installable: Boolean = false,
    val installing: Boolean = false,
)

/** Экран «Языковые серверы (LSP)». */
@Immutable
data class LspUi(
    val servers: List<LspRow> = emptyList(),
    val restartNeeded: Boolean = false,
    val autoFeedErrors: Boolean = false,
    val rootfsReady: Boolean = false,
)

private val EXT_TOKEN_RE = Regex("^\\.[^./\\\\\\s]{1,24}$")
private val LANG_ID_RE = Regex("^[A-Za-z0-9_+.-]{1,32}$")

@Composable
internal fun lspCount(ui: LspUi): String {
    val active = ui.servers.count { it.enabled && it.installed }
    return if (active == 0) {
        stringResource(R.string.st_lsp_none)
    } else {
        pluralStringResource(R.plurals.st_lsp_count, active, active)
    }
}

@Composable
private fun lspStatusText(row: LspRow): String = stringResource(
    when {
        !row.enabled -> R.string.st_lsp_off
        row.installed -> R.string.st_lsp_active
        else -> R.string.st_lsp_missing
    },
)

@Composable
private fun lspStatusColor(row: LspRow) = when {
    !row.enabled -> Dsh.colors.t3
    row.installed -> Dsh.colors.ok
    else -> Dsh.colors.warn
}

/** Страница `StPage.Lsp`: пресеты и пользовательские серверы LSP с проверкой установки в Linux. */
@Composable
internal fun LspPage(
    ui: LspUi,
    a: SettingsActions,
    toast: ToastState,
    onOpen: (String) -> Unit,
    onAdd: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var restarting by remember { mutableStateOf(false) }
    val activeInstallIds by lspActiveInstallIds.collectAsState()
    val restarted = stringResource(R.string.st_mcp_restarted)
    val failed = stringResource(R.string.st_mcp_restart_failed)
    val needRootfsMsg = stringResource(R.string.w6_st_lsp_need_rootfs)
    val appResources = androidx.compose.ui.platform.LocalContext.current.applicationContext.resources
    FsView {
        if (ui.restartNeeded || restarting) {
            Row(
                Modifier
                    .padding(bottom = 4.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.warnSoft)
                    .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.st_mcp_restart_note),
                    style = body(14.sp, 19.6.sp),
                    color = c.warn,
                    modifier = Modifier.weight(1f),
                )
                KBtn(
                    stringResource(if (restarting) R.string.st_mcp_restarting else R.string.st_mcp_restart),
                    {
                        restarting = true
                        scope.launch {
                            val ok = a.restartHost()
                            restarting = false
                            toast.show(if (ok) restarted else failed)
                        }
                    },
                    kind = BtnKind.Primary,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 14.sp,
                    horizontal = 14.dp,
                    enabled = !restarting,
                    busy = restarting,
                )
            }
        }
        GLabel(stringResource(R.string.w6_st_lsp_agent_group))
        Gl {
            row {
                StToggle(
                    title = stringResource(R.string.w6_st_lsp_autofeed),
                    checked = ui.autoFeedErrors,
                    onChange = { on -> a.setLspAutoFeedErrors(on) },
                    icon = DshGlyphs.Bug,
                    tile = Si.c4,
                    sub = stringResource(R.string.w6_st_lsp_autofeed_sub),
                )
            }
        }
        GLabel(stringResource(R.string.st_lsp_servers))
        if (ui.servers.isEmpty()) {
            FsEmpty(stringResource(R.string.st_lsp_empty))
        } else {
            Gl {
                ui.servers.forEach { s ->
                    val canInstall = !s.installed && (s.installable || LspServerInstaller.isInstallable(s.id))
                    val isInstalling = s.installing || s.id in activeInstallIds
                    row {
                        LspServerRow(
                            row = s,
                            showInstallButton = canInstall,
                            installing = isInstalling,
                            onInstall = {
                                if (!ui.rootfsReady) {
                                    toast.show(needRootfsMsg)
                                    return@LspServerRow
                                }
                                if (s.id in lspActiveInstallIds.value) return@LspServerRow
                                lspActiveInstallIds.update { it + s.id }
                                lspInstallScope.launch {
                                    val res = try {
                                        a.lspInstall(s.id)
                                    } finally {
                                        lspActiveInstallIds.update { it - s.id }
                                    }
                                    res.fold(
                                        onSuccess = {
                                            toast.show(appResources.getString(R.string.w6_st_lsp_installed_toast, s.name))
                                        },
                                        onFailure = { err ->
                                            val reason = err.message ?: appResources.getString(R.string.st_unknown_error)
                                            toast.show(appResources.getString(R.string.w6_st_lsp_install_failed, reason))
                                        },
                                    )
                                }
                            },
                            onClick = { onOpen(s.id) },
                        )
                    }
                }
            }
        }
        Gl(Modifier.padding(top = 12.dp)) {
            row {
                StRow(
                    stringResource(R.string.st_lsp_add),
                    icon = DshGlyphs.Plus,
                    tile = Si.c1,
                    chevron = true,
                    onClick = onAdd,
                )
            }
        }
        SubNote(stringResource(R.string.st_lsp_note))
    }
}

@Composable
private fun LspServerRow(
    row: LspRow,
    showInstallButton: Boolean = false,
    installing: Boolean = false,
    onInstall: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val state = lspStatusText(row)
    val exts = row.extensions.joinToString(", ")
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .rowClick(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "${row.name}, $state" }
            .padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SiTile(DshGlyphs.Code, if (row.enabled && row.installed) Si.c3 else Si.c6)
        Column(Modifier.weight(1f)) {
            Text(row.name, style = body(15.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(row.command, exts).filter { it.isNotBlank() }.joinToString(" · "),
                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 16.sp),
                color = c.t3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showInstallButton && onInstall != null) {
                KBtn(
                    stringResource(if (installing) R.string.w6_st_lsp_installing else R.string.w6_st_lsp_install),
                    onInstall,
                    modifier = Modifier.padding(top = 8.dp),
                    kind = BtnKind.Primary,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 13.sp,
                    horizontal = 12.dp,
                    enabled = !installing,
                    busy = installing,
                )
            }
        }
        if (!(showInstallButton && onInstall != null)) {
            Text(
                state,
                style = body(13.5.sp, 18.sp),
                color = lspStatusColor(row),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 112.dp),
            )
        }
        Icon(DshGlyphs.Right, null, tint = c.t3, modifier = Modifier.size(18.dp))
    }
}

/** Лист настроек конкретного LSP-сервера (`LSP_SHEET`). */
@Composable
internal fun ColumnScope.LspSheet(
    row: LspRow,
    a: SettingsActions,
    toast: ToastState,
    rootfsReady: Boolean = true,
    close: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val appResources = androidx.compose.ui.platform.LocalContext.current.applicationContext.resources
    val activeInstallIds by lspActiveInstallIds.collectAsState()
    var sheetActive by remember(row.id) { mutableStateOf(true) }
    DisposableEffect(row.id) {
        sheetActive = true
        onDispose { sheetActive = false }
    }
    var armed by remember(row.id) { mutableStateOf(false) }
    var toggling by remember(row.id) { mutableStateOf(false) }
    var deleting by remember(row.id) { mutableStateOf(false) }
    val busy = toggling || deleting
    val activeInstall = row.installing || row.id in activeInstallIds
    val enabledMsg = stringResource(R.string.st_lsp_enabled_toast)
    val disabledMsg = stringResource(R.string.st_lsp_disabled_toast)
    val toggleFailed = stringResource(R.string.st_lsp_toggle_failed)
    val removedMsg = stringResource(R.string.st_lsp_removed)
    val removeFailed = stringResource(R.string.st_lsp_remove_failed)
    val needRootfsMsg = stringResource(R.string.w6_st_lsp_need_rootfs)
    val canInstall = !row.installed && (row.installable || LspServerInstaller.isInstallable(row.id))

    SheetTitle(row.name)
    Column(
        Modifier
            .padding(bottom = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.s2)
            .padding(horizontal = 14.dp, vertical = 2.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.st_lsp_cmd), style = body(14.sp, 19.6.sp), color = c.t2)
            Text(
                (listOf(row.command) + row.args).joinToString(" "),
                style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp),
                color = c.t1,
            )
        }
        Line()
        KvRow(stringResource(R.string.st_lsp_exts), row.extensions.joinToString(", "))
        Line()
        KvRow(
            stringResource(R.string.st_lsp_state),
            when {
                !row.enabled -> stringResource(R.string.st_lsp_state_off)
                row.installed -> stringResource(R.string.st_lsp_state_active)
                else -> stringResource(R.string.st_lsp_state_missing)
            },
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canInstall) {
            KBtn(
                stringResource(if (activeInstall) R.string.w6_st_lsp_installing else R.string.w6_st_lsp_install),
                {
                    if (!rootfsReady) {
                        toast.show(needRootfsMsg)
                        return@KBtn
                    }
                    if (row.id in lspActiveInstallIds.value) return@KBtn
                    lspActiveInstallIds.update { it + row.id }
                    lspInstallScope.launch {
                        val res = try {
                            a.lspInstall(row.id)
                        } finally {
                            lspActiveInstallIds.update { it - row.id }
                        }
                        res.fold(
                            onSuccess = {
                                if (sheetActive) close()
                                toast.show(appResources.getString(R.string.w6_st_lsp_installed_toast, row.name))
                            },
                            onFailure = { err ->
                                val reason = err.message ?: appResources.getString(R.string.st_unknown_error)
                                toast.show(appResources.getString(R.string.w6_st_lsp_install_failed, reason))
                            },
                        )
                    }
                },
                Modifier.fillMaxWidth(),
                kind = BtnKind.Primary,
                height = 48.dp,
                radius = 16.dp,
                fontSize = 15.sp,
                enabled = !busy && !activeInstall,
                busy = activeInstall,
            )
        }
        KBtn(
            stringResource(if (row.enabled) R.string.st_lsp_disable else R.string.st_lsp_enable),
            {
                toggling = true
                scope.launch {
                    val target = !row.enabled
                    val ok = try {
                        a.lspSetEnabled(row.id, target)
                    } finally {
                        toggling = false
                    }
                    if (ok) {
                        close()
                        toast.show(if (target) enabledMsg else disabledMsg)
                    } else {
                        toast.show(toggleFailed)
                    }
                }
            },
            Modifier.fillMaxWidth(),
            kind = if (row.enabled) BtnKind.Ghost else BtnKind.Primary,
            height = 52.dp,
            radius = 16.dp,
            fontSize = 16.sp,
            enabled = !busy && !activeInstall,
            busy = toggling,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!row.builtin) {
                KBtn(
                    stringResource(if (armed) R.string.st_lsp_delete_confirm else R.string.st_lsp_delete),
                    {
                        if (!armed) {
                            armed = true
                            return@KBtn
                        }
                        deleting = true
                        scope.launch {
                            val ok = try {
                                a.lspRemove(row.id)
                            } finally {
                                deleting = false
                            }
                            if (ok) {
                                close()
                                toast.show(removedMsg)
                            } else {
                                toast.show(removeFailed)
                            }
                        }
                    },
                    Modifier.weight(1f),
                    kind = BtnKind.Ghost,
                    ink = c.danger,
                    height = 52.dp,
                    radius = 16.dp,
                    fontSize = 16.sp,
                    horizontal = 10.dp,
                    enabled = !busy && !activeInstall,
                    busy = deleting,
                )
            }
            KBtn(
                stringResource(R.string.st_done),
                close,
                Modifier.weight(1.35f),
                kind = if (row.enabled) BtnKind.Primary else BtnKind.Ghost,
                height = 52.dp,
                radius = 16.dp,
                fontSize = 16.sp,
            )
        }
    }
}

/** Страница добавления пользовательского LSP-сервера (`StPage.LspAdd`). */
@Composable
internal fun LspAddPage(
    ui: LspUi,
    a: SettingsActions,
    toast: ToastState,
    onDone: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var id by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var cmdLine by rememberSaveable { mutableStateOf("") }
    var extsRaw by rememberSaveable { mutableStateOf("") }
    var languageId by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    val cleanId = id.trim()
    val cleanName = name.trim()
    val parsedCmd = McpServers.splitCommand(cmdLine)
    val parsedExts = extsRaw.split(',', ' ', '\t', '\n')
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .map { if (it.startsWith('.')) it else ".$it" }
    val cleanLang = languageId.trim().lowercase()

    val error = when {
        cleanId.isNotEmpty() && !LspServers.validId(cleanId) -> stringResource(R.string.st_lsp_bad_id)
        cleanId.isNotEmpty() && ui.servers.any { it.id == cleanId } -> stringResource(R.string.st_lsp_taken)
        cmdLine.isNotBlank() && (parsedCmd == null || !LspServers.validCommand(parsedCmd.first)) -> stringResource(R.string.st_lsp_bad_cmd)
        extsRaw.isNotBlank() && (parsedExts.isEmpty() || parsedExts.any { !EXT_TOKEN_RE.matches(it) }) -> stringResource(R.string.st_lsp_bad_exts)
        cleanLang.isNotEmpty() && !LANG_ID_RE.matches(cleanLang) -> stringResource(R.string.st_lsp_bad_lang)
        else -> ""
    }

    val addedMsg = stringResource(R.string.st_lsp_added)
    val failedMsg = stringResource(R.string.st_lsp_add_failed)
    val canAdd = error.isEmpty() && cleanId.isNotEmpty() && cleanName.isNotEmpty() &&
        parsedCmd != null && parsedExts.isNotEmpty() && cleanLang.isNotEmpty() && !busy

    FsView {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ObField(stringResource(R.string.st_lsp_id), id, { id = it.take(32) }, "zls", mono = true)
            LspHint(stringResource(R.string.st_lsp_id_hint))
            ObField(stringResource(R.string.st_lsp_name), name, { name = it }, "Zig (zls)")
            ObField(stringResource(R.string.st_lsp_cmd), cmdLine, { cmdLine = it }, "zls --stdio", mono = true)
            LspHint(stringResource(R.string.st_lsp_cmd_hint))
            ObField(stringResource(R.string.st_lsp_exts_label), extsRaw, { extsRaw = it }, ".zig, .zon", mono = true)
            LspHint(stringResource(R.string.st_lsp_exts_hint))
            ObField(stringResource(R.string.st_lsp_lang_label), languageId, { languageId = it }, "zig", mono = true)
            Text(
                error,
                style = body(13.sp, 18.sp),
                color = c.danger,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .heightIn(min = 18.dp)
                    .semantics { liveRegion = LiveRegionMode.Assertive },
            )
            KBtn(
                stringResource(R.string.st_lsp_add_go),
                {
                    val (cmd, args) = parsedCmd ?: return@KBtn
                    val extMap = parsedExts.associateWith { cleanLang }
                    busy = true
                    scope.launch {
                        val ok = a.lspAdd(cleanId, cleanName, cmd, args, extMap)
                        busy = false
                        if (ok) {
                            onDone()
                            toast.show(addedMsg)
                        } else {
                            toast.show(failedMsg)
                        }
                    }
                },
                Modifier.fillMaxWidth(),
                kind = BtnKind.Primary,
                height = 52.dp,
                radius = 16.dp,
                fontSize = 16.sp,
                enabled = canAdd,
                busy = busy,
            )
        }
    }
}

@Composable
private fun LspHint(text: String) = Text(
    text,
    style = small(12.5.sp, 18.sp),
    color = Dsh.colors.t3,
    modifier = Modifier
        .padding(horizontal = 4.dp)
        .layout { m, cons ->
            val p = m.measure(cons)
            val up = 6.dp.roundToPx()
            layout(p.width, (p.height - up).coerceAtLeast(0)) { p.place(0, -up) }
        },
)
