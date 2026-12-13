package com.dsh

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import com.dsh.core.model.MessageRole
import com.dsh.feature.settings.HostPermissionPreset
import com.dsh.feature.settings.logic.AutoRun
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.logic.AutomationStore
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.runtime.host.RuntimePhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import com.dsh.core.model.ScheduleInfo
import com.dsh.core.model.runSuspendCatching
import java.io.File

/**
 * Расписание автоматизаций: у каждой включённой — одно задание JobScheduler на время
 * следующего запуска с её условиями («только при зарядке», «только по Wi‑Fi»).
 * Если условие не выполнено, Android откладывает задание; запуск позже часа отмечается
 * в истории как перенесённый.
 */
object AutomationScheduler {
    private const val EXTRA_ID = "automation_id"
    private const val EXTRA_AT = "planned_at"

    /** Номера заданий автоматизаций: 0x4155_0000…0x4155_FFFF. */
    private const val JOB_BASE = 0x4155_0000
    private const val JOB_SPAN = 0x1_0000

    /**
     * Свободный номер задания для [id]. Первый кандидат — от хэша id (у одной автоматизации он обычно
     * один и тот же), но 16 бит хэша у разных UUID совпадают: тогда берётся следующий свободный номер.
     * Раньше совпавший номер молча заменял задание другой автоматизации, и та переставала запускаться (DSH-12).
     */
    private fun freeJobId(js: JobScheduler, id: String): Int? {
        val taken = js.allPendingJobs.mapTo(HashSet()) { it.id }
        val start = id.hashCode() and 0xffff
        return (0 until JOB_SPAN).asSequence().map { JOB_BASE or ((start + it) and 0xffff) }.firstOrNull { it !in taken }
    }

    /** Задания этой автоматизации — по её id в данных задания, а не по номеру. */
    private fun jobsOf(js: JobScheduler, id: String): List<Int> =
        js.allPendingJobs.filter { (it.id and 0xffff.inv()) == JOB_BASE && it.extras.getString(EXTRA_ID) == id }.map { it.id }

    private fun prefs(context: Context) = context.getSharedPreferences("automation_scheduler", Context.MODE_PRIVATE)

    fun waitingReason(context: Context, a: Automation): String? {
        val battery = context.getSystemService(android.os.BatteryManager::class.java)
        if (a.charge && battery?.isCharging != true) return com.dsh.core.model.Tr.t("Waiting for charging", "Ожидает зарядки")
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val network = cm?.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        if (a.wifi && caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) != true)
            return com.dsh.core.model.Tr.t("Waiting for Wi-Fi", "Ожидает Wi-Fi")
        if (caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) != true)
            return com.dsh.core.model.Tr.t("Waiting for network", "Ожидает сети")
        return null
    }

    fun status(context: Context, a: Automation): String {
        if (!a.on) return com.dsh.core.model.Tr.t("Disabled", "Выключено")
        if (prefs(context).getBoolean("error/${a.id}", false))
            return com.dsh.core.model.Tr.t("Could not schedule. Edit and save to retry.", "Не удалось запланировать. Измените и сохраните для повтора.")
        val js = context.getSystemService(JobScheduler::class.java)
        val job = js?.allPendingJobs?.firstOrNull { it.extras.getString(EXTRA_ID) == a.id }
            ?: return com.dsh.core.model.Tr.t("Not scheduled", "Не запланировано")
        val at = job.extras.getLong(EXTRA_AT)
        val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(at))
        return if (System.currentTimeMillis() < at) {
            val prefix = if (prefs(context).getBoolean("clock/${a.id}", false)) com.dsh.core.model.Tr.t("Clock changed; next run: ", "Время изменено; следующий запуск: ")
                else com.dsh.core.model.Tr.t("Scheduled: ", "Запланировано: ")
            prefix + time
        }
        else waitingReason(context, a) ?: com.dsh.core.model.Tr.t("Waiting for Android", "Ожидает разрешения Android")
    }

    private fun occurrences(context: Context, id: String): List<String> {
        val p = prefs(context)
        val raw = p.getString("occurrences/$id", null)
        if (raw != null) {
            val rows = org.json.JSONArray(raw)
            return (0 until rows.length()).map { rows.getString(it) }
        }
        // Read markers from earlier development builds without losing an uncertain run.
        return listOfNotNull(
            (p.all["started/$id"] as? Long)?.let { "pending:$it" },
            (p.all["completed/$id"] as? Long)?.let { "done:$it" },
        )
    }
    private fun saveOccurrences(context: Context, id: String, rows: List<String>): Boolean = prefs(context).edit()
        .putString("occurrences/$id", org.json.JSONArray(rows.takeLast(128)).toString())
        .remove("started/$id").remove("completed/$id").commit()

    internal enum class ClaimOutcome { CLAIMED, ALREADY_RECORDED, WRITE_FAILED }

    @Synchronized internal fun claimOccurrenceOutcome(context: Context, id: String, at: Long): ClaimOutcome {
        val rows = occurrences(context, id)
        if (rows.any { it.substringAfter(':').toLongOrNull() == at }) return ClaimOutcome.ALREADY_RECORDED
        if (saveOccurrences(context, id, rows + "pending:$at")) return ClaimOutcome.CLAIMED
        // В Android SharedPreferencesImpl неудавшийся commit() оставляет запись в mMap в памяти — откатываем её (DSH-064).
        prefs(context).edit()
            .putString("occurrences/$id", org.json.JSONArray(rows.takeLast(128)).toString())
            .apply()
        return ClaimOutcome.WRITE_FAILED
    }

    @Synchronized internal fun claimOccurrence(context: Context, id: String, at: Long): Boolean =
        claimOccurrenceOutcome(context, id, at) == ClaimOutcome.CLAIMED

    @Synchronized internal fun releaseOccurrence(context: Context, id: String, at: Long): Boolean {
        val updated = occurrences(context, id).filterNot { it == "pending:$at" }
        return saveOccurrences(context, id, updated)
    }

    @Synchronized internal fun completeOccurrence(context: Context, id: String, at: Long): Boolean {
        val updated = occurrences(context, id).filterNot { it.substringAfter(':').toLongOrNull() == at } + "done:$at"
        return saveOccurrences(context, id, updated)
    }

    fun schedule(context: Context, a: Automation, preservePending: Boolean = false, clockChanged: Boolean = false) {
        val js = context.getSystemService(JobScheduler::class.java)
        if (js == null) { prefs(context).edit().putBoolean("error/${a.id}", true).apply(); return }
        if (preservePending && jobsOf(js, a.id).isNotEmpty()) return
        prefs(context).edit().putBoolean("clock/${a.id}", clockChanged).apply()
        jobsOf(js, a.id).forEach(js::cancel)
        val at = AutomationStore.nextRun(a) ?: return
        val jobId = freeJobId(js, a.id) ?: run { prefs(context).edit().putBoolean("error/${a.id}", true).apply(); return }
        val extras = PersistableBundle().apply { putString(EXTRA_ID, a.id); putLong(EXTRA_AT, at) }
        val builder = JobInfo.Builder(jobId, ComponentName(context, AutomationJobService::class.java))
            .setMinimumLatency((at - System.currentTimeMillis()).coerceAtLeast(0))
            .setRequiresCharging(a.charge)
            .setPersisted(true)
            .setExtras(extras)
        if (a.wifi && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            builder.setRequiredNetwork(
                android.net.NetworkRequest.Builder()
                    .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
            )
        } else {
            builder.setRequiredNetworkType(
                if (a.wifi) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY,
            )
        }
        val accepted = runCatching { js.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS }.getOrDefault(false)
        prefs(context).edit().putBoolean("error/${a.id}", !accepted).apply()
    }

    fun cancel(context: Context, id: String) {
        val js = context.getSystemService(JobScheduler::class.java) ?: return
        jobsOf(js, id).forEach(js::cancel)
    }

    /** Пересчитать все задания (после запуска приложения, перезагрузки или обновления). */
    fun rescheduleAll(context: Context, preservePending: Boolean = true) {
        AutomationStore.items.forEach { if (it.on) schedule(context, it, preservePending = preservePending) else cancel(context, it.id) }
    }

    private val _statuses = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Фоновый кэш статусов расписания (id -> строка), обновляемый на `Dispatchers.IO` без UI Binder-поллинга. */
    val statusesFlow: StateFlow<Map<String, String>> = _statuses.asStateFlow()

    suspend fun refreshStatuses(context: Context) {
        val snapshot = AutomationStore.items.toList()
        val computed = withContext(Dispatchers.IO) {
            snapshot.associate { it.id to status(context, it) }
        }
        _statuses.value = computed
    }

    internal fun idOf(params: JobParameters): String? = params.extras.getString(EXTRA_ID)
    internal fun plannedOf(params: JobParameters): Long = params.extras.getLong(EXTRA_AT)
}

/** Задание JobScheduler: запускает автоматизацию в фоне и гарантированно вызывает `jobFinished` в `finally`. */
class AutomationJobService : JobService() {
    private val jobs = java.util.concurrent.ConcurrentHashMap<Int, kotlinx.coroutines.Job>()
    private val stoppedBySystem = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    override fun onStartJob(params: JobParameters): Boolean {
        val id = AutomationScheduler.idOf(params) ?: return false
        val app = applicationContext as DshApplication
        stoppedBySystem.remove(params.jobId)
        jobs[params.jobId] = app.applicationScope.launch {
            var needsReschedule = false
            try {
                val a = AutomationStore.get(id)
                if (a == null || !a.on) {
                    needsReschedule = false
                    return@launch
                }
                if (AutomationScheduler.waitingReason(app, a) != null) {
                    needsReschedule = true
                    return@launch
                }
                val accepted = AutomationRunner.run(app, id, AutomationScheduler.plannedOf(params))
                needsReschedule = !accepted
                if (accepted) AutomationStore.get(id)?.let { AutomationScheduler.schedule(app, it) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                needsReschedule = true
            } finally {
                if (!stoppedBySystem.remove(params.jobId)) {
                    runCatching { jobFinished(params, needsReschedule) }
                }
                val current = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                if (current != null) jobs.remove(params.jobId, current)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stoppedBySystem.add(params.jobId)
        jobs.remove(params.jobId)?.cancel()
        val id = AutomationScheduler.idOf(params) ?: return false
        return AutomationStore.get(id)?.on == true &&
            (android.os.Build.VERSION.SDK_INT < 31 || params.stopReason != JobParameters.STOP_REASON_CANCELLED_BY_APP)
    }

    override fun onDestroy() {
        stoppedBySystem.clear()
        jobs.values.toList().forEach { it.cancel() }
        jobs.clear()
        super.onDestroy()
    }
}

/** Перерасчёт расписания при смене часов/пояса, загрузке устройства и обновлении приложения. */
class AutomationTimeReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) {
        when (intent.action) {
            android.content.Intent.ACTION_TIME_CHANGED,
            android.content.Intent.ACTION_TIMEZONE_CHANGED,
            -> AutomationStore.items.forEach {
                if (it.on) AutomationScheduler.schedule(context, it, clockChanged = true)
            }
            android.content.Intent.ACTION_BOOT_COMPLETED ->
                AutomationScheduler.rescheduleAll(context, preservePending = true)
            android.content.Intent.ACTION_MY_PACKAGE_REPLACED ->
                AutomationScheduler.rescheduleAll(context, preservePending = false)
        }
    }
}

/**
 * Один запуск автоматизации: Host → новая сессия в проекте → права и модель →
 * промпт → ожидание конца хода → итог в историю, уведомление по правилу, следующий запуск.
 */
object AutomationRunner {
    private const val LOCAL_HOST = "local-host"
    private const val TURN_TIMEOUT_MS = 30 * 60_000L
    internal const val WAKE_LOCK_TIMEOUT_MS = TURN_TIMEOUT_MS + 60_000L

    internal data class ActiveRun(
        val hostId: String,
        val sessionId: String,
        val perm: String,
        val projectDir: File? = null,
        val guestWorkspacePath: String = HOST_WORKSPACE_ROOT,
    )

    /** Автоматизации, которые сейчас идут в этом процессе. */
    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val activeSessions = java.util.concurrent.ConcurrentHashMap<String, ActiveRun>()
    private val _activeRunIds = MutableStateFlow<Set<String>>(emptySet())
    /** Реактивный поток активных запусков автоматизаций (без 5-секундного UI-поллинга). */
    val activeRunIdsFlow: StateFlow<Set<String>> = _activeRunIds.asStateFlow()

    fun hasActiveRuns(): Boolean = active.isNotEmpty() || activeSessions.isNotEmpty()

    private fun publishActiveRuns() {
        _activeRunIds.value = (active + activeSessions.keys).toSet()
    }

    internal fun ownsSession(sessionId: String?): Boolean =
        sessionId != null && activeSessions.values.any { it.sessionId == sessionId }
    internal fun ownsSession(hostId: String, sessionId: String?): Boolean =
        sessionId != null && activeSessions.values.any { it.hostId == hostId && it.sessionId == sessionId }
    internal fun permissionOf(hostId: String, sessionId: String?): String? =
        activeRunOf(hostId, sessionId)?.perm

    internal fun activeRunOf(hostId: String, sessionId: String?): ActiveRun? =
        if (sessionId == null) null else activeSessions.values.firstOrNull { it.hostId == hostId && it.sessionId == sessionId }

    /**
     * Занять запуск [id]; false — он уже идёт. Запись «run» в истории без живого запуска осталась от убитого
     * процесса (перезагрузка, нехватка памяти, смахивание): раньше по ней автоматизация считалась идущей
     * и больше не запускалась никогда. Теперь такая запись отмечается ошибкой [interrupted].
     */
    internal fun claim(id: String, interrupted: String): Boolean {
        if (!active.add(id)) return false
        publishActiveRuns()
        com.dsh.runtime.host.HostRuntimeHolder.onTaskActivityChanged?.invoke()
        AutomationStore.get(id)?.history?.firstOrNull()?.takeIf { it.status == "run" }?.let { stale ->
            AutomationStore.addRun(id, stale.copy(status = "err", result = interrupted))
        }
        return true
    }

    internal fun release(id: String) {
        active.remove(id)
        publishActiveRuns()
        com.dsh.runtime.host.HostRuntimeHolder.onTaskActivityChanged?.invoke()
    }

    internal suspend fun <T> withRunWakeLock(context: Context, block: suspend () -> T): T {
        val lock = runCatching {
            (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)
                ?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "dsh:automation-run")
                ?.apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_TIMEOUT_MS)
                }
        }.getOrNull()
        return try {
            block()
        } finally {
            if (lock != null && lock.isHeld) {
                runCatching { lock.release() }
            }
        }
    }

    private val activeRunRepos = java.util.concurrent.ConcurrentHashMap<String, com.dsh.core.data.DshRepository>()
    private val cancelledStopResults = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    suspend fun run(app: DshApplication, id: String, plannedAt: Long = 0): Boolean {
        val a = AutomationStore.get(id) ?: return true
        if (!claim(id, app.getString(R.string.au_run_interrupted))) return false
        try {
            if (plannedAt > 0) {
                when (AutomationScheduler.claimOccurrenceOutcome(app, id, plannedAt)) {
                    AutomationScheduler.ClaimOutcome.ALREADY_RECORDED -> return true
                    // Сбой записи SharedPreferences — возвращаем false, чтобы JobService перепланировал запуск (DSH-064).
                    AutomationScheduler.ClaimOutcome.WRITE_FAILED -> return false
                    AutomationScheduler.ClaimOutcome.CLAIMED -> Unit
                }
            }
            withRunWakeLock(app) {
                runClaimed(app, id, a, plannedAt)
            }
            if (plannedAt > 0 && !AutomationScheduler.completeOccurrence(app, id, plannedAt)) {
                android.util.Log.w("AutomationRunner", "Failed to persist completeOccurrence for $id@$plannedAt")
            }
            return true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Локальная сессия автоматизации уже отменяется внутри execute() до закрытия dedicatedClient (DSH-038).
            val sid = activeSessions[id]?.sessionId
            val stopped = sid == null || cancelledStopResults.remove(id) == true
            if (stopped && plannedAt > 0) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    if (!AutomationScheduler.releaseOccurrence(app, id, plannedAt)) {
                        android.util.Log.w("AutomationRunner", "Failed to persist releaseOccurrence for $id@$plannedAt")
                    }
                }
            }
            throw cancelled
        } finally {
            cancelledStopResults.remove(id)
            activeRunRepos.remove(id)
            activeSessions.remove(id)
            release(id)
        }
    }

    private suspend fun runClaimed(app: DshApplication, id: String, a: Automation, plannedAt: Long) {
        val started = System.currentTimeMillis()
        if (plannedAt > 0 && started - plannedAt > 60 * 60_000L) {
            AutomationStore.addRun(id, AutoRun(plannedAt, "skip", null, app.getString(R.string.au_run_postponed, conditionsText(app, a))))
        }
        AutomationStore.addRun(id, AutoRun(started, "run", null, app.getString(R.string.au_run_working)))
        val outcome = try { execute(app, a) } catch (cancelled: kotlinx.coroutines.CancellationException) {
            AutomationStore.addRun(id, AutoRun(started, "err", System.currentTimeMillis() - started, app.getString(R.string.au_run_interrupted)))
            throw cancelled
        } catch (error: Exception) { Outcome(false, error.message ?: app.getString(R.string.au_run_failed), null, false) }
        val finished = System.currentTimeMillis()
        AutomationStore.addRun(id, AutoRun(started, if (outcome.ok) "ok" else "err", finished - started, outcome.summary, outcome.sessionId))
        notifyIfNeeded(app, a, outcome)
    }

    private data class Outcome(val ok: Boolean, val summary: String, val sessionId: String?, val changed: Boolean)

    private suspend fun execute(app: DshApplication, a: Automation): Outcome = withContext(Dispatchers.IO) {
        val workspaceRoot = StorageAccess.workspaceRoot(app)
        val workspace = automationWorkspacePath(a.project, workspaceRoot)
            ?: return@withContext Outcome(false, app.getString(R.string.au_run_no_project), null, false)
        val projectDir = File(workspaceRoot, workspace.removePrefix(HOST_WORKSPACE_ROOT).trimStart('/'))
        if (!projectDir.isDirectory) return@withContext Outcome(false, app.getString(R.string.au_run_no_project), null, false)
        // Host: разбудить локальный процесс и открыть выделенный локальный клиент, не трогая defaultClient UI (DSH-038).
        val status = app.runtimeManager.getStatus().takeIf { it.phase == RuntimePhase.RUNNING && it.port != null }
            ?: app.runtimeManager.start(workspaceRoot.absolutePath).getOrNull()
            ?: return@withContext Outcome(false, app.getString(R.string.au_run_no_host), null, false)
        val port = status.port ?: return@withContext Outcome(false, app.getString(R.string.au_run_no_host), null, false)
        val runScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        val (dedicatedClient, repo) = app.openDedicatedLocalRepository(port, status.token, runScope)
            ?: run {
                runScope.cancel()
                return@withContext Outcome(false, app.getString(R.string.au_run_no_host), null, false)
            }
        activeRunRepos[a.id] = repo
        try {
            repo.subscribeRemoteEvents(LOCAL_HOST)

            val session = repo.createSession(LOCAL_HOST, a.name, workspace).getOrElse {
                return@withContext Outcome(false, app.getString(R.string.au_run_no_session, it.message ?: ""), null, false)
            }
            val sid = session.sessionId
            activeSessions[a.id] = ActiveRun(LOCAL_HOST, sid, a.perm, projectDir = projectDir, guestWorkspacePath = workspace)
            repo.markSessionViewed(LOCAL_HOST, sid)
            repo.watchSession(LOCAL_HOST, sid)
            // Права — до промпта, и без запасного пути: не удалось — сессия не запускается. Иначе автоматизация
            // «только читать» в фоне, без пользователя, работала бы с правами сессии по умолчанию (вплоть до полного доступа).
            val preset = presetFor(a.perm)
            if (com.dsh.core.model.runSuspendCatching { repo.selectPermissionPreset(LOCAL_HOST, sid, preset) }.getOrDefault(false) != true) {
                return@withContext Outcome(false, app.getString(R.string.au_run_no_perm), sid, false)
            }
            repo.hostSettings.refreshModelCatalog(LOCAL_HOST)
            val selection = modelFor(app, a, repo.hostSettings.modelCatalogFlow.value)
                ?: return@withContext Outcome(false, app.getString(R.string.au_run_no_model), sid, false)
            if (repo.selectModel(LOCAL_HOST, sid, selection.first, selection.second, selection.third).isFailure) {
                return@withContext Outcome(false, app.getString(R.string.au_run_no_model), sid, false)
            }

            val beforeFingerprint = snapshotProjectFingerprint(projectDir)
            val prompt = buildString {
                append(a.prompt.trim())
                if (a.perm == "read") append("\n\n").append(app.getString(R.string.au_run_read_only))
            }
            repo.sendMessage(LOCAL_HOST, sid, prompt).onFailure {
                return@withContext Outcome(false, app.getString(R.string.au_run_send_failed, it.message.orEmpty()), sid, false)
            }
            val key = com.dsh.core.data.SessionKey(LOCAL_HOST, sid)
            val settled = withTimeoutOrNull(TURN_TIMEOUT_MS) {
                repo.runStatesFlow.first { it[key]?.terminal == true }[key]
            }
            val done = settled != null
            if (!done || settled?.status != com.dsh.core.model.RunStatus.SUCCEEDED) {
                com.dsh.core.model.runSuspendCatching { repo.cancelSession(LOCAL_HOST, sid) }
            }
            if (settled != null && settled.status != com.dsh.core.model.RunStatus.SUCCEEDED) {
                return@withContext Outcome(false, settled.message ?: app.getString(R.string.au_run_failed), sid, false)
            }
            val messages = withTimeoutOrNull(10_000) { repo.getMessages(LOCAL_HOST, sid).first { list -> list.any { it.role == MessageRole.ASSISTANT } } }.orEmpty()
            val answer = messages.lastOrNull { it.role == MessageRole.ASSISTANT }
                ?.let { com.dsh.core.model.MessageBlocksCodec.visibleText(it.blocks.ifEmpty { com.dsh.core.model.MessageBlocksCodec.decode(it.content, it.role) }) }
                .orEmpty()
            // Определяем реальные файловые изменения по фактическому диффу, ChangesSummary и отпечатку проекта (DSH-065).
            val afterFingerprint = snapshotProjectFingerprint(projectDir)
            val changesSeq = repo.currentChangesSeq(LOCAL_HOST, sid).takeIf { it > 0L } ?: (settled?.seq ?: 0L)
            val summaryFromHost = if (changesSeq > 0L) {
                com.dsh.core.model.runSuspendCatching {
                    (dedicatedClient.fetchChangesSummary(LOCAL_HOST, sid, changesSeq) as? com.dsh.core.protocol.RemoteResult.Success)?.data
                }.getOrNull()
            } else {
                null
            }
            val announcedChanges = summaryFromHost?.files?.isNotEmpty() == true || repo.changesFlow.value?.files?.isNotEmpty() == true
            val changed = announcedChanges || beforeFingerprint != afterFingerprint
            val summary = answer.lineSequence().map { it.trim().trimStart('#', '-', '*', ' ') }.firstOrNull { it.isNotBlank() }?.take(140)
            when {
                !done -> Outcome(false, app.getString(R.string.au_run_timeout), sid, changed)
                answer.startsWith("⚠️") -> Outcome(false, answer.removePrefix("⚠️").trim().take(140), sid, changed)
                summary == null -> Outcome(false, app.getString(R.string.au_run_empty), sid, changed)
                else -> Outcome(true, summary, sid, changed)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Отменяем сессию через выделенный локальный repo ДО закрытия dedicatedClient в finally (DSH-038).
            val sid = activeSessions[a.id]?.sessionId
            if (sid != null) {
                val stopped = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    com.dsh.core.model.runSuspendCatching {
                        repo.cancelSession(LOCAL_HOST, sid, AutomationStore.get(a.id)?.history?.firstOrNull()?.at)
                    }.getOrDefault(false)
                }
                cancelledStopResults[a.id] = stopped
            }
            throw cancelled
        } finally {
            activeRunRepos.remove(a.id, repo)
            runScope.cancel()
            runCatching { dedicatedClient.close() }
        }
    }

    /** Снимок отпечатков проекта (отсортированный обход файлов, каталогов и симлинков) для детекции правок (DSH-065). */
    internal fun snapshotProjectFingerprint(projectDir: File, maxEntries: Int = 5_000): Map<String, Pair<Long, Long>> {
        if (!projectDir.isDirectory) return emptyMap()
        val result = LinkedHashMap<String, Pair<Long, Long>>()
        val basePath = projectDir.absolutePath.trimEnd(File.separatorChar) + File.separatorChar
        val stack = ArrayDeque<File>()
        stack.addLast(projectDir)
        while (stack.isNotEmpty() && result.size < maxEntries) {
            val dir = stack.removeLast()
            val children = dir.listFiles()?.sortedBy { it.name } ?: continue
            for (child in children) {
                val name = child.name
                if (name == ".git" || name == "node_modules" || name == ".dsh-tmp") continue
                val rel = child.absolutePath.removePrefix(basePath)
                val path = child.toPath()
                if (java.nio.file.Files.isSymbolicLink(path)) {
                    val target = runCatching { java.nio.file.Files.readSymbolicLink(path).toString() }.getOrDefault("")
                    result["link:$rel"] = target.hashCode().toLong() to child.lastModified()
                } else if (child.isDirectory) {
                    result["dir:$rel"] = 0L to 0L
                    stack.addLast(child)
                } else if (child.isFile) {
                    result[rel] = child.length() to child.lastModified()
                }
                if (result.size >= maxEntries) break
            }
        }
        return result
    }

    /** Пресет прав Host: «только читать» или «править в рабочей папке». */
    private fun presetFor(perm: String): String {
        val options = HostPermissionPreset.options.map { it.value }
        return if (perm == "edit") options.firstOrNull { "workspace" in it || ("write" in it && "danger" !in it) } ?: "workspace-write"
        else options.firstOrNull { "read" in it } ?: "read-only"
    }

    /** Модель по названию из каталога Host: (id, провайдер, уровень рассуждения). */
    private fun modelFor(
        app: DshApplication,
        a: Automation,
        catalog: com.dsh.core.model.ModelCatalogInfo = app.dshRepository.hostSettings.modelCatalogFlow.value,
    ): Triple<String, String?, String?>? {
        val latest = AutomationStore.get(a.id) ?: a
        val default = automationDefault(AutomationStore.defaultModel, app.settingsRepository.settingsFlow.value, catalog)
        val resolved = resolveAutomationModel(latest, catalog, default) ?: return null
        if (resolved != latest) {
            // Атомарно обновляем модель и reasoning только если пользователь не изменил их параллельно (DSH-063).
            AutomationStore.updateIfPresent(a.id) { current ->
                val unchanged = current.model == latest.model &&
                    current.providerId == latest.providerId &&
                    current.modelId == latest.modelId &&
                    current.reasoning == latest.reasoning &&
                    current.reasoningEffort == latest.reasoningEffort
                if (!unchanged) current else current.copy(
                    model = resolved.model,
                    providerId = resolved.providerId,
                    modelId = resolved.modelId,
                    reasoning = resolved.reasoning,
                    reasoningEffort = resolved.reasoningEffort,
                )
            }
        }
        return Triple(resolved.modelId!!, resolved.providerId, resolved.reasoningEffort)
    }

    private fun conditionsText(context: Context, a: Automation): String = listOfNotNull(
        if (a.charge) context.getString(R.string.au_run_no_charge) else null,
        if (a.wifi) context.getString(R.string.au_run_no_wifi) else null,
    ).joinToString(", ").ifBlank { context.getString(R.string.au_run_phone_busy) }

    private fun notifyIfNeeded(context: Context, a: Automation, o: Outcome) {
        if (!shouldNotifyAutomation(DshUserPrefs.notifAuto, a.notify, o.ok, o.changed)) return
        DshNotifications.notify(
            context,
            context.getString(if (o.ok) R.string.au_run_notif_ok else R.string.au_run_notif_err, a.name),
            o.summary,
        )
    }
}

/** Решение об отправке уведомления автоматизации: глобальное правило (`never`/`err`/`always`) + правило задачи (`always`/`changes`/`err`). */
internal fun shouldNotifyAutomation(
    globalRule: String,
    itemRule: String,
    ok: Boolean,
    changed: Boolean,
): Boolean = when (globalRule) {
    "never" -> false
    "err" -> !ok
    else -> when (itemRule) {
        "always" -> true
        "changes" -> !ok || changed
        else -> !ok
    }
}


