package com.dsh.core.data

import com.dsh.core.protocol.parseHostJson
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ComposerStats
import com.dsh.core.model.GoalInfo
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.QueuedMessageInfo
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.TodoEntryInfo
import com.dsh.core.model.Tr
import com.dsh.core.model.WorkflowRunInfo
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Collections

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
    /** Кэш последних аргументов инструментов по `(hostId, sessionId, callId)` для fail-closed оценки риска. */
    private val recentToolArgs = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 256
        },
    )

    /** Кэш `workspacePath` по `(hostId, sessionId)` для привязки гранулярных правил к проекту. */
    private val sessionWorkspaces = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun findToolArgs(hostId: String, sessionId: String?, callId: String?): String? {
        if (callId.isNullOrBlank()) return null
        if (!sessionId.isNullOrBlank()) {
            recentToolArgs["$hostId\u0000$sessionId\u0000$callId"]?.let { return it }
        }
        return recentToolArgs["$hostId\u0000*\u0000$callId"]
    }

    fun sessionProjectKey(hostId: String, sessionId: String?): String? {
        if (sessionId.isNullOrBlank()) return null
        return sessionWorkspaces["$hostId\u0000$sessionId"]
    }

    private fun recordToolArgs(message: ChatMessage) {
        if (message.role != MessageRole.TOOL) return
        val parts = message.content.split('\u0002')
        if (parts.size < 7 || parts[1] != "TOOL") return
        val callId = parts[2]
        val args = parts[6]
        if (callId.isNotBlank() && args.isNotBlank()) {
            recentToolArgs["${message.hostId}\u0000${message.sessionId}\u0000$callId"] = args
            recentToolArgs["${message.hostId}\u0000*\u0000$callId"] = args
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
            val cleaned = entities.filterNot { it.role == "USER" && isInjectedContextMessage(it.contentJson.orEmpty()) }
            var previous: MessageEntity? = null
            cleaned.filter { entity ->
                val prev = previous
                previous = entity
                prev == null || !isLegacyEchoPair(prev, entity)
            }.map { entity ->
                ChatMessage(
                    hostId = entity.hostId,
                    sessionId = entity.sessionId,
                    messageId = entity.messageId,
                    role = runCatching { MessageRole.valueOf(entity.role ?: "USER") }.getOrDefault(MessageRole.USER),
                    content = entity.contentJson ?: "",
                    seq = entity.seq ?: 0L,
                    createdAt = entity.createdAt ?: System.currentTimeMillis(),
                )
            }
        }

    /** Первая строка последнего ответа агента по каждой сессии, без разметки Markdown. */
    fun sessionPreviews(hostId: String): Flow<Map<String, String>> =
        dao.lastAssistantMessages(hostId).map { rows ->
            rows.mapNotNull { row ->
                val line = row.content.orEmpty().lineSequence()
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
    ): Result<Unit> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        dao.touchSession(hostId, sessionId, System.currentTimeMillis())
        client.sendMessage(hostId, sessionId, content, images).toResult().map { }
    }

    /**
     * Убрать из локального кэша сообщения удалённых сессий и всё старше [MESSAGE_KEEP] последних в сессии (G-17).
     * Это только кэш: история остаётся у Host и догружается прокруткой.
     */
    suspend fun pruneMessageCache() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching {
            dao.deleteOrphanMessages()
            dao.sessionsWithMoreMessagesThan(MESSAGE_KEEP).forEach { dao.trimSessionMessages(it.hostId, it.sessionId, MESSAGE_KEEP) }
        }
    }

        /** Догрузить более раннюю историю (при прокрутке к началу); false — истории больше нет. */
    suspend fun loadOlderMessages(hostId: String, sessionId: String): Boolean =
        (client.loadOlderHistory(hostId, sessionId) as? RemoteResult.Success)?.data ?: false

    // ── Открытая сессия ───────────────────────────────────────────────────────

    // Selection and both stream buffers use one monitor; no cross-buffer lock ordering.
    private val viewedSessionLock = Any()
    @Volatile private var viewedSessionId: String? = null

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

    /** Пользователь смотрит [sessionId] (null — ни одну): состояние прошлой сессии сбрасывается. */
    fun markSessionViewed(sessionId: String?) = synchronized(viewedSessionLock) {
        if (sessionId != viewedSessionId) {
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
        viewedSessionId = sessionId
        if (sessionId != null) unreadSessionIdsFlow.update { it - sessionId }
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
        val seq = changesSeq.takeIf { it > 0L } ?: return null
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
        return runCatching { android.util.Base64.decode(data, android.util.Base64.DEFAULT) }.getOrNull()
    }

    /** ZIP с журналом сессии (`session.export`). */
    suspend fun exportSessionLog(hostId: String, sessionId: String): ByteArray? =
        (client.downloadSessionExport(hostId, sessionId) as? RemoteResult.Success)?.data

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
        forViewedSession(sessionId) { _messageFeedbackFlow.value = feedback }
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

    private val subscribedHosts = Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Подписаться на все потоки событий Host. Повторный вызов для того же Host ничего
     * не делает — иначе события пришли бы дважды.
     */
    fun subscribeRemoteEvents(hostId: String) {
        if (!subscribedHosts.add(hostId)) return
        // Каждая подписка переживает обрыв и перезапуск Host (keepSubscribed): исключение потока
        // в области приложения без обработчика роняло процесс, а оборванная подписка не возобновлялась.
        scope.launch(Dispatchers.IO) { keepSubscribed { client.subscribeEvents(hostId).collect { onSessionEvent(hostId, it) } } }
        scope.launch(Dispatchers.IO) { keepSubscribed { client.forwardedHostEvents(hostId).collect { onHostEvent(hostId, it) } } }
        scope.launch(Dispatchers.IO) { keepSubscribed { client.watchAccount(hostId).collect(account::onAccountView) } }
        scope.launch(Dispatchers.IO) { keepSubscribed { client.forwardedWaterfalls(hostId).collect { approvals.onWaterfall(hostId, it) } } }
        scope.launch(Dispatchers.IO) { keepSubscribed { client.forwardedEventPayloads(hostId).collect(plugins::onEventPayload) } }
        scope.launch(Dispatchers.IO) { keepSubscribed { client.sessionControl(hostId).collect(::onControlFrame) } }
        scope.launch(Dispatchers.IO) {
            keepSubscribed { client.workspaceFollow(hostId).collect { frame ->
                val root = runCatching { hostJson.parseHostJson(frame) as? JsonObject }.getOrNull()
                    ?: return@collect
                workspaceTreeHost = hostId
                _hostWorkspacesFlow.value = workspaceTree.apply(root)
                // Закрепление и архив ведёт Host: без этого значок «закреплено» не появлялся вовсе,
                // а архив с другого устройства не скрывал сессию.
                workspaceTree.pinnedSessionIds?.let { dao.syncSessionsPinned(hostId, it.toList()) }
                workspaceTree.archivedSessionIds?.let { dao.syncSessionsArchived(hostId, it.toList()) }
                // Серия кадров — одно обновление списка сессий.
                workspaceRefreshJob?.cancel()
                workspaceRefreshJob = scope.launch {
                    delay(250)
                    refreshSessions(hostId)
                }
            } }
        }
    }

    /** События сессий: ход, фрагменты текста, сообщения, изменения, результаты. */
    private suspend fun onSessionEvent(hostId: String, event: RemoteEvent) {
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
            }
            is RemoteEvent.SessionRunning -> {
                if (event.seq > 0 && (runStatesFlow.value[SessionKey(hostId, event.sessionId)]?.seq ?: -1) > event.seq) return
                if (event.running && event.seq > 0) {
                    val key = SessionKey(hostId, event.sessionId)
                    runStatesFlow.update { states ->
                        if ((states[key]?.seq ?: -1) >= event.seq) states else states + (key to com.dsh.core.model.RunState(com.dsh.core.model.RunStatus.RUNNING, event.seq, event.at))
                    }
                }
                runningSessionIdsFlow.update { if (event.running) it + event.sessionId else it - event.sessionId }
                if (!event.running) {
                    if (!forViewedSession(event.sessionId) { clearStreaming() }) {
                        unreadSessionIdsFlow.update { it + event.sessionId }
                    }
                }
            }
            is RemoteEvent.MessageDelta -> {
                runningSessionIdsFlow.update { it + event.sessionId }
                forViewedSession(event.sessionId) { streamingText.append(event.delta, event.baseline) }
            }
            is RemoteEvent.ReasoningDelta -> {
                runningSessionIdsFlow.update { it + event.sessionId }
                forViewedSession(event.sessionId) { streamingReasoning.append(event.delta, event.baseline) }
            }
            is RemoteEvent.WorkflowRunUpdated -> forViewedSession(event.sessionId) {
                _workflowRunsFlow.update { all ->
                    val runs = all[event.sessionId].orEmpty().toMutableList()
                    val index = runs.indexOfFirst { it.runId == event.run.runId }
                    if (index >= 0) runs[index] = event.run else runs += event.run
                    all + (event.sessionId to runs)
                }
            }
            is RemoteEvent.UserImages -> forViewedSession(event.sessionId) {
                _messageImagesFlow.update { it + (event.messageId to event.images) }
            }
            is RemoteEvent.ChangesAnnounced -> forViewedSession(event.sessionId) {
                changesSeq = event.seq
                scope.launch(Dispatchers.IO) {
                    val summary = (client.fetchChangesSummary(hostId, event.sessionId, event.seq) as? RemoteResult.Success)?.data
                    if (summary != null) forViewedSession(event.sessionId) {
                        if (changesSeq == event.seq) _changesFlow.value = summary
                    }
                }
            }
            is RemoteEvent.DeliverablesPresented -> forViewedSession(event.sessionId) {
                _deliverablesFlow.update { (it + event.files).distinctBy { file -> file.path } }
            }
            is RemoteEvent.HistoryBatch -> {
                if (event.messages.isNotEmpty()) {
                    val entities = event.messages.map { message ->
                        recordToolArgs(message)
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
                    // Исторический пакет вставляется без dao.touchSession(...), чтобы не перезаписывать updatedAt.
                    entities.chunked(200).forEach { chunk -> dao.insertMessages(chunk) }
                }
            }
            is RemoteEvent.MessageDone -> {
                // «Идёт ход» решают только turn/start и turn/end: иначе сообщение после
                // turn/end вернуло бы сессию в работу, и кнопка «Стоп» залипла бы.
                val message = event.message
                recordToolArgs(message)
                if (message.role == MessageRole.ASSISTANT) {
                    forViewedSession(message.sessionId) { clearStreaming() }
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

    /** Кадр `session/control`: модели всех сессий и проекции открытой. */
    private fun onControlFrame(text: String) {
        val root = runCatching { hostJson.parseHostJson(text) as? JsonObject }.getOrNull() ?: return
        when (root.str("type")) {
            "baseline" -> {
                val projections = (root["value"] as? JsonObject)?.get("projections") as? JsonObject ?: return
                _sessionModelFlow.value = projections.mapNotNull { (sessionId, projection) ->
                    val values = (projection as? JsonObject)?.get("values") as? JsonObject
                    forViewedSession(sessionId) {
                        _todosFlow.value = parseTodos(values?.get("todos"))
                        _goalFlow.value = parseGoal(values?.get("goal"))
                        _subagentsFlow.value = parseSubagents(values?.get("subagentCatalog"))
                        _queuedMessagesFlow.value = parseQueue(values?.get("inbox"))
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
                    "todos" -> forViewedSession(sessionId) { _todosFlow.value = parseTodos(value) }
                    "goal" -> forViewedSession(sessionId) { _goalFlow.value = parseGoal(value) }
                    "subagentCatalog" -> forViewedSession(sessionId) { _subagentsFlow.value = parseSubagents(value) }
                    "inbox" -> forViewedSession(sessionId) { _queuedMessagesFlow.value = parseQueue(value) }
                }
            }
        }
    }

    /** Select/check and stream mutation share one owner, including after suspending event delivery. */
    private inline fun forViewedSession(sessionId: String, action: () -> Unit): Boolean =
        synchronized(viewedSessionLock) {
            if (sessionId != viewedSessionId) false else {
                action()
                true
            }
        }

    private fun clearStreaming() {
        streamingText.clear()
        streamingReasoning.clear()
    }

    private companion object {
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
    if (cached == null) return fresh.copy(title = title.ifBlank { null })
    return fresh.copy(
        title = title.ifBlank { cached.title.orEmpty() }.ifBlank { null },
        workspacePath = cached.workspacePath ?: workspacePath,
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
    title = title,
    workspacePath = workspacePath,
    status = status,
    updatedAt = updatedAt,
    lastSeq = 0L,
    archived = if (archived) 1 else 0,
    pinned = if (pinned) 1 else 0,
    model = model,
    permissionPreset = permissionPreset,
)

/**
 * Пара «своё оптимистичное сообщение + эхо Host» из кэша старых версий: тот же текст подряд в пределах
 * 1,5 с, и хотя бы одно из двух — локальная копия (id приложения `msg_…`/`local_…`). Два сообщения
 * с id Host — это два настоящих сообщения (пользователь намеренно повторил «continue»), они остаются (DSH-09).
 */
internal fun isLegacyEchoPair(prev: MessageEntity, next: MessageEntity): Boolean =
    prev.role == "USER" && next.role == "USER" && prev.contentJson == next.contentJson &&
        kotlin.math.abs((next.createdAt ?: 0L) - (prev.createdAt ?: 0L)) < 1_500 &&
        (isLocalMessageId(prev.messageId) || isLocalMessageId(next.messageId))

private fun isLocalMessageId(id: String): Boolean = id.startsWith("msg_") || id.startsWith("local_")

/** Вывод инструмента в кэше — не больше [MAX_TOOL_BODY] символов (G-17): чат показывает его в листе, целиком он у Host. */
internal const val MAX_TOOL_BODY = 64 * 1024

/** Текст сообщения для кэша: у вызова инструмента (`\u0002TOOL\u0002id\u0002имя\u0002статус\u0002вывод\u0002аргументы`) обрезается вывод. */
internal fun storedContent(message: ChatMessage): String {
    val content = message.content
    if (message.role != MessageRole.TOOL || content.length <= MAX_TOOL_BODY) return content
    val parts = content.split('\u0002').toMutableList()
    if (parts.size > 5 && parts[5].length > MAX_TOOL_BODY) {
        parts[5] = parts[5].take(MAX_TOOL_BODY) + "\n… " + Tr.t("output truncated", "вывод обрезан")
    }
    return parts.joinToString("\u0002")
}
