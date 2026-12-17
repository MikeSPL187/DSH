package com.dsh

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshCobaltPanel
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshProgressBar
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshTag
import com.dsh.core.model.AgentTeamSummary
import com.dsh.core.model.TeamTaskItem

/**
 * Нативный интерфейс плагина «Команда агентов» (`55-2`) в Дизайн-системе 2.0.
 */
internal object AgentTeamPluginUi {
    /** Profile bundle, при котором появляется действие команды. */
    const val BUNDLE = "@deepseek-ai/dsh-experimental-agent-team-profile"

    /** Действие команды в шапке сессии с Lucide-иконкой `DshGlyphs.Users`. */
    @Composable
    fun HeaderAction(memberCount: Int, running: Boolean, onClick: () -> Unit) {
        val c = Dsh.colors
        val title = stringResource(R.string.official_agent_team_title)
        Box(
            Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = title },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier.height(34.dp).clip(CircleShape).background(c.low).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(DshGlyphs.Users, null, tint = c.ink, modifier = Modifier.size(16.dp))
                Text(
                    if (memberCount > 1) stringResource(R.string.header_agents_count, memberCount) else title,
                    style = Dsh.type.footnote.copy(fontWeight = FontWeight.Medium),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 152.dp),
                )
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (running) c.accent else c.muted))
            }
        }
    }
}

/**
 * Команда агента листом DS 2.0 (`55-2`): кобальтовая hero-панель прогресса, участники и общие задачи.
 */
@Composable
internal fun AgentTeamMenuPanel(
    summary: AgentTeamSummary?,
    fallbackTasks: List<TeamTaskItem>,
    loading: Boolean,
    error: String?,
    currentSessionId: String?,
    onOpenMember: (String) -> Unit,
) {
    val c = Dsh.colors
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    DshSheetTitle(stringResource(R.string.team_title))
    if (error != null) {
        DshNote(text = error, kind = DshNoteKind.Danger, modifier = Modifier.padding(bottom = 10.dp))
    }
    when {
        summary == null && loading -> DshNote(text = stringResource(R.string.agent_team_loading), kind = DshNoteKind.Neutral)
        summary == null -> DshNote(text = stringResource(R.string.agent_team_unavailable), kind = DshNoteKind.Neutral)
        summary.failure != null -> DshNote(text = stringResource(R.string.agent_team_invalid, summary.failure ?: ""), kind = DshNoteKind.Danger)
        else -> {
            val tasks = if (summary.tasks.isNotEmpty()) {
                summary.tasks.map { task ->
                    TeamTaskItem(id = task.id, subject = task.subject, description = task.description, status = task.status, ownerName = task.ownerName) to task
                }
            } else {
                fallbackTasks.map { it to null }
            }
            if (tasks.isNotEmpty()) {
                val doneCount = tasks.count { it.first.status == "completed" }
                DshCobaltPanel(modifier = Modifier.padding(bottom = 14.dp)) {
                    Text(
                        text = stringResource(R.string.agent_team_tasks).uppercase(),
                        style = Dsh.type.sectionLabel,
                        color = Color.White.copy(alpha = 0.78f),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "$doneCount / ${tasks.size}",
                        style = Dsh.type.hero.copy(fontSize = 32.sp, lineHeight = 36.sp),
                        color = Color.White,
                    )
                    Text(
                        text = stringResource(R.string.agent_team_task_completed),
                        style = Dsh.type.footnote,
                        color = Color.White.copy(alpha = 0.82f),
                    )
                    Spacer(Modifier.height(6.dp))
                    DshProgressBar(
                        progress = doneCount.toFloat() / tasks.size.coerceAtLeast(1),
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.24f),
                    )
                }
            }

            val members = summary.members
            if (members.isNotEmpty()) {
                val currentTag = stringResource(R.string.agent_team_current_session)
                val memberEntries = members.map { member ->
                    val (phase, tone) = when (member.phase) {
                        "provisioning" -> stringResource(R.string.agent_team_phase_provisioning) to c.accent
                        "failed" -> stringResource(R.string.agent_team_phase_failed) to c.danger
                        "active" -> stringResource(R.string.agent_team_phase_active) to c.accent
                        else -> stringResource(R.string.agent_team_phase_idle) to c.muted
                    }
                    Triple(member, phase, tone)
                }
                DshSectionLabel(
                    text = stringResource(R.string.agent_team_members),
                    trailing = if (members.size > 1) members.size.toString() else null,
                    modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
                )
                DshFlatRows(topRule = true, bottomRule = true) {
                    memberEntries.forEach { (member, phase, tone) ->
                        row {
                            val sub = listOfNotNull(phase, member.error?.takeIf { it.isNotBlank() }).joinToString(" · ")
                            DshRow2(
                                title = member.name,
                                subtitle = sub,
                                leading = {
                                    DshCircleBadge(size = 34.dp, bg = c.blueSoft, ink = c.accent) {
                                        Text(
                                            member.name.take(1).uppercase(),
                                            style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                                        )
                                    }
                                },
                                trailing = {
                                    if (member.id == currentSessionId) {
                                        DshTag(currentTag)
                                    } else {
                                        Box(Modifier.size(8.dp).clip(CircleShape).background(tone))
                                    }
                                },
                                chevron = true,
                                onClick = if (member.phase != "provisioning") ({ onOpenMember(member.id) }) else null,
                            )
                        }
                    }
                }
            }

            if (tasks.isEmpty()) {
                DshNote(
                    text = stringResource(R.string.agent_team_no_tasks),
                    kind = DshNoteKind.Neutral,
                    modifier = Modifier.padding(top = 14.dp),
                )
            } else {
                var showAllTasks by remember { mutableStateOf(false) }
                val visibleTasks = if (showAllTasks) tasks else tasks.take(12)
                val unassignedLabel = stringResource(R.string.agent_team_owner_unassigned)
                val blockedLabel = stringResource(R.string.agent_team_blocked)
                val readyLabel = stringResource(R.string.agent_team_ready)
                val depsLabel = stringResource(R.string.agent_team_dependencies)
                val scopesLabel = stringResource(R.string.agent_team_write_scopes)
                val statusInProgress = stringResource(R.string.agent_team_task_in_progress)
                val statusCompleted = stringResource(R.string.agent_team_task_completed)
                val statusPending = stringResource(R.string.agent_team_task_pending)
                val moreTasksText = if (!showAllTasks && tasks.size > 12) {
                    val remaining = tasks.size - 12
                    pluralStringResource(R.plurals.plr_agent_team_more_tasks, remaining, remaining)
                } else null

                DshSectionLabel(
                    text = stringResource(R.string.agent_team_tasks),
                    trailing = if (tasks.size > 1) tasks.size.toString() else null,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                )
                DshFlatRows(topRule = true, bottomRule = true) {
                    visibleTasks.forEach { (task, full) ->
                        row {
                            val open = expanded[task.id] == true
                            val (status, bgTone, fgTone) = when (task.status) {
                                "in_progress" -> Triple(statusInProgress, c.blueSoft, c.accent)
                                "completed" -> Triple(statusCompleted, c.greenSoft, c.ok)
                                else -> Triple(statusPending, c.low, c.muted)
                            }
                            val owner = task.ownerName ?: unassignedLabel
                            val summaryMeta = buildString {
                                append(owner)
                                if (task.status == "pending") append(" · ").append(if (full?.ready == false) blockedLabel else readyLabel)
                            }
                            Column(
                                Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded[task.id] = !open }
                                    .padding(vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(task.subject, style = Dsh.type.rowTitle, color = c.ink, maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                                if (task.description.isNotBlank()) {
                                    Text(
                                        task.description,
                                        style = Dsh.type.footnote,
                                        color = c.soft,
                                        maxLines = if (open) Int.MAX_VALUE else 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Row(
                                    Modifier.padding(top = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    DshTag(text = status, bg = bgTone, ink = fgTone)
                                    Text(summaryMeta, style = Dsh.type.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                }
                                if (open) {
                                    val extraMeta = buildList {
                                        full?.blockedBy?.takeIf { it.isNotEmpty() }?.let { add("$depsLabel: ${it.joinToString(", ")}") }
                                        full?.writeScopes?.takeIf { it.isNotEmpty() }?.let { add("$scopesLabel: ${it.joinToString(", ")}") }
                                    }.joinToString(" · ")
                                    if (extraMeta.isNotEmpty()) {
                                        Text(extraMeta, style = Dsh.type.caption, color = c.muted, modifier = Modifier.padding(top = 2.dp))
                                    }
                                    full?.writeScopeWarnings?.forEach { warning ->
                                        Text(warning, style = Dsh.type.caption, color = c.warn, modifier = Modifier.padding(top = 2.dp))
                                    }
                                }
                            }
                        }
                    }
                    if (moreTasksText != null) {
                        row {
                            Box(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { showAllTasks = true }
                                    .padding(vertical = 12.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(moreTasksText, style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium), color = c.accent)
                            }
                        }
                    }
                }
            }
        }
    }
}
