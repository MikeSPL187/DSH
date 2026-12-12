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
import kotlinx.coroutines.flow.first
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
    private val dao: DshDao,
    private val client: DshClientProtocol,
    private val scope: CoroutineScope,
) {
    private val calls = HostCalls(client)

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

    /** Сессии, известные Host (последний `session/list`). */
    val liveSessionIdsFlow = MutableStateFlow<Set<String>>(emptySet())

    /** Сессии, в которых сейчас идёт ход. */
    val runningSessionIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    val runStatesFlow = MutableStateFlow<Map<SessionKey, com.dsh.core.model.RunState>>(emptyMap())
    private val _sessionEvents = MutableSharedFlow<Pair<String, RemoteEvent>>(extraBufferCapacity = 128)
    val sessionEvents: SharedFlow<Pair<String, RemoteEvent>> = _sessionEvents.asSharedFlow()


    /** Сессии, где ход закончился, пока пользователь смотрел другую. */
    val unreadSessionIdsFlow = MutableStateFlow<Set<String>>(emptySet())

    /** Модель каждой сессии из проекций `session/control`. */
    private val _sessionModelFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    val sessionModelFlow: StateFlow<Map<String, String>> = _sessionModelFlow.asStateFlow()

    private val _sessionStatsFlow = MutableStateFlow<Map<String, ComposerStats>>(emptyMap())

    /** Рабочие папки Host по порядку (`workspace/follow`). */
    private val _hostWorkspacesFlow = MutableStateFlow<List<HostWorkspaceInfo>>(emptyList())
    val hostWorkspacesFlow: StateFlow<List<HostWorkspaceInfo>> = _hostWorkspacesFlow.asStateFlow()
    private val workspaceTree = WorkspaceTree()
    /** Host, чьи кадры workspace/follow собраны в [workspaceTree]: его наборы закреплений не применяются к другим Host. */
    @Volatile private var workspaceTreeHost: String? = null
    private var workspaceRefreshJob: Job? = null

    fun getSessions(hostId: String): Flow<List<SessionInfo>> =
        dao.getSessionsForHost(hostId).map { entities ->
            entities.map { entity ->
                SessionInfo(
                    hostId = entity.hostId,
                    sessionId = entity.sessionId,
                    title = entity.title ?: Tr.t("Untitled session", "Сессия без названия"),
                    workspacePath = entity.workspacePath,
                    status = entity.status ?: "idle",
                    updatedAt = entity.updatedAt ?: System.currentTimeMillis(),
                    archived = entity.archived != 0,
                    pinned = entity.pinned != 0,
                    model = entity.model,
                    permissionPreset = entity.permissionPreset,
                )
            }
        }

    suspend fun refreshSessions(hostId: String) {
        val sessions = (client.listSessions(hostId) as? RemoteResult.Success)?.data ?: return
        liveSessionIdsFlow.value = sessions.map { it.sessionId }.toSet()
        val running = sessions.filter { it.status == "running" }.map { it.sessionId }.toSet()
        runningSessionIdsFlow.value = running
        _sessionEvents.emit(hostId to RemoteEvent.SessionCatalog(running))
        upsertSessions(hostId, sessions)
    }

    /**
     * Записать сессии от Host поверх кэша, не теряя того, чего в ответе Host нет: закрепление и архив
     * (их ведёт workspace/follow), модель, курсор истории `lastSeq`, а при пустом названии — локальное.
     * Простая замена строки обнуляла бы всё это при каждом обновлении списка.
     */
    /** Кэш последних аргументов инструментов по `(SessionKey, callId)` для fail-closed оценки риска. */
    private val recentToolArgs = BoundedLruCache<Pair<SessionKey, String>, String>(maxSize = 256)

    /** Кэш `requestId` сообщений пользователя по `(hostId, sessionId, messageId)` для дедупликации оптимистичных и серверных записей. */
    private val messageRequestIds = BoundedLruCache<Triple<String, String, String>, String>(maxSize = 512)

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

    private fun recordToolArgs(message: ChatMessage) {
        if (message.role != MessageRole.TOOL) return
        val sessionKey = SessionKey(message.hostId, message.sessionId)
        val wildcardKey = SessionKey(message.hostId, "*")
        for (block in message.resolvedBlocks()) {
            when (block) {
                is MessageBlock.ToolCall -> if (block.callId.isNotBlank() && block.arguments.isNotBlank()) {
                    recentToolArgs.put(sessionKey to block.callId, block.arguments)
                    recentToolArgs.put(wildcardKey to block.callId, block.arguments)
                }
                is MessageBlock.ToolResult -> if (block.callId.isNotBlank() && block.arguments.isNotBlank()) {
                    recentToolArgs.put(sessionKey to block.callId, block.arguments)
                    recentToolArgs.put(wildcardKey to block.callId, block.arguments)
                }
                else -> Unit
            }
        }
    }

    private suspend fun upsertSessions(hostId: String, sessions: List<SessionInfo>) {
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
            liveSessionIdsFlow.update { it + session.sessionId }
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
            .onSuccess { dao.updateSessionModel(hostId, sessionId, displayName ?: model) }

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
        if (stopped) runningSessionIdsFlow.update { it - sessionId }
        if (stopped && stopJobsSince != null) return tasks.cancelRunJobs(hostId, sessionId, stopJobsSince)
        return stopped
    }

    /** Ответ на вопрос агента в ходе работы; false — Host не принял ответ (G-22), вопрос остаётся открытым. */
    suspend fun answerUserQuestion(hostId: String, sessionId: String, callId: String, questionId: String, selected: String): Boolean =
        client.answerUserQuestion(hostId, sessionId, callId, questionId, selected)

    fun getStatsForSession(sessionId: String): Flow<ComposerStats> =
        _sessionStatsFlow.map { it[sessionId] ?: ComposerStats() }

    suspend fun refreshSessionStats(hostId: String, sessionId: String) {
        val stats = (client.getSessionStats(hostId, sessionId) as? RemoteResult.Success)?.data ?: return
        _sessionStatsFlow.update { it + (sessionId to stats) }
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

    private val _doneMessages = MutableSharedFlow<ChatMessage>(extraBufferCapacity = 256)

    /** Готовые сообщения всех сессий, включая вызовы инструментов: по ним ведётся журнал вызовов. */
    val doneMessages: SharedFlow<ChatMessage> = _doneMessages.asSharedFlow()

    fun getMessages(hostId: String, sessionId: String): Flow<List<ChatMessage>> =
        dao.getMessages(hostId, sessionId).map { entities ->
            // Старые версии сохраняли служебные вставки Host и дубли «своё сообщение + эхо Host».
            val cleaned = entities.filterNot { entity ->
                entity.role == "USER" &&
                    isInjectedContextMessage(MessageBlocksCodec.visibleTextFromRaw(entity.contentJson, MessageRole.USER))
            }
            var previous: MessageEntity? = null
            val seenRequestIds = mutableSetOf<String>()
            cleaned.filter { entity ->
                val prev = previous
                val reqId = messageRequestIds.get(Triple(entity.hostId, entity.sessionId, entity.messageId))
                if (entity.role == "USER" && reqId != null && !seenRequestIds.add(reqId)) {
                    return@filter false
                }
                if (entity.role == "USER" && prev != null && prev.role == "USER") {
                    val prevReqId = messageRequestIds.get(Triple(prev.hostId, prev.sessionId, prev.messageId))
                    val sameRequest = (reqId != null && (reqId == prev.messageId || reqId == prevReqId)) ||
                        (prevReqId != null && prevReqId == entity.messageId)
                    if (sameRequest) {
                        return@filter false
                    }
                }
                previous = entity
                prev == null || !isLegacyEchoPair(prev, entity)
            }.map { entity ->
                val role = runCatching { MessageRole.valueOf(entity.role ?: "USER") }.getOrDefault(MessageRole.USER)
                val blocks = MessageBlocksCodec.decode(entity.contentJson, role)
                val visible = MessageBlocksCodec.visibleText(blocks)
                val reqId = messageRequestIds.get(Triple(entity.hostId, entity.sessionId, entity.messageId))
                ChatMessage(
                    hostId = entity.hostId,
                    sessionId = entity.sessionId,
                    messageId = entity.messageId,
                    role = role,
                    content = visible,
                    seq = entity.seq ?: 0L,
                    createdAt = entity.createdAt ?: System.currentTimeMillis(),
                    retryMessageId = reqId,
                    blocks = blocks,
                )
            }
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

        /** Догрузить более раннюю историю (при прокрутке к началу); false — истории больше нет. */
    suspend fun loadOlderMessages(hostId: String, sessionId: String): Boolean =
        (client.loadOlderHistory(hostId, sessionId) as? RemoteResult.Success)?.data ?: false

    // ── Открытая сессия и посессионное состояние стримов/проекций ──────────────

    private class SessionTransientState {
        val streamText = StringBuilder()
        val streamReasoning = StringBuilder()
        var todos: List<TodoEntryInfo> = emptyList()
        var goal: GoalInfo? = null
        var subagents: List<com.dsh.core.model.SubagentInfo> = emptyList()
        var queuedMessages: List<QueuedMessageInfo> = emptyList()
        var changesSeq: Long = 0L
        var changes: ChangesSummaryInfo? = null
        var deliverables: List<PresentedFileInfo> = emptyList()
        var workflowRuns: List<WorkflowRunInfo> = emptyList()
        var messageImages: Map<String, List<AttachmentImageRef>> = emptyMap()
        var messageFeedback: Map<String, MessageFeedbackInfo> = emptyMap()
    }

    // Selection, per-session maps, and both stream buffers share one monitor; no cross-buffer lock ordering.
    private val viewedSessionLock = Any()
    @Volatile private var viewedHostId: String? = null
    @Volatile private var viewedSessionId: String? = null
    private val transientBySession = LinkedHashMap<SessionKey, SessionTransientState>(32, 0.75f, true)

    /** Текст ответа, который печатается сейчас (база при переподключении + живые фрагменты). */
    private val streamingText = StreamingTextBuffer(scope, viewedSessionLock)
    val streamingTextFlow: StateFlow<String> = streamingText.snapshots

    /** Рассуждение, которое печатается сейчас. */
    private val streamingReasoning = StreamingTextBuffer(scope, viewedSessionLock)
    val streamingReasoningFlow: StateFlow<String> = streamingReasoning.snapshots

    /** План агента (проекция `todos`). */
    private val _todosFlow = MutableStateFlow<List<TodoEntryInfo>>(emptyList())
    val todosFlow: StateFlow<List<TodoEntryInfo>> = _todosFlow.asStateFlow()

    /** Субагенты открытой сессии (проекция `subagentCatalog`). */
    private val _subagentsFlow = MutableStateFlow<List<com.dsh.core.model.SubagentInfo>>(emptyList())
    val subagentsFlow: StateFlow<List<com.dsh.core.model.SubagentInfo>> = _subagentsFlow.asStateFlow()

    /** Цель сессии (проекция `goal`). */
    private val _goalFlow = MutableStateFlow<GoalInfo?>(null)
    val goalFlow: StateFlow<GoalInfo?> = _goalFlow.asStateFlow()

    /** Сообщения, отправленные во время хода, — ждут следующего (проекция `inbox`). */
    private val _queuedMessagesFlow = MutableStateFlow<List<QueuedMessageInfo>>(emptyList())
    val queuedMessagesFlow: StateFlow<List<QueuedMessageInfo>> = _queuedMessagesFlow.asStateFlow()

    /** Изменения файлов за последний ход (`workspace/changes` + `changes.summary`). */
    private val _changesFlow = MutableStateFlow<ChangesSummaryInfo?>(null)
    val changesFlow: StateFlow<ChangesSummaryInfo?> = _changesFlow.asStateFlow()
    private var changesSeq: Long = 0L

    /** Файлы — результат хода (`deliverables/presented`). */
    private val _deliverablesFlow = MutableStateFlow<List<PresentedFileInfo>>(emptyList())
    val deliverablesFlow: StateFlow<List<PresentedFileInfo>> = _deliverablesFlow.asStateFlow()

    /** Запуски workflow по сессиям, в порядке создания. */
    private val _workflowRunsFlow = MutableStateFlow<Map<String, List<WorkflowRunInfo>>>(emptyMap())
    val workflowRunsFlow: StateFlow<Map<String, List<WorkflowRunInfo>>> = _workflowRunsFlow.asStateFlow()

    /** Картинки в сообщениях пользователя по id сообщения. */
    private val _messageImagesFlow = MutableStateFlow<Map<String, List<AttachmentImageRef>>>(emptyMap())
    val messageImagesFlow: StateFlow<Map<String, List<AttachmentImageRef>>> = _messageImagesFlow.asStateFlow()

    /** Оценки ответов по id сообщения. */
    private val _messageFeedbackFlow = MutableStateFlow<Map<String, MessageFeedbackInfo>>(emptyMap())
    val messageFeedbackFlow: StateFlow<Map<String, MessageFeedbackInfo>> = _messageFeedbackFlow.asStateFlow()

    /** Открыть сессию: `session/follow` проигрывает историю и результаты, плюс оценки ответов. */
    fun watchSession(hostId: String, sessionId: String) {
        client.followSession(hostId, sessionId)
        scope.launch(Dispatchers.IO) { refreshMessageFeedback(hostId, sessionId) }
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
        if (sessionId != null) unreadSessionIdsFlow.update { it - sessionId }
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

    private fun stateForLocked(key: SessionKey): SessionTransientState {
        transientBySession[key]?.let { return it }
        val created = SessionTransientState()
        transientBySession[key] = created
        trimTransientStatesLocked()
        return created
    }

    private fun trimTransientStatesLocked() {
        if (transientBySession.size <= MAX_SESSION_TRANSIENT_STATES) return
        val running = runningSessionIdsFlow.value
        val it = transientBySession.entries.iterator()
        while (transientBySession.size > MAX_SESSION_TRANSIENT_STATES && it.hasNext()) {
            val (key, _) = it.next()
            val isViewed = matchesViewedLocked(key.hostId, key.sessionId)
            val isRunning = key.sessionId in running
            if (!isViewed && !isRunning) {
                it.remove()
            }
        }
    }

    private fun matchesViewedLocked(hostId: String, sessionId: String): Boolean {
        if (viewedSessionId != sessionId) return false
        val expectedHost = viewedHostId
        return expectedHost == null || expectedHost == hostId
    }

    private fun appendBounded(sb: StringBuilder, delta: String, baseline: Boolean) {
        if (baseline) sb.setLength(0)
        sb.append(delta)
        if (sb.length > MAX_STREAM_BUFFER_CHARS) {
            sb.delete(0, sb.length - MAX_STREAM_BUFFER_CHARS)
        }
    }

    /**
     * Изменить сообщение в очереди (`session/updateQueue`).
     * @param action `edit` (новый [text]), `remove` или `steer` (отправить в текущий ход).
     */
    suspend fun updateQueue(hostId: String, sessionId: String, itemId: String, action: String, text: String? = null): Boolean {
        val request = buildJsonObject {
            put("sessionId", sessionId)
            put("itemId", itemId)
            put("action", buildJsonObject {
                put("kind", action)
                if (action == "edit") {
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", text.orEmpty())
                        })
                    })
                }
            })
        }
        return calls.ok(hostId, "session/updateQueue", requestOf(request))
    }

    /** Построчное сравнение файла [index] из последних изменений (`changes.diff`). */
    suspend fun loadChangeDiff(hostId: String, sessionId: String, index: Int): ChangesDiffInfo? {
        val seq = synchronized(viewedSessionLock) {
            transientBySession[SessionKey(hostId, sessionId)]?.changesSeq ?: changesSeq
        }.takeIf { it > 0L } ?: return null
        return (client.fetchChangesDiff(hostId, sessionId, seq, index) as? RemoteResult.Success)?.data
    }

    /** Байты принятой Host картинки (`session/attachment`, base64). */
    suspend fun loadAttachmentImage(hostId: String, sessionId: String, attachmentId: String): ByteArray? {
        val request = buildJsonObject {
            put("sessionId", sessionId)
            put("attachmentId", attachmentId)
        }
        val value = calls.value(hostId, "session/attachment", requestOf(request)) as? JsonObject ?: return null
        val data = (value.takeIf { it["data"] != null } ?: value["value"] as? JsonObject ?: value).str("data")
            ?: return null
        return withContext(Dispatchers.Default) {
            runCatching { android.util.Base64.decode(data, android.util.Base64.DEFAULT) }.getOrNull()
        }
    }

    /** ZIP с журналом сессии (`session.export`). */
    suspend fun exportSessionLog(hostId: String, sessionId: String): ByteArray? =
        (client.downloadSessionExport(hostId, sessionId) as? RemoteResult.Success)?.data

    /** Потоково выгрузить ZIP с журналом сессии в файл (`session.export`). */
    suspend fun exportSessionLogToFile(hostId: String, sessionId: String, targetFile: java.io.File): Result<Long> =
        client.downloadSessionExportToFile(hostId, sessionId, targetFile).toResult()

    /** Последние сырые кадры сессии (диагностика). */
    fun rawSessionFrames(sessionId: String): List<SessionRawFrame> = client.rawSessionFrames(sessionId)

    /** Полоса модов Claude Code сессии: снимок на каждую перерисовку. */
    fun claudeCodeBand(hostId: String, sessionId: String): Flow<ClaudeCodeBandSnapshot?> = flow {
        // Обрыв потока при перезапуске Host ронял приложение (сбор идёт в LaunchedEffect) — переподключаемся.
        keepSubscribed { client.watchClaudeCodeBand(hostId, sessionId).collect { emit(parseBandSnapshot(it)) } }
    }.flowOn(Dispatchers.Default)

    /**
     * Нажать кнопку на полосе модов.
     * @param generation поколение снимка: на устаревшую кнопку Host ответит отказом.
     */
    suspend fun pressClaudeCodeBand(hostId: String, sessionId: String, generation: Long, actionId: String): Result<ClaudeCodeBandSnapshot?> {
        val args = buildJsonObject {
            put("agentId", sessionId)
            put("generation", generation)
            put("actionId", actionId)
        }
        return calls.valueOrThrow(hostId, "claudeCodeMods/pressBand", args).mapCatching(::parseBandSnapshot)
    }

    /**
     * Оценить ответ: берём у Host текущую версию записи, затем put или delete,
     * обновлённый список — в [messageFeedbackFlow]. [rating] null — снять оценку.
     */
    suspend fun rateMessage(hostId: String, sessionId: String, messageId: String, rating: String?, note: String?): Boolean {
        val version = listMessageFeedback(hostId, sessionId)[messageId]?.version
        val saved = try {
            if (rating != null) {
                calls.ok(hostId, "messageFeedback/put", requestOf(buildJsonObject {
                    put("sessionId", sessionId)
                    put("messageId", messageId)
                    put("rating", rating)
                    if (!note.isNullOrBlank()) put("note", note)
                    // null — записи ещё нет.
                    if (version == null) put("ifVersion", JsonNull) else put("ifVersion", version)
                }))
            } else if (version != null) {
                calls.ok(hostId, "messageFeedback/delete", requestOf(buildJsonObject {
                    put("sessionId", sessionId)
                    put("messageId", messageId)
                    put("ifVersion", version)
                }))
            } else true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        refreshMessageFeedback(hostId, sessionId)
        return saved
    }

    suspend fun refreshMessageFeedback(hostId: String, sessionId: String) {
        val feedback = listMessageFeedback(hostId, sessionId)
        synchronized(viewedSessionLock) {
            stateForLocked(SessionKey(hostId, sessionId)).messageFeedback = feedback
            if (matchesViewedLocked(hostId, sessionId)) {
                _messageFeedbackFlow.value = feedback
            }
        }
    }

    private suspend fun listMessageFeedback(hostId: String, sessionId: String): Map<String, MessageFeedbackInfo> {
        val request = requestOf(buildJsonObject { put("sessionId", sessionId) })
        var value = calls.value(hostId, "messageFeedback/list", request) as? JsonObject ?: return emptyMap()
        // Ответ messageFeedback обёрнут ещё раз: {ok, value: {items}}.
        if (value["items"] == null) value = value["value"] as? JsonObject ?: value
        val items = value["items"] as? kotlinx.serialization.json.JsonArray ?: return emptyMap()
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val messageId = obj.str("messageId") ?: return@mapNotNull null
            messageId to MessageFeedbackInfo(
                messageId = messageId,
                rating = obj.str("rating").orEmpty(),
                note = obj.str("note"),
                version = obj.str("version").orEmpty(),
            )
        }.toMap()
    }

    // ── События Host ──────────────────────────────────────────────────────────

    private val subscriptionLock = Any()
    @Volatile private var activeSubscribedHostId: String? = null
    private val hostSubscriptionJobs = mutableListOf<Job>()

    /**
     * Подписаться на все потоки событий активного Host.
     * Повторный вызов для того же активного Host (если подписки живы) ничего не делает;
     * при переключении на другой Host ВСЕ Job предыдущего Host отменяются,
     * чтобы исключить утечку и перекрёстное дублирование событий между хостами.
     */
    fun subscribeRemoteEvents(hostId: String) {
        synchronized(subscriptionLock) {
            if (activeSubscribedHostId == hostId && hostSubscriptionJobs.any { it.isActive }) return
            hostSubscriptionJobs.forEach { it.cancel() }
            hostSubscriptionJobs.clear()
            workspaceRefreshJob?.cancel()
            workspaceRefreshJob = null
            if (activeSubscribedHostId != null && activeSubscribedHostId != hostId) {
                workspaceTreeHost = null
                _hostWorkspacesFlow.value = emptyList()
                liveSessionIdsFlow.value = emptySet()
                runningSessionIdsFlow.value = emptySet()
                _sessionModelFlow.value = emptyMap()
            }
            activeSubscribedHostId = hostId
            // Каждая подписка переживает обрыв и перезапуск Host (keepSubscribed): исключение потока
            // в области приложения без обработчика роняло процесс, а оборванная подписка не возобновлялась.
            hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
                keepSubscribed {
                    client.subscribeEvents(hostId).collect { event ->
                        if (activeSubscribedHostId == hostId) onSessionEvent(hostId, event)
                    }
                }
            }
            hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
                keepSubscribed {
                    client.forwardedHostEvents(hostId).collect { name ->
                        if (activeSubscribedHostId == hostId) onHostEvent(hostId, name)
                    }
                }
            }
            hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
                keepSubscribed {
                    client.watchAccount(hostId).collect { view ->
                        if (activeSubscribedHostId == hostId) account.onAccountView(view)
                    }
                }
            }
            hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
                keepSubscribed {
                    client.forwardedWaterfalls(hostId).collect { waterfall ->
                        if (activeSubscribedHostId == hostId && waterfall.hostId == hostId) {
                            approvals.onWaterfall(hostId, waterfall)
                        }
                    }
                }
            }
            hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
                keepSubscribed {
                    client.forwardedEventPayloads(hostId).collect { payload ->
                        if (activeSubscribedHostId == hostId) plugins.onEventPayload(payload)
                    }
                }
            }
            hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
                keepSubscribed {
                    client.sessionControl(hostId).collect { frame ->
                        if (activeSubscribedHostId == hostId) onControlFrame(hostId, frame)
                    }
                }
            }
            hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
                keepSubscribed {
                    client.workspaceFollow(hostId).collect { frame ->
                        if (activeSubscribedHostId != hostId) return@collect
                        val root = runCatching { hostJson.parseHostJson(frame) as? JsonObject }.getOrNull()
                            ?: return@collect
                        workspaceTreeHost = hostId
                        _hostWorkspacesFlow.value = workspaceTree.apply(root)
                        // Закрепление и архив ведёт Host: без этого значок «закреплено» не появлялся вовсе,
                        // а архив с другого устройства не скрывал сессию.
                        workspaceTree.pinnedSessionIds?.let { dao.syncSessionsPinned(hostId, it.toList()) }
                        workspaceTree.archivedSessionIds?.let { dao.syncSessionsArchived(hostId, it.toList()) }
                        // Серия кадров — одно обновление списка сессий.
                        synchronized(subscriptionLock) {
                            if (activeSubscribedHostId != hostId) return@synchronized
                            workspaceRefreshJob?.cancel()
                            workspaceRefreshJob = scope.launch {
                                delay(250)
                                if (activeSubscribedHostId == hostId) refreshSessions(hostId)
                            }
                        }
                    }
                }
            }
        }
    }

    /** События сессий: ход, фрагменты текста, сообщения, изменения, результаты. */
    private suspend fun onSessionEvent(hostId: String, event: RemoteEvent) {
        if (activeSubscribedHostId != null && activeSubscribedHostId != hostId) return
        when (event) {
            is RemoteEvent.Ready -> if (event.hostId != hostId) return
            is RemoteEvent.MessageDone -> if (event.message.hostId != hostId) return
            is RemoteEvent.SessionUpdated -> if (event.session.hostId != hostId) return
            else -> Unit
        }
        _sessionEvents.emit(hostId to event)
        when (event) {
            is RemoteEvent.TurnCompleted -> {
                val key = SessionKey(hostId, event.sessionId)
                runStatesFlow.update { states ->
                    val previous = states[key]
                    if (previous != null && (previous.seq > event.state.seq || previous.status == com.dsh.core.model.RunStatus.FAILED && previous.seq < event.state.seq && event.state.status == com.dsh.core.model.RunStatus.SUCCEEDED)) states
                    else states + (key to event.state)
                }
                runningSessionIdsFlow.update { it - event.sessionId }
                synchronized(viewedSessionLock) {
                    transientBySession[key]?.let {
                        it.streamText.setLength(0)
                        it.streamReasoning.setLength(0)
                    }
                    if (matchesViewedLocked(hostId, event.sessionId)) clearStreaming()
                }
            }
            is RemoteEvent.SessionRunning -> {
                val key = SessionKey(hostId, event.sessionId)
                if (event.seq > 0 && (runStatesFlow.value[key]?.seq ?: -1) > event.seq) return
                if (event.running && event.seq > 0) {
                    runStatesFlow.update { states ->
                        if ((states[key]?.seq ?: -1) >= event.seq) states else states + (key to com.dsh.core.model.RunState(com.dsh.core.model.RunStatus.RUNNING, event.seq, event.at))
                    }
                }
                runningSessionIdsFlow.update { if (event.running) it + event.sessionId else it - event.sessionId }
                if (!event.running) {
                    val wasViewed = synchronized(viewedSessionLock) {
                        transientBySession[key]?.let {
                            it.streamText.setLength(0)
                            it.streamReasoning.setLength(0)
                        }
                        if (matchesViewedLocked(hostId, event.sessionId)) {
                            clearStreaming()
                            true
                        } else {
                            false
                        }
                    }
                    if (!wasViewed) {
                        unreadSessionIdsFlow.update { it + event.sessionId }
                    }
                }
            }
            is RemoteEvent.MessageDelta -> {
                runningSessionIdsFlow.update { it + event.sessionId }
                synchronized(viewedSessionLock) {
                    val state = stateForLocked(SessionKey(hostId, event.sessionId))
                    appendBounded(state.streamText, event.delta, event.baseline)
                    if (matchesViewedLocked(hostId, event.sessionId)) {
                        streamingText.append(event.delta, event.baseline)
                    }
                }
            }
            is RemoteEvent.ReasoningDelta -> {
                runningSessionIdsFlow.update { it + event.sessionId }
                synchronized(viewedSessionLock) {
                    val state = stateForLocked(SessionKey(hostId, event.sessionId))
                    appendBounded(state.streamReasoning, event.delta, event.baseline)
                    if (matchesViewedLocked(hostId, event.sessionId)) {
                        streamingReasoning.append(event.delta, event.baseline)
                    }
                }
            }
            is RemoteEvent.WorkflowRunUpdated -> synchronized(viewedSessionLock) {
                val state = stateForLocked(SessionKey(hostId, event.sessionId))
                val runs = state.workflowRuns.toMutableList()
                val index = runs.indexOfFirst { it.runId == event.run.runId }
                if (index >= 0) runs[index] = event.run else runs += event.run
                state.workflowRuns = runs
                if (matchesViewedLocked(hostId, event.sessionId)) {
                    _workflowRunsFlow.update { all -> all + (event.sessionId to runs) }
                }
            }
            is RemoteEvent.UserImages -> synchronized(viewedSessionLock) {
                val state = stateForLocked(SessionKey(hostId, event.sessionId))
                val updated = state.messageImages + (event.messageId to event.images)
                state.messageImages = updated
                if (matchesViewedLocked(hostId, event.sessionId)) {
                    _messageImagesFlow.value = updated
                }
            }
            is RemoteEvent.ChangesAnnounced -> {
                val key = SessionKey(hostId, event.sessionId)
                synchronized(viewedSessionLock) {
                    stateForLocked(key).changesSeq = event.seq
                    if (matchesViewedLocked(hostId, event.sessionId)) {
                        changesSeq = event.seq
                    }
                }
                scope.launch(Dispatchers.IO) {
                    if (activeSubscribedHostId != null && activeSubscribedHostId != hostId) return@launch
                    val summary = (client.fetchChangesSummary(hostId, event.sessionId, event.seq) as? RemoteResult.Success)?.data
                    if (summary != null && (activeSubscribedHostId == null || activeSubscribedHostId == hostId)) {
                        synchronized(viewedSessionLock) {
                            val state = stateForLocked(key)
                            if (state.changesSeq == event.seq) {
                                state.changes = summary
                                if (matchesViewedLocked(hostId, event.sessionId)) {
                                    changesSeq = event.seq
                                    _changesFlow.value = summary
                                }
                            }
                        }
                    }
                }
            }
            is RemoteEvent.DeliverablesPresented -> synchronized(viewedSessionLock) {
                val state = stateForLocked(SessionKey(hostId, event.sessionId))
                val merged = (state.deliverables + event.files).distinctBy { file -> file.path }
                state.deliverables = merged
                if (matchesViewedLocked(hostId, event.sessionId)) {
                    _deliverablesFlow.value = merged
                }
            }
            is RemoteEvent.HistoryBatch -> {
                val matching = event.messages.filter { it.hostId == hostId }
                if (matching.isNotEmpty()) {
                    val entities = matching.map { message ->
                        recordToolArgs(message)
                        message.retryMessageId?.takeIf { it.isNotBlank() }?.let { reqId ->
                            messageRequestIds.put(Triple(message.hostId, message.sessionId, message.messageId), reqId)
                        }
                        MessageEntity(
                            hostId = message.hostId,
                            sessionId = message.sessionId,
                            messageId = message.messageId,
                            role = message.role.name,
                            seq = message.seq,
                            contentJson = storedContent(message),
                            createdAt = message.createdAt,
                            status = "done",
                        )
                    }
                    // Исторический пакет вставляется в одной транзакции без dao.touchSession(...), чтобы не перезаписывать updatedAt.
                    dao.insertHistoryBatch(entities)
                }
            }
            is RemoteEvent.MessageDone -> {
                // «Идёт ход» решают только turn/start и turn/end: иначе сообщение после
                // turn/end вернуло бы сессию в работу, и кнопка «Стоп» залипла бы.
                val message = event.message
                recordToolArgs(message)
                message.retryMessageId?.takeIf { it.isNotBlank() }?.let { reqId ->
                    messageRequestIds.put(Triple(message.hostId, message.sessionId, message.messageId), reqId)
                }
                if (message.role == MessageRole.ASSISTANT) {
                    val key = SessionKey(message.hostId, message.sessionId)
                    synchronized(viewedSessionLock) {
                        transientBySession[key]?.let {
                            it.streamText.setLength(0)
                            it.streamReasoning.setLength(0)
                        }
                        if (matchesViewedLocked(message.hostId, message.sessionId)) clearStreaming()
                    }
                }
                _doneMessages.tryEmit(message)
                dao.touchSession(message.hostId, message.sessionId, System.currentTimeMillis())
                dao.insertMessages(listOf(MessageEntity(
                    hostId = message.hostId,
                    sessionId = message.sessionId,
                    messageId = message.messageId,
                    role = message.role.name,
                    seq = message.seq,
                    contentJson = storedContent(message),
                    createdAt = message.createdAt,
                    status = "done",
                )))
            }
            is RemoteEvent.SessionUpdated -> upsertSessions(event.session.hostId, listOf(event.session))
            else -> Unit
        }
    }

    /** Пересланные события Host: что-то изменилось — перечитать затронутое. */
    private suspend fun onHostEvent(hostId: String, name: String) {
        if (activeSubscribedHostId != null && activeSubscribedHostId != hostId) return
        when (name) {
            // Те же события слушает выбор модели в веб-клиенте.
            "llm/adapters-updated", "settings/document-updated",
            "credentials/record-updated", "credentials/reference-updated" -> hostSettings.refreshModelCatalog(hostId)
            "plugin-manager/changed" -> plugins.refreshAll(hostId)
            "plugin-market/changed" -> plugins.refreshBridgePluginCatalog()
            "schedule/changed" -> tasks.onSchedulesChanged(hostId)
            "deepseek-account/session-expired" -> account.onSessionExpired()
            "deepseek-account/model-sign-in-required" -> account.onModelSignInRequired()
            "commands/change" -> viewedSessionId?.let { commands.refreshHostCommands(hostId, it) }
            "api-session/added", "api-session/removed", "api-session/status",
            "api-session/activity", "api-session/error",
            "agent-preset/selected", "goal/activation-changed" -> refreshSessions(hostId)
        }
    }

    /** Кадр `session/control`: модели и проекции всех сессий (`Map<SessionKey, ...>`). */
    private fun onControlFrame(hostId: String, text: String) {
        if (activeSubscribedHostId != null && activeSubscribedHostId != hostId) return
        val root = runCatching { hostJson.parseHostJson(text) as? JsonObject }.getOrNull() ?: return
        when (root.str("type")) {
            "baseline" -> {
                val projections = (root["value"] as? JsonObject)?.get("projections") as? JsonObject ?: return
                _sessionModelFlow.value = projections.mapNotNull { (sessionId, projection) ->
                    val values = (projection as? JsonObject)?.get("values") as? JsonObject
                    val todos = parseTodos(values?.get("todos"))
                    val goal = parseGoal(values?.get("goal"))
                    val subagents = parseSubagents(values?.get("subagentCatalog"))
                    val queue = parseQueue(values?.get("inbox"))
                    synchronized(viewedSessionLock) {
                        val state = stateForLocked(SessionKey(hostId, sessionId))
                        state.todos = todos
                        state.goal = goal
                        state.subagents = subagents
                        state.queuedMessages = queue
                        if (matchesViewedLocked(hostId, sessionId)) {
                            _todosFlow.value = todos
                            _goalFlow.value = goal
                            _subagentsFlow.value = subagents
                            _queuedMessagesFlow.value = queue
                        }
                    }
                    parseSelectedModel(values?.get("modelSelection"))?.let { sessionId to it }
                }.toMap()
            }
            "projection" -> {
                val sessionId = root.str("sessionId") ?: return
                val value = root["value"]
                when (root.str("key")) {
                    "modelSelection" -> parseSelectedModel(value)?.let { model ->
                        _sessionModelFlow.update { it + (sessionId to model) }
                    }
                    "todos" -> {
                        val parsed = parseTodos(value)
                        synchronized(viewedSessionLock) {
                            stateForLocked(SessionKey(hostId, sessionId)).todos = parsed
                            if (matchesViewedLocked(hostId, sessionId)) _todosFlow.value = parsed
                        }
                    }
                    "goal" -> {
                        val parsed = parseGoal(value)
                        synchronized(viewedSessionLock) {
                            stateForLocked(SessionKey(hostId, sessionId)).goal = parsed
                            if (matchesViewedLocked(hostId, sessionId)) _goalFlow.value = parsed
                        }
                    }
                    "subagentCatalog" -> {
                        val parsed = parseSubagents(value)
                        synchronized(viewedSessionLock) {
                            stateForLocked(SessionKey(hostId, sessionId)).subagents = parsed
                            if (matchesViewedLocked(hostId, sessionId)) _subagentsFlow.value = parsed
                        }
                    }
                    "inbox" -> {
                        val parsed = parseQueue(value)
                        synchronized(viewedSessionLock) {
                            stateForLocked(SessionKey(hostId, sessionId)).queuedMessages = parsed
                            if (matchesViewedLocked(hostId, sessionId)) _queuedMessagesFlow.value = parsed
                        }
                    }
                }
            }
        }
    }

    private fun clearStreaming() {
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
        val MARKDOWN_MARKS = Regex("[*_`#>]+")
        // Адрес со сбалансированными скобками (`[f](f.py#print("hi"))`) — как в чате; иначе в превью оставалась «)».
        val MARKDOWN_LINK = Regex("\\[([^\\]]*)]\\((?:[^()]|\\([^()]*\\))*\\)")
    }
}

/** Большинство вызовов сессий и папок принимают аргументы в виде `{request: {...}}`. */
private fun requestOf(request: JsonObject) = buildJsonObject { put("request", request) }

/** Служебная вставка Host (контекст для модели), а не ввод пользователя — в чате не показывается. */
private fun isInjectedContextMessage(text: String): Boolean {
    val trimmed = text.trimStart()
    return trimmed.startsWith("Current runtime context") ||
        trimmed.startsWith("Time sampled while preparing turn") ||
        trimmed.startsWith("Browser time zone for this request:")
}

/** Сессия от Host поверх строки кэша [cached] (см. `upsertSessions`); без строки — как есть. */
internal fun SessionInfo.mergedInto(cached: SessionEntity?): SessionEntity {
    val fresh = toEntity()
    if (cached == null) return fresh.copy(title = title.ifBlank { null }?.take(MAX_SESSION_TITLE_CHARS))
    return fresh.copy(
        title = title.ifBlank { cached.title.orEmpty() }.ifBlank { null }?.take(MAX_SESSION_TITLE_CHARS),
        workspacePath = (cached.workspacePath ?: workspacePath)?.take(MAX_WORKSPACE_PATH_CHARS),
        lastSeq = cached.lastSeq,
        archived = cached.archived,
        pinned = cached.pinned,
        model = model ?: cached.model,
        permissionPreset = permissionPreset ?: cached.permissionPreset,
    )
}

private fun SessionInfo.toEntity(archived: Boolean = this.archived, pinned: Boolean = this.pinned) = SessionEntity(
    hostId = hostId,
    sessionId = sessionId,
    title = title.take(MAX_SESSION_TITLE_CHARS),
    workspacePath = workspacePath?.take(MAX_WORKSPACE_PATH_CHARS),
    status = status,
    updatedAt = updatedAt,
    lastSeq = 0L,
    archived = if (archived) 1 else 0,
    pinned = if (pinned) 1 else 0,
    model = model,
    permissionPreset = permissionPreset,
)

internal const val MAX_SESSION_TITLE_CHARS = 1024
internal const val MAX_WORKSPACE_PATH_CHARS = 4096

/**
 * Пара «своё оптимистичное сообщение + эхо Host» из кэша старых версий: тот же текст подряд в пределах
 * 1,5 с, и хотя бы одно из двух — локальная копия (id приложения `msg_…`/`local_…`). Два сообщения
 * с id Host — это два настоящих сообщения (пользователь намеренно повторил «continue»), они остаются (DSH-09).
 */
internal fun isLegacyEchoPair(prev: MessageEntity, next: MessageEntity): Boolean =
    prev.role == "USER" && next.role == "USER" &&
        MessageBlocksCodec.visibleTextFromRaw(prev.contentJson, MessageRole.USER) ==
        MessageBlocksCodec.visibleTextFromRaw(next.contentJson, MessageRole.USER) &&
        kotlin.math.abs((next.createdAt ?: 0L) - (prev.createdAt ?: 0L)) < 1_500 &&
        (isLocalMessageId(prev.messageId) || isLocalMessageId(next.messageId))

private fun isLocalMessageId(id: String): Boolean = id.startsWith("msg_") || id.startsWith("local_")

/** Вывод инструмента в кэше — не больше [MAX_TOOL_BODY] символов (G-17): чат показывает его в листе, целиком он у Host. */
internal const val MAX_TOOL_BODY = MessageBlocksCodec.MAX_TOOL_OUTPUT_CHARS

/** Содержимое сообщения для кэша Room: типизированный JSON [MessageBlock] строго `< 512 КБ`. */
internal fun storedContent(message: ChatMessage): String =
    MessageBlocksCodec.encode(message.resolvedBlocks())
