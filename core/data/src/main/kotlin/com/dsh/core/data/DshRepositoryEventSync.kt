package com.dsh.core.data

import com.dsh.core.model.MessageRole
import com.dsh.core.protocol.RemoteEvent
import com.dsh.core.protocol.RemoteResult
import com.dsh.core.protocol.parseHostJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Подписки и диспетчеризация событий Host (`subscribeRemoteEvents`, `onSessionEvent`, `onHostEvent`, `onControlFrame`).
 * Выделено из [DshRepository] для модульности (`< 700` строк на файл).
 */
internal fun DshRepository.subscribeRemoteEventsImpl(hostId: String) {
    synchronized(subscriptionLock) {
        if (activeSubscribedHostId == hostId && hostSubscriptionJobs.any { it.isActive }) return
        hostSubscriptionJobs.forEach { it.cancel() }
        hostSubscriptionJobs.clear()
        workspaceRefreshJob?.cancel()
        workspaceRefreshJob = null
        if (activeSubscribedHostId != null && activeSubscribedHostId != hostId) {
            workspaceTree.reset()
            workspaceTreeHost = null
            _hostWorkspacesFlow.value = emptyList()
            liveSessionIdsFlow.value = _liveSessionsByHostFlow.value[hostId].orEmpty()
            runningSessionIdsFlow.value = _runningSessionsByHostFlow.value[hostId].orEmpty()
            unreadSessionIdsFlow.value = _unreadSessionsByHostFlow.value[hostId].orEmpty()
            _sessionModelFlow.value = buildMap {
                _sessionModelByKeyFlow.value.forEach { (k, v) -> if (k.hostId == hostId) put(k.sessionId, v) }
            }
        }
        activeSubscribedHostId = hostId
        tasks.setActiveHost(hostId)
        hostSettings.setActiveHost(hostId)
        hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
            keepSubscribed {
                client.subscribeEvents(hostId).collect { event ->
                    if (activeSubscribedHostId == hostId) onSessionEventImpl(hostId, event)
                }
            }
        }
        hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
            keepSubscribed {
                client.forwardedHostEvents(hostId).collect { name ->
                    if (activeSubscribedHostId == hostId) onHostEventImpl(hostId, name)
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
                    if (activeSubscribedHostId == hostId) onControlFrameImpl(hostId, frame)
                }
            }
        }
        hostSubscriptionJobs += scope.launch(Dispatchers.IO) {
            keepSubscribed {
                client.workspaceFollow(hostId).collect { frame ->
                    if (activeSubscribedHostId != hostId) return@collect
                    val root = runCatching { hostJson.parseHostJson(frame) as? JsonObject }.getOrNull()
                        ?: return@collect
                    if (workspaceTreeHost != hostId) {
                        workspaceTree.reset()
                        workspaceTreeHost = hostId
                    }
                    _hostWorkspacesFlow.value = workspaceTree.apply(root)
                    workspaceTree.pinnedSessionIds?.let { dao.syncSessionsPinned(hostId, it.toList()) }
                    workspaceTree.archivedSessionIds?.let { dao.syncSessionsArchived(hostId, it.toList()) }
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
internal suspend fun DshRepository.onSessionEventImpl(hostId: String, event: RemoteEvent) {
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
            val prevState = runStatesFlow.value[key]
            val staleSeq = prevState != null && event.state.seq > 0L && prevState.seq > event.state.seq
            if (staleSeq) return
            runStatesFlow.update { states ->
                val previous = states[key]
                if (previous != null && (previous.seq > event.state.seq || previous.status == com.dsh.core.model.RunStatus.FAILED && previous.seq < event.state.seq && event.state.status == com.dsh.core.model.RunStatus.SUCCEEDED)) states
                else states + (key to event.state)
            }
            removeHostRunningSessionImpl(hostId, event.sessionId)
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
            if (event.running) addHostRunningSessionImpl(hostId, event.sessionId)
            else removeHostRunningSessionImpl(hostId, event.sessionId)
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
                    addHostUnreadSessionImpl(hostId, event.sessionId)
                }
            }
        }
        is RemoteEvent.MessageDelta -> {
            addHostRunningSessionImpl(hostId, event.sessionId)
            synchronized(viewedSessionLock) {
                val state = stateForLocked(SessionKey(hostId, event.sessionId))
                appendBounded(state.streamText, event.delta, event.baseline)
                if (matchesViewedLocked(hostId, event.sessionId)) {
                    streamingText.append(event.delta, event.baseline)
                }
            }
        }
        is RemoteEvent.ReasoningDelta -> {
            addHostRunningSessionImpl(hostId, event.sessionId)
            synchronized(viewedSessionLock) {
                val state = stateForLocked(SessionKey(hostId, event.sessionId))
                appendBounded(state.streamReasoning, event.delta, event.baseline)
                if (matchesViewedLocked(hostId, event.sessionId)) {
                    streamingReasoning.append(event.delta, event.baseline)
                }
            }
        }
        is RemoteEvent.WorkflowRunUpdated -> synchronized(viewedSessionLock) {
            val key = SessionKey(hostId, event.sessionId)
            val state = stateForLocked(key)
            val runs = state.workflowRuns.toMutableList()
            val index = runs.indexOfFirst { it.runId == event.run.runId }
            if (index >= 0) runs[index] = event.run else runs += event.run
            state.workflowRuns = runs
            _workflowRunsByKeyFlow.update { all -> all + (key to runs) }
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
            val accepted = synchronized(viewedSessionLock) {
                val state = stateForLocked(key)
                // Не позволяем старому историческому событию откатывать changesSeq и _changesFlow (DSH-056).
                if (event.seq < state.changesSeq) return@synchronized false
                state.changesSeq = event.seq
                if (matchesViewedLocked(hostId, event.sessionId)) {
                    changesSeq = event.seq
                }
                true
            }
            if (!accepted) return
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
            persistHistoryBatchImpl(hostId, event.messages)
        }
        is RemoteEvent.MessageDone -> {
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
            val entity = message.toEntity()
            dao.insertMessages(listOf(entity))
            indexFtsBestEffort(dao, listOf(entity))
        }
        is RemoteEvent.SessionUpdated -> upsertSessions(event.session.hostId, listOf(event.session))
        else -> Unit
    }
}

/** Пересланные события Host: что-то изменилось — перечитать затронутое. */
internal suspend fun DshRepository.onHostEventImpl(hostId: String, name: String) {
    if (activeSubscribedHostId != null && activeSubscribedHostId != hostId) return
    when (name) {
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
internal fun DshRepository.onControlFrameImpl(hostId: String, text: String) {
    if (activeSubscribedHostId != null && activeSubscribedHostId != hostId) return
    val root = runCatching { hostJson.parseHostJson(text) as? JsonObject }.getOrNull() ?: return
    when (root.str("type")) {
        "baseline" -> {
            val projections = (root["value"] as? JsonObject)?.get("projections") as? JsonObject ?: return
            val hostModels = projections.mapNotNull { (sessionId, projection) ->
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
            _sessionModelByKeyFlow.update { existing ->
                existing.filterKeys { it.hostId != hostId } + hostModels.mapKeys { (sid, _) -> SessionKey(hostId, sid) }
            }
            if (activeSubscribedHostId == null || activeSubscribedHostId == hostId) {
                _sessionModelFlow.value = hostModels
            }
        }
        "projection" -> {
            val sessionId = root.str("sessionId") ?: return
            val value = root["value"]
            when (root.str("key")) {
                "modelSelection" -> parseSelectedModel(value)?.let { model ->
                    _sessionModelByKeyFlow.update { it + (SessionKey(hostId, sessionId) to model) }
                    if (activeSubscribedHostId == null || activeSubscribedHostId == hostId) {
                        _sessionModelFlow.update { it + (sessionId to model) }
                    }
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
