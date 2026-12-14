package com.dsh.feature.settings.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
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
import com.dsh.core.designsystem.kit.StChips
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.rowClick
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

/** Состояние MCP-сервера в Host: подключён, не запустился, ждёт перезапуска Host. */
enum class McpStatus { OK, ERROR, PENDING, STARTING, STOPPED }

/** Строка списка MCP-серверов (`http` или `stdio`). */
@Immutable
data class McpRow(
    val name: String,
    val http: Boolean,
    val where: String,
    val hasToken: Boolean,
    val status: McpStatus,
    val credentialEnvKeys: List<String> = emptyList(),
    val toolCount: Int? = null,
)

/** Экран «MCP-серверы»: строки, проектный `.mcp.json`, очередь секретов и нужен ли перезапуск Host. */
@Immutable
data class McpUi(
    val servers: List<McpRow> = emptyList(),
    val restartNeeded: Boolean = false,
    val projectMcp: com.dsh.core.model.McpProjectReloadInfo? = null,
    val pendingSecretSyncs: Int = 0,
)

private val NAME = Regex("^[A-Za-z0-9_-]{1,32}$")
private val URL = Regex("""^(https://[^\s/?#]+(?:[/?#]\S*)?|http://(localhost|127\.0\.0\.1)(:\d{1,5})?(/\S*)?)$""")

/** Ключ имени, как у ссылки на токен в Host: регистр и «-»/«_» не различаются. */
internal fun nameKey(name: String) = name.uppercase().replace('-', '_')

/** Значение строки корня «MCP-серверы»: «2 сервера» или «нет». */
@Composable
internal fun mcpCount(ui: McpUi): String =
    if (ui.servers.isEmpty()) stringResource(R.string.st_mcp_none) else pluralStringResource(R.plurals.st_mcp_count, ui.servers.size, ui.servers.size)

@Composable
private fun statusText(s: McpStatus) = stringResource(
    when (s) {
        McpStatus.OK -> R.string.st_mcp_ok
        McpStatus.ERROR -> R.string.st_mcp_err
        McpStatus.PENDING -> R.string.st_mcp_pending
        McpStatus.STARTING -> R.string.st_mcp_starting
        McpStatus.STOPPED -> R.string.st_mcp_stopped
    },
)

@Composable
private fun statusColor(s: McpStatus) = when (s) {
    McpStatus.OK -> Dsh.colors.ok
    McpStatus.ERROR -> Dsh.colors.danger
    McpStatus.PENDING, McpStatus.STARTING -> Dsh.colors.warn
    McpStatus.STOPPED -> Dsh.colors.t3
}

/** Страница `mcp`: баннер перезапуска Host, список серверов, доверие `.mcp.json` и добавление сервера. */
@Composable
internal fun McpPage(ui: McpUi, a: SettingsActions, toast: ToastState, onOpen: (String) -> Unit, onAdd: () -> Unit) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var restarting by remember { mutableStateOf(false) }
    val restarted = stringResource(R.string.st_mcp_restarted)
    val failed = stringResource(R.string.st_mcp_restart_failed)
    FsView {
        if (ui.restartNeeded || restarting) {
            Row(
                Modifier.padding(bottom = 4.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.warnSoft)
                    .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.st_mcp_restart_note), style = body(14.sp, 19.6.sp), color = c.warn, modifier = Modifier.weight(1f))
                KBtn(
                    stringResource(if (restarting) R.string.st_mcp_restarting else R.string.st_mcp_restart), {
                        restarting = true
                        scope.launch {
                            val ok = a.restartHost()
                            restarting = false
                            toast.show(if (ok) restarted else failed)
                        }
                    },
                    kind = BtnKind.Primary, height = 40.dp, radius = 12.dp, fontSize = 14.sp, horizontal = 14.dp, enabled = !restarting, busy = restarting,
                )
            }
        }
        GLabel(stringResource(R.string.st_mcp_servers))
        if (ui.servers.isEmpty()) FsEmpty(stringResource(R.string.st_mcp_empty))
        else Gl { ui.servers.forEach { s -> row { McpServerRow(s) { onOpen(s.name) } } } }
        ui.projectMcp?.let { proj ->
            val trustedToast = stringResource(R.string.st_mcp_project_trusted_toast)
            val revokedToast = stringResource(R.string.st_mcp_project_revoked_toast)
            val trustFailedToast = stringResource(R.string.st_mcp_project_trust_failed)
            val revokeFailedToast = stringResource(R.string.st_mcp_project_revoke_failed)
            var projBusy by remember(proj.sha256) { mutableStateOf(false) }
            GLabel(stringResource(R.string.st_mcp_project_title))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.s1)
                    .border(1.dp, c.line, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(DshGlyphs.Shield, null, tint = if (proj.trusted) c.ok else c.warn, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(if (proj.trusted) R.string.st_mcp_project_trusted else R.string.st_mcp_project_untrusted),
                        style = body(14.sp, 18.sp, FontWeight.SemiBold),
                        color = if (proj.trusted) c.ok else c.warn,
                    )
                }
                Text(
                    text = "SHA-256: ${proj.sha256.take(16)}…",
                    style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 16.sp),
                    color = c.t3,
                )
                proj.servers.forEach { srv ->
                    Text(
                        text = "• ${srv.serverName} (${srv.transport})",
                        style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.5.sp, lineHeight = 17.sp),
                        color = c.t2,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!proj.trusted) {
                        KBtn(
                            stringResource(R.string.st_mcp_project_trust_btn),
                            {
                                projBusy = true
                                scope.launch {
                                    val ok = a.mcpTrustProject(proj.sha256)
                                    projBusy = false
                                    toast.show(if (ok) trustedToast else trustFailedToast)
                                }
                            },
                            Modifier.weight(1f),
                            kind = BtnKind.Primary,
                            height = 42.dp,
                            radius = 12.dp,
                            enabled = !projBusy,
                            busy = projBusy,
                        )
                    } else {
                        KBtn(
                            stringResource(R.string.st_mcp_project_revoke_btn),
                            {
                                projBusy = true
                                scope.launch {
                                    val ok = a.mcpRevokeProject()
                                    projBusy = false
                                    toast.show(if (ok) revokedToast else revokeFailedToast)
                                }
                            },
                            Modifier.weight(1f),
                            kind = BtnKind.Ghost,
                            ink = c.danger,
                            height = 42.dp,
                            radius = 12.dp,
                            enabled = !projBusy,
                            busy = projBusy,
                        )
                    }
                }
            }
        }
        if (ui.pendingSecretSyncs > 0) {
            SubNote(stringResource(R.string.st_mcp_pending_secrets, ui.pendingSecretSyncs))
        }
        Gl(Modifier.padding(top = 12.dp)) { row { StRow(stringResource(R.string.st_mcp_add), icon = DshGlyphs.Plus, tile = Si.c1, chevron = true, onClick = onAdd) } }
        SubNote(stringResource(R.string.st_mcp_note))
    }
}

/** `.st-row.mcp-row`: подпись — адрес или команда моноширинным 12 sp в одну строку с многоточием. */
@Composable
private fun McpServerRow(s: McpRow, onClick: () -> Unit) {
    val c = Dsh.colors
    val state = statusText(s.status)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).rowClick(onClick = onClick).semantics(mergeDescendants = true) { contentDescription = "${s.name}, $state" }
            .padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SiTile(if (s.http) DshGlyphs.Globe else DshGlyphs.Term, if (s.http) Si.c7 else Si.c6)
        Column(Modifier.weight(1f)) {
            Text(s.name, style = body(15.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(s.where, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 16.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(state, style = body(14.sp, 18.sp), color = statusColor(s.status), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 128.dp))
        Icon(DshGlyphs.Right, null, tint = c.t3, modifier = Modifier.size(18.dp))
    }
}

/** Лист `#sheet-mcp`: Live Inspector (инструменты, ресурсы, логи), переподключение, редактирование и удаление. */
@Composable
internal fun ColumnScope.McpSheet(
    row: McpRow,
    a: SettingsActions,
    toast: ToastState,
    onEdit: ((McpRow) -> Unit)? = null,
    onOAuth: ((McpRow) -> Unit)? = null,
    close: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var armed by remember(row.name) { mutableStateOf(false) }
    var busy by remember(row.name) { mutableStateOf(false) }
    var reconnecting by remember(row.name) { mutableStateOf(false) }
    var inspection by remember(row.name) { mutableStateOf<com.dsh.core.model.McpLiveInspection?>(null) }
    var inspectLoaded by remember(row.name) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(row.name) {
        inspection = a.mcpInspect(row.name)
        inspectLoaded = true
    }
    val removed = stringResource(R.string.st_mcp_removed)
    val failed = stringResource(R.string.st_mcp_remove_failed)
    val reconnectedMsg = stringResource(R.string.st_mcp_reconnected)
    val reconnectFailedMsg = stringResource(R.string.st_mcp_reconnect_failed)
    SheetTitle(row.name)
    Column(Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.s2).padding(horizontal = 14.dp, vertical = 2.dp)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(if (row.http) R.string.st_mcp_url else R.string.st_mcp_cmd), style = body(14.sp, 19.6.sp), color = c.t2)
            Text(row.where, style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp), color = c.t1)
        }
        if (row.http) {
            Line()
            KvRow(stringResource(R.string.st_mcp_token), stringResource(if (row.hasToken) R.string.st_mcp_token_saved else R.string.st_mcp_no_token))
        } else if (row.credentialEnvKeys.isNotEmpty()) {
            Line()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.st_mcp_env_secrets), style = body(14.sp, 19.6.sp), color = c.t2)
                Text(row.credentialEnvKeys.joinToString(", "), style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp), color = c.t1)
            }
        }
        Line()
        val liveSummary = inspection?.summary
        KvRow(
            stringResource(R.string.st_mcp_state),
            liveSummary?.let { "${it.status} · ${it.toolCount}" } ?: when (row.status) {
                McpStatus.OK -> stringResource(R.string.st_mcp_state_ok, row.name)
                McpStatus.ERROR -> stringResource(R.string.st_mcp_state_err)
                McpStatus.PENDING -> stringResource(R.string.st_mcp_state_pending)
                McpStatus.STARTING -> stringResource(R.string.st_mcp_starting)
                McpStatus.STOPPED -> stringResource(R.string.st_mcp_stopped)
            },
            error = row.status == McpStatus.ERROR || liveSummary?.status == "error",
        )
        liveSummary?.lastError?.takeIf { it.isNotBlank() }?.let { err ->
            Line()
            Text(err, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 16.sp), color = c.danger, modifier = Modifier.padding(vertical = 8.dp))
        }
    }
    inspection?.let { insp ->
        if (insp.tools.isNotEmpty()) {
            Column(
                Modifier.padding(bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.s2).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.st_mcp_tools_title, insp.tools.size), style = body(13.sp, 17.sp, FontWeight.SemiBold), color = c.t2)
                Text(insp.tools.take(16).joinToString(", "), style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 17.sp), color = c.t1)
            }
        }
        if (insp.resources.isNotEmpty()) {
            Column(
                Modifier.padding(bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.s2).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.st_mcp_resources_title, insp.resources.size), style = body(13.sp, 17.sp, FontWeight.SemiBold), color = c.t2)
                insp.resources.take(8).forEach { res ->
                    Text("${res.name} (${res.uri})", style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 16.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (insp.logs.isNotEmpty()) {
            Column(
                Modifier.padding(bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.s2).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(stringResource(R.string.st_mcp_logs_title), style = body(13.sp, 17.sp, FontWeight.SemiBold), color = c.t2)
                insp.logs.takeLast(5).forEach { log ->
                    val logColor = when (log.level) {
                        "error" -> c.danger
                        "warn" -> c.warn
                        else -> c.t2
                    }
                    Text("[${log.level}] ${log.message}", style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp, lineHeight = 15.sp), color = logColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    } ?: if (!inspectLoaded) {
        Text(stringResource(R.string.st_mcp_inspecting), style = small(12.5.sp, 16.sp), color = c.t3, modifier = Modifier.padding(bottom = 10.dp))
    } else Unit

    Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KBtn(
            stringResource(R.string.st_mcp_reconnect),
            {
                reconnecting = true
                scope.launch {
                    val res = a.mcpReconnect(row.name)
                    if (res != null) {
                        inspection = a.mcpInspect(row.name)
                        toast.show(reconnectedMsg)
                    } else {
                        toast.show(reconnectFailedMsg)
                    }
                    reconnecting = false
                }
            },
            Modifier.weight(1f),
            kind = BtnKind.Ghost,
            height = 44.dp,
            radius = 14.dp,
            fontSize = 14.sp,
            horizontal = 10.dp,
            enabled = !reconnecting && !busy,
            busy = reconnecting,
        )
        if (onEdit != null) {
            KBtn(
                stringResource(R.string.st_mcp_edit),
                { close(); onEdit(row) },
                Modifier.weight(1f),
                kind = BtnKind.Ghost,
                height = 44.dp,
                radius = 14.dp,
                fontSize = 14.sp,
                horizontal = 10.dp,
                enabled = !busy,
            )
        }
    }
    if (row.http && onOAuth != null) {
        KBtn(
            stringResource(R.string.w6_st_mcp_oauth_btn),
            { close(); onOAuth(row) },
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            kind = BtnKind.Ghost,
            height = 44.dp,
            radius = 14.dp,
            fontSize = 14.sp,
            horizontal = 12.dp,
            enabled = !busy,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KBtn(
            stringResource(if (armed) R.string.st_mcp_delete_confirm else R.string.st_mcp_delete), {
                if (!armed) { armed = true; return@KBtn }
                busy = true
                scope.launch {
                    val ok = a.mcpRemove(row.name)
                    busy = false
                    if (ok) { close(); toast.show(removed) } else toast.show(failed)
                }
            },
            Modifier.weight(1f), kind = BtnKind.Ghost, ink = c.danger, height = 52.dp, radius = 16.dp, fontSize = 16.sp, horizontal = 10.dp, enabled = !busy, busy = busy,
        )
        KBtn(stringResource(R.string.st_done), close, Modifier.weight(1.35f), kind = BtnKind.Primary, height = 52.dp, radius = 16.dp, fontSize = 16.sp)
    }
}

@Composable
internal fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(Dsh.colors.line))

/** Строка `.mcp-kv div`: подпись t2 слева, значение 500 справа (ошибка — красным, обычным начертанием). */
@Composable
internal fun KvRow(label: String, value: String, error: Boolean = false) {
    val c = Dsh.colors
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val labelMax = maxWidth * 0.52f
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(label, style = body(14.sp, 19.6.sp), color = c.t2, modifier = Modifier.widthIn(max = labelMax))
            Text(
                value, style = body(14.sp, 19.6.sp, if (error) FontWeight.Normal else FontWeight.Medium), color = if (error) c.danger else c.t1,
                textAlign = TextAlign.End, modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Страница добавления/редактирования MCP-сервера (`mcpadd`). */
@Composable
internal fun McpAddPage(
    ui: McpUi,
    a: SettingsActions,
    toast: ToastState,
    editing: McpRow? = null,
    onOpenOAuth: ((name: String, url: String, editing: Boolean) -> Unit)? = null,
    onDone: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var http by rememberSaveable(editing?.name) { mutableStateOf(editing?.http ?: true) }
    var name by rememberSaveable(editing?.name) { mutableStateOf(editing?.name.orEmpty()) }
    var where by rememberSaveable(editing?.name) { mutableStateOf(editing?.where.orEmpty()) }
    // Токен и секретные env не сохраняются в savedInstanceState.
    var token by remember(editing?.name) { mutableStateOf("") }
    var envKeyInput by remember(editing?.name) { mutableStateOf("") }
    var envValInput by remember(editing?.name) { mutableStateOf("") }
    var envSecrets by remember(editing?.name) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var shown by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val n = name.trim()
    val w = where.trim()
    val duplicateName = editing == null && ui.servers.any { nameKey(it.name) == nameKey(n) }
    val badCommand = !http && w.isNotEmpty() && com.dsh.runtime.host.McpServers.splitCommand(w) == null
    val error = when {
        n.isNotEmpty() && !NAME.matches(n) -> stringResource(R.string.st_mcp_bad_name)
        n.isNotEmpty() && duplicateName -> stringResource(R.string.st_mcp_taken)
        http && w.isNotEmpty() && !com.dsh.runtime.host.McpServers.validUrl(w) -> stringResource(R.string.st_mcp_bad_url)
        badCommand -> stringResource(R.string.st_mcp_bad_cmd)
        else -> ""
    }
    val added = stringResource(if (editing != null) R.string.st_mcp_updated else R.string.st_mcp_added)
    val failed = stringResource(R.string.st_mcp_save_failed)
    FsView {
        if (editing == null) {
            StChips(listOf(stringResource(R.string.st_mcp_by_url), stringResource(R.string.st_mcp_cmd)), if (http) 0 else 1, { http = it == 0; where = "" }, Modifier.padding(bottom = 10.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (editing == null) {
                ObField(stringResource(R.string.st_mcp_name), name, { name = it.take(32) }, "github")
                Hint(stringResource(R.string.st_mcp_name_hint))
            } else {
                Text(editing.name, style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.SemiBold, fontSize = 15.sp), color = c.t1)
            }
            if (http) {
                ObField(stringResource(R.string.st_mcp_url), where, { where = it }, "https://example.com/mcp", mono = true, keyboard = KeyboardType.Uri)
                ObField(stringResource(R.string.st_mcp_token_opt), token, { token = it.trim() }, "ghp_…", mono = true, icon = DshGlyphs.Key, secret = !shown, keyboard = KeyboardType.Password) {
                    val label = stringResource(if (shown) R.string.st_mcp_hide else R.string.st_mcp_show)
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { shown = !shown }.semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) { Icon(DshGlyphs.Eye, null, tint = if (shown) c.accent else c.t3, modifier = Modifier.size(18.dp)) }
                }
                Hint(stringResource(R.string.st_mcp_token_hint))
                if (onOpenOAuth != null) {
                    KBtn(
                        stringResource(R.string.w6_st_mcp_oauth_signin),
                        { onOpenOAuth(n, w, editing != null) },
                        Modifier.fillMaxWidth(),
                        kind = BtnKind.Ghost,
                        height = 44.dp,
                        radius = 14.dp,
                        fontSize = 14.sp,
                        enabled = !busy,
                    )
                }
            } else {
                ObField(stringResource(R.string.st_mcp_cmd), where, { where = it }, "npx -y @modelcontextprotocol/server-filesystem \"/workspace/my dir\"", mono = true)
                Hint(stringResource(R.string.st_mcp_cmd_hint))
                // Секретные переменные окружения (`credentialEnv` через ApiKeyVault + McpSecretSyncQueue).
                Text(stringResource(R.string.st_mcp_env_secrets), style = small(12.5.sp, 17.sp), color = c.t2)
                val existingKeys = editing?.credentialEnvKeys.orEmpty()
                if (existingKeys.isNotEmpty() || envSecrets.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.s2).padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        (existingKeys + envSecrets.keys).distinct().forEach { k ->
                            Text("• $k = ••••", style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.5.sp), color = c.t1)
                        }
                    }
                }
                ObField(stringResource(R.string.st_mcp_env_key), envKeyInput, { envKeyInput = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' }.take(64) }, "GITHUB_TOKEN", mono = true)
                ObField(stringResource(R.string.st_mcp_env_val), envValInput, { envValInput = it }, "ghp_…", mono = true, secret = true, keyboard = KeyboardType.Password)
                val envKeyClean = envKeyInput.trim()
                KBtn(
                    stringResource(R.string.st_mcp_env_add),
                    {
                        if (com.dsh.runtime.host.McpServers.validEnvKey(envKeyClean) && envValInput.isNotEmpty()) {
                            envSecrets = envSecrets + (envKeyClean to envValInput)
                            envKeyInput = ""
                            envValInput = ""
                        }
                    },
                    Modifier.fillMaxWidth(),
                    kind = BtnKind.Ghost,
                    height = 42.dp,
                    radius = 12.dp,
                    enabled = com.dsh.runtime.host.McpServers.validEnvKey(envKeyClean) && envValInput.isNotEmpty(),
                )
            }
            Text(
                error, style = body(13.sp, 18.sp), color = c.danger,
                modifier = Modifier.padding(horizontal = 4.dp).heightIn(min = 18.dp).semantics { liveRegion = LiveRegionMode.Assertive },
            )
            KBtn(
                stringResource(if (editing != null) R.string.st_save else R.string.st_mcp_add_go), {
                    busy = true
                    scope.launch {
                        val finalEnv = if (!http && com.dsh.runtime.host.McpServers.validEnvKey(envKeyInput.trim()) && envValInput.isNotEmpty()) {
                            envSecrets + (envKeyInput.trim() to envValInput)
                        } else {
                            envSecrets
                        }
                        val ok = a.mcpSave(http, n, w, token.ifEmpty { null }, finalEnv, editing != null)
                        busy = false
                        if (ok) {
                            token = ""
                            envValInput = ""
                            envSecrets = emptyMap()
                            onDone()
                            toast.show(added)
                        } else {
                            toast.show(failed)
                        }
                    }
                },
                Modifier.fillMaxWidth(), kind = BtnKind.Primary, height = 52.dp, radius = 16.dp, fontSize = 16.sp,
                enabled = error.isEmpty() && n.isNotEmpty() && w.isNotEmpty() && !busy, busy = busy,
            )
        }
    }
}

/** `.mcp-hint`: поднята на 6 к своему полю. */
@Composable
private fun Hint(text: String) = Text(text, style = small(12.5.sp, 18.sp), color = Dsh.colors.t3, modifier = Modifier.padding(horizontal = 4.dp).layoutUp(6))

private fun Modifier.layoutUp(dp: Int): Modifier = this.then(
    Modifier.layout { m, cons ->
        val p = m.measure(cons)
        val up = dp.dp.roundToPx()
        layout(p.width, (p.height - up).coerceAtLeast(0)) { p.place(0, -up) }
    },
)

/** Поле ввода `.ob-field` (54 dp, рамка и кольцо фокуса, опциональный `secret` и `trailing`). */
@Composable
internal fun ObField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    mono: Boolean = false,
    icon: ImageVector? = null,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    /** Итог проверки (`.ob-field.ok` / `.bad`): рамка зелёная или красная, пока поле не в фокусе; null — обычная. */
    verdict: Boolean? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    val rest = when (verdict) { true -> lerp(c.line, c.ok, 0.6f); false -> lerp(c.line, c.danger, 0.6f); null -> c.line }
    val edge by animateColorAsState(if (focused) c.accent else rest, tween(250), label = "mcp-edge")
    val ring by animateColorAsState(if (focused) c.accentSoft else Color.Transparent, tween(250), label = "mcp-ring")
    val shape = RoundedCornerShape(16.dp)
    Column {
        Text(label, style = body(13.sp, 17.sp), color = c.t2, modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 6.dp))
        Row(
            Modifier.fillMaxWidth().drawBehind {
                val w = 4.dp.toPx()
                drawRoundRect(ring, Offset(-w / 2, -w / 2), Size(size.width + w, size.height + w), CornerRadius(16.dp.toPx() + w / 2), style = Stroke(w))
            }.height(54.dp).clip(shape).background(c.s1).border(1.5.dp, edge, shape).padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (icon != null) Icon(icon, null, tint = c.t3, modifier = Modifier.size(18.dp))
            Box(Modifier.weight(1f).padding(end = if (trailing == null) 8.dp else 0.dp), contentAlignment = Alignment.CenterStart) {
                val style = if (mono) TextStyle(fontFamily = DshFonts.mono, fontSize = 14.sp, color = c.t1) else body(15.sp).copy(color = c.t1)
                if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.t3), maxLines = 1, overflow = TextOverflow.Ellipsis)
                com.dsh.core.designsystem.ProtectedTextField(
                    value, onChange, singleLine = true, textStyle = style, cursorBrush = SolidColor(c.accent),
                    secret = secret || keyboard == KeyboardType.Password, revealed = !secret && keyboard == KeyboardType.Password, label = label,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }.onFocusChanged { focused = it.isFocused },
                )
            }
            trailing?.invoke()
        }
    }
}
