package com.dsh

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.dsh.core.model.ScheduleInfo
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.logic.AutomationStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** «Автоматизация» поверх хранилища, планировщика и расписания Host. */
@androidx.compose.runtime.Composable
internal fun DshAutomationRoute(
    projects: List<com.dsh.feature.settings.ui.AutoProject>,
    models: List<String>,
    hostTasks: List<ScheduleInfo>,
    onOpenSession: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext as DshApplication
    val toast = com.dsh.core.designsystem.kit.rememberToast()
    val reasoning = com.dsh.feature.chat.ReasoningLevel.entries.map { context.getString(it.labelResId) }
    androidx.compose.runtime.LaunchedEffect(Unit) { HostSchedules.refresh?.invoke() }
    val rawCatalog by app.dshRepository.hostSettings.modelCatalogFlow.collectAsState()
    val fallbackGroups = androidx.compose.runtime.remember(rawCatalog) {
        if (rawCatalog.groups.isEmpty()) DirectProfileResolver.availableDirectModelGroups() else emptyList()
    }
    val modelCatalog = androidx.compose.runtime.remember(rawCatalog, fallbackGroups) {
        if (rawCatalog.groups.isNotEmpty() || fallbackGroups.isEmpty()) rawCatalog
        else com.dsh.core.model.ModelCatalogInfo(
            groups = fallbackGroups,
            routableProviders = fallbackGroups.map { it.id },
            defaultModel = fallbackGroups.firstOrNull()?.models?.firstOrNull()?.id.orEmpty(),
        )
    }
    val appSettings by app.settingsRepository.settingsFlow.collectAsState()
    val default = automationDefault(AutomationStore.defaultModel, appSettings, modelCatalog)
    androidx.compose.runtime.LaunchedEffect(modelCatalog, default) {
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
    androidx.compose.runtime.LaunchedEffect(itemsSnapshot, activeRunIds) {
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
    /** Расписания Host как поток (после отмены обновляется сам). */
    var flow: kotlinx.coroutines.flow.StateFlow<List<ScheduleInfo>>? = null
        private set

    /** Прочитать при входе на страницу (о новых напоминаниях Host клиенту не сообщает). */
    var refresh: (suspend () -> Unit)? = null
        private set

    /** Вызывается один раз из эффекта сессии в MainAppHost. */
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
