package com.dsh.core.data

import com.dsh.core.model.AgentTeamSummary
import com.dsh.core.model.AutomationTaskItem
import com.dsh.core.model.ScheduleInfo
import com.dsh.core.model.TeamTaskItem
import com.dsh.core.model.Tr
import com.dsh.core.protocol.DshClientProtocol
import com.dsh.core.protocol.HostJobInfo
import com.dsh.core.protocol.RemoteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Работа агента вне чата: команда, задачи, расписания и фоновые процессы сессии. */
class TasksRepository internal constructor(
    private val client: DshClientProtocol,
    private val calls: HostCalls,
    private val scope: CoroutineScope,
) {
    private val _automationTasksFlow = MutableStateFlow<List<AutomationTaskItem>>(emptyList())
    val automationTasksFlow: StateFlow<List<AutomationTaskItem>> = _automationTasksFlow.asStateFlow()

    private val _teamTasksFlow = MutableStateFlow<List<TeamTaskItem>>(emptyList())
    val teamTasksFlow: StateFlow<List<TeamTaskItem>> = _teamTasksFlow.asStateFlow()

    /** Команда текущей сессии (`agentTeam`); null — команды нет. */
    private val _agentTeamFlow = MutableStateFlow<AgentTeamSummary?>(null)
    val agentTeamFlow: StateFlow<AgentTeamSummary?> = _agentTeamFlow.asStateFlow()

    /** Все расписания Host с привязкой к сессиям и состоянием (`schedule/catalog`), изолированно по `hostId`. */
    private val _scheduleCatalogByHostFlow = MutableStateFlow<Map<String, List<ScheduleInfo>>>(emptyMap())
    private val _scheduleCatalogFlow = MutableStateFlow<List<ScheduleInfo>>(emptyList())
    val scheduleCatalogFlow: StateFlow<List<ScheduleInfo>> = _scheduleCatalogFlow.asStateFlow()

    @Volatile
    private var activeScheduleHostId: String? = null

    fun setActiveHost(hostId: String) {
        if (activeScheduleHostId == hostId) return
        activeScheduleHostId = hostId
        _scheduleCatalogFlow.value = _scheduleCatalogByHostFlow.value[hostId].orEmpty()
    }

    /** Фоновые процессы, видимые в текущей сессии (`job/list`). */
    private val _jobsFlow = MutableStateFlow<List<HostJobInfo>>(emptyList())
    val jobsFlow: StateFlow<List<HostJobInfo>> = _jobsFlow.asStateFlow()

    private var jobsHostId: String? = null
    private var jobsSessionId: String? = null
    private var jobsJob: Job? = null

    /** Перечитать команду сессии; без сессии — очистить. */
    suspend fun refreshAgentTeam(hostId: String, sessionId: String?) {
        _agentTeamFlow.value = sessionId?.takeIf { it.isNotBlank() }
            ?.let { (client.getAgentTeam(hostId, it) as? RemoteResult.Success)?.data }
    }

    suspend fun refreshAutomationTasks(hostId: String) {
        (client.getAutomationTasks(hostId) as? RemoteResult.Success)?.data?.let { _automationTasksFlow.value = it }
    }

    suspend fun refreshTeamTasks(hostId: String) {
        (client.getTeamTasks(hostId) as? RemoteResult.Success)?.data?.let { _teamTasksFlow.value = it }
    }

    /** Перечитать расписания (`schedule/catalog`; сессии не активируются). При отказе очищает кэш хоста (DSH-127). */
    suspend fun refreshScheduleCatalog(hostId: String) {
        val items = calls.value(hostId, "schedule/catalog") as? JsonArray
        if (items == null) {
            _scheduleCatalogByHostFlow.value = _scheduleCatalogByHostFlow.value + (hostId to emptyList())
            if (activeScheduleHostId == null || activeScheduleHostId == hostId) {
                _scheduleCatalogFlow.value = emptyList()
            }
            return
        }
        val parsed = items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            ScheduleInfo(
                id = obj.str("id") ?: return@mapNotNull null,
                title = obj.str("title").orEmpty(),
                prompt = obj.str("prompt").orEmpty(),
                scheduledAt = obj.str("scheduledAt").orEmpty(),
                sessionId = obj.str("sessionId").orEmpty(),
                status = obj.str("status").orEmpty(),
                kind = obj.str("kind").orEmpty(),
                afterSeconds = obj.str("afterSeconds")?.toLongOrNull() ?: 0,
                everySeconds = obj.str("everySeconds")?.toLongOrNull() ?: 0,
                time = obj.str("time").orEmpty(),
                weekdays = (obj["weekdays"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull() }.orEmpty(),
                expression = obj.str("expression").orEmpty(),
            )
        }
        _scheduleCatalogByHostFlow.value = _scheduleCatalogByHostFlow.value + (hostId to parsed)
        if (activeScheduleHostId == null || activeScheduleHostId == hostId) {
            _scheduleCatalogFlow.value = parsed
        }
    }

    /** Удалить расписание (`schedule/delete`). */
    suspend fun deleteSchedule(hostId: String, sessionId: String, id: String): Boolean {
        val args = buildJsonObject {
            put("request", buildJsonObject {
                put("sessionId", sessionId)
                put("id", id)
            })
        }
        val value = calls.valueOrThrow(hostId, "schedule/delete", args).getOrNull() as? JsonObject
        val ok = (value?.get("deleted") as? JsonPrimitive)?.booleanOrNull == true
        if (ok) refreshScheduleCatalog(hostId)
        return ok
    }

    /** Следить за фоновыми процессами сессии; при смене сессии подписка меняется. */
    fun watchJobs(hostId: String, sessionId: String) {
        if (jobsHostId == hostId && jobsSessionId == sessionId) return
        jobsJob?.cancel()
        jobsHostId = hostId
        jobsSessionId = sessionId
        _jobsFlow.value = emptyList()
        jobsJob = scope.launch(Dispatchers.IO) {
            keepSubscribed { client.jobList(hostId, sessionId).collect { _jobsFlow.value = it } }
        }
    }

    /** Перестать следить (ушли из сессии). */
    fun unwatchJobs() {
        jobsJob?.cancel()
        jobsJob = null
        jobsHostId = null
        jobsSessionId = null
        _jobsFlow.value = emptyList()
    }

    /**
     * Вывод фонового процесса (`job/follow`). Обрыв соединения — не исключение у сборщика
     * (оно роняло приложение), а последний кадр `status` «соединение потеряно»: вывод встал не молча.
     */
    fun followJob(hostId: String, sessionId: String?, jobId: String, from: Long? = null): Flow<String> =
        client.jobFollow(hostId, sessionId, jobId, from)
            .catch { e ->
                if (e is CancellationException) throw e
                emit(buildJsonObject { put("type", "status"); put("job", buildJsonObject { put("status", Tr.t("connection lost", "соединение потеряно")) }) }.toString())
            }

    /** Остановить фоновый процесс (`job/kill`). */
    suspend fun killJob(hostId: String, sessionId: String, jobId: String): String? =
        (client.killJob(hostId, sessionId, jobId) as? RemoteResult.Success)?.data

    /** Остановить фоновый процесс (`job/kill`) с сохранением причины ошибки для UI (DSH-135). */
    suspend fun killJobResult(hostId: String, sessionId: String, jobId: String): RemoteResult<String> =
        client.killJob(hostId, sessionId, jobId)

    /** Stop only this session's jobs started by the cancelled turn, then observe their exit. */
    suspend fun cancelRunJobs(hostId: String, sessionId: String, since: Long): Boolean =
        try { kotlinx.coroutines.withTimeoutOrNull(10_000) {
            val jobs = client.jobList(hostId, sessionId).first()
            val owned = jobsForCancelledRun(jobs, sessionId, since)
            for (job in owned) if (client.killJob(hostId, sessionId, job.id) !is RemoteResult.Success) return@withTimeoutOrNull false
            if (owned.isNotEmpty()) client.jobList(hostId, sessionId).first { rows ->
                rows.none { it.id in owned.map { job -> job.id } && it.finishedAt == null && it.status in setOf("running", "stopping", "pending") }
            }
            true
        } ?: false } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }

    /** Расписания изменились (`schedule/changed`). */
    internal suspend fun onSchedulesChanged(hostId: String) {
        refreshAutomationTasks(hostId)
        refreshTeamTasks(hostId)
        refreshScheduleCatalog(hostId)
    }
}

/** A timestamp cannot grant ownership of another session or an earlier background server. */
internal fun jobsForCancelledRun(jobs: List<com.dsh.core.protocol.HostJobInfo>, session: String, since: Long) =
    jobs.filter { since > 0 && it.owner == session && it.startedAt >= since && it.finishedAt == null && it.status in setOf("running", "stopping", "pending") }
