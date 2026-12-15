package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshDialogButton
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.DshTag
import com.dsh.core.protocol.HostJobInfo
import kotlinx.coroutines.delay

private val LOCAL_DEV_URL_REGEX = Regex(
    """(?i)(?<![A-Za-z0-9._-])(?:https?://)?(?:localhost|127\.0\.0\.1|\[::1\]):(\d{2,5})(?:/[^\s'"<>()\[\]{}`]*)?""",
)

/**
 * Извлечь разрешённый локальный адрес dev-сервера (`localhost:*` / `127.0.0.1:*` / `[::1]:*`)
 * из текста/вывода процесса. Всегда прогоняется через [BrowserUrls.normalize] с [blockedPorts],
 * чтобы внутренние порты Host/Bridge/Proxy никогда не открывались во встроенном браузере.
 */
internal fun extractLocalDevUrl(
    vararg texts: String?,
    blockedPorts: Set<Int> = emptySet(),
): String? {
    for (raw in texts) {
        if (raw.isNullOrBlank()) continue
        for (match in LOCAL_DEV_URL_REGEX.findAll(raw)) {
            val candidate = match.value.trimEnd('.', ',', ';', ':', '!', '?')
            val normalized = BrowserUrls.normalize(candidate, blockedPorts) ?: continue
            val uri = runCatching { java.net.URI(normalized) }.getOrNull()
            return if (uri?.rawPath == "/" && uri.rawQuery == null && uri.rawFragment == null) {
                normalized.removeSuffix("/")
            } else {
                normalized
            }
        }
    }
    return null
}

/**
 * Лист процессов и фоновых задач сессии (`41-4`, `job/list`) в Дизайн-системе 2.0:
 * плоский список `DshFlatRows` / `DshRow2`, кнопка «Открыть» для `localhost:*`,
 * остановка идущих процессов и кнопка «Новая вкладка».
 */
@Composable
fun JobsPanel(
    jobs: List<HostJobInfo>,
    onKill: (HostJobInfo) -> Unit,
    onOpenOutput: (HostJobInfo) -> Unit,
    onOpenUrl: ((String) -> Unit)? = null,
    onOpenNewTerminalTab: (() -> Unit)? = null,
    blockedPorts: Set<Int> = emptySet(),
) {
    val c = Dsh.colors
    var pendingKillIds by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(jobs) {
        val activeIds = jobs.filter { it.status == "running" || it.status == "stopping" }.mapTo(HashSet()) { it.id }
        pendingKillIds = pendingKillIds.intersect(activeIds)
    }
    LaunchedEffect(pendingKillIds) {
        if (pendingKillIds.isNotEmpty()) {
            delay(4_000)
            pendingKillIds = emptySet()
        }
    }
    DshSheetTitle(stringResource(R.string.jobs_title))
    if (jobs.isEmpty()) {
        DshBox(padding = 16.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(DshGlyphs.Activity, contentDescription = null, tint = c.muted, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.jobs_empty), style = Dsh.type.body, color = c.soft)
            }
        }
    } else {
        val stopText = stringResource(R.string.jobs_kill)
        val openUrlText = stringResource(R.string.jobs_open_url)
        val outputText = stringResource(R.string.jobs_view_output)
        DshFlatRows {
            jobs.forEach { job ->
                row {
                    val running = job.status == "running" || job.status == "stopping"
                    val stopping = job.status == "stopping" || job.id in pendingKillIds
                    val jobTitle = job.label.ifBlank { job.id }
                    val devUrl = remember(job.label, job.detail, blockedPorts) {
                        extractLocalDevUrl(job.label, job.detail, blockedPorts = blockedPorts)
                    }
                    val devHost = devUrl?.removePrefix("http://")?.removePrefix("https://")?.removeSuffix("/")
                    val sub = buildString {
                        append(devHost ?: job.kind)
                        job.progress?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                        if (!running) job.detail?.takeIf { it.isNotBlank() && it != devUrl }?.let { append(" · $it") }
                    }.ifBlank { null }
                    DshRow2(
                        title = jobTitle,
                        subtitle = sub,
                        leading = {
                            if (running) {
                                DshSpinner(c.accent, 20.dp, 2.dp)
                            } else {
                                val (icon, tint) = when (job.status) {
                                    "completed" -> DshGlyphs.CircleCheck to c.ok
                                    "failed", "killed" -> DshGlyphs.CircleX to c.danger
                                    else -> DshGlyphs.Term to c.soft
                                }
                                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
                            }
                        },
                        trailing = {
                            when {
                                running && devUrl != null && onOpenUrl != null -> {
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = DshSpace.touch)
                                            .clickable(role = Role.Button) { onOpenUrl(devUrl) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        DshTag(text = openUrlText)
                                    }
                                    DshIconButton(
                                        icon = DshGlyphs.Stop,
                                        contentDescription = "$stopText: $jobTitle",
                                        tint = if (stopping) c.muted else c.danger,
                                        enabled = !stopping,
                                        onClick = {
                                            pendingKillIds = pendingKillIds + job.id
                                            onKill(job)
                                        },
                                    )
                                }
                                running -> {
                                    Row(
                                        modifier = Modifier
                                            .heightIn(min = DshSpace.touch)
                                            .clip(RoundedCornerShape(DshSpace.chipRadius))
                                            .semantics { contentDescription = "$stopText: $jobTitle" }
                                            .clickable(enabled = !stopping, role = Role.Button) {
                                                pendingKillIds = pendingKillIds + job.id
                                                onKill(job)
                                            }
                                            .padding(horizontal = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (stopping) DshSpinner(c.muted, 13.dp, 1.75.dp)
                                        Text(
                                            text = stopText,
                                            style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                                            color = if (stopping) c.muted else c.danger,
                                        )
                                    }
                                }
                                else -> {
                                    Text(outputText, style = Dsh.type.footnote, color = c.muted)
                                }
                            }
                        },
                        onClick = { onOpenOutput(job) },
                    )
                }
            }
        }
    }
    if (onOpenNewTerminalTab != null) {
        Spacer(Modifier.height(14.dp))
        DshButton(
            text = stringResource(R.string.tm_add),
            onClick = onOpenNewTerminalTab,
            kind = DshButtonKind.Ghost,
            icon = DshGlyphs.Plus,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Диалог вывода процесса (`59-3`, `job/follow`) в Дизайн-системе 2.0:
 * строка статуса/идентификатора, тёмный контейнер `#161925` с копированием и «Открыть ↗» для `localhost:*`.
 */
@Composable
fun JobOutputDialog(
    job: HostJobInfo,
    output: String,
    statusLine: String?,
    onDismiss: () -> Unit,
    onOpenUrl: ((String) -> Unit)? = null,
    blockedPorts: Set<Int> = emptySet(),
) {
    val c = Dsh.colors
    val clipboard = LocalClipboardManager.current
    val devUrl = remember(output, job.label, job.detail, blockedPorts) {
        extractLocalDevUrl(output, job.label, job.detail, blockedPorts = blockedPorts)
    }
    val (statusTextRes, statusColor) = when (job.status) {
        "running", "stopping" -> R.string.jobs_status_running to c.ok
        "failed", "killed" -> R.string.jobs_status_failed to c.danger
        else -> R.string.jobs_status_done to c.soft
    }
    DshDialog(
        onDismiss = onDismiss,
        title = job.label.ifBlank { job.id },
        closeLabel = stringResource(R.string.action_close),
        description = statusLine?.takeIf { it.isNotBlank() },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(statusTextRes),
                        style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                        color = statusColor,
                    )
                    Text(
                        text = "${job.kind} · ${job.id.take(10)}",
                        style = Dsh.type.code,
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (output.isBlank()) {
                    DshBox(padding = 14.dp) {
                        Text(stringResource(R.string.jobs_output_empty), style = Dsh.type.callout, color = c.muted)
                    }
                } else {
                    val scroll = rememberScrollState()
                    var autoFollow by remember(job.id) { mutableStateOf(true) }
                    LaunchedEffect(scroll.isScrollInProgress) {
                        if (!scroll.isScrollInProgress) {
                            autoFollow = scroll.maxValue == 0 || (scroll.maxValue - scroll.value) <= 64
                        }
                    }
                    LaunchedEffect(output, scroll.maxValue) {
                        if (autoFollow) scroll.scrollTo(scroll.maxValue)
                    }
                    val shape = RoundedCornerShape(DshSpace.buttonRadius)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(c.codeBlockBg)
                            .border(1.dp, c.line, shape)
                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.jobs_output_recent).uppercase(),
                                style = Dsh.type.sectionLabel,
                                color = c.codeMuted,
                            )
                            DshIconButton(
                                icon = DshGlyphs.Copy,
                                contentDescription = stringResource(R.string.tm_copy),
                                tint = c.codeMuted,
                                onClick = { clipboard.setText(AnnotatedString(output)) },
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp)
                                .verticalScroll(scroll)
                                .padding(end = 8.dp),
                        ) {
                            Text(
                                text = output,
                                style = androidx.compose.ui.text.TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 17.sp),
                                color = c.codeInk,
                            )
                        }
                    }
                }
            }
        },
        footer = {
            DshDialogButton(
                text = stringResource(R.string.action_close),
                primary = false,
                enabled = true,
                onClick = onDismiss,
            )
            if (onOpenUrl != null && devUrl != null) {
                DshDialogButton(
                    text = stringResource(R.string.jobs_open_url_arrow),
                    primary = true,
                    enabled = true,
                    onClick = {
                        onDismiss()
                        onOpenUrl(devUrl)
                    },
                )
            }
        },
    )
}
