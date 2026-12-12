package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.Si
import com.dsh.core.designsystem.kit.StChips
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.small
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
import com.dsh.core.protocol.HostTransportFactory
import com.dsh.core.protocol.TlsFingerprint
import com.dsh.feature.settings.R
import com.dsh.runtime.host.SshWorkspaces
import kotlinx.coroutines.launch

internal fun isValidRemoteToken(token: String): Boolean {
    val t = token.trim()
    return t.length in 16..4096 && t.none { it.isWhitespace() || it.isISOControl() }
}

internal fun hostTransportGlyph(transport: RemoteHostTransport) = when (transport) {
    RemoteHostTransport.GATEWAY_HTTPS -> DshGlyphs.Server
    RemoteHostTransport.CLOUD -> DshGlyphs.Globe
    RemoteHostTransport.SSH -> DshGlyphs.Term
}

internal fun hostTransportTile(transport: RemoteHostTransport) = when (transport) {
    RemoteHostTransport.GATEWAY_HTTPS -> Si.c2
    RemoteHostTransport.CLOUD -> Si.c7
    RemoteHostTransport.SSH -> Si.c6
}

/**
 * Секция «Удалённые хосты и SSH» на странице Host: локальный телефон, список удалённых
 * ПК / Облако (HTTPS + SHA-256) и SSH-воркспейсов (`@deepseek-ai/dsh-ssh`), кнопка добавления.
 */
@Composable
internal fun RemoteHostsSection(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    onOpenHost: (String) -> Unit,
    onAddHost: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val localId = HostDescriptor.Local().id
    val localActive = ui.activeHostId == localId || ui.remotes.none { it.id == ui.activeHostId }
    val switchedMsg = stringResource(R.string.st_host_switched)

    GLabel(stringResource(R.string.st_remotes))
    Gl {
        row {
            StRow(
                stringResource(R.string.st_host_local_phone),
                icon = DshGlyphs.Phone,
                tile = Si.c3,
                sub = stringResource(R.string.st_host_local_phone_sub),
                value = if (localActive) stringResource(R.string.st_host_active) else null,
                valueColor = Dsh.colors.ok,
                onClick = if (localActive) null else ({
                    scope.launch {
                        val err = a.selectHost(localId)
                        toast.show(err ?: switchedMsg)
                    }
                }),
            )
        }
        ui.remotes.forEach { r ->
            val sub = r.subtitle.ifBlank {
                when (r.transport) {
                    RemoteHostTransport.SSH -> "SSH · ${r.sshHost}"
                    RemoteHostTransport.CLOUD -> "Cloud · ${r.fingerprint}"
                    RemoteHostTransport.GATEWAY_HTTPS -> "HTTPS · ${r.fingerprint}"
                }
            }
            row {
                val statusLabel = when {
                    r.authRequired -> stringResource(R.string.st_host_auth_req)
                    r.active -> stringResource(R.string.st_host_active)
                    r.online -> stringResource(R.string.st_online)
                    else -> stringResource(R.string.st_offline)
                }
                val statusColor = when {
                    r.authRequired -> Dsh.colors.danger
                    r.active || r.online -> Dsh.colors.ok
                    else -> Dsh.colors.t3
                }
                StRow(
                    r.name,
                    icon = hostTransportGlyph(r.transport),
                    tile = hostTransportTile(r.transport),
                    sub = sub,
                    value = statusLabel,
                    valueColor = statusColor,
                    chevron = true,
                    onClick = { onOpenHost(r.id) },
                )
            }
        }
        row {
            StRow(
                stringResource(R.string.st_pair),
                icon = DshGlyphs.Plus,
                tile = Si.c6,
                sub = stringResource(R.string.st_pair_sub),
                chevron = true,
                onClick = onAddHost,
            )
        }
    }
    SubNote(stringResource(R.string.st_host_pin_note))
    if (ui.remotes.any { it.active && it.authRequired }) {
        Text(
            stringResource(R.string.st_host_auth_banner),
            style = small(12.5.sp, 18.sp),
            color = Dsh.colors.danger,
            modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp),
        )
    }
}

/**
 * Страница добавления удалённого хоста (`StPage.HostAdd`):
 * - Вкладка 0: Удалённый ПК / Облако (HTTPS + обязательный SHA-256 TLS pin + токен в Keystore или QR-код JSON).
 * - Вкладка 1: SSH-воркспейс (`@deepseek-ai/dsh-ssh`).
 */
@Composable
internal fun HostAddPage(
    a: SettingsActions,
    toast: ToastState,
    onDone: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var tab by rememberSaveable { mutableIntStateOf(0) } // 0 = HTTPS/Cloud, 1 = SSH
    var isCloud by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var fingerprint by rememberSaveable { mutableStateOf("") }
    var qrPayload by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }

    // SSH fields
    var sshHost by rememberSaveable { mutableStateOf("") }
    var sshWorkspace by rememberSaveable { mutableStateOf("") }
    var sshHelperPath by rememberSaveable { mutableStateOf("") }
    var sshHelperHash by rememberSaveable { mutableStateOf("") }
    var sshExecutable by rememberSaveable { mutableStateOf(false) }
    var sshNodePath by rememberSaveable { mutableStateOf("/usr/bin/node") }

    var busy by remember { mutableStateOf(false) }
    var serverError by remember { mutableStateOf("") }

    val addedMsg = stringResource(R.string.st_host_added)
    val badUrlMsg = stringResource(R.string.st_host_bad_url)
    val badFpMsg = stringResource(R.string.st_host_bad_fp)
    val badTokenMsg = stringResource(R.string.st_host_bad_token)

    val gatewayError = remember(tab, url, fingerprint, token, qrPayload) {
        if (tab != 0 || qrPayload.isNotBlank()) return@remember ""
        val u = url.trim()
        if (u.isNotEmpty() && !HostTransportFactory.isValidGatewayUrl(u)) {
            return@remember badUrlMsg
        }
        val fp = fingerprint.trim()
        if (fp.isNotEmpty() && runCatching { TlsFingerprint.parse(fp) }.isFailure) {
            return@remember badFpMsg
        }
        val t = token.trim()
        if (t.isNotEmpty() && !isValidRemoteToken(t)) {
            return@remember badTokenMsg
        }
        ""
    }

    val sshRecordPreview = remember(name, sshHost, sshWorkspace, sshHelperPath, sshHelperHash, sshExecutable, sshNodePath) {
        RemoteHostRecord(
            id = "",
            name = name.trim(),
            transport = RemoteHostTransport.SSH,
            sshHost = sshHost.trim(),
            sshWorkspace = sshWorkspace.trim(),
            sshHelperPath = sshHelperPath.trim(),
            sshHelperHash = sshHelperHash.trim().lowercase(),
            sshLaunchKind = if (sshExecutable) "executable" else "node-script",
            sshNodePath = if (sshExecutable) "" else sshNodePath.trim(),
        )
    }
    val sshError = remember(tab, sshRecordPreview) {
        if (tab != 1) return@remember ""
        if (sshHost.isBlank() && sshWorkspace.isBlank() && sshHelperPath.isBlank() && sshHelperHash.isBlank()) return@remember ""
        SshWorkspaces.validate(sshRecordPreview).orEmpty()
    }

    val displayError = serverError.ifBlank { if (tab == 0) gatewayError else sshError }

    FsView {
        StChips(
            listOf(stringResource(R.string.st_host_tab_https), stringResource(R.string.st_host_tab_ssh)),
            tab,
            { focus.clearFocus(); keyboard?.hide(); tab = it; serverError = "" },
            Modifier.padding(bottom = 12.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (tab == 0) {
                StChips(
                    listOf(stringResource(R.string.st_host_kind_pc), stringResource(R.string.st_host_kind_cloud)),
                    if (isCloud) 1 else 0,
                    { isCloud = it == 1 },
                )
                ObField(
                    stringResource(R.string.st_host_qr_label),
                    qrPayload,
                    { qrPayload = it; serverError = "" },
                    """{"v":1,"name":"PC","url":"https://…","fp":"SHA256:…","pair":"…"}""",
                    mono = true,
                )
                SubNote(stringResource(R.string.st_host_qr_hint))
                if (qrPayload.isBlank()) {
                    ObField(stringResource(R.string.st_host_name), name, { name = it.take(40); serverError = "" }, "Workstation")
                    ObField(
                        stringResource(R.string.st_host_url),
                        url,
                        { url = it; serverError = "" },
                        "https://host.example.com",
                        mono = true,
                        keyboard = KeyboardType.Uri,
                    )
                    ObField(
                        stringResource(R.string.st_host_fp),
                        fingerprint,
                        { fingerprint = it; serverError = "" },
                        "SHA256:…",
                        mono = true,
                        icon = DshGlyphs.Shield,
                    )
                    ObField(
                        stringResource(R.string.st_host_token),
                        token,
                        { token = it; serverError = "" },
                        "tok_…",
                        mono = true,
                        icon = DshGlyphs.Key,
                        secret = !showToken,
                        keyboard = KeyboardType.Password,
                    ) {
                        val label = stringResource(if (showToken) R.string.st_mcp_hide else R.string.st_mcp_show)
                        Box(
                            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) { showToken = !showToken }
                                .semantics { contentDescription = label },
                            contentAlignment = Alignment.Center,
                        ) { Icon(DshGlyphs.Eye, null, tint = if (showToken) c.accent else c.t3, modifier = Modifier.size(18.dp)) }
                    }
                }
                Text(
                    displayError,
                    style = body(13.sp, 18.sp),
                    color = c.danger,
                    modifier = Modifier.padding(horizontal = 4.dp).heightIn(min = 18.dp).semantics { liveRegion = LiveRegionMode.Assertive },
                )
                val canSave = if (qrPayload.isNotBlank()) {
                    !busy
                } else {
                    gatewayError.isEmpty() && name.isNotBlank() && url.isNotBlank() && fingerprint.isNotBlank() && isValidRemoteToken(token) && !busy
                }
                KBtn(
                    stringResource(if (qrPayload.isNotBlank()) R.string.st_host_pair_go else R.string.st_host_add_go),
                    {
                        focus.clearFocus()
                        keyboard?.hide()
                        busy = true
                        serverError = ""
                        scope.launch {
                            val err = try {
                                if (qrPayload.isNotBlank()) {
                                    a.pairRemoteQr(qrPayload.trim(), if (isCloud) RemoteHostTransport.CLOUD else RemoteHostTransport.GATEWAY_HTTPS)
                                } else {
                                    a.addGatewayHost(
                                        name = name.trim(),
                                        baseUrl = url.trim(),
                                        tlsFingerprint = fingerprint.trim(),
                                        token = token.trim(),
                                        transport = if (isCloud) RemoteHostTransport.CLOUD else RemoteHostTransport.GATEWAY_HTTPS,
                                    )
                                }
                            } finally {
                                busy = false
                            }
                            if (err == null) {
                                token = ""
                                qrPayload = ""
                                onDone()
                                toast.show(addedMsg)
                            } else {
                                serverError = err
                            }
                        }
                    },
                    Modifier.fillMaxWidth(),
                    kind = BtnKind.Primary,
                    height = 52.dp,
                    radius = 16.dp,
                    fontSize = 16.sp,
                    enabled = canSave,
                    busy = busy,
                )
            } else {
                ObField(stringResource(R.string.st_host_name), name, { name = it.take(40); serverError = "" }, "Dev SSH")
                ObField(stringResource(R.string.st_ssh_host), sshHost, { sshHost = it; serverError = "" }, "user@devbox", mono = true)
                ObField(stringResource(R.string.st_ssh_workspace), sshWorkspace, { sshWorkspace = it; serverError = "" }, "/home/user/project", mono = true)
                ObField(stringResource(R.string.st_ssh_helper), sshHelperPath, { sshHelperPath = it; serverError = "" }, "/opt/dsh/ssh-helper.mjs", mono = true)
                ObField(stringResource(R.string.st_ssh_hash), sshHelperHash, { sshHelperHash = it; serverError = "" }, "64 hex SHA-256", mono = true, icon = DshGlyphs.Shield)
                StChips(
                    listOf("node-script", "executable"),
                    if (sshExecutable) 1 else 0,
                    { sshExecutable = it == 1 },
                )
                if (!sshExecutable) {
                    ObField(stringResource(R.string.st_ssh_node), sshNodePath, { sshNodePath = it; serverError = "" }, "/usr/bin/node", mono = true)
                }
                Text(
                    displayError,
                    style = body(13.sp, 18.sp),
                    color = c.danger,
                    modifier = Modifier.padding(horizontal = 4.dp).heightIn(min = 18.dp).semantics { liveRegion = LiveRegionMode.Assertive },
                )
                val canSaveSsh = name.isNotBlank() && SshWorkspaces.validate(sshRecordPreview) == null && !busy
                KBtn(
                    stringResource(R.string.st_host_add_go),
                    {
                        focus.clearFocus()
                        keyboard?.hide()
                        busy = true
                        serverError = ""
                        scope.launch {
                            val err = try {
                                a.addSshHost(sshRecordPreview)
                            } finally {
                                busy = false
                            }
                            if (err == null) {
                                onDone()
                                toast.show(addedMsg)
                            } else {
                                serverError = err
                            }
                        }
                    },
                    Modifier.fillMaxWidth(),
                    kind = BtnKind.Primary,
                    height = 52.dp,
                    radius = 16.dp,
                    fontSize = 16.sp,
                    enabled = canSaveSsh,
                    busy = busy,
                )
            }
        }
    }
}

/** Лист деталей удалённого хоста: транспорт, отпечаток, токен `••••1234`, переключение, замена токена, 2-tap удаление. */
@Composable
internal fun ColumnScope.HostDetailSheet(
    row: RemoteHostRow,
    a: SettingsActions,
    toast: ToastState,
    close: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var armed by remember(row.id) { mutableStateOf(false) }
    var busy by remember(row.id) { mutableStateOf(false) }
    var editingToken by remember(row.id) { mutableStateOf(row.authRequired) }
    var newToken by remember(row.id) { mutableStateOf("") }
    var showToken by remember(row.id) { mutableStateOf(false) }

    val switchedMsg = stringResource(R.string.st_host_switched)
    val removedMsg = stringResource(R.string.st_host_removed)
    val tokenSavedMsg = stringResource(R.string.st_host_token_updated)
    val tokenFailedMsg = stringResource(R.string.st_host_bad_token)

    SheetTitle(row.name)
    Column(
        Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.s2)
            .padding(horizontal = 14.dp, vertical = 2.dp),
    ) {
        KvRow(
            stringResource(R.string.st_host_transport),
            when (row.transport) {
                RemoteHostTransport.GATEWAY_HTTPS -> stringResource(R.string.st_host_kind_pc)
                RemoteHostTransport.CLOUD -> stringResource(R.string.st_host_kind_cloud)
                RemoteHostTransport.SSH -> "SSH (@deepseek-ai/dsh-ssh)"
            },
        )
        Line()
        if (row.transport == RemoteHostTransport.SSH) {
            KvRow(stringResource(R.string.st_ssh_host), row.sshHost)
            Line()
            KvRow(stringResource(R.string.st_ssh_workspace), row.sshWorkspace)
        } else {
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.st_host_fp), style = body(14.sp, 19.6.sp), color = c.t2)
                Text(row.fingerprint, style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp), color = c.t1)
            }
            Line()
            KvRow(
                stringResource(R.string.st_host_token),
                row.tokenLast4?.let { "••••$it" } ?: stringResource(R.string.st_host_auth_req),
                error = row.authRequired || row.tokenLast4 == null,
            )
        }
    }

    if (row.transport == RemoteHostTransport.SSH) {
        RemoteHostSshSection(row = row, a = a, toast = toast)
    }

    if (row.transport != RemoteHostTransport.SSH && editingToken) {
        val tokenValid = isValidRemoteToken(newToken)
        Column(Modifier.padding(bottom = 12.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ObField(
                stringResource(R.string.st_host_token_new),
                newToken,
                { newToken = it },
                "tok_…",
                mono = true,
                icon = DshGlyphs.Key,
                secret = !showToken,
                keyboard = KeyboardType.Password,
                verdict = if (newToken.isBlank()) null else tokenValid,
            ) {
                val label = stringResource(if (showToken) R.string.st_mcp_hide else R.string.st_mcp_show)
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { showToken = !showToken }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) { Icon(DshGlyphs.Eye, null, tint = if (showToken) c.accent else c.t3, modifier = Modifier.size(18.dp)) }
            }
            if (newToken.isNotBlank() && !tokenValid) {
                Text(tokenFailedMsg, style = small(12.5.sp, 17.sp), color = c.danger)
            }
            KBtn(
                stringResource(R.string.st_host_token_save),
                {
                    focus.clearFocus()
                    keyboard?.hide()
                    busy = true
                    scope.launch {
                        val ok = try {
                            a.replaceHostToken(row.id, newToken.trim())
                        } finally {
                            busy = false
                        }
                        if (ok) {
                            newToken = ""
                            editingToken = false
                            toast.show(tokenSavedMsg)
                        } else {
                            toast.show(tokenFailedMsg)
                        }
                    }
                },
                Modifier.fillMaxWidth(),
                kind = BtnKind.Primary,
                height = 48.dp,
                radius = 14.dp,
                fontSize = 15.sp,
                enabled = tokenValid && !busy,
                busy = busy,
            )
        }
    } else if (row.transport != RemoteHostTransport.SSH) {
        KBtn(
            stringResource(R.string.st_host_token_replace),
            { editingToken = true },
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            kind = BtnKind.Ghost,
            height = 46.dp,
            radius = 14.dp,
            fontSize = 14.sp,
            enabled = !busy,
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KBtn(
            stringResource(if (armed) R.string.st_mcp_delete_confirm else R.string.st_mcp_delete),
            {
                if (!armed) { armed = true; return@KBtn }
                busy = true
                scope.launch {
                    try {
                        a.removeHost(row.id)
                    } finally {
                        busy = false
                    }
                    close()
                    toast.show(removedMsg)
                }
            },
            Modifier.weight(1f),
            kind = BtnKind.Ghost,
            ink = c.danger,
            height = 52.dp,
            radius = 16.dp,
            fontSize = 16.sp,
            horizontal = 10.dp,
            enabled = !busy,
            busy = busy,
        )
        KBtn(
            stringResource(if (row.active) R.string.st_done else R.string.st_host_connect),
            {
                focus.clearFocus()
                keyboard?.hide()
                if (row.active) {
                    close()
                } else {
                    busy = true
                    scope.launch {
                        val err = try {
                            a.selectHost(row.id)
                        } finally {
                            busy = false
                        }
                        if (err == null) {
                            close()
                            toast.show(switchedMsg)
                        } else {
                            toast.show(err)
                        }
                    }
                }
            },
            Modifier.weight(1.35f),
            kind = BtnKind.Primary,
            height = 52.dp,
            radius = 16.dp,
            fontSize = 16.sp,
            enabled = !busy,
            busy = busy,
        )
    }
}
