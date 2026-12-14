package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.ProtectedTextField
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import com.dsh.runtime.host.SshPortForwarder
import kotlinx.coroutines.launch

/**
 * Секции управления клиентским `Ed25519` SSH-ключом (`ApiKeyVault`) и локальным пробросом портов
 * (`-L 127.0.0.1:<local>:127.0.0.1:<remote>`) внутри [HostDetailSheet] для SSH-воркспейсов.
 */
@Composable
internal fun ColumnScope.RemoteHostSshSection(
    row: RemoteHostRow,
    a: SettingsActions,
    toast: ToastState,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val resources = LocalContext.current.resources

    var localKeyOverride by remember(row.id, row.sshKey) { mutableStateOf(row.sshKey) }
    var showImport by remember(row.id) { mutableStateOf(false) }
    var importPem by remember(row.id) { mutableStateOf("") }
    var keyBusy by remember(row.id) { mutableStateOf(false) }
    var armedDeleteKey by remember(row.id, localKeyOverride) { mutableStateOf(false) }

    var knownHostLine by remember(row.id) { mutableStateOf("") }
    var knownHostBusy by remember(row.id) { mutableStateOf(false) }

    var localPortText by remember(row.id) { mutableStateOf("8080") }
    var remotePortText by remember(row.id) { mutableStateOf("3000") }
    var forwardBusy by remember(row.id) { mutableStateOf(false) }
    var stoppingId by remember(row.id) { mutableStateOf<String?>(null) }
    var extraTunnels by remember(row.id, row.sshTunnels) { mutableStateOf<List<SshTunnelUi>>(emptyList()) }
    var removedTunnelIds by remember(row.id, row.sshTunnels) { mutableStateOf<Set<String>>(emptySet()) }

    val generatedToast = stringResource(R.string.w6_st_ssh_key_generated_toast)
    val importedToast = stringResource(R.string.w6_st_ssh_key_imported_toast)
    val deletedToast = stringResource(R.string.w6_st_ssh_key_deleted_toast)
    val deleteFailedToast = stringResource(R.string.w6_st_ssh_key_delete_failed)
    val genFailedToast = stringResource(R.string.w6_st_ssh_key_gen_failed)
    val importFailedToast = stringResource(R.string.w6_st_ssh_key_import_failed)
    val pubCopiedToast = stringResource(R.string.w6_st_ssh_pub_copied)
    val knownHostSavedToast = stringResource(R.string.w6_st_ssh_known_hosts_saved)
    val knownHostBadToast = stringResource(R.string.w6_st_ssh_known_hosts_bad)
    val fwdStoppedToast = stringResource(R.string.w6_st_ssh_fwd_stopped)
    val fwdFailedToast = stringResource(R.string.w6_st_ssh_fwd_failed)
    val needRootfsToast = stringResource(R.string.w6_st_lsp_need_rootfs)

    // 1. Ed25519 SSH Key Card (закрытый ключ НИКОГДА не показывается и не копируется наружу)
    Column(
        Modifier
            .padding(bottom = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.s2)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(DshGlyphs.Key, null, tint = if (localKeyOverride != null) c.ok else c.t2, modifier = Modifier.size(18.dp))
            Text(
                stringResource(R.string.w6_st_ssh_key_title),
                style = body(14.sp, 18.sp, FontWeight.SemiBold),
                color = c.t1,
            )
        }

        val activeKey = localKeyOverride
        if (activeKey != null) {
            Text(
                text = activeKey.fingerprintSha256,
                style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
                color = c.ok,
            )
            Text(
                text = activeKey.publicKey,
                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp, lineHeight = 16.sp),
                color = c.t2,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            val copyLabel = stringResource(R.string.w6_st_ssh_key_copy_pub)
            val delLabel = stringResource(if (armedDeleteKey) R.string.w6_st_ssh_key_delete_confirm else R.string.w6_st_ssh_key_delete)
            AdaptiveButtonPair(
                firstLabel = copyLabel,
                secondLabel = delLabel,
                firstWeight = 1.3f,
                secondWeight = 0.95f,
                fontSize = 13.5.sp,
                horizontalPadding = 10.dp,
                first = { mod ->
                    KBtn(
                        copyLabel,
                        {
                            clipboard.setText(AnnotatedString(activeKey.publicKey))
                            toast.show(pubCopiedToast)
                        },
                        mod,
                        kind = BtnKind.Primary,
                        height = 42.dp,
                        radius = 12.dp,
                        fontSize = 13.5.sp,
                        horizontal = 10.dp,
                        enabled = !keyBusy,
                    )
                },
                second = { mod ->
                    KBtn(
                        delLabel,
                        {
                            if (!armedDeleteKey) {
                                armedDeleteKey = true
                                return@KBtn
                            }
                            keyBusy = true
                            scope.launch {
                                val ok = try {
                                    a.sshDeleteKey(row.id)
                                } finally {
                                    keyBusy = false
                                }
                                armedDeleteKey = false
                                if (ok) {
                                    localKeyOverride = null
                                    toast.show(deletedToast)
                                } else {
                                    toast.show(deleteFailedToast)
                                }
                            }
                        },
                        mod,
                        kind = BtnKind.Ghost,
                        ink = c.danger,
                        height = 42.dp,
                        radius = 12.dp,
                        fontSize = 13.5.sp,
                        horizontal = 10.dp,
                        enabled = !keyBusy,
                        busy = keyBusy,
                    )
                },
            )
        } else {
            Text(stringResource(R.string.w6_st_ssh_key_none), style = small(12.5.sp, 17.sp), color = c.t3)
            val genLabel = stringResource(R.string.w6_st_ssh_key_generate)
            val impLabel = stringResource(R.string.w6_st_ssh_key_import)
            AdaptiveButtonPair(
                firstLabel = genLabel,
                secondLabel = impLabel,
                firstWeight = 1.2f,
                secondWeight = 1f,
                fontSize = 13.5.sp,
                horizontalPadding = 10.dp,
                first = { mod ->
                    KBtn(
                        genLabel,
                        {
                            keyBusy = true
                            scope.launch {
                                val res = try {
                                    a.sshGenerateKey(row.id, row.name)
                                } finally {
                                    keyBusy = false
                                }
                                res.fold(
                                    onSuccess = { meta ->
                                        localKeyOverride = meta
                                        showImport = false
                                        importPem = ""
                                        toast.show(generatedToast)
                                    },
                                    onFailure = { err ->
                                        val msg = err.message.orEmpty()
                                        val display = if (msg.contains("requires Linux rootfs", ignoreCase = true)) {
                                            needRootfsToast
                                        } else {
                                            msg.ifBlank { genFailedToast }
                                        }
                                        toast.show(display)
                                    },
                                )
                            }
                        },
                        mod,
                        kind = BtnKind.Primary,
                        height = 42.dp,
                        radius = 12.dp,
                        fontSize = 13.5.sp,
                        horizontal = 10.dp,
                        enabled = !keyBusy,
                        busy = keyBusy,
                    )
                },
                second = { mod ->
                    KBtn(
                        impLabel,
                        { showImport = !showImport; importPem = "" },
                        mod,
                        kind = BtnKind.Ghost,
                        height = 42.dp,
                        radius = 12.dp,
                        fontSize = 13.5.sp,
                        horizontal = 10.dp,
                        enabled = !keyBusy,
                    )
                },
            )
        }

        if (showImport) {
            val importLabel = stringResource(R.string.w6_st_ssh_key_import_label)
            Text(importLabel, style = small(12.sp, 16.sp), color = c.t2)
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp, max = 96.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.s1)
                    .border(1.dp, c.line, RoundedCornerShape(14.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (importPem.isEmpty()) {
                    Text(
                        "-----BEGIN OPENSSH PRIVATE KEY-----",
                        style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.5.sp, color = c.t3),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ProtectedTextField(
                    value = importPem,
                    onValueChange = { importPem = it },
                    secret = true,
                    revealed = false,
                    label = importLabel,
                    singleLine = false,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, color = c.t1),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val pasteLabel = stringResource(R.string.st_key_paste)
            val saveImportLabel = stringResource(R.string.w6_st_ssh_key_import_save)
            AdaptiveButtonPair(
                firstLabel = pasteLabel,
                secondLabel = saveImportLabel,
                firstWeight = 0.85f,
                secondWeight = 1.3f,
                fontSize = 13.5.sp,
                horizontalPadding = 10.dp,
                first = { mod ->
                    KBtn(
                        pasteLabel,
                        {
                            clipboard.getText()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { pasted ->
                                importPem = pasted
                                clipboard.setText(AnnotatedString(""))
                            }
                        },
                        mod,
                        kind = BtnKind.Ghost,
                        height = 40.dp,
                        radius = 12.dp,
                        fontSize = 13.5.sp,
                        horizontal = 10.dp,
                        enabled = !keyBusy,
                    )
                },
                second = { mod ->
                    KBtn(
                        saveImportLabel,
                        {
                            val candidate = importPem.trim()
                            if (candidate.isEmpty()) return@KBtn
                            keyBusy = true
                            scope.launch {
                                val res = try {
                                    a.sshImportKey(row.id, candidate)
                                } finally {
                                    keyBusy = false
                                }
                                res.fold(
                                    onSuccess = { meta ->
                                        importPem = ""
                                        showImport = false
                                        localKeyOverride = meta
                                        toast.show(importedToast)
                                    },
                                    onFailure = { err ->
                                        toast.show(err.message?.takeIf { it.isNotBlank() } ?: importFailedToast)
                                    },
                                )
                            }
                        },
                        mod,
                        kind = BtnKind.Primary,
                        height = 40.dp,
                        radius = 12.dp,
                        fontSize = 13.5.sp,
                        horizontal = 10.dp,
                        enabled = importPem.isNotBlank() && !keyBusy,
                        busy = keyBusy,
                    )
                },
            )
        }

        Line()
        ObField(
            stringResource(R.string.w6_st_ssh_known_hosts_label),
            knownHostLine,
            { knownHostLine = it },
            "${row.sshHost.substringAfter('@').ifBlank { "devbox" }} ssh-ed25519 AAAA…",
            mono = true,
        )
        KBtn(
            stringResource(R.string.w6_st_ssh_known_hosts_add),
            {
                val line = knownHostLine.trim()
                if (line.isEmpty()) return@KBtn
                knownHostBusy = true
                scope.launch {
                    val ok = try {
                        a.sshAddKnownHost(line)
                    } finally {
                        knownHostBusy = false
                    }
                    if (ok) {
                        knownHostLine = ""
                        toast.show(knownHostSavedToast)
                    } else {
                        toast.show(knownHostBadToast)
                    }
                }
            },
            Modifier.fillMaxWidth(),
            kind = BtnKind.Ghost,
            height = 40.dp,
            radius = 12.dp,
            fontSize = 13.5.sp,
            enabled = knownHostLine.isNotBlank() && !knownHostBusy,
            busy = knownHostBusy,
        )
    }

    // 2. Local SSH Port Forwarding Card (-L 127.0.0.1:<localPort>:127.0.0.1:<remotePort>)
    val localPort = localPortText.toIntOrNull()
    val remotePort = remotePortText.toIntOrNull()
    val portsValid = localPort != null && remotePort != null &&
        localPort in SshPortForwarder.MIN_UNPRIVILEGED_PORT..SshPortForwarder.MAX_PORT &&
        remotePort in SshPortForwarder.MIN_UNPRIVILEGED_PORT..SshPortForwarder.MAX_PORT
    val mergedTunnels = remember(row.sshTunnels, extraTunnels, removedTunnelIds) {
        (row.sshTunnels + extraTunnels)
            .distinctBy { it.id }
            .filterNot { it.id in removedTunnelIds }
    }

    Column(
        Modifier
            .padding(bottom = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.s2)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(DshGlyphs.Globe, null, tint = c.accent, modifier = Modifier.size(18.dp))
            Text(
                stringResource(R.string.w6_st_ssh_fwd_title),
                style = body(14.sp, 18.sp, FontWeight.SemiBold),
                color = c.t1,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1f)) {
                ObField(
                    stringResource(R.string.w6_st_ssh_fwd_local),
                    localPortText,
                    { localPortText = it.filter(Char::isDigit).take(5) },
                    "8080",
                    mono = true,
                    keyboard = KeyboardType.Number,
                )
            }
            Box(Modifier.weight(1f)) {
                ObField(
                    stringResource(R.string.w6_st_ssh_fwd_remote),
                    remotePortText,
                    { remotePortText = it.filter(Char::isDigit).take(5) },
                    "3000",
                    mono = true,
                    keyboard = KeyboardType.Number,
                )
            }
        }
        if ((localPortText.isNotEmpty() || remotePortText.isNotEmpty()) && !portsValid) {
            Text(stringResource(R.string.w6_st_ssh_fwd_port_hint), style = small(12.sp, 16.sp), color = c.warn)
        }
        KBtn(
            stringResource(R.string.w6_st_ssh_fwd_start),
            {
                val lp = localPort ?: return@KBtn
                val rp = remotePort ?: return@KBtn
                forwardBusy = true
                scope.launch {
                    val res = try {
                        a.sshStartForward(row.id, lp, rp)
                    } finally {
                        forwardBusy = false
                    }
                    res.fold(
                        onSuccess = { tunnel ->
                            extraTunnels = extraTunnels + tunnel
                            toast.show(resources.getString(R.string.w6_st_ssh_fwd_started, tunnel.localPort, tunnel.remotePort))
                        },
                        onFailure = { err ->
                            toast.show(err.message?.takeIf { it.isNotBlank() } ?: fwdFailedToast)
                        },
                    )
                }
            },
            Modifier.fillMaxWidth(),
            kind = BtnKind.Primary,
            height = 44.dp,
            radius = 12.dp,
            fontSize = 14.sp,
            enabled = portsValid && !forwardBusy,
            busy = forwardBusy,
        )

        mergedTunnels.forEach { tunnel ->
            Line()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "127.0.0.1:${tunnel.localPort} → ${row.sshHost}:${tunnel.remotePort}",
                    style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 12.5.sp, lineHeight = 17.sp),
                    color = c.t1,
                )
                val openBrowserLabel = stringResource(R.string.w6_st_ssh_fwd_open_browser)
                val stopFwdLabel = stringResource(R.string.w6_st_ssh_fwd_stop)
                AdaptiveButtonPair(
                    firstLabel = openBrowserLabel,
                    secondLabel = stopFwdLabel,
                    firstWeight = 1.4f,
                    secondWeight = 0.8f,
                    fontSize = 13.sp,
                    horizontalPadding = 10.dp,
                    first = { mod ->
                        KBtn(
                            openBrowserLabel,
                            { a.openLocalPortInBrowser(tunnel.localPort) },
                            mod,
                            kind = BtnKind.Primary,
                            height = 40.dp,
                            radius = 12.dp,
                            fontSize = 13.sp,
                            horizontal = 10.dp,
                        )
                    },
                    second = { mod ->
                        KBtn(
                            stopFwdLabel,
                            {
                                stoppingId = tunnel.id
                                scope.launch {
                                    val ok = try {
                                        a.sshStopForward(tunnel.id)
                                    } finally {
                                        stoppingId = null
                                    }
                                    if (ok) {
                                        removedTunnelIds = removedTunnelIds + tunnel.id
                                        toast.show(fwdStoppedToast)
                                    }
                                }
                            },
                            mod,
                            kind = BtnKind.Ghost,
                            ink = c.danger,
                            height = 40.dp,
                            radius = 12.dp,
                            fontSize = 13.sp,
                            horizontal = 10.dp,
                            enabled = stoppingId != tunnel.id,
                            busy = stoppingId == tunnel.id,
                        )
                    },
                )
            }
        }
    }
}
