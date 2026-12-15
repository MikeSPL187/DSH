package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCard
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshProgressBar
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshScreenTitle
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.DshFilterChip
import com.dsh.core.model.SessionInfo
import com.dsh.core.protocol.ForwardedWaterfall
import com.dsh.core.protocol.HostJobInfo
import com.dsh.core.protocol.optString
import java.util.Locale

internal enum class BackgroundTaskKind { AGENT_RUN, DEV_SERVER, SHELL_JOB, AUTOMATION }

internal data class BackgroundTaskItem(
    val id: String,
    val kind: BackgroundTaskKind,
    val title: String,
    val subtitle: String,
    val active: Boolean,
    val progressFraction: Float? = null,
    val elapsedText: String? = null,
    val devServerUrl: String? = null,
    val sessionId: String? = null,
    val hostJob: HostJobInfo? = null,
)

internal data class PendingTaskAction(
    val id: String,
    val title: String,
    val subtitle: String,
    val sessionId: String?,
)

private val PROGRESS_RATIO_REGEX = Regex("""(\d+)\s*(?:/|из|of)\s*(\d+)""", RegexOption.IGNORE_CASE)
private val PROGRESS_PERCENT_REGEX = Regex("""(\d{1,3})\s*%""")

/** Разобрать строку прогресса (`"12 из 18"`, `"12/18"`, `"67%"`) в долю `0f..1f` или `null`. */
internal fun parseProgressFraction(progress: String?): Float? {
    val text = progress?.trim().orEmpty()
    if (text.isEmpty()) return null
    PROGRESS_RATIO_REGEX.find(text)?.let { m ->
        val cur = m.groupValues[1].toIntOrNull() ?: return@let
        val total = m.groupValues[2].toIntOrNull() ?: return@let
        if (total > 0 && cur >= 0) return (cur.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }
    PROGRESS_PERCENT_REGEX.find(text)?.let { m ->
        val pct = m.groupValues[1].toIntOrNull() ?: return@let
        if (pct in 0..100) return pct / 100f
    }
    return null
}

/** Форматирование длительности задачи: `"02:18"` или `"1:04:12"`. */
internal fun formatTaskElapsed(startedAtMs: Long, finishedAtMs: Long?, nowMs: Long): String {
    if (startedAtMs <= 0L) return ""
    val end = finishedAtMs?.takeIf { it >= startedAtMs } ?: nowMs
    val sec = ((end - startedAtMs) / 1000L).coerceAtLeast(0L)
    val h = sec / 3600L
    val m = (sec % 3600L) / 60L
    val s = sec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

/** Собрать единый детерминированный список фоновых задач (`70-2`) из Host-процессов, активных сессий и автоматизаций. */
internal fun buildBackgroundTaskItems(
    hostJobs: List<HostJobInfo>,
    runningSessions: List<SessionInfo>,
    activeAutomations: List<Pair<String, String>>,
    workspaceLabel: String,
    blockedPorts: Set<Int> = emptySet(),
    nowMs: Long = System.currentTimeMillis(),
): List<BackgroundTaskItem> {
    val out = ArrayList<BackgroundTaskItem>(hostJobs.size + runningSessions.size + activeAutomations.size)
    runningSessions.forEach { s ->
        out += BackgroundTaskItem(
            id = "session:${s.sessionId}",
            kind = BackgroundTaskKind.AGENT_RUN,
            title = s.title.ifBlank { s.sessionId },
            subtitle = workspaceLabel.ifBlank { s.workspacePath.orEmpty() },
            active = true,
            elapsedText = formatTaskElapsed(s.updatedAt, null, nowMs).ifBlank { null },
            sessionId = s.sessionId,
        )
    }
    activeAutomations.forEach { (id, name) ->
        out += BackgroundTaskItem(
            id = "auto:$id",
            kind = BackgroundTaskKind.AUTOMATION,
            title = name,
            subtitle = workspaceLabel,
            active = true,
        )
    }
    hostJobs.forEach { job ->
        val running = job.status == "running" || job.status == "stopping"
        val devUrl = extractLocalDevUrl(job.label, job.detail, blockedPorts = blockedPorts)
        val kind = if (devUrl != null) BackgroundTaskKind.DEV_SERVER else BackgroundTaskKind.SHELL_JOB
        val subtitle = buildString {
            append(job.kind)
            job.progress?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
            if (!running) job.detail?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
        }
        out += BackgroundTaskItem(
            id = "job:${job.id}",
            kind = kind,
            title = job.label.ifBlank { job.id },
            subtitle = subtitle,
            active = running,
            progressFraction = parseProgressFraction(job.progress),
            elapsedText = formatTaskElapsed(job.startedAt, job.finishedAt, nowMs).ifBlank { null },
            devServerUrl = devUrl,
            hostJob = job,
        )
    }
    return out
}

internal fun buildPendingTaskActions(
    pendingApprovals: List<ForwardedWaterfall>,
    pendingQuestions: List<ForwardedWaterfall>,
    approvalSub: String,
    questionSub: String,
): List<PendingTaskAction> {
    val out = ArrayList<PendingTaskAction>(pendingApprovals.size + pendingQuestions.size)
    pendingApprovals.forEach { w ->
        val label = w.request.optString("toolName")
            ?: w.request.optString("title")
            ?: w.event
        out += PendingTaskAction(
            id = "approval:${w.eventId}",
            title = label,
            subtitle = approvalSub,
            sessionId = w.agentId,
        )
    }
    pendingQuestions.forEach { w ->
        val label = w.request.optString("question")
            ?: w.request.optString("title")
            ?: w.event
        out += PendingTaskAction(
            id = "question:${w.eventId}",
            title = label.take(80),
            subtitle = questionSub,
            sessionId = w.agentId,
        )
    }
    return out
}

/** Экран «Фоновые задачи» (`70-2`) в Дизайн-системе 2.0. */
@Composable
internal fun BackgroundTasksPane(
    items: List<BackgroundTaskItem>,
    pendingActions: List<PendingTaskAction>,
    onOpenSession: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenJobOutput: (HostJobInfo) -> Unit,
    onKillJob: (HostJobInfo) -> Unit,
    onOpenPendingAction: (PendingTaskAction) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    var filter by rememberSaveable { mutableIntStateOf(0) } // 0 = Active, 1 = Completed
    val activeItems = remember(items) { items.filter { it.active } }
    val completedItems = remember(items) { items.filter { !it.active } }
    val visibleItems = if (filter == 0) activeItems else completedItems

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.bg)
            .navigationBarsPadding()
            .padding(horizontal = DshSpace.screenMargin),
    ) {
        Spacer(Modifier.height(14.dp))
        DshScreenTitle(stringResource(R.string.bg_tasks_title))
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DshFilterChip(
                label = stringResource(R.string.bg_tasks_active),
                icon = DshGlyphs.Activity,
                count = activeItems.size,
                selected = filter == 0,
                onClick = { filter = 0 },
            )
            DshFilterChip(
                label = stringResource(R.string.bg_tasks_done),
                count = completedItems.size,
                selected = filter == 1,
                onClick = { filter = 1 },
            )
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (visibleItems.isEmpty()) {
                item(key = "empty-$filter") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                            Icon(DshGlyphs.Activity, contentDescription = null, modifier = Modifier.size(20.dp))
                        }
                        Text(
                            text = stringResource(if (filter == 0) R.string.bg_tasks_empty_active else R.string.bg_tasks_empty_done),
                            style = Dsh.type.body,
                            color = c.soft,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                items(visibleItems, key = { it.id }) { task ->
                    BackgroundTaskCard(
                        task = task,
                        onOpenSession = onOpenSession,
                        onOpenUrl = onOpenUrl,
                        onOpenJobOutput = onOpenJobOutput,
                        onKillJob = onKillJob,
                    )
                }
            }
            if (pendingActions.isNotEmpty()) {
                item(key = "pending-actions") {
                    Column(Modifier.fillMaxWidth()) {
                        DshSectionLabel(stringResource(R.string.bg_tasks_action_needed))
                        DshFlatRows(topRule = true, bottomRule = true) {
                            pendingActions.forEach { action ->
                                row {
                                    DshRow2(
                                        title = action.title,
                                        subtitle = action.subtitle,
                                        icon = DshGlyphs.Alert,
                                        iconTint = c.warn,
                                        chevron = true,
                                        onClick = { onOpenPendingAction(action) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        DshButton(
            text = stringResource(R.string.bg_tasks_notif_settings),
            onClick = onOpenNotificationSettings,
            kind = DshButtonKind.Ghost,
            icon = DshGlyphs.Bell,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp),
        )
    }
}

@Composable
private fun BackgroundTaskCard(
    task: BackgroundTaskItem,
    onOpenSession: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenJobOutput: (HostJobInfo) -> Unit,
    onKillJob: (HostJobInfo) -> Unit,
) {
    val c = Dsh.colors
    val icon = when (task.kind) {
        BackgroundTaskKind.AGENT_RUN -> DshGlyphs.Bot
        BackgroundTaskKind.DEV_SERVER -> DshGlyphs.Globe
        BackgroundTaskKind.SHELL_JOB -> DshGlyphs.Term
        BackgroundTaskKind.AUTOMATION -> DshGlyphs.Clock
    }
    DshCard(padding = 16.dp) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = task.title,
                    style = Dsh.type.itemTitle,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (task.subtitle.isNotBlank()) {
                    Text(
                        text = task.subtitle,
                        style = Dsh.type.footnote,
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        task.progressFraction?.let { fraction ->
            Spacer(Modifier.height(12.dp))
            DshProgressBar(progress = fraction)
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val leftMeta = task.devServerUrl?.removePrefix("http://")?.removePrefix("https://")?.removeSuffix("/")
                ?: task.elapsedText.orEmpty()
            Text(
                text = leftMeta,
                style = Dsh.type.code,
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (task.active && task.hostJob != null) {
                    val isStopping = task.hostJob.status.equals("stopping", ignoreCase = true)
                    DshIconButton(
                        icon = DshGlyphs.Stop,
                        contentDescription = "${stringResource(R.string.jobs_kill)}: ${task.title}",
                        tint = if (isStopping) c.muted else c.danger,
                        enabled = !isStopping,
                        onClick = { onKillJob(task.hostJob) },
                    )
                }
                val actionPair: Pair<String, () -> Unit>? = when (task.kind) {
                    BackgroundTaskKind.DEV_SERVER -> if (task.active && task.devServerUrl != null) {
                        stringResource(R.string.bg_tasks_open_arrow) to { onOpenUrl(task.devServerUrl) }
                    } else {
                        task.hostJob?.let { job ->
                            stringResource(R.string.bg_tasks_output_arrow) to { onOpenJobOutput(job) }
                        }
                    }
                    BackgroundTaskKind.AGENT_RUN -> task.sessionId?.let { sid ->
                        stringResource(R.string.bg_tasks_team_arrow) to { onOpenSession(sid) }
                    }
                    BackgroundTaskKind.SHELL_JOB -> task.hostJob?.let { job ->
                        stringResource(R.string.bg_tasks_output_arrow) to { onOpenJobOutput(job) }
                    }
                    BackgroundTaskKind.AUTOMATION -> task.sessionId?.let { sid ->
                        stringResource(R.string.bg_tasks_open_arrow) to { onOpenSession(sid) }
                    }
                }
                actionPair?.let { (label, onClick) ->
                    Box(
                        modifier = Modifier
                            .heightIn(min = DshSpace.touch)
                            .clickable(role = Role.Button, onClick = onClick),
                        contentAlignment = Alignment.Center,
                    ) {
                        DshTag(text = label)
                    }
                }
            }
        }
    }
}
