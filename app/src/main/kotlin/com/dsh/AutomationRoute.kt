package com.dsh

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.kit.SBar
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.model.ScheduleInfo
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.ForwardedWaterfall
import com.dsh.core.protocol.HostJobInfo
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.logic.AutomationStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** «Автоматизация» и «Фоновые задачи» (`70-2`) поверх хранилища, планировщика и процессов Host. */
@Composable
internal fun DshAutomationRoute(
    projects: List<com.dsh.feature.settings.ui.AutoProject>,
    models: List<String>,
    hostTasks: List<ScheduleInfo>,
    onOpenSession: (String) -> Unit,
    onClose: () -> Unit,
    hostJobs: List<HostJobInfo> = emptyList(),
    runningSessions: List<SessionInfo> = emptyList(),
    pendingApprovals: List<ForwardedWaterfall> = emptyList(),
    pendingQuestions: List<ForwardedWaterfall> = emptyList(),
    workspaceLabel: String = "",
    blockedPorts: Set<Int> = emptySet(),
    onKillJob: (HostJobInfo) -> Unit = {},
    onOpenJobOutput: (HostJobInfo) -> Unit = {},
    onOpenBrowserUrl: (String) -> Unit = {},
    onOpenNotificationSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext as DshApplication
    val toast = rememberToast()
    val reasoning = com.dsh.feature.chat.ReasoningLevel.entries.map { context.getString(it.labelResId) }
    LaunchedEffect(Unit) { HostSchedules.refresh?.invoke() }
    val rawCatalog by app.dshRepository.hostSettings.modelCatalogFlow.collectAsState()
    val fallbackGroups = remember(rawCatalog) {
        if (rawCatalog.groups.isEmpty()) DirectProfileResolver.availableDirectModelGroups() else emptyList()
    }
    val modelCatalog = remember(rawCatalog, fallbackGroups) {
        if (rawCatalog.groups.isNotEmpty() || fallbackGroups.isEmpty()) rawCatalog
        else com.dsh.core.model.ModelCatalogInfo(
            groups = fallbackGroups,
            routableProviders = fallbackGroups.map { it.id },
            defaultModel = fallbackGroups.firstOrNull()?.models?.firstOrNull()?.id.orEmpty(),
        )
    }
    val appSettings by app.settingsRepository.settingsFlow.collectAsState()
    val default = automationDefault(AutomationStore.defaultModel, appSettings, modelCatalog)
    LaunchedEffect(modelCatalog, default) {
        AutomationStore.items.filter { it.model.isBlank() }.forEach { legacy ->
            resolveAutomationModel(legacy, modelCatalog, default)?.let { resolved ->
                AutomationStore.updateIfPresent(legacy.id) { current ->
                    if (current.model.isNotBlank()) current else current.copy(
                        model = resolved.model,
                        providerId = resolved.providerId,
                        modelId = resolved.modelId,
                        reasoning = resolved.reasoning,
                        reasoningEffort = resolved.reasoningEffort,
                    )
                }
            }
        }
    }
    val activeRunIds by AutomationRunner.activeRunIdsFlow.collectAsState()
    val scheduleStatuses by AutomationScheduler.statusesFlow.collectAsState()
    val itemsSnapshot = AutomationStore.items.toList()
    LaunchedEffect(itemsSnapshot, activeRunIds) {
        AutomationScheduler.refreshStatuses(context)
    }
    val actions = object : com.dsh.feature.settings.ui.AutomationActions {
        override fun scheduleStatus(id: String): String {
            if (id in activeRunIds) return context.getString(R.string.au_run_working)
            return scheduleStatuses[id].orEmpty()
        }
        private fun resolveForSave(a: Automation): Automation? {
            val resolved = resolveAutomationModel(a, modelCatalog, default)
            if (resolved != null) return resolved
            if (!a.on) return a
            toast.show(context.getString(R.string.au_run_no_model))
            return null
        }
        override fun save(a: Automation): Boolean {
            val selected = resolveForSave(a) ?: return false
            AutomationStore.upsert(selected)
            app.applicationScope.launch(Dispatchers.IO) {
                AutomationScheduler.schedule(context, selected)
                AutomationScheduler.refreshStatuses(context)
            }
            return true
        }
        override fun updateExisting(a: Automation): Boolean {
            val selected = resolveForSave(a) ?: return false
            val updated = AutomationStore.updateIfPresent(a.id) { current ->
                selected.copy(history = current.history)
            } ?: return false
            app.applicationScope.launch(Dispatchers.IO) {
                AutomationScheduler.schedule(context, updated)
                AutomationScheduler.refreshStatuses(context)
            }
            return true
        }
        override fun delete(id: String) {
            AutomationStore.delete(id)
            app.applicationScope.launch(Dispatchers.IO) {
                AutomationScheduler.cancel(context, id)
                AutomationScheduler.refreshStatuses(context)
            }
        }
        override fun runNow(id: String) {
            val a = AutomationStore.get(id) ?: return
            val selected = resolveAutomationModel(a, modelCatalog, default)
            if (selected != null) {
                AutomationStore.updateIfPresent(id) { current ->
                    current.copy(
                        model = selected.model,
                        providerId = selected.providerId,
                        modelId = selected.modelId,
                        reasoning = selected.reasoning,
                        reasoningEffort = selected.reasoningEffort,
                    )
                }
            }
            AutomationStore.get(id)?.let { toast.show(context.getString(R.string.au_run_started, it.name)) }
            app.applicationScope.launch {
                AutomationRunner.run(app, id, 0)
                AutomationScheduler.refreshStatuses(context)
            }
        }
        override fun openSession(sessionId: String) = onOpenSession(sessionId)
        override suspend fun cancelAgentTask(id: String): Boolean =
            hostTasks.firstOrNull { it.id == id }?.let { HostSchedules.cancel(it) } ?: false
    }
    val tasks = hostTasks.filter { it.status.isBlank() || it.status == "pending" || it.status == "scheduled" || it.status == "active" }.map { s ->
        com.dsh.feature.settings.ui.AgentTask(s.id, s.title.ifBlank { s.prompt.take(60) }, scheduleText(context, s), s.sessionId.ifBlank { null })
    }
    val activeAutomations = remember(itemsSnapshot, activeRunIds) {
        itemsSnapshot.filter { it.id in activeRunIds }.map { it.id to it.name }
    }
    val bgItems = remember(hostJobs, runningSessions, activeAutomations, workspaceLabel, blockedPorts) {
        buildBackgroundTaskItems(
            hostJobs = hostJobs,
            runningSessions = runningSessions,
            activeAutomations = activeAutomations,
            workspaceLabel = workspaceLabel,
            blockedPorts = blockedPorts,
        )
    }
    val approvalSub = stringResource(R.string.bg_tasks_approval_sub)
    val questionSub = stringResource(R.string.bg_tasks_question_sub)
    val pendingActions = remember(pendingApprovals, pendingQuestions, approvalSub, questionSub) {
        buildPendingTaskActions(pendingApprovals, pendingQuestions, approvalSub, questionSub)
    }
    val activeCount = remember(bgItems, pendingActions) {
        bgItems.count { it.active } + pendingActions.size
    }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val stateHolder = rememberSaveableStateHolder()
    val bgBaseLabel = stringResource(R.string.bg_tasks_tab_background)
    val bgTabLabel = if (activeCount > 0) "$bgBaseLabel · $activeCount" else bgBaseLabel

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Dsh.colors.bg)
            .statusBarsPadding(),
    ) {
        DshTabs(
            tabs = listOf(stringResource(R.string.bg_tasks_tab_automations), bgTabLabel),
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
            scrollable = false,
            modifier = Modifier.padding(horizontal = DshSpace.screenMargin),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize()
                .consumeWindowInsets(WindowInsets.statusBars),
        ) {
            if (selectedTab == 0) {
                stateHolder.SaveableStateProvider("tasks:automations") {
                    com.dsh.feature.settings.ui.AutomationHomeScreen(
                        items = AutomationStore.items.map { a ->
                            val group = modelCatalog.groups.find { it.id == a.providerId }
                            val model = group?.models?.find { it.id == a.modelId }
                            if (group != null && model != null) a.copy(model = automationModelLabel(modelCatalog, group, model)) else a
                        },
                        onClose = onClose,
                        actions = actions,
                        agentTasks = tasks,
                        projects = projects,
                        models = modelCatalog.groups.flatMap { group -> group.models.map { automationModelLabel(modelCatalog, group, it) } }.ifEmpty { models },
                        reasoningLevels = reasoning,
                        defaultModel = default,
                        toast = toast,
                    )
                }
            } else {
                BackHandler(onBack = onClose)
                stateHolder.SaveableStateProvider("tasks:background") {
                    Column(Modifier.fillMaxSize()) {
                        SBar(
                            title = stringResource(R.string.bg_tasks_tab_background),
                            subtitle = null,
                            onBack = onClose,
                            backDescription = stringResource(R.string.action_back),
                        )
                        BackgroundTasksPane(
                            items = bgItems,
                            pendingActions = pendingActions,
                            onOpenSession = onOpenSession,
                            onOpenUrl = onOpenBrowserUrl,
                            onOpenJobOutput = onOpenJobOutput,
                            onKillJob = onKillJob,
                            onOpenPendingAction = { action ->
                                action.sessionId?.let(onOpenSession) ?: onClose()
                            },
                            onOpenNotificationSettings = onOpenNotificationSettings,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

private fun scheduleText(context: Context, s: ScheduleInfo): String {
    val time = s.time.take(5)
    return when (s.kind) {
        "daily" -> context.getString(R.string.au_sched_daily, time)
        "weekly" -> context.getString(R.string.au_sched_weekly, time)
        "every" -> context.getString(R.string.au_sched_every, android.text.format.DateUtils.formatElapsedTime(s.everySeconds))
        "cron" -> context.getString(R.string.au_sched_cron, s.expression)
        else -> context.getString(R.string.au_sched_at, s.scheduledAt.replace('T', ' ').take(16))
    }
}

/**
 * Мост к расписанию Host: задачи, которые агент поставил сам.
 *
 * Список — `schedule/catalog`, отмена — `schedule/delete`.
 */
object HostSchedules {
    var flow: kotlinx.coroutines.flow.StateFlow<List<ScheduleInfo>>? = null
        private set

    var refresh: (suspend () -> Unit)? = null
        private set

    fun wire(
        repository: com.dsh.core.data.DshRepository,
        hostId: String,
        scope: kotlinx.coroutines.CoroutineScope,
    ) {
        repository.tasks.setActiveHost(hostId)
        flow = repository.tasks.scheduleCatalogFlow
        refresh = { runSuspendCatching { repository.tasks.refreshScheduleCatalog(hostId) } }
        scope.launch { refresh?.invoke() }
        canceller = { schedule ->
            runSuspendCatching {
                repository.tasks.deleteSchedule(hostId, schedule.sessionId, schedule.id)
            }.getOrDefault(false)
        }
    }

    private var canceller: (suspend (ScheduleInfo) -> Boolean)? = null

    suspend fun cancel(schedule: ScheduleInfo): Boolean = canceller?.invoke(schedule) ?: false
}
