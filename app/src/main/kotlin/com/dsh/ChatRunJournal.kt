package com.dsh

import com.dsh.core.model.RunStatus
import com.dsh.core.model.Tr
import com.dsh.core.protocol.RemoteEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.logging.Level
import java.util.logging.Logger

@Serializable
data class SavedImage(
    val path: String,
    val mediaType: String,
    val name: String,
    val localPath: String = "",
)

@Serializable
data class SavedPrompt(
    val text: String,
    val prompt: String,
    val images: List<SavedImage>,
    val model: ModelChoice,
    val permission: String? = null,
    val id: String = "",
    val hostId: String = "local-host",
    val sessionId: String? = null,
    val workspace: String = "",
    val workspaceName: String = "",
    val createdAt: Long = 0,
    val status: RunStatus = RunStatus.QUEUED,
    val error: String? = null,
    val partial: String = "",
    val startedSeq: Long = 0,
    val baselineSeq: Long = 0,
    val conversationId: String = "",
    val submissionOrder: Long = 0,
    val requiresModelSelection: Boolean = false,
    val deliveryMode: String = "queue",
)

/**
 * Atomic private journal. [records] contains committed snapshots, never unpersisted text.
 * The application owns [checkpointScope]; Activity recreation must not cancel pending writes.
 */
class ChatRunJournal(private val file: File, private val checkpointScope: CoroutineScope) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutable = MutableStateFlow(loadInitialRecords())
    val records = mutable.asStateFlow()

    private fun loadInitialRecords(): List<SavedPrompt> {
        if (!file.exists()) return emptyList()
        val raw = try {
            file.readText()
        } catch (error: Exception) {
            LOGGER.log(Level.WARNING, "Failed to read chat journal", error)
            return emptyList()
        }
        // Поэлементный разбор массива: один битый элемент не сбрасывает валидные записи (DSH-144).
        val parsed = try {
            val root = json.parseToJsonElement(raw)
            val array = root as? kotlinx.serialization.json.JsonArray
                ?: throw IllegalArgumentException("Journal root is not a JSON array")
            val valid = mutableListOf<SavedPrompt>()
            var corruptCount = 0
            for (elem in array) {
                runCatching { json.decodeFromJsonElement(SavedPrompt.serializer(), elem) }
                    .onSuccess { valid += it }
                    .onFailure { corruptCount += 1 }
            }
            if (corruptCount > 0) {
                val corrupt = File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
                runCatching { Files.copy(file.toPath(), corrupt.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                LOGGER.log(Level.WARNING, "Recovered ${valid.size} valid journal entries; skipped $corruptCount corrupt entries (backup: ${corrupt.name})")
            }
            valid to (corruptCount > 0)
        } catch (error: Exception) {
            // Полностью невалидный JSON — переносим в `.corrupt` резервную копию рядом.
            val corrupt = File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
            runCatching { Files.move(file.toPath(), corrupt.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            LOGGER.log(Level.WARNING, "Corrupt chat journal moved to ${corrupt.name}", error)
            return emptyList()
        }
        val decoded = parsed.first
        var changed = parsed.second
        // Осиротевшие ACTIVE-записи без sessionId (процесс умер до создания сессии на Host)
        // никогда не получат SessionSnapshot — сразу помечаем их прерванными для повтора.
        val cleaned = decoded.map { item ->
            if (item.status in ACTIVE && item.sessionId == null) {
                changed = true
                item.copy(status = RunStatus.INTERRUPTED, error = item.error ?: interruptedText())
            } else {
                item
            }
        }
        if (changed) {
            runCatching {
                file.parentFile?.mkdirs()
                val temp = File(file.parentFile, file.name + ".tmp")
                try {
                    java.io.FileOutputStream(temp).use { stream ->
                        stream.write(json.encodeToString(cleaned).toByteArray(Charsets.UTF_8))
                        stream.fd.sync()
                    }
                    moveAtomicallyOrReplace(temp, file)
                } finally {
                    if (temp.isFile) runCatching { temp.delete() }
                }
            }
        }
        return cleaned
    }
    /** Live replies use repository streams; this projection only changes chat history/navigation. */
    val messageRecords = records.map(::forMessages).distinctUntilChanged()
        .stateIn(checkpointScope, SharingStarted.Eagerly, forMessages(mutable.value))
    private val recovering = mutable.value.filter { it.status in ACTIVE }.mapTo(mutableSetOf()) { it.id }
    private val snapshots = mutableSetOf<Pair<String, String>>()
    private val catalogs = mutableMapOf<String, Set<String>>()
    private val liveSessionsByHost = mutableMapOf<String, Set<String>>()
    private val lastSessionSeq = mutableMapOf<Pair<String, String>, Long>()
    private val partials = mutableMapOf<String, JournalPartialBuffer>()
    private val partialRevs = mutableMapOf<String, Long>()
    private var nextPartialRev = 0L
    private var lastPartialCheckpoint: Long? = null
    private var checkpointJob: Job? = null
    private var checkpointGeneration = 0L
    private var writeGeneration = 0L
    private var diskWriting = false
    private var structuralWaiters = 0
    private val conversationSessions = mutable.value.filter { it.sessionId != null && it.conversationId.isNotBlank() }
        .associate { (it.hostId to it.conversationId) to it.sessionId!! }.toMutableMap()
    private val submissionTails = mutableMapOf<String, kotlinx.coroutines.CompletableDeferred<Unit>>()

    data class Submission(val previous: kotlinx.coroutines.Deferred<Unit>?, val completion: kotlinx.coroutines.CompletableDeferred<Unit>, val order: Long)
    private var nextSubmission = mutable.value.maxOfOrNull { it.submissionOrder } ?: 0L

    @Synchronized fun reserveSubmission(host: String): Submission {
        val completion = kotlinx.coroutines.CompletableDeferred<Unit>()
        return Submission(submissionTails.put(host, completion), completion, ++nextSubmission)
    }

    @Synchronized fun sessionForConversation(host: String, conversation: String): String? = conversationSessions[host to conversation]

    @Synchronized fun bindConversation(host: String, conversation: String, session: String) {
        commit(
            buildValue = {
                val baseline = lastSessionSeq[host to session] ?: 0L
                currentRecords().map {
                    if (it.hostId == host && it.conversationId == conversation && it.sessionId == null)
                        it.copy(sessionId = session, baselineSeq = if (it.baselineSeq == 0L) baseline else it.baselineSeq) else it
                }
            },
            beforePublish = { conversationSessions[host to conversation] = session },
        )
    }

    @Synchronized fun put(request: SavedPrompt) {
        commit(buildValue = {
            val withBaseline = if (request.sessionId != null && request.baselineSeq == 0L) {
                val baseline = lastSessionSeq[request.hostId to request.sessionId] ?: 0L
                if (baseline > 0L) request.copy(baselineSeq = baseline) else request
            } else request
            (currentRecords().filterNot { it.id == withBaseline.id } + withBaseline).sortedBy { it.submissionOrder }
        })
    }

    @Synchronized fun update(id: String, change: (SavedPrompt) -> SavedPrompt) {
        commit(buildValue = { currentRecords().map { if (it.id == id) change(it) else it } })
    }

    /** A later queued request may finish model setup after the first request failed. */
    @Synchronized fun modelSelected(host: String, session: String) {
        commit(buildValue = {
            currentRecords().map {
                if (it.hostId == host && it.sessionId == session && it.requiresModelSelection)
                    it.copy(requiresModelSelection = false) else it
            }
        })
    }

    @Synchronized fun remove(id: String) {
        commit(buildValue = { currentRecords().filterNot { it.id == id } })
    }

    /**
     * Сбросить осиротевшие ACTIVE-записи для [hostId], если Host остановлен и не исполняет их.
     */
    @Synchronized fun markOrphanedActiveInterrupted(hostId: String) {
        waitUntilDiskFreeLocked(isStructural = true)
        val current = currentRecords()
        var changed = false
        val updated = current.map { req ->
            if (req.hostId == hostId && req.status in ACTIVE) {
                changed = true
                req.copy(status = RunStatus.INTERRUPTED, error = req.error ?: interruptedText())
            } else {
                req
            }
        }
        if (changed) {
            commit(
                buildValue = { updated },
                beforePublish = {
                    recovering.removeAll(updated.filter { it.hostId == hostId }.mapTo(mutableSetOf()) { it.id })
                },
            )
        }
    }

    @Synchronized fun onLiveSessions(host: String, ids: Set<String>) {
        liveSessionsByHost[host] = ids
        reconcileRecovery()
    }

    private fun recordSeq(host: String, sessionId: String, seq: Long) {
        if (seq <= 0L) return
        val key = host to sessionId
        val prev = lastSessionSeq[key] ?: 0L
        if (seq > prev) lastSessionSeq[key] = seq
    }

    @Synchronized fun onEvent(host: String, event: RemoteEvent) {
        when (event) {
            is RemoteEvent.SessionCatalog -> catalogs[host] = event.running
            is RemoteEvent.SessionSnapshot -> snapshots += host to event.sessionId
            is RemoteEvent.UsageReported -> recordSeq(host, event.sessionId, event.seq)
            is RemoteEvent.ChangesAnnounced -> recordSeq(host, event.sessionId, event.seq)
            is RemoteEvent.SessionRunning -> {
                recordSeq(host, event.sessionId, event.seq)
                if (event.running && event.seq > 0) {
                    waitUntilDiskFreeLocked(isStructural = true)
                    val reqId = event.requestId
                    val first = if (reqId != null) {
                        mutable.value.firstOrNull {
                            it.hostId == host && it.sessionId == event.sessionId && it.id == reqId && it.status in ACTIVE
                        }
                    } else {
                        mutable.value.firstOrNull {
                            it.hostId == host && it.sessionId == event.sessionId && it.status in ACTIVE && it.startedSeq == 0L &&
                                if (it.baselineSeq > 0L) event.seq > it.baselineSeq
                                else (event.at == 0L || event.at >= it.createdAt)
                        }
                    }
                    if (first != null) {
                        update(first.id) { it.copy(status = RunStatus.RUNNING, startedSeq = event.seq) }
                        recovering.remove(first.id)
                    }
                }
            }
            is RemoteEvent.TurnCompleted -> {
                recordSeq(host, event.sessionId, event.state.seq)
                waitUntilDiskFreeLocked(isStructural = true)
                val reqId = event.requestId
                val first = if (reqId != null) {
                    mutable.value.firstOrNull {
                        it.hostId == host && it.sessionId == event.sessionId && it.id == reqId && it.status in ACTIVE
                    }
                } else {
                    mutable.value.firstOrNull {
                        it.hostId == host && it.sessionId == event.sessionId && it.status in ACTIVE &&
                            it.startedSeq > 0L && event.state.seq > it.startedSeq
                    }
                }
                if (first != null) {
                    if (event.state.status == RunStatus.SUCCEEDED) remove(first.id)
                    else update(first.id) { it.copy(status = event.state.status, error = event.state.message ?: interruptedText()) }
                }
            }
            is RemoteEvent.MessageDelta -> {
                // Пишем MessageDelta строго по requestId либо в единственную RUNNING-запись (DSH-145), не в чужую QUEUED.
                val reqId = event.requestId?.takeIf { it.isNotBlank() }
                val request = if (reqId != null) {
                    mutable.value.firstOrNull {
                        it.hostId == host && it.sessionId == event.sessionId && it.id == reqId && it.status in ACTIVE
                    }
                } else {
                    val runningMatches = mutable.value.filter {
                        it.hostId == host && it.sessionId == event.sessionId && it.status == RunStatus.RUNNING
                    }
                    if (runningMatches.isNotEmpty()) {
                        runningMatches.singleOrNull()
                    } else {
                        mutable.value.filter {
                            it.hostId == host && it.sessionId == event.sessionId && it.status in ACTIVE
                        }.singleOrNull()
                    }
                }
                if (request != null) {
                    // A restarted Host may replay an active attempt with no in-memory stream.
                    // That empty baseline cannot erase the checkpoint saved before process death.
                    val hasPartial = partials[request.id]?.isNotEmpty ?: request.partial.isNotEmpty()
                    val emptyRecoverySnapshot = request.id in recovering && event.baseline &&
                        event.delta.isEmpty() && hasPartial
                    if (!emptyRecoverySnapshot && (event.baseline || event.delta.isNotEmpty())) {
                        partials.getOrPut(request.id) { JournalPartialBuffer(request.partial) }
                            .append(event.delta, event.baseline)
                        partialRevs[request.id] = ++nextPartialRev
                        checkpointPartial()
                    }
                }
            }
            else -> Unit
        }
        reconcileRecovery()
    }

    private fun reconcileRecovery() {
        if (recovering.isEmpty()) return
        // A replay can stream many deltas before its catalog/snapshot arrives.
        // Do not materialize a growing tail until metadata can actually resolve a request.
        fun hasReconcilableRequest(): Boolean = mutable.value.any { request ->
            val missingFromLive = request.sessionId != null &&
                request.hostId in catalogs &&
                request.sessionId !in catalogs.getValue(request.hostId) &&
                liveSessionsByHost[request.hostId]?.let { it.isNotEmpty() && request.sessionId !in it } == true
            request.id in recovering && (request.sessionId == null || missingFromLive ||
                ((request.hostId to request.sessionId) in snapshots && request.hostId in catalogs))
        }
        if (!hasReconcilableRequest()) return
        waitUntilDiskFreeLocked(isStructural = true)
        if (recovering.isEmpty() || !hasReconcilableRequest()) return
        // Historical events have now replayed; only a current Host catalog can establish interruption.
        val current = currentRecords()
        // Для каждой работающей на Host сессии выбираем максимум ОДНУ выполняющуюся запись,
        // не переводя стоящие в очереди QUEUED в RUNNING (DSH-146).
        val runningPrimaryBySession = mutableMapOf<Pair<String, String>, String>()
        current.groupBy { it.hostId to it.sessionId }.forEach { (pair, items) ->
            val sid = pair.second ?: return@forEach
            val sessionPair = pair.first to sid
            if (sessionPair in snapshots && pair.first in catalogs && sid in catalogs.getValue(pair.first)) {
                val primary = items.firstOrNull { it.status == RunStatus.RUNNING }
                    ?: items.filter { it.id in recovering && it.startedSeq > 0L }.minByOrNull { it.submissionOrder }
                    ?: items.filter { it.id in recovering && it.status in ACTIVE }.minByOrNull { it.submissionOrder }
                if (primary != null) runningPrimaryBySession[sessionPair] = primary.id
            }
        }
        val resolved = mutableSetOf<String>()
        val replacements = current.map { request ->
            val missingFromLive = request.sessionId != null &&
                request.hostId in catalogs &&
                request.sessionId !in catalogs.getValue(request.hostId) &&
                liveSessionsByHost[request.hostId]?.let { it.isNotEmpty() && request.sessionId !in it } == true
            if (request.id !in recovering) request
            else if (request.sessionId == null || missingFromLive) {
                resolved += request.id
                request.copy(status = RunStatus.INTERRUPTED, error = interruptedText())
            } else if ((request.hostId to request.sessionId) in snapshots && request.hostId in catalogs) {
                val key = request.hostId to request.sessionId
                val runningOnHost = request.sessionId in catalogs.getValue(request.hostId)
                when {
                    runningOnHost && runningPrimaryBySession[key] == request.id -> {
                        resolved += request.id
                        request.copy(status = RunStatus.RUNNING)
                    }
                    // Не убираем QUEUED из recovering пока активный ход ещё идёт на Host (C-23/DSH-146).
                    runningOnHost && request.status == RunStatus.QUEUED -> request
                    else -> {
                        resolved += request.id
                        request.copy(status = RunStatus.INTERRUPTED, error = interruptedText())
                    }
                }
            } else request
        }
        if (resolved.isNotEmpty()) {
            commit(buildValue = { replacements }, beforePublish = { recovering.removeAll(resolved) })
        }
    }

    /** Materialize text only for a checkpoint or a structural/status change. Caller holds this monitor. */
    private fun currentRecords(): List<SavedPrompt> = mutable.value.map { request ->
        partials[request.id]?.let { request.copy(partial = it.snapshot()) } ?: request
    }

    private fun checkpointPartial() {
        // One writer also owns retries. A later delta must not bypass a failed pending write.
        if (checkpointJob != null) return
        val elapsed = lastPartialCheckpoint?.let { elapsedMillis() - it }
        if (elapsed == null || elapsed >= CHECKPOINT_MILLIS) {
            try {
                commitInternal(buildValue = { currentRecords() })
                return
            } catch (error: IOException) {
                LOGGER.log(Level.WARNING, "Chat checkpoint failed; retaining pending text for retry", error)
                schedulePartialRetry(CHECKPOINT_MILLIS, initialFailureReported = true)
            }
        } else {
            schedulePartialRetry((CHECKPOINT_MILLIS - elapsed).coerceAtLeast(1), initialFailureReported = false)
        }
    }

    private fun schedulePartialRetry(initialDelayMs: Long, initialFailureReported: Boolean = false) {
        if (checkpointJob != null) return
        val generation = checkpointGeneration
        checkpointJob = checkpointScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            delay(initialDelayMs)
            var failureReported = initialFailureReported
            while (isActive) {
                // Снимаем снимок под монитором, а JSON-сериализацию + запись .tmp + fd.sync выполняем ВНЕ монитора (OPT-29),
                // чтобы стримовые MessageDelta не блокировались на fsync.
                var snapshot: List<SavedPrompt>? = null
                var snapGen = 0L
                var capturedRevs: Map<String, Long> = emptyMap()
                val doneEarly = synchronized(this@ChatRunJournal) {
                    waitUntilDiskFreeLocked(isStructural = false)
                    if (!isActive || generation != checkpointGeneration || partials.isEmpty()) {
                        if (generation == checkpointGeneration) checkpointJob = null
                        true
                    } else {
                        snapshot = currentRecords()
                        snapGen = writeGeneration
                        capturedRevs = HashMap(partialRevs)
                        diskWriting = true
                        false
                    }
                }
                if (doneEarly) break
                val targetSnapshot = snapshot ?: break

                val temp = File(file.parentFile, file.name + ".tmp")
                var writeError: IOException? = null
                try {
                    file.parentFile?.mkdirs()
                    val payload = json.encodeToString(targetSnapshot).toByteArray(Charsets.UTF_8)
                    java.io.FileOutputStream(temp).use { stream ->
                        stream.write(payload)
                        stream.fd.sync()
                    }
                } catch (error: IOException) {
                    if (temp.isFile) runCatching { temp.delete() }
                    writeError = error
                } catch (t: Throwable) {
                    if (temp.isFile) runCatching { temp.delete() }
                    synchronized(this@ChatRunJournal) {
                        diskWriting = false
                        (this@ChatRunJournal as Object).notifyAll()
                        if (generation == checkpointGeneration) checkpointJob = null
                    }
                    throw t
                }

                if (writeError != null) {
                    synchronized(this@ChatRunJournal) {
                        diskWriting = false
                        (this@ChatRunJournal as Object).notifyAll()
                    }
                    if (!failureReported) {
                        LOGGER.log(Level.WARNING, "Chat checkpoint failed; retaining pending text for retry", writeError)
                        failureReported = true
                    }
                    delay(CHECKPOINT_MILLIS)
                    continue
                }

                var shouldRetry = false
                synchronized(this@ChatRunJournal) {
                    try {
                        if (writeGeneration != snapGen || structuralWaiters > 0) {
                            // Структурный коммит уже прошёл или ждёт очереди: уступаем ему .tmp без лишнего rename.
                            if (temp.isFile) runCatching { temp.delete() }
                            shouldRetry = writeGeneration == snapGen && partials.isNotEmpty()
                            if (!shouldRetry && generation == checkpointGeneration) {
                                checkpointJob = null
                            }
                        } else {
                            try {
                                moveAtomicallyOrReplace(temp, file)
                            } finally {
                                if (temp.isFile) runCatching { temp.delete() }
                            }
                            lastPartialCheckpoint = elapsedMillis()
                            writeGeneration++
                            val postGen = writeGeneration
                            // Очищаем только зафиксированные буферы; дельты, пришедшие во время fsync, остаются в partials.
                            for ((id, rev) in capturedRevs) {
                                if (partialRevs[id] == rev) {
                                    partials.remove(id)
                                    partialRevs.remove(id)
                                }
                            }
                            recovering.retainAll(targetSnapshot.mapTo(mutableSetOf()) { it.id })
                            // Освобождаем diskWriting ДО публикации mutable.value, чтобы реентрантный observer не попал в self-wait.
                            diskWriting = false
                            (this@ChatRunJournal as Object).notifyAll()
                            mutable.value = targetSnapshot
                            // Если за время записи/публикации не пришли новые дельты и структурный commit не изменил поколение — завершаем.
                            if (writeGeneration == postGen && partials.isEmpty()) {
                                checkpointGeneration++
                                checkpointJob = null
                                shouldRetry = false
                            } else if (writeGeneration != postGen) {
                                shouldRetry = false
                            } else {
                                shouldRetry = true
                            }
                        }
                    } catch (error: IOException) {
                        if (temp.isFile) runCatching { temp.delete() }
                        if (!failureReported) {
                            LOGGER.log(Level.WARNING, "Chat checkpoint failed; retaining pending text for retry", error)
                            failureReported = true
                        }
                        shouldRetry = true
                    } catch (t: Throwable) {
                        if (temp.isFile) runCatching { temp.delete() }
                        if (generation == checkpointGeneration) {
                            checkpointJob = null
                        }
                        throw t
                    } finally {
                        if (diskWriting) {
                            diskWriting = false
                            (this@ChatRunJournal as Object).notifyAll()
                        }
                    }
                }
                if (!shouldRetry) break
                delay(CHECKPOINT_MILLIS)
            }
        }
        checkpointJob?.start()
    }

    private fun waitUntilDiskFreeLocked(isStructural: Boolean) {
        if (!diskWriting) return
        if (isStructural) structuralWaiters++
        try {
            var interrupted = false
            while (diskWriting) {
                try {
                    (this as Object).wait()
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        } finally {
            if (isStructural) structuralWaiters--
        }
    }

    private fun commit(buildValue: () -> List<SavedPrompt>, beforePublish: () -> Unit = {}) {
        commitInternal(buildValue, beforePublish)
    }

    private fun commitInternal(buildValue: () -> List<SavedPrompt>, beforePublish: () -> Unit = {}) {
        waitUntilDiskFreeLocked(isStructural = true)
        val value = buildValue()
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            java.io.FileOutputStream(temp).use { stream ->
                stream.write(json.encodeToString(value).toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            moveAtomicallyOrReplace(temp, file)
        } finally {
            if (temp.isFile) runCatching { temp.delete() }
        }
        if (partials.isNotEmpty()) lastPartialCheckpoint = elapsedMillis()
        writeGeneration++
        checkpointGeneration++
        checkpointJob?.cancel()
        checkpointJob = null
        partials.clear()
        partialRevs.clear()
        recovering.retainAll(value.mapTo(mutableSetOf()) { it.id })
        beforePublish()
        // Last operation: a synchronous observer may enqueue another request or delta here.
        mutable.value = value
    }

    companion object {
        private const val CHECKPOINT_MILLIS = 1_500L
        private val LOGGER = Logger.getLogger(ChatRunJournal::class.java.name)
        private fun moveAtomicallyOrReplace(temp: File, target: File) {
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
        private fun elapsedMillis() = System.nanoTime() / 1_000_000
        private fun forMessages(records: List<SavedPrompt>) = records.map {
            if (it.status in ACTIVE && it.partial.isNotEmpty()) it.copy(partial = "") else it
        }
        val ACTIVE = setOf(RunStatus.QUEUED, RunStatus.RUNNING)
        fun interruptedText() = Tr.t("Interrupted when the app stopped. You can retry this request.", "Запрос прерван при остановке приложения. Его можно повторить.")
    }
}
