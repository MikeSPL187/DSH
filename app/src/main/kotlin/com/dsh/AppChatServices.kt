package com.dsh

import android.content.Context
import com.dsh.core.data.DshRepository
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.model.WorkflowRunInfo
import com.dsh.core.protocol.AttachmentImageRef
import com.dsh.core.protocol.SessionRawFrame
import com.dsh.feature.chat.ChatServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.chat.RewindChange
import com.dsh.feature.chat.RewindPlan

/**
 * [ChatServices] поверх [DshRepository] для открытой сессии ([AppUiState.selectedSessionId])
 * текущего Host. Новая сессия (ещё без id) ничего не делает.
 */
class AppChatServices(
    private val context: Context,
    private val repository: DshRepository,
    private val ui: AppUiState,
    private val scope: CoroutineScope,
    /** Точки возврата файлов открытого проекта. */
    private val checkpoints: () -> com.dsh.runtime.host.FileCheckpoints? = { null },
    /** Текущее имя открытого проекта (для изоляции привязки вариантов DSH-175). */
    private val currentWorkspaceName: () -> String = { "" },
    /** Подставить текст в поле ввода. */
    private val onDraft: (String) -> Unit = {},
) : ChatServices {
    private val host get() = ui.activeHostId
    private val isAgentMode get() = ui.chatMode == com.dsh.core.model.ChatMode.AGENT
    private inline fun withSession(block: (String) -> Unit) {
        if (isAgentMode) ui.selectedSessionId?.let(block)
    }

    override val feedback: StateFlow<Map<String, MessageFeedbackInfo>> = repository.messageFeedbackFlow

    override fun refreshFeedback() = withSession { sid -> scope.launch { repository.refreshMessageFeedback(host, sid) } }

    override fun rate(messageId: String, rating: String?, note: String?) =
        withSession { sid ->
            scope.launch {
                // Отказ Host — видно, а не «кнопка просто не нажалась».
                if (!repository.rateMessage(host, sid, messageId, rating, note)) {
                    android.widget.Toast.makeText(
                        context,
                        com.dsh.core.model.Tr.t("Rating was not saved", "Оценка не сохранилась"),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }

    override val images: StateFlow<Map<String, List<AttachmentImageRef>>> = repository.messageImagesFlow

    override suspend fun loadImage(ref: AttachmentImageRef): ByteArray? =
        ui.selectedSessionId?.let { repository.loadAttachmentImage(host, it, ref.attachmentId) }

    override val workflowRuns: Flow<List<WorkflowRunInfo>> =
        kotlinx.coroutines.flow.combine(
            repository.workflowRunsByKeyFlow,
            androidx.compose.runtime.snapshotFlow { ui.activeHostId to ui.selectedSessionId },
        ) { runs, (activeHost, sid) ->
            sid?.let { runs[com.dsh.core.data.SessionKey(activeHost, it)] }.orEmpty()
        }

    override fun sessionFrames(): List<SessionRawFrame> =
        ui.selectedSessionId?.let { repository.rawSessionFrames(host, it) }.orEmpty()

    override fun forkAt(seq: Int) = withSession { sid ->
        scope.launch {
            val forked = repository.forkSession(host, sid, seq)
            if (forked != null) {
                ui.selectedSessionId = forked
                runSuspendCatching { repository.watchSession(host, forked) }
            } else {
                android.widget.Toast.makeText(context, context.getString(R.string.session_fork_failed), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun exportSession() = withSession { sid -> scope.launch { performSessionExport(context, repository, host, sid) } }

    override fun shareText(title: String, text: String, fileName: String) = shareMarkdown(context, title, text, fileName)

    /** Точка «как было» перед последним возвратом файлов — по сессии; состояние Compose, чтобы лист видел отмену. */
    private val undoPoints = androidx.compose.runtime.mutableStateMapOf<String, com.dsh.runtime.host.FileCheckpoints.Point>()

    private fun pointOf(message: ChatMessage): com.dsh.runtime.host.FileCheckpoints.Point? =
        checkpoints()?.pointFor(
            session = message.sessionId,
            text = message.content,
            sentAt = message.createdAt,
            messageId = message.messageId,
            requestId = message.retryMessageId.orEmpty(),
            seq = message.seq,
        )

    private fun toRewindPlan(preview: com.dsh.runtime.host.FileCheckpoints.Preview): RewindPlan = RewindPlan(
        hasPoint = true,
        files = preview.modified.map { it to RewindChange.MODIFIED } +
            preview.removed.map { it to RewindChange.REMOVED } +
            preview.restored.map { it to RewindChange.RESTORED },
    )

    private fun toCheckpointPreview(plan: RewindPlan): com.dsh.runtime.host.FileCheckpoints.Preview =
        com.dsh.runtime.host.FileCheckpoints.Preview(
            modified = plan.files.filter { it.second == RewindChange.MODIFIED }.map { it.first },
            restored = plan.files.filter { it.second == RewindChange.RESTORED }.map { it.first },
            removed = plan.files.filter { it.second == RewindChange.REMOVED }.map { it.first },
        )

    override suspend fun rewindPlan(message: ChatMessage): RewindPlan? = withContext(Dispatchers.IO) {
        val cp = checkpoints() ?: return@withContext null
        val point = pointOf(message) ?: return@withContext RewindPlan(hasPoint = false, files = emptyList())
        val preview = cp.preview(point) ?: return@withContext RewindPlan(hasPoint = false, files = emptyList())
        toRewindPlan(preview)
    }

    override suspend fun rewindFiles(message: ChatMessage, expectedPlan: RewindPlan?): Result<Int> = withContext(Dispatchers.IO) {
        val cp = checkpoints() ?: return@withContext Result.failure(IllegalStateException("no checkpoints"))
        val point = pointOf(message) ?: return@withContext Result.failure(IllegalStateException("no checkpoint"))
        val expected = expectedPlan?.takeIf { it.hasPoint }?.let(::toCheckpointPreview)
        cp.restore(point, message.sessionId, expectedPreview = expected).fold(
            onSuccess = { (change, before) ->
                withContext(Dispatchers.Main) { undoPoints[message.sessionId] = before }
                Result.success(change.total)
            },
            onFailure = { err ->
                if (err is com.dsh.runtime.host.FileCheckpoints.PreviewChangedException) {
                    Result.failure(com.dsh.feature.chat.RewindPreviewChangedException(toRewindPlan(err.actual)))
                } else {
                    Result.failure(err)
                }
            },
        )
    }

    override fun canUndoRewind(): Boolean = ui.selectedSessionId?.let { undoPoints.containsKey(it) } == true

    override suspend fun undoRewind(): Result<Int> {
        val sid = ui.selectedSessionId ?: return Result.failure(IllegalStateException("no session"))
        val point = undoPoints[sid] ?: return Result.failure(IllegalStateException("nothing to undo"))
        val cp = checkpoints() ?: return Result.failure(IllegalStateException("no checkpoints"))
        return withContext(Dispatchers.IO) { cp.restore(point, sid) }.map { (change, _) -> undoPoints.remove(sid); change.total }
    }

    // ── Варианты ответа: один и тот же запрос с одной точки, у каждого — своя развилка разговора ──

    /** Группы вариантов открытого проекта; состояние Compose, чтобы панель «Вариант N из M» обновлялась сама. */
    private var groups by androidx.compose.runtime.mutableStateOf<List<com.dsh.runtime.host.FileCheckpoints.Group>>(emptyList())
    private var groupsOf: com.dsh.runtime.host.FileCheckpoints? = null

    /** Синхронизировать группы вариантов вне композиции (`LaunchedEffect`, C-07). */
    fun syncCheckpoints() {
        scope.launch {
            val cp = withContext(Dispatchers.IO) { runCatching { checkpoints() }.getOrNull() }
            reloadGroupsAsync(cp)
        }
    }

    /** Асинхронная загрузка `variants.json` на `Dispatchers.IO`, чтобы не делать дисковый I/O в композиции. */
    private fun reloadGroupsAsync(cp: com.dsh.runtime.host.FileCheckpoints?) {
        groupsOf = cp
        if (cp == null) {
            groups = emptyList()
            return
        }
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { runCatching { cp.groups() }.getOrDefault(emptyList()) }
            if (groupsOf === cp) {
                groups = loaded
            }
        }
    }

    private fun draftOf(message: ChatMessage) = message.content.removePrefix(context.getString(R.string.plan_prompt_prefix)).trim()

    /** Все файлы, которые меняет [p]. */
    private fun filesOf(p: com.dsh.runtime.host.FileCheckpoints.Preview) = p.modified + p.restored + p.removed

    /**
     * Найти группу вариантов строго для ЭТОГО сообщения: проверяются все группы сессии,
     * включая дочерние форкнутые варианты, у которых `seq` сдвигается из-за `session/end-seed` (DSH-177).
     */
    private fun matchingGroupFor(
        cp: com.dsh.runtime.host.FileCheckpoints,
        message: ChatMessage,
        msgPoint: com.dsh.runtime.host.FileCheckpoints.Point?,
    ): com.dsh.runtime.host.FileCheckpoints.Group? {
        val candidates = cp.groupsOf(message.sessionId).asReversed()
        if (candidates.isEmpty()) return null
        val trimmed = message.content.trim()
        val msgHash = trimmed.hashCode()
        val msgSha = sha256Hex(trimmed)
        for (group in candidates) {
            val isRoot = group.variants.firstOrNull()?.session == message.sessionId
            val variant = group.variants.firstOrNull { it.session == message.sessionId }
            val textMatches = if (group.textSha256.isNotEmpty()) group.textSha256 == msgSha else group.textHash == msgHash
            val matched = if (isRoot) {
                when {
                    group.originMessageId.isNotBlank() && message.messageId.isNotBlank() ->
                        group.originMessageId == message.messageId
                    group.originSeq > 0L && message.seq > 0L ->
                        group.originSeq == message.seq
                    msgPoint != null ->
                        group.origin == msgPoint.id
                    else -> false
                }
            } else {
                when {
                    variant != null && variant.promptMessageId.isNotBlank() && message.messageId.isNotBlank() ->
                        variant.promptMessageId == message.messageId
                    variant != null && variant.promptSeq > 0L && message.seq > 0L ->
                        variant.promptSeq == message.seq
                    msgPoint != null && group.origin == msgPoint.id ->
                        true
                    textMatches && group.originSeq <= 1L ->
                        message.seq <= 2L
                    textMatches && group.originSeq > 1L ->
                        message.seq >= group.originSeq
                    else -> false
                }
            }
            if (matched) return group
        }
        return null
    }

    private fun sha256Hex(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    override fun variantsInfo(): com.dsh.feature.chat.VariantsInfo? {
        if (!isAgentMode) return null
        val sid = ui.selectedSessionId ?: return null
        val g = groups.lastOrNull { g -> g.variants.any { it.session == sid } }?.takeIf { it.variants.size >= 2 } ?: return null
        return com.dsh.feature.chat.VariantsInfo(g.variants.indexOfFirst { it.session == sid }, g.variants.size)
    }

    override suspend fun variantPlan(message: ChatMessage): com.dsh.feature.chat.VariantPlan? = withContext(Dispatchers.IO) {
        val cp = checkpoints() ?: return@withContext null
        val msgPoint = pointOf(message)
        val group = matchingGroupFor(cp, message, msgPoint)
        val origin = group?.let { cp.pointById(it.origin) } ?: msgPoint
        val number = group?.variants?.indexOfFirst { it.session == message.sessionId }?.plus(1) ?: 1
        com.dsh.feature.chat.VariantPlan(number, origin?.let { cp.preview(it) }?.let(::filesOf))
    }

    override fun startVariant(message: ChatMessage) {
        val sid = message.sessionId
        val capturedHost = host
        val draft = draftOf(message)
        scope.launch {
            val cp = withContext(Dispatchers.IO) { checkpoints() } ?: return@launch
            val hash = message.content.trim().hashCode()
            // 1. Сначала определяем точку origin БЕЗ модификации файлов (DSH-174, DSH-177).
            val prepared = withContext(Dispatchers.IO) {
                runCatching {
                    val msgPoint = pointOf(message)
                    val existing = matchingGroupFor(cp, message, msgPoint)
                    val origin = existing?.let { cp.pointById(it.origin) } ?: msgPoint ?: return@runCatching null
                    existing to origin
                }.getOrNull()
            }
            if (prepared == null) {
                android.widget.Toast.makeText(context, context.getString(com.dsh.feature.chat.R.string.vr_failed), android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            val (existing, origin) = prepared

            // 2. Развилка сессии выполняется ДО любых изменений файлов на диске (DSH-174).
            val forked = if (message.seq > 1) {
                runSuspendCatching { repository.forkSession(capturedHost, sid, (message.seq - 1).toInt()) }.getOrNull()
            } else null
            if (message.seq > 1 && forked == null) {
                android.widget.Toast.makeText(context, context.getString(com.dsh.feature.chat.R.string.vr_failed), android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }

            // 3. Снимаем результат текущего варианта, сначала фиксируем группу (DSH-179), затем откатываем файлы.
            val capturedWorkspace = currentWorkspaceName()
            val trimmedContent = message.content.trim()
            val textSha = sha256Hex(trimmedContent)
            val variantNumber = withContext(Dispatchers.IO) {
                runCatching {
                    val result = cp.snapshot(sid, com.dsh.runtime.host.FileCheckpoints.VARIANT_TEXT) ?: return@runCatching null
                    val base = existing ?: com.dsh.runtime.host.FileCheckpoints.Group(
                        origin = origin.id,
                        textHash = hash,
                        variants = listOf(
                            com.dsh.runtime.host.FileCheckpoints.Variant(
                                session = sid,
                                promptMessageId = message.messageId,
                                promptSeq = message.seq,
                            )
                        ),
                        originMessageId = message.messageId,
                        originSeq = message.seq,
                        textSha256 = textSha,
                    )
                    val updatedVariants = base.variants.map {
                        if (it.session == sid) {
                            it.copy(
                                result = result.id,
                                promptMessageId = it.promptMessageId.ifBlank { message.messageId },
                                promptSeq = if (it.promptSeq > 0L) it.promptSeq else message.seq,
                            )
                        } else it
                    }
                    val finalVariants = if (forked != null) updatedVariants + com.dsh.runtime.host.FileCheckpoints.Variant(forked) else updatedVariants
                    val updatedGroup = base.copy(variants = finalVariants, textSha256 = base.textSha256.ifBlank { textSha })
                    // Сохраняем группу ДО изменения файлов на диске: при повреждённом variants.json диск останется нетронутым (DSH-179).
                    cp.putGroup(updatedGroup)
                    val restored = cp.restore(origin, sid)
                    if (restored.isFailure) {
                        runCatching {
                            if (existing != null) cp.putGroup(existing) else cp.removeGroup(updatedGroup.origin)
                        }
                        return@runCatching null
                    }
                    finalVariants.size.coerceAtLeast(2)
                }.getOrNull()
            }
            reloadGroupsAsync(cp)
            if (variantNumber == null) {
                android.widget.Toast.makeText(context, context.getString(com.dsh.feature.chat.R.string.vr_failed), android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }

            if (forked != null) {
                ui.selectedSessionId = forked
                runSuspendCatching { repository.watchSession(capturedHost, forked) }
            } else {
                // Для первого хода: сначала сбрасываем selectedSessionId (чтобы setter не перезаписал pendingChatId, C-06/DSH-175).
                val variantConvId = "variant-${java.util.UUID.randomUUID()}"
                ui.selectedSessionId = null
                ui.pendingChatId = variantConvId
                val journal = (context.applicationContext as? DshApplication)?.chatRunJournal
                if (journal != null) {
                    val targetOriginId = origin.id
                    scope.launch {
                        val boundSid = kotlinx.coroutines.withTimeoutOrNull(120_000L) {
                            journal.records.map { list ->
                                list.firstOrNull {
                                    it.hostId == capturedHost &&
                                        it.conversationId == variantConvId &&
                                        !it.sessionId.isNullOrBlank() &&
                                        (capturedWorkspace.isBlank() || it.workspaceName.isBlank() || it.workspaceName == capturedWorkspace)
                                }?.sessionId ?: journal.sessionForConversation(capturedHost, variantConvId)
                            }.first { it != null }
                        }
                        if (boundSid != null && boundSid != sid) {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    val targetGroup = cp.groups().lastOrNull { it.origin == targetOriginId } ?: cp.groupOf(sid)
                                    targetGroup?.let { g ->
                                        if (g.variants.none { it.session == boundSid }) {
                                            cp.putGroup(g.copy(variants = g.variants + com.dsh.runtime.host.FileCheckpoints.Variant(boundSid)))
                                        }
                                    }
                                }
                            }
                            reloadGroupsAsync(cp)
                        }
                    }
                }
            }
            ui.pendingAutoSend = draft
            android.widget.Toast.makeText(
                context,
                context.getString(com.dsh.feature.chat.R.string.vr_started, variantNumber),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    override suspend fun variantRows(): List<com.dsh.feature.chat.VariantRow> = withContext(Dispatchers.IO) {
        val cp = checkpoints() ?: return@withContext emptyList()
        val sid = ui.selectedSessionId ?: return@withContext emptyList()
        val g = cp.groupOf(sid) ?: return@withContext emptyList()
        val origin = cp.pointById(g.origin) ?: return@withContext emptyList()
        g.variants.mapIndexed { i, v ->
            val change = if (v.session == sid) cp.preview(origin) else v.result?.let(cp::pointById)?.let { cp.changes(origin, it) }
            com.dsh.feature.chat.VariantRow(i + 1, change?.let(::filesOf).orEmpty(), v.session == sid)
        }
    }

    override fun keepVariant(index: Int) {
        val sid = ui.selectedSessionId ?: return
        val capturedHost = host
        scope.launch {
            val cp = withContext(Dispatchers.IO) { checkpoints() } ?: return@launch
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val g = cp.groupOf(sid) ?: return@runCatching KeepOutcome.Failed
                    val candidate = g.variants.getOrNull(index) ?: return@runCatching KeepOutcome.Failed
                    // Повторный выбор уже открытого варианта — безопасный no-op без ошибки vr_failed (DSH-178).
                    if (candidate.session == sid) return@runCatching KeepOutcome.AlreadyCurrent
                    val point = candidate.result?.let(cp::pointById) ?: return@runCatching KeepOutcome.Failed
                    val result = cp.snapshot(sid, com.dsh.runtime.host.FileCheckpoints.VARIANT_TEXT)
                        ?: return@runCatching KeepOutcome.Failed
                    val updatedGroup = g.copy(variants = g.variants.map { if (it.session == sid) it.copy(result = result.id) else it })
                    // Фиксируем группу ДО перезаписи файлов на диске (DSH-179).
                    cp.putGroup(updatedGroup)
                    if (cp.restore(point, sid).isFailure) {
                        runCatching { cp.putGroup(g) }
                        return@runCatching KeepOutcome.Failed
                    }
                    KeepOutcome.Switched(candidate.session)
                }.getOrDefault(KeepOutcome.Failed)
            }
            reloadGroupsAsync(cp)
            when (outcome) {
                is KeepOutcome.AlreadyCurrent -> Unit
                is KeepOutcome.Failed -> {
                    android.widget.Toast.makeText(context, context.getString(com.dsh.feature.chat.R.string.vr_failed), android.widget.Toast.LENGTH_LONG).show()
                }
                is KeepOutcome.Switched -> {
                    ui.selectedSessionId = outcome.sessionId
                    runSuspendCatching { repository.watchSession(capturedHost, outcome.sessionId) }
                    android.widget.Toast.makeText(context, context.getString(com.dsh.feature.chat.R.string.vr_kept, index + 1), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private sealed interface KeepOutcome {
        data object AlreadyCurrent : KeepOutcome
        data object Failed : KeepOutcome
        data class Switched(val sessionId: String) : KeepOutcome
    }

    /**
     * Новая ветка до [message]: развилка на событии перед ним, текст — в поле ввода.
     * Возвращает true при успехе, чтобы вызывающий экран дождался результата (DSH-176).
     */
    override suspend fun rewindConversation(message: ChatMessage): Boolean {
        val draft = draftOf(message)
        if (!isAgentMode) {
            onDraft(draft)
            return true
        }
        val capturedHost = host
        val forked = if (message.seq > 1) {
            runSuspendCatching { repository.forkSession(capturedHost, message.sessionId, (message.seq - 1).toInt()) }.getOrNull()
        } else null
        if (message.seq > 1 && forked == null) {
            return false
        }
        ui.selectedSessionId = forked
        if (forked != null) runSuspendCatching { repository.watchSession(capturedHost, forked) }
        onDraft(draft)
        return true
    }
}
