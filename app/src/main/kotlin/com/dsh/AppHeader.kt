package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp


/** Шапка вложенной страницы: та же, что у экранов дизайн-системы. */
@Composable
fun PageBackBar(
    title: String,
    onBack: () -> Unit,
) {
    com.dsh.core.designsystem.DshTopBar(
        title = title,
        onBack = onBack,
        backDescription = stringResource(R.string.action_back),
        modifier = Modifier.background(com.dsh.core.designsystem.Dsh.colors.bg),
    )
}

/** Заголовок вложенной страницы; совпадает с пунктом меню. */
@Composable
internal fun pageTitleOf(page: ActivePage): String = when (page) {
    ActivePage.PLUGINS -> stringResource(R.string.page_plugins)
    ActivePage.AUTOMATION -> stringResource(R.string.page_automation)
    ActivePage.FILES -> stringResource(R.string.page_files)
    ActivePage.TERMINAL -> stringResource(R.string.tm_title)
    ActivePage.SETTINGS -> stringResource(R.string.page_settings)
    ActivePage.MORE -> stringResource(R.string.nav_more)
    ActivePage.CONTINUE_WORK -> stringResource(com.dsh.feature.sessions.R.string.dw2_continue_work)
    ActivePage.REVIEW_RESULT -> stringResource(com.dsh.feature.sessions.R.string.dw2_review_bar)
    ActivePage.CHAT -> "DSH"
}


/** Плашка «Доступно обновление Linux» над чатом (`.note` 2.0): версия «было → станет», «Обновить» и «Скрыть». */
@Composable
internal fun RootfsUpdateBanner(
    installed: String,
    available: String,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = com.dsh.core.designsystem.Dsh.colors
    val versionLine = when {
        installed.isNotBlank() && available.isNotBlank() -> "$installed → $available"
        available.isNotBlank() -> available
        installed.isNotBlank() -> installed
        else -> ""
    }
    Box(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .padding(horizontal = com.dsh.core.designsystem.DshSpace.composerMargin, vertical = 6.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(com.dsh.core.designsystem.DshSpace.noteRadius))
                .background(c.blueSoft)
                .clickable(role = Role.Button, onClick = onUpdate)
                .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(com.dsh.core.designsystem.DshGlyphs.Box, null, tint = c.accent, modifier = Modifier.size(19.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.runtime_update_available),
                    style = com.dsh.core.designsystem.Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (versionLine.isNotEmpty()) {
                    Text(
                        versionLine,
                        style = com.dsh.core.designsystem.Dsh.type.footnote,
                        color = c.soft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                stringResource(R.string.action_update),
                style = com.dsh.core.designsystem.Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                color = c.accent,
                maxLines = 1,
                softWrap = false,
            )
            com.dsh.core.designsystem.DshIconButton(
                icon = com.dsh.core.designsystem.DshGlyphs.X,
                contentDescription = stringResource(R.string.dismiss_reminder),
                tint = c.soft,
                onClick = onDismiss,
            )
        }
    }
}
@Composable
fun ModernTopAppBar(
    title: String,
    /** Папка проекта под названием (`.title span`). */
    workspace: String? = null,
    /** Host на связи — зелёная точка у папки. */
    live: Boolean = true,
    /** Лента прокручена — «стекло» и линия под шапкой. */
    scrolled: Boolean = false,
    onNew: () -> Unit = {},
    teamTasks: List<com.dsh.core.model.TeamTaskItem> = emptyList(),
    /** Фоновые процессы сессии (job/list); если есть — кнопка задач. */
    hostJobs: List<com.dsh.core.protocol.HostJobInfo> = emptyList(),
    onKillJob: (com.dsh.core.protocol.HostJobInfo) -> Unit = {},
    onOpenJobOutput: (com.dsh.core.protocol.HostJobInfo) -> Unit = {},
    onOpenJobUrl: ((String) -> Unit)? = null,
    onOpenNewTerminalTab: (() -> Unit)? = null,
    blockedPorts: Set<Int> = emptySet(),
    /** Команда текущей сессии (данные действия команды в шапке). */
    agentTeam: com.dsh.core.model.AgentTeamSummary? = null,
    /** Команда читается впервые (панель показывает «Загрузка команды…»). */
    agentTeamLoading: Boolean = false,
    /** Включён ли плагин «Команда агентов»; только тогда есть действие команды. */
    teamEnabled: Boolean = false,
    currentSessionId: String? = null,
    onOpenMember: (String) -> Unit = {},
    /** Включён ли плагин «Инструменты разработчика»; только тогда есть диагностика сессии. */
    inspectorEnabled: Boolean = false,
    onOpenInspector: () -> Unit = {},
    /** Панели нативных плагинов; null — ни один плагин их не добавил. */
    onToggleRightPane: (() -> Unit)? = null,
    /** Поиск по сообщениям открытого чата (верхний бар обычного чата). */
    onSearchChat: (() -> Unit)? = null,
    searchActive: Boolean = false,
    /** Оглавление (вопросы) открытого чата (верхний бар обычного чата). */
    onOutlineChat: (() -> Unit)? = null,
    /** Компактная кнопка переключения Инкогнито в шапке. */
    onToggleIncognito: (() -> Unit)? = null,
    incognitoActive: Boolean = false,
    /** Заполненность контекста сессии; null — неизвестна или не сессия. */
    context: com.dsh.feature.chat.ChatContextChip? = null,
    /** Дополнительный слот нативного плагина в шапке (внутри RowScope перед «Новой сессией»). */
    trailingSlot: (@Composable RowScope.() -> Unit)? = null,
    onMenuClick: () -> Unit
) {
    val c = com.dsh.core.designsystem.Dsh.colors
    var teamPanelOpen by remember { mutableStateOf(false) }
    var jobsPanelOpen by remember { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    val teamMemberCount = agentTeam?.members?.size ?: 0
    val teamRunning = agentTeam?.members?.any { it.phase == "active" || it.phase == "provisioning" } == true
    val hasCodingOverflow = onToggleRightPane != null || inspectorEnabled || teamEnabled
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 420.dp
        com.dsh.feature.chat.ChatTopBar(
            title = title,
            workspace = workspace,
            live = live,
            scrolled = scrolled,
            onMenu = onMenuClick,
            onNew = onNew,
            context = context,
        ) {
            // Дополнительные действия сессии — те же круглые кнопки шапки.
            if (onToggleIncognito != null) {
                com.dsh.feature.chat.ChatIconBtn(
                    com.dsh.core.designsystem.DshGlyphs.Lock,
                    stringResource(com.dsh.feature.chat.R.string.w6_mode_incognito),
                    tint = if (incognitoActive) c.accent else c.t1,
                    onClick = onToggleIncognito,
                )
            }
            if (onSearchChat != null) {
                com.dsh.feature.chat.ChatIconBtn(
                    com.dsh.core.designsystem.DshGlyphs.Search,
                    stringResource(com.dsh.feature.chat.R.string.w6_cmd_search_chat),
                    tint = if (searchActive) c.accent else c.t1,
                    onClick = onSearchChat,
                )
            }
            if (onOutlineChat != null) {
                com.dsh.feature.chat.ChatIconBtn(
                    com.dsh.core.designsystem.DshGlyphs.Tasks,
                    stringResource(com.dsh.feature.chat.R.string.w6_cmd_outline),
                    onClick = onOutlineChat,
                )
            }
            if (!narrow) {
                if (onToggleRightPane != null) {
                    com.dsh.feature.chat.ChatIconBtn(
                        com.dsh.core.designsystem.DshGlyphs.Puzzle, stringResource(R.string.plugin_panes_title),
                        onClick = onToggleRightPane,
                    )
                }
                if (inspectorEnabled) {
                    com.dsh.feature.chat.ChatIconBtn(com.dsh.core.designsystem.DshGlyphs.Bug, stringResource(R.string.session_diagnostics), onClick = onOpenInspector)
                }
                if (teamEnabled) {
                    AgentTeamPluginUi.HeaderAction(
                        memberCount = teamMemberCount,
                        running = teamRunning,
                        onClick = { teamPanelOpen = !teamPanelOpen },
                    )
                }
            }
            // Фоновые задачи сессии (job/list): компактный индикатор со счётчиком и полным описанием для TalkBack.
            if (hostJobs.isNotEmpty()) {
                val liveCount = hostJobs.count { it.status == "running" || it.status == "stopping" }
                val label = if (liveCount > 0) {
                    pluralStringResource(R.plurals.header_jobs_running, liveCount, liveCount)
                } else {
                    pluralStringResource(R.plurals.header_jobs_idle, hostJobs.size, hostJobs.size)
                }
                val badgeCount = if (liveCount > 0) liveCount else hostJobs.size
                Box(
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { jobsPanelOpen = !jobsPanelOpen }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier
                            .heightIn(min = 32.dp)
                            .clip(CircleShape)
                            .background(c.s2)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(if (liveCount > 0) c.accent else c.t3))
                        Text(
                            badgeCount.toString(),
                            style = com.dsh.feature.chat.ckBody(12.5.sp, 16.sp, FontWeight.Medium),
                            color = c.t1,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            if (narrow && hasCodingOverflow) {
                com.dsh.feature.chat.ChatIconBtn(
                    com.dsh.core.designsystem.DshGlyphs.More,
                    stringResource(R.string.action_more),
                    tint = if (teamRunning) c.accent else c.ink,
                    onClick = { overflowOpen = true },
                )
            }
            trailingSlot?.invoke(this)
        }
        if (overflowOpen) {
            val teamLabel = if (teamMemberCount > 1) {
                stringResource(R.string.header_agents_count, teamMemberCount)
            } else {
                stringResource(R.string.official_agent_team_title)
            }
            com.dsh.core.designsystem.DshDialog(
                onDismiss = { overflowOpen = false },
                title = stringResource(R.string.action_more),
                closeLabel = stringResource(R.string.action_close),
                content = {
                    com.dsh.core.designsystem.DshFlatRows {
                        if (teamEnabled) {
                            row {
                                com.dsh.core.designsystem.DshRow2(
                                    title = teamLabel,
                                    icon = com.dsh.core.designsystem.DshGlyphs.Users,
                                    iconTint = if (teamRunning) c.accent else c.soft,
                                    chevron = true,
                                    onClick = { overflowOpen = false; teamPanelOpen = true },
                                )
                            }
                        }
                        if (onToggleRightPane != null) {
                            row {
                                com.dsh.core.designsystem.DshRow2(
                                    title = stringResource(R.string.plugin_panes_title),
                                    icon = com.dsh.core.designsystem.DshGlyphs.Puzzle,
                                    chevron = true,
                                    onClick = { overflowOpen = false; onToggleRightPane() },
                                )
                            }
                        }
                        if (inspectorEnabled) {
                            row {
                                com.dsh.core.designsystem.DshRow2(
                                    title = stringResource(R.string.session_diagnostics),
                                    icon = com.dsh.core.designsystem.DshGlyphs.Bug,
                                    chevron = true,
                                    onClick = { overflowOpen = false; onOpenInspector() },
                                )
                            }
                        }
                    }
                },
            )
        }
        // Команда агента — системный лист.
        if (teamPanelOpen) {
            com.dsh.core.designsystem.DshHeadlessModal(onDismiss = { teamPanelOpen = false }) {
                        AgentTeamMenuPanel(
                            summary = agentTeam,
                            fallbackTasks = teamTasks,
                            loading = agentTeamLoading,
                            error = null,
                            currentSessionId = currentSessionId,
                            onOpenMember = { memberId ->
                                teamPanelOpen = false
                                onOpenMember(memberId)
                            },
                        )
                    }
        }
        // Фоновые задачи — системный лист.
        if (jobsPanelOpen) {
            com.dsh.core.designsystem.DshHeadlessModal(onDismiss = { jobsPanelOpen = false }) {
                        JobsPanel(
                            jobs = hostJobs,
                            onKill = { job -> onKillJob(job) },
                            onOpenOutput = { job ->
                                jobsPanelOpen = false
                                onOpenJobOutput(job)
                            },
                            onOpenUrl = onOpenJobUrl?.let { open ->
                                { url -> jobsPanelOpen = false; open(url) }
                            },
                            onOpenNewTerminalTab = onOpenNewTerminalTab?.let { open ->
                                { jobsPanelOpen = false; open() }
                            },
                            blockedPorts = blockedPorts,
                        )
                    }
        }
    }
}
