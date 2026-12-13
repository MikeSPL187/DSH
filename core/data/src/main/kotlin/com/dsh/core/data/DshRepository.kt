package com.dsh.core.data

import com.dsh.core.protocol.parseHostJson
import com.dsh.core.model.BoundedLruCache
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ComposerStats
import com.dsh.core.model.GoalInfo
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.QueuedMessageInfo
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.TodoEntryInfo
import com.dsh.core.model.Tr
import com.dsh.core.model.WorkflowRunInfo
import com.dsh.core.model.resolvedBlocks
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.AttachmentImageRef
import com.dsh.core.protocol.ChangesDiffInfo
import com.dsh.core.protocol.ChangesSummaryInfo
import com.dsh.core.protocol.DshClientProtocol
import com.dsh.core.protocol.PresentedFileInfo
import com.dsh.core.protocol.PromptImagePart
import com.dsh.core.protocol.RemoteEvent
import com.dsh.core.protocol.RemoteResult
import com.dsh.core.protocol.SessionRawFrame
import com.dsh.core.protocol.SessionSearchHit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Данные приложения: Host (через [DshClientProtocol]) и локальный кэш Room.
 *
 * Сам репозиторий отвечает за сессии, сообщения, рабочие папки и открытую сессию,
 * а также разводит события Host по областям. Остальное — в областях:
 * [plugins], [account], [tasks], [terminals], [commands], [approvals], [hostSettings],
 * [speech], [translation].
 */
class DshRepository(
    internal val dao: DshDao,
    internal val client: DshClientProtocol,
    internal val scope: CoroutineScope,
) {
    internal val calls = HostCalls(client)

    val plugins = PluginsRepository(client, calls)
    val account = AccountRepository(client, calls)
    val tasks = TasksRepository(client, calls, scope)
    val terminals = TerminalRepository(client, calls)
    val commands = CommandsRepository(calls)
    val context = ContextRepository(calls)
    val approvals = ApprovalsRepository(client, scope)
    val hostSettings = HostSettingsRepository(client, calls)
    val speech = SpeechRepository(calls)
    val translation = TranslationRepository(calls)

    // ── Сессии ────────────────────────────────────────────────────────────────

    /** Сессии, известные Host (последний `session/list`), изолированно по `hostId` (DSH-041). */
    internal val _liveSessionsByHostFlow = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val liveSessionIdsFlow = MutableStateFlow<Set<String>>(emptySet())

    /** Сессии, в которых сейчас идёт ход, изолированно по `hostId` (DSH-041). */
    internal val _runningSessionsByHostFlow = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val runningSessionIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    val runStatesFlow = MutableStateFlow<Map<SessionKey, com.dsh.core.model.RunState>>(emptyMap())
    internal val _sessionEvents = MutableSharedFlow<Pair<String, RemoteEvent>>(extraBufferCapacity = 128)
    val sessionEvents: SharedFlow<Pair<String, RemoteEvent>> = _sessionEvents.asSharedFlow()

    /** Сессии, где ход закончился, пока пользователь смотрел другую, изолированно по `hostId` (DSH-041). */
    internal val _unreadSessionsByHostFlow = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val unreadSessionIdsFlow = MutableStateFlow<Set<String>>(emptySet())

    /** Модель каждой сессии из проекций `session/control`, ключуется по `SessionKey(hostId, sessionId)` (DSH-040). */
    internal val _sessionModelByKeyFlow = MutableStateFlow<Map<SessionKey, String>>(emptyMap())
    internal val _sessionModelFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    val sessionModelFlow: StateFlow<Map<String, String>> = _sessionModelFlow.asStateFlow()

    private val _sessionStatsByKeyFlow = MutableStateFlow<Map<SessionKey, ComposerStats>>(emptyMap())

    fun liveSessionIdsForHost(hostId: String): Flow<Set<String>> =
        _liveSessionsByHostFlow.map { it[hostId].orEmpty() }

    fun runningSessionIdsForHost(hostId: String): Flow<Set<String>> =
        _runningSessionsByHostFlow.map { it[hostId].orEmpty() }

    fun unreadSessionIdsForHost(hostId: String): Flow<Set<String>> =
        _unreadSessionsByHostFlow.map { it[hostId].orEmpty() }

    fun hasRunningSessionsOnAnyHost(): Boolean =
        runningSessionIdsFlow.value.isNotEmpty() || _runningSessionsByHostFlow.value.values.any { it.isNotEmpty() }

    fun sessionModelsForHost(hostId: String): Flow<Map<String, String>> =
        _sessionModelByKeyFlow.map { all ->
            buildMap { all.forEach { (k, v) -> if (k.hostId == hostId) put(k.sessionId, v) } }
        }

    /** Рабочие папки Host по порядку (`workspace/follow`). */
    internal val _hostWorkspacesFlow = MutableStateFlow<List<HostWorkspaceInfo>>(emptyList())
    val hostWorkspacesFlow: StateFlow<List<HostWorkspaceInfo>> = _hostWorkspacesFlow.asStateFlow()
    internal val workspaceTree = WorkspaceTree()
    /** Host, чьи кадры workspace/follow собраны в [workspaceTree]: его наборы закреплений не применяются к другим Host. */
    @Volatile internal var workspaceTreeHost: String? = null
    internal var workspaceRefreshJob: Job? = null

    fun getSessions(hostId: String): Flow<List<SessionInfo>> =
        dao.getSessionsForHost(hostId).map { entities -> entities.map { it.toSessionInfo() } }

    suspend fun refreshSessions(hostId: String) {
        val sessions = (client.listSessions(hostId) as? RemoteResult.Success)?.data ?: return
        setHostLiveSessionsImpl(hostId, sessions.map { it.sessionId }.toSet())
        val running = sessions.filter { it.status == "running" }.map { it.sessionId }.toSet()
        setHostRunningSessionsImpl(hostId, running)
        _sessionEvents.emit(hostId to RemoteEvent.SessionCatalog(running))
        upsertSessions(hostId, sessions)
        pruneRemovedHostSessionsImpl(hostId, sessions)
    }

    /**
     * Записать сессии от Host поверх кэша, не теряя того, чего в ответе Host нет: закрепление и архив
     * (их ведёт workspace/follow), модель, курсор истории `lastSeq`, а при пустом названии — локальное.
     * Простая замена строки обнуляла бы всё это при каждом обновлении списка.
     */
    /** Кэш последних аргументов инструментов по `(SessionKey, callId)` для fail-closed оценки риска. */
    internal val recentToolArgs = BoundedLruCache<Pair<SessionKey, String>, String>(maxSize = 256)

    /** Кэш `requestId` сообщений пользователя по `(hostId, sessionId, messageId)` для дедупликации оптимистичных и серверных записей. */
    internal val messageRequestIds = BoundedLruCache<Triple<String, String, String>, String>(maxSize = 512)

    /** Кэш `workspacePath` по `(hostId, sessionId)` для привязки гранулярных правил к проекту. */
    private val sessionWorkspaces = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun findToolArgs(hostId: String, sessionId: String?, callId: String?): String? {
        if (callId.isNullOrBlank()) return null
        if (!sessionId.isNullOrBlank()) {
            recentToolArgs.get(SessionKey(hostId, sessionId) to callId)?.let { return it }
        }
        return recentToolArgs.get(SessionKey(hostId, "*") to callId)
    }

    fun sessionProjectKey(hostId: String, sessionId: String?): String? {
        if (sessionId.isNullOrBlank()) return null
        return sessionWorkspaces["$hostId\u0000$sessionId"]
    }

    internal fun recordToolArgs(message: ChatMessage) = recordToolArgsImpl(message)

    internal suspend fun upsertSessions(hostId: String, sessions: List<SessionInfo>) {
        if (sessions.isEmpty()) return
        sessions.forEach { session ->
            session.workspacePath?.takeIf { it.isNotBlank() }?.let { ws ->
                sessionWorkspaces["$hostId\u0000${session.sessionId}"] = ws
            }
        }
        val cached = dao.getSessionsForHost(hostId).first().associateBy { it.sessionId }
        // Наборы Host из workspace/follow могли прийти раньше, чем строка сессии появилась в кэше:
        // тогда их UPDATE ничего не изменил, и при вставке отметки берутся из них (R2-03).
        val tree = workspaceTree.takeIf { workspaceTreeHost == hostId }
        val pinned = tree?.pinnedSessionIds
        val archived = tree?.archivedSessionIds
        dao.insertSessions(sessions.map { session ->
            session.mergedInto(cached[session.sessionId]).let { row ->
                row.copy(
                    pinned = pinned?.let { if (row.sessionId in it) 1 else 0 } ?: row.pinned,
                    archived = archived?.let { if (row.sessionId in it) 1 else 0 } ?: row.archived,
                )
            }
        })
    }

    suspend fun createSession(
        hostId: String,
        title: String,
        workspacePath: String?,
        agentPreset: String? = null,
    ): Result<SessionInfo> =
        client.createSession(hostId, title, workspacePath, agentPreset).toResult().onSuccess { session ->
            addHostLiveSessionImpl(hostId, session.sessionId)
            dao.insertSessions(listOf(session.toEntity(archived = false, pinned = false)))
        }

    /** Переименовать сессию (`session/rename`). */
    suspend fun renameSession(hostId: String, sessionId: String, title: String): Boolean =
        sessionCall(hostId, "session/rename", buildJsonObject {
            put("sessionId", sessionId)
            put("title", title)
        })

    /**
     * Ветвить сессию (`session/fork`) с последнего полного хода или с [atSeq].
     * @return id новой сессии; null — Host отказал.
     */
    suspend fun forkSession(hostId: String, sessionId: String, atSeq: Int? = null): String? {
        val args = buildJsonObject {
            put("request", buildJsonObject {
                put("sessionId", sessionId)
                if (atSeq != null) put("atSeq", atSeq)
            })
        }
        val newSessionId = (calls.value(hostId, "session/fork", args) as? JsonObject)?.str("sessionId")
        if (newSessionId != null) refreshSessions(hostId)
        return newSessionId
    }

    /** Закрепить или открепить сессию (`workspace/pinSession` / `unpinSession`). */
    suspend fun setSessionPinned(hostId: String, sessionId: String, pinned: Boolean): Boolean =
        sessionCall(
            hostId,
            if (pinned) "workspace/pinSession" else "workspace/unpinSession",
            buildJsonObject { put("sessionId", sessionId) },
        )

    /** Архивировать сессию или вернуть из архива (`workspace/archiveSession` / `unarchiveSession`). */
    suspend fun setSessionArchived(hostId: String, sessionId: String, archived: Boolean): Boolean {
        val method = if (archived) "workspace/archiveSession" else "workspace/unarchiveSession"
        val ok = calls.ok(hostId, method, requestOf(buildJsonObject { put("sessionId", sessionId) }))
        if (ok) {
            // `session/list` архивных сессий не возвращает — локальную строку надо отметить
            // самим, иначе фильтр «Скрыть архивные» не увидит изменения.
            dao.updateSessionArchived(hostId, sessionId, if (archived) 1 else 0)
            refreshSessions(hostId)
        }
        return ok
    }

    /** Поиск сессий по содержимому (`session/search`). */
    suspend fun searchSessions(hostId: String, query: String): List<SessionSearchHit> =
        (client.searchSessions(hostId, query) as? RemoteResult.Success)?.data.orEmpty()

    suspend fun selectModel(
        hostId: String,
        sessionId: String,
        model: String,
        provider: String? = null,
        reasoningEffort: String? = null,
        displayName: String? = null,
    ): Result<Unit> =
        // Кэш меняется только после согласия Host: при ошибке остаётся прежняя модель.
        client.selectModel(hostId, sessionId, model, provider, reasoningEffort).toResult()
            .map { }
            .onSuccess {
                val qualified = if (!provider.isNullOrBlank()) "$provider/$model" else (displayName ?: model)
                dao.updateSessionModel(hostId, sessionId, qualified)
            }

    /**
     * Выбрать пресет прав сессии; true — Host его принял. Локально пресет сохраняется только после
     * ответа Host: экран не должен показывать права, которых у сессии на самом деле нет.
     */
    suspend fun selectPermissionPreset(hostId: String, sessionId: String, preset: String): Boolean {
        val result = client.selectPermissionPreset(hostId, sessionId, preset)
        val accepted = result is com.dsh.core.protocol.RemoteResult.Success && result.data
        if (accepted) dao.updateSessionPermission(hostId, sessionId, preset)
        return accepted
    }

    /**
     * Остановить ход. Сессия перестаёт считаться идущей только после согласия Host: при сбое
     * агент продолжает работать, и «Агент работает» не должен пропасть.
     */
    suspend fun cancelSession(hostId: String, sessionId: String, stopJobsSince: Long? = null): Boolean {
        val stopped = client.cancelSession(hostId, sessionId)
        if (stopped) removeHostRunningSessionImpl(hostId, sessionId)
        if (stopped && stopJobsSince != null) return tasks.cancelRunJobs(hostId, sessionId, stopJobsSince)
        return stopped
    }

    /** Ответ на вопрос агента в ходе работы; false — Host не принял ответ (G-22), вопрос остаётся открытым. */
    suspend fun answerUserQuestion(hostId: String, sessionId: String, callId: String, questionId: String, selected: String): Boolean =
        client.answerUserQuestion(hostId, sessionId, callId, questionId, selected)

    fun getStatsForSession(hostId: String, sessionId: String): Flow<ComposerStats> =
        _sessionStatsByKeyFlow.map { it[SessionKey(hostId, sessionId)] ?: ComposerStats() }

    fun getStatsForSession(sessionId: String): Flow<ComposerStats> =
        _sessionStatsByKeyFlow.map { map ->
            val preferred = viewedHostId ?: activeSubscribedHostId
            if (preferred != null) map[SessionKey(preferred, sessionId)] ?: ComposerStats()
            else map.entries.lastOrNull { it.key.sessionId == sessionId }?.value ?: ComposerStats()
        }

    suspend fun refreshSessionStats(hostId: String, sessionId: String) {
        val stats = (client.getSessionStats(hostId, sessionId) as? RemoteResult.Success)?.data ?: return
        _sessionStatsByKeyFlow.update { it + (SessionKey(hostId, sessionId) to stats) }
    }

    /** Вызов Host над сессией; true — только при `ok: true` (G-11: HTTP 200 с отказом — не успех). */
    private suspend fun sessionCall(hostId: String, method: String, request: JsonObject): Boolean {
        val ok = calls.ok(hostId, method, requestOf(request))
        if (ok) refreshSessions(hostId)
        return ok
    }

    // ── Рабочие папки ─────────────────────────────────────────────────────────

    /** Зарегистрировать папку как рабочую (`workspace/create`). */
    suspend fun createWorkspace(hostId: String, path: String): Boolean =
        calls.ok(hostId, "workspace/create", requestOf(buildJsonObject { put("path", path) }))

    /** Снять регистрацию рабочей папки, не удаляя её (`workspace/delete`). */
    suspend fun deleteWorkspace(hostId: String, workspaceId: String): Boolean =
        calls.ok(hostId, "workspace/delete", requestOf(buildJsonObject { put("workspaceId", workspaceId) }))

    suspend fun workspaceRename(hostId: String, workspaceId: String, title: String): Result<Unit> =
        calls.valueOrThrow(hostId, "workspace/rename", requestOf(buildJsonObject {
            put("workspaceId", workspaceId)
            put("title", title)
        })).map { }

    /** Обновляет пути сессий в Room после переименования папки проекта (гостевой `/workspace/<name>` и хостовый путь). */
    suspend fun renameWorkspacePaths(
        hostId: String,
        oldName: String,
        newName: String,
        oldPath: String,
        newPath: String,
    ) {
        if (oldName.isNotBlank() && newName.isNotBlank() && oldName != newName) {
            dao.updateSessionsWorkspacePath(hostId, "/workspace/$oldName", "/workspace/$newName")
        }
        if (oldPath.isNotBlank() && newPath.isNotBlank() && oldPath != newPath) {
            dao.updateSessionsWorkspacePath(hostId, oldPath, newPath)
        }
    }

    /** Переставить рабочую папку перед [beforeWorkspaceId] (null — в конец) (`workspace/insertBefore`). */
    suspend fun moveWorkspace(hostId: String, workspaceId: String, beforeWorkspaceId: String?): Boolean =
        calls.ok(hostId, "workspace/insertBefore", requestOf(buildJsonObject {
            put("workspaceId", workspaceId)
            if (beforeWorkspaceId != null) put("beforeWorkspaceId", beforeWorkspaceId)
        }))

    // ── Сообщения ─────────────────────────────────────────────────────────────

    internal val _doneMessages = MutableSharedFlow<ChatMessage>(extraBufferCapacity = 256)

    /** Готовые сообщения всех сессий, включая вызовы инструментов: по ним ведётся журнал вызовов. */
    val doneMessages: SharedFlow<ChatMessage> = _doneMessages.asSharedFlow()

    internal val _messageWindowBySession = MutableStateFlow<Map<SessionKey, Int>>(emptyMap())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getMessages(hostId: String, sessionId: String): Flow<List<ChatMessage>> =
        _messageWindowBySession
            .map { it[SessionKey(hostId, sessionId)] ?: MESSAGE_WINDOW }
            .distinctUntilChanged()
            .flatMapLatest { limit ->
                dao.getMessages(hostId, sessionId, limit).map { entities -> cleanAndMapMessagesImpl(entities) }
            }

    /** Прочитать всю историю сессии из Room без ограничения окна 1500 записей (для экспорта ShareSession, DSH-047). */
    suspend fun getAllMessagesOnce(hostId: String, sessionId: String): List<ChatMessage> =
        withContext(Dispatchers.IO) {
            cleanAndMapMessagesImpl(dao.getAllSessionMessagesOnce(hostId, sessionId))
        }

    /** Первая строка последнего ответа агента по каждой сессии, без разметки Markdown и без рассуждений. */
    fun sessionPreviews(hostId: String): Flow<Map<String, String>> =
        dao.lastAssistantMessages(hostId).map { rows ->
            rows.mapNotNull { row ->
                val visible = MessageBlocksCodec.visibleTextFromRaw(row.content, MessageRole.ASSISTANT)
                val line = visible.lineSequence()
                    .map { it.replace(MARKDOWN_MARKS, "").replace(MARKDOWN_LINK, "$1").trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("```") }
                line?.let { row.sessionId to it.take(120) }
            }.toMap()
        }

    /**
     * Отправить сообщение и дождаться ответа Host. В историю оно попадёт, когда Host проиграет
     * его обратно (`user/message` после claim): своя оптимистичная запись дала бы дубль с другим id.
     * Мгновенный пузырь показывает вызывающий; при отказе он же оставляет сообщение с «Повторить» —
     * текст и вложения пользователя не теряются.
     */
    suspend fun sendMessage(
        hostId: String,
        sessionId: String,
        content: String,
        images: List<PromptImagePart> = emptyList(),
        requestId: String = java.util.UUID.randomUUID().toString(),
    ): Result<Unit> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        dao.touchSession(hostId, sessionId, System.currentTimeMillis())
        client.sendMessage(hostId, sessionId, content, images, requestId).toResult().map { }
    }

    /**
     * Убрать из локального кэша сообщения удалённых сессий и всё старше [MESSAGE_KEEP] последних в сессии (G-17).
     * Это только кэш: история остаётся у Host и догружается прокруткой.
     */
    suspend fun pruneMessageCache() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runSuspendCatching {
            dao.deleteOrphanMessages()
            dao.sessionsWithMoreMessagesThan(MESSAGE_KEEP).forEach { dao.trimSessionMessages(it.hostId, it.sessionId, MESSAGE_KEEP) }
        }
    }

    /**
     * Догрузить более раннюю историю (при прокрутке к началу); ждёт фиксации пакета в Room до возврата
     * и расширяет окно отображения сессии сверх 1500 записей (DSH-043, DSH-047, DSH-048).
     */
    suspend fun loadOlderMessages(hostId: String, sessionId: String): Boolean {
        val key = SessionKey(hostId, sessionId)
        val res = client.loadOlderHistoryPage(hostId, sessionId) { batch ->
            persistHistoryBatchImpl(hostId, batch)
        }
        val currentLimit = _messageWindowBySession.value[key] ?: MESSAGE_WINDOW
        if (currentLimit < MAX_EXPANDED_MESSAGE_WINDOW) {
            _messageWindowBySession.update { it + (key to (currentLimit + MESSAGE_WINDOW).coerceAtMost(MAX_EXPANDED_MESSAGE_WINDOW)) }
        }
        return (res as? RemoteResult.Success)?.data ?: false
    }

    /** Полный результат догрузки истории (отличает сетевой сбой от конца истории, DSH-048). */
    suspend fun loadOlderMessagesResult(hostId: String, sessionId: String): Result<Boolean> {
        val key = SessionKey(hostId, sessionId)
        val res = client.loadOlderHistoryPage(hostId, sessionId) { batch ->
            persistHistoryBatchImpl(hostId, batch)
        }
        if (res is RemoteResult.Success) {
            val currentLimit = _messageWindowBySession.value[key] ?: MESSAGE_WINDOW
            if (currentLimit < MAX_EXPANDED_MESSAGE_WINDOW) {
                _messageWindowBySession.update { it + (key to (currentLimit + MESSAGE_WINDOW).coerceAtMost(MAX_EXPANDED_MESSAGE_WINDOW)) }
            }
        }
        return res.toResult()
    }

    // ── Открытая сессия и посессионное состояние стримов/проекций ──────────────

    // Selection, per-session maps, and both stream buffers share one monitor; no cross-buffer lock ordering.
    internal val viewedSessionLock = Any()
    @Volatile internal var viewedHostId: String? = null
    @Volatile internal var viewedSessionId: String? = null
    internal val transientBySession = LinkedHashMap<SessionKey, SessionTransientState>(32, 0.75f, true)

    /** Текст ответа, который печатается сейчас (база при переподключении + живые фрагменты). */
    internal val streamingText = StreamingTextBuffer(scope, viewedSessionLock)
    val streamingTextFlow: StateFlow<String> = streamingText.snapshots

    /** Рассуждение, которое печатается сейчас. */
    internal val streamingReasoning = StreamingTextBuffer(scope, viewedSessionLock)
    val streamingReasoningFlow: StateFlow<String> = streamingReasoning.snapshots

    /** План агента (проекция `todos`). */
    internal val _todosFlow = MutableStateFlow<List<TodoEntryInfo>>(emptyList())
    val todosFlow: StateFlow<List<TodoEntryInfo>> = _todosFlow.asStateFlow()

    /** Субагенты открытой сессии (проекция `subagentCatalog`). */
    internal val _subagentsFlow = MutableStateFlow<List<com.dsh.core.model.SubagentInfo>>(emptyList())
    val subagentsFlow: StateFlow<List<com.dsh.core.model.SubagentInfo>> = _subagentsFlow.asStateFlow()

    /** Цель сессии (проекция `goal`). */
    internal val _goalFlow = MutableStateFlow<GoalInfo?>(null)
    val goalFlow: StateFlow<GoalInfo?> = _goalFlow.asStateFlow()

    /** Сообщения, отправленные во время хода, — ждут следующего (проекция `inbox`). */
    internal val _queuedMessagesFlow = MutableStateFlow<List<QueuedMessageInfo>>(emptyList())
    val queuedMessagesFlow: StateFlow<List<QueuedMessageInfo>> = _queuedMessagesFlow.asStateFlow()

    /** Изменения файлов за последний ход (`workspace/changes` + `changes.summary`). */
    internal val _changesFlow = MutableStateFlow<ChangesSummaryInfo?>(null)
    val changesFlow: StateFlow<ChangesSummaryInfo?> = _changesFlow.asStateFlow()
    internal var changesSeq: Long = 0L

    /** Файлы — результат хода (`deliverables/presented`). */
    internal val _deliverablesFlow = MutableStateFlow<List<PresentedFileInfo>>(emptyList())
    val deliverablesFlow: StateFlow<List<PresentedFileInfo>> = _deliverablesFlow.asStateFlow()

    /** Запуски workflow по `SessionKey(hostId, sessionId)`, в порядке создания (DSH-040). */
    internal val _workflowRunsByKeyFlow = MutableStateFlow<Map<SessionKey, List<WorkflowRunInfo>>>(emptyMap())
    val workflowRunsByKeyFlow: StateFlow<Map<SessionKey, List<WorkflowRunInfo>>> = _workflowRunsByKeyFlow.asStateFlow()
    internal val _workflowRunsFlow = MutableStateFlow<Map<String, List<WorkflowRunInfo>>>(emptyMap())
    val workflowRunsFlow: StateFlow<Map<String, List<WorkflowRunInfo>>> = _workflowRunsFlow.asStateFlow()

    fun workflowRunsForSession(hostId: String, sessionId: String?): Flow<List<WorkflowRunInfo>> =
        _workflowRunsByKeyFlow.map { all ->
            if (sessionId.isNullOrBlank()) emptyList() else all[SessionKey(hostId, sessionId)].orEmpty()
        }

    /** Картинки в сообщениях пользователя по id сообщения. */
    internal val _messageImagesFlow = MutableStateFlow<Map<String, List<AttachmentImageRef>>>(emptyMap())
    val messageImagesFlow: StateFlow<Map<String, List<AttachmentImageRef>>> = _messageImagesFlow.asStateFlow()

    /** Оценки ответов по id сообщения. */
    internal val _messageFeedbackFlow = MutableStateFlow<Map<String, MessageFeedbackInfo>>(emptyMap())
    val messageFeedbackFlow: StateFlow<Map<String, MessageFeedbackInfo>> = _messageFeedbackFlow.asStateFlow()

    /** Открыть сессию: `session/follow` проигрывает историю и результаты, плюс оценки ответов. */
    fun watchSession(hostId: String, sessionId: String) {
        client.followSession(hostId, sessionId)
        scope.launch(Dispatchers.IO) { refreshMessageFeedback(hostId, sessionId) }
    }

    /** Отписаться от `session/follow` для сессии (DSH-045). */
    fun unwatchSession(hostId: String, sessionId: String) {
        client.unfollowSession(hostId, sessionId)
    }

    /** Пользователь смотрит сессию [sessionId] (совместимость без hostId). */
    fun markSessionViewed(sessionId: String?) = markSessionViewedInternal(hostId = null, sessionId = sessionId)

    /** Пользователь смотрит сессию ([hostId], [sessionId]): мгновенно восстанавливает накопленные стримы и проекции. */
    fun markSessionViewed(hostId: String, sessionId: String?) =
        markSessionViewedInternal(hostId = hostId, sessionId = sessionId)

    private fun markSessionViewedInternal(hostId: String?, sessionId: String?) = synchronized(viewedSessionLock) {
        val changed = hostId != viewedHostId || sessionId != viewedSessionId
        viewedHostId = hostId
        viewedSessionId = sessionId
        if (changed) {
            val restored = resolveTransientStateLocked(hostId, sessionId)
            if (restored != null && sessionId != null) {
                streamingText.restore(restored.streamText.toString())
                streamingReasoning.restore(restored.streamReasoning.toString())
                _todosFlow.value = restored.todos
                _goalFlow.value = restored.goal
                _subagentsFlow.value = restored.subagents
                _deliverablesFlow.value = restored.deliverables
                _changesFlow.value = restored.changes
                changesSeq = restored.changesSeq
                _queuedMessagesFlow.value = restored.queuedMessages
                _messageFeedbackFlow.value = restored.messageFeedback
                _messageImagesFlow.value = restored.messageImages
                _workflowRunsFlow.value = if (restored.workflowRuns.isEmpty()) emptyMap() else mapOf(sessionId to restored.workflowRuns)
            } else {
                streamingText.clear()
                streamingReasoning.clear()
                _todosFlow.value = emptyList()
                _goalFlow.value = null
                _subagentsFlow.value = emptyList()
                _deliverablesFlow.value = emptyList()
                _changesFlow.value = null
                changesSeq = 0L
                _queuedMessagesFlow.value = emptyList()
                _messageFeedbackFlow.value = emptyMap()
                _messageImagesFlow.value = emptyMap()
                _workflowRunsFlow.value = emptyMap()
            }
        }
        if (sessionId != null) removeHostUnreadSessionImpl(hostId, sessionId)
    }

    private fun resolveTransientStateLocked(hostId: String?, sessionId: String?): SessionTransientState? {
        if (sessionId == null) return null
        if (hostId != null) return transientBySession[SessionKey(hostId, sessionId)]
        var matched: SessionTransientState? = null
        for ((key, state) in transientBySession) {
            if (key.sessionId == sessionId) matched = state
        }
        return matched
    }

    internal fun stateForLocked(key: SessionKey): SessionTransientState {
        transientBySession[key]?.let { return it }
        val created = SessionTransientState()
        transientBySession[key] = created
        trimTransientStatesLocked()
        return created
    }

    private fun trimTransientStatesLocked() {
        if (transientBySession.size <= MAX_SESSION_TRANSIENT_STATES) return
        val runningByHost = _runningSessionsByHostFlow.value
        val activeRunning = runningSessionIdsFlow.value
        val it = transientBySession.entries.iterator()
        while (transientBySession.size > MAX_SESSION_TRANSIENT_STATES && it.hasNext()) {
            val (key, _) = it.next()
            val isViewed = matchesViewedLocked(key.hostId, key.sessionId)
            val isRunning = key.sessionId in runningByHost[key.hostId].orEmpty() ||
                (activeSubscribedHostId == key.hostId && key.sessionId in activeRunning)
            if (!isViewed && !isRunning) {
                it.remove()
            }
        }
    }

    internal fun matchesViewedLocked(hostId: String, sessionId: String): Boolean {
        if (viewedSessionId != sessionId) return false
        val expectedHost = viewedHostId
        return expectedHost == null || expectedHost == hostId
    }

    internal fun appendBounded(sb: StringBuilder, delta: String, baseline: Boolean) {
        if (baseline) sb.setLength(0)
        sb.append(delta)
        if (sb.length > MAX_STREAM_BUFFER_CHARS) {
            sb.delete(0, sb.length - MAX_STREAM_BUFFER_CHARS)
        }
    }

    /** Изменить сообщение в очереди (`session/updateQueue`). */
    suspend fun updateQueue(hostId: String, sessionId: String, itemId: String, action: String, text: String? = null): Boolean =
        updateQueueImpl(hostId, sessionId, itemId, action, text)

    /** Текущий `seq` изменений файлов для сессии ([hostId], [sessionId]) (DSH-065). */
    fun currentChangesSeq(hostId: String, sessionId: String): Long = synchronized(viewedSessionLock) {
        transientBySession[SessionKey(hostId, sessionId)]?.changesSeq
            ?: if (matchesViewedLocked(hostId, sessionId)) changesSeq else 0L
    }

    /** Построчное сравнение файла [index] из последних изменений (`changes.diff`). */
    suspend fun loadChangeDiff(hostId: String, sessionId: String, index: Int): ChangesDiffInfo? =
        loadChangeDiffImpl(hostId, sessionId, index)

    /** Байты принятой Host картинки (`session/attachment`, base64). */
    suspend fun loadAttachmentImage(hostId: String, sessionId: String, attachmentId: String): ByteArray? =
        loadAttachmentImageImpl(hostId, sessionId, attachmentId)

    /** ZIP с журналом сессии (`session.export`). */
    suspend fun exportSessionLog(hostId: String, sessionId: String): ByteArray? =
        (client.downloadSessionExport(hostId, sessionId) as? RemoteResult.Success)?.data

    /** Потоково выгрузить ZIP с журналом сессии в файл (`session.export`). */
    suspend fun exportSessionLogToFile(hostId: String, sessionId: String, targetFile: java.io.File): Result<Long> =
        client.downloadSessionExportToFile(hostId, sessionId, targetFile).toResult()

    /** Последние сырые кадры сессии (диагностика) с явным hostId (DSH-040). */
    fun rawSessionFrames(hostId: String, sessionId: String): List<SessionRawFrame> = client.rawSessionFrames(hostId, sessionId)

    fun rawSessionFrames(sessionId: String): List<SessionRawFrame> = client.rawSessionFrames(sessionId)

    /** Полоса модов Claude Code сессии: снимок на каждую перерисовку. */
    fun claudeCodeBand(hostId: String, sessionId: String): Flow<ClaudeCodeBandSnapshot?> =
        claudeCodeBandImpl(hostId, sessionId)

    /** Нажать кнопку на полосе модов. */
    suspend fun pressClaudeCodeBand(hostId: String, sessionId: String, generation: Long, actionId: String): Result<ClaudeCodeBandSnapshot?> =
        pressClaudeCodeBandImpl(hostId, sessionId, generation, actionId)

    /** Оценить ответ (`messageFeedback/put` / `delete`). */
    suspend fun rateMessage(hostId: String, sessionId: String, messageId: String, rating: String?, note: String?): Boolean =
        rateMessageImpl(hostId, sessionId, messageId, rating, note)

    suspend fun refreshMessageFeedback(hostId: String, sessionId: String) =
        refreshMessageFeedbackImpl(hostId, sessionId)

    // ── События Host ──────────────────────────────────────────────────────────

    internal val subscriptionLock = Any()
    @Volatile internal var activeSubscribedHostId: String? = null
    internal val hostSubscriptionJobs = mutableListOf<Job>()

    /** Подписаться на все потоки событий активного Host (отменяя подписки предыдущего Host). */
    fun subscribeRemoteEvents(hostId: String) = subscribeRemoteEventsImpl(hostId)

    internal fun clearStreaming() {
        streamingText.clear()
        streamingReasoning.clear()
    }

    /** Эфемерный `/btw` поток без записи в историю сессии (`session/btw`). */
    fun streamBtw(
        hostId: String,
        sessionId: String,
        prompt: String,
        maxTokens: Int = 1024,
    ): kotlinx.coroutines.flow.Flow<com.dsh.core.protocol.SessionBtwChunk> =
        client.streamBtw(hostId, sessionId, prompt, maxTokens)

    private companion object {
        const val MAX_SESSION_TRANSIENT_STATES = 32
        const val MAX_STREAM_BUFFER_CHARS = 256 * 1024
        const val MAX_EXPANDED_MESSAGE_WINDOW = 30_000
        val MARKDOWN_MARKS = Regex("[*_`#>]+")
        val MARKDOWN_LINK = Regex("\\[([^\\]]*)]\\((?:[^()]|\\([^()]*\\))*\\)")
    }
}
