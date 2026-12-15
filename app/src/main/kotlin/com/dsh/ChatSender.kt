package com.dsh

import android.content.Context
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.dsh.core.data.DshRepository
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole
import com.dsh.feature.chat.ChatAttachment
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.RuntimePhase
import com.dsh.runtime.host.RuntimeStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Сессии ещё нет: пузырь первого сообщения новой сессии. */
internal const val PENDING_SESSION = "pending"

/**
 * Отправка сообщения из чата: «/команда» — Host (`commands/execute`, неизвестная команда
 * уходит обычным сообщением), иначе prompt в текущую сессию или новую (создаётся с первым
 * сообщением, при сбое Host перезапускается один раз). Картинки-вложения уходят частью
 * prompt (base64), файлы — ссылками «@путь». Пока ответ не пришёл, сообщение видно в
 * private journal. Отказ Host или сети — не потеря: пузырь остаётся с пометкой
 * «Не отправлено» и кнопкой «Повторить», которая отправляет тот же текст и те же картинки.
 */
class ChatSender(
    private val context: Context,
    private val scope: CoroutineScope,
    private val repository: DshRepository,
    private val ui: AppUiState,
    private val runtimeUi: AppRuntimeUiState,
    private val runtimeManager: HostRuntimeManager,
    private val attachments: SnapshotStateList<ChatAttachment>,
    private val workspaceRoot: () -> File,
    /** Точки возврата файлов открытого проекта; null — недоступны. */
    private val checkpoints: () -> com.dsh.runtime.host.FileCheckpoints? = { null },
    /** Точки возврата для конкретного проекта из очереди `SavedPrompt` (DSH-059). */
    private val checkpointsForWorkspace: ((workspaceRoot: File, workspaceName: String) -> com.dsh.runtime.host.FileCheckpoints?)? = null,
    /** Реактивный поток статуса Host (по умолчанию из DshApplication.hostRunner). */
    private val hostStatusFlow: StateFlow<RuntimeStatus>? = (context.applicationContext as? DshApplication)?.hostRunner?.statusFlow,
) {
    private val journal = (context.applicationContext as DshApplication).chatRunJournal
    private val activeSends = AtomicInteger(0)

    /**
     * «Сжать сейчас» из листа «Контекст и расход»: `/compact` прямо в `commands/execute`, мимо поля ввода —
     * черновик и вложения остаются на месте. Итог Host — тостом, затем свежая заполненность.
     */
    fun compactNow() {
        val sid = ui.selectedSessionId ?: return
        val hostId = ui.activeHostId
        toast(context.getString(com.dsh.feature.chat.R.string.ctx_compacting))
        scope.launch {
            val result = repository.commands.executeHostCommand(hostId, sid, "/compact")
            toast(result?.let { it.text ?: it.kind } ?: context.getString(com.dsh.feature.chat.R.string.ctx_compact_failed))
            repository.refreshSessionStats(hostId, sid)
        }
    }

    /** Снимок цели отправки, захваченный синхронно до асинхронного развёртывания `@`-упоминаний. */
    data class SendSnapshot(
        val hostId: String,
        val sessionId: String?,
        val pendingChatId: String,
        val workspace: String,
        val workspaceName: String,
        val attachments: List<ChatAttachment>,
        val quote: com.dsh.core.model.QuotedReply?,
        val planMode: Boolean,
        val pendingPermissionPreset: String?,
        val deliveryMode: String = "queue",
    )

    fun send(text: String, model: ModelChoice, snapshot: SendSnapshot? = null) {
        // Слэш-команда идёт в commands/execute; захватываем (hostId, sessionId, workspace) синхронно до launch (DSH-058).
        val commandLine = text.trim()
        val commandHost = snapshot?.hostId ?: ui.activeHostId
        val commandSession = if (snapshot != null) snapshot.sessionId else ui.selectedSessionId
        val commandPendingChatId = snapshot?.pendingChatId ?: ui.pendingChatId
        val commandWorkspace = snapshot?.workspace?.ifBlank { workspaceRoot().absolutePath } ?: workspaceRoot().absolutePath
        val commandWorkspaceName = snapshot?.workspaceName?.ifBlank { runtimeUi.activeWorkspaceName } ?: runtimeUi.activeWorkspaceName
        val effectiveAttachments = snapshot?.attachments ?: attachments.toList()
        if (commandLine.startsWith("/")) {
            val slashToken = commandLine.substringBefore(' ').substringBefore('\n').lowercase()
            if (commandSession != null) {
                // Вложения уже в тексте команды (@путь); картинки команде не передать — сказать, а не
                // оставлять их в поле: иначе они молча ушли бы со следующим сообщением.
                if (effectiveAttachments.any { imageTypeOf(it.displayName) != null }) toast(context.getString(R.string.cmd_images_skipped))
                if (snapshot == null) attachments.clear()
                executeSlashCommand(
                    commandHost = commandHost,
                    commandSession = commandSession,
                    commandLine = commandLine,
                    model = model,
                    commandWorkspace = commandWorkspace,
                    commandWorkspaceName = commandWorkspaceName,
                    conversationId = commandPendingChatId,
                )
                return
            }
            val knownHostCommands = repository.commands.hostCommandsFlow.value
                .map { "/" + it.name.trimStart('/').lowercase() }
                .toSet()
            val sessionOnlyCommands = SESSION_ONLY_SLASH_COMMANDS + (knownHostCommands - "/goal")
            if (slashToken in sessionOnlyCommands) {
                if (snapshot == null) attachments.clear()
                toast(context.getString(com.dsh.feature.chat.R.string.cmd_requires_session))
                return
            }
            if (slashToken == "/goal") {
                val goalArg = commandLine.substringAfter(' ', "").trim()
                if (goalArg.isBlank()) {
                    toast(context.getString(com.dsh.feature.chat.R.string.cmd_goal_hint))
                    return
                }
                if (effectiveAttachments.any { imageTypeOf(it.displayName) != null }) toast(context.getString(R.string.cmd_images_skipped))
                if (snapshot == null) attachments.clear()
                val presetForNew = if (snapshot != null) snapshot.pendingPermissionPreset else ui.pendingPermissionPreset
                scope.launch {
                    val created = repository.createSession(
                        commandHost,
                        sessionTitle(goalArg),
                        "/workspace/$commandWorkspaceName",
                        (ui.pendingAgentPreset ?: ui.currentAppSettings.transcriptView).takeIf { it.isNotBlank() },
                    )
                    val newSid = created.getOrNull()?.sessionId
                    if (newSid == null || !com.dsh.core.model.WorkspacePathGuard.isSafeSegment(newSid)) {
                        toast(context.getString(R.string.session_create_failed), long = true)
                        return@launch
                    }
                    ui.bindPendingSession(commandPendingChatId, newSid)
                    repository.selectModel(commandHost, newSid, model.modelId, model.providerId, model.reasoningEffort)
                    val perm = presetForNew ?: com.dsh.feature.settings.HostPermissionPreset.current?.takeIf { it.isNotBlank() } ?: DEFAULT_PERMISSION_PRESET
                    if (repository.selectPermissionPreset(commandHost, newSid, perm) && ui.pendingPermissionPreset == perm) {
                        ui.pendingPermissionPreset = null
                    }
                    executeSlashCommand(
                        commandHost = commandHost,
                        commandSession = newSid,
                        commandLine = commandLine,
                        model = model,
                        commandWorkspace = commandWorkspace,
                        commandWorkspaceName = commandWorkspaceName,
                        conversationId = commandPendingChatId,
                    )
                }
                return
            }
        }
        val activeQuote = if (snapshot != null) snapshot.quote else ui.activeDirectQuote.also { if (it != null) ui.activeDirectQuote = null }
        val quotedText = formatQuotedPrompt(text, activeQuote)
        val isPlanMode = snapshot?.planMode ?: runtimeUi.chatPlanMode
        val prompt = if (isPlanMode) context.getString(R.string.plan_prompt_prefix) + quotedText else quotedText
        // Картинки уходят частью image внутри prompt (base64) — модель с
        // поддержкой изображений видит их; остальные файлы — ссылкой @.
        // Разрешение относительных путей через File.isFile вынесено в deliver() на Dispatchers.IO.
        val images = effectiveAttachments.mapNotNull { attachment ->
            val mediaType = imageTypeOf(attachment.displayName) ?: return@mapNotNull null
            SavedImage(attachment.workspaceRelativePath, mediaType, attachment.displayName, attachment.localPath.orEmpty())
        }
        if (snapshot == null) attachments.clear()
        val pendingPerm = if (snapshot != null) {
            snapshot.pendingPermissionPreset.takeIf { commandSession == null }
        } else {
            ui.pendingPermissionPreset.takeIf { ui.selectedSessionId == null }
        }
        dispatch(
            SavedPrompt(
                text = quotedText,
                prompt = prompt,
                images = images,
                model = model,
                permission = pendingPerm,
                hostId = commandHost,
                sessionId = commandSession,
                workspace = commandWorkspace,
                workspaceName = commandWorkspaceName,
                conversationId = if (snapshot != null) commandPendingChatId else "",
                deliveryMode = snapshot?.deliveryMode ?: "queue",
            ),
            useExplicitTarget = snapshot != null,
        )
    }

    private fun executeSlashCommand(
        commandHost: String,
        commandSession: String,
        commandLine: String,
        model: ModelChoice,
        commandWorkspace: String,
        commandWorkspaceName: String,
        conversationId: String,
    ) {
        scope.launch {
            when (val outcome = repository.commands.executeHostCommandOutcome(commandHost, commandSession, commandLine)) {
                is com.dsh.core.data.CommandExecuteOutcome.Executed -> {
                    toast(outcome.result.text ?: outcome.result.kind)
                    repository.refreshSessionStats(commandHost, commandSession)
                }
                is com.dsh.core.data.CommandExecuteOutcome.TransportError -> {
                    // При транспортной ошибке НЕ отправляем команду как обычное сообщение в другой чат (DSH-058).
                    toast(friendlySendError(outcome.message), long = true)
                }
                is com.dsh.core.data.CommandExecuteOutcome.UnknownCommand -> {
                    dispatch(
                        SavedPrompt(
                            text = commandLine,
                            prompt = commandLine,
                            images = emptyList(),
                            model = model,
                            hostId = commandHost,
                            sessionId = commandSession,
                            workspace = commandWorkspace,
                            workspaceName = commandWorkspaceName,
                            conversationId = conversationId,
                        ),
                        useExplicitTarget = true,
                    )
                }
            }
        }
    }

    /** «Повторить» у неотправленного сообщения. */
    fun retry(messageId: String) {
        val outgoing = journal.records.value.firstOrNull { it.id == messageId } ?: return
        if (outgoing.status in ChatRunJournal.ACTIVE) return
        ui.activeHostId = outgoing.hostId
        ui.selectedSessionId = outgoing.sessionId
        dispatch(outgoing.copy(id = "", status = com.dsh.core.model.RunStatus.QUEUED, error = null, partial = "", startedSeq = 0, conversationId = if (outgoing.sessionId == null) ui.pendingChatId else outgoing.conversationId), replacing = messageId)
    }

    private fun dispatch(
        outgoing: SavedPrompt,
        replacing: String? = null,
        useExplicitTarget: Boolean = false,
    ) {
        val (capturedSession, capturedPendingChatId) = ui.captureSessionTarget()
        val targetHost = if (useExplicitTarget) outgoing.hostId else ui.activeHostId
        val targetSession = if (useExplicitTarget) outgoing.sessionId else capturedSession
        val submission = journal.reserveSubmission(targetHost)
        val request = outgoing.copy(
            id = java.util.UUID.randomUUID().toString(),
            hostId = targetHost,
            sessionId = targetSession,
            workspace = outgoing.workspace.ifBlank { workspaceRoot().absolutePath },
            workspaceName = outgoing.workspaceName.ifBlank { runtimeUi.activeWorkspaceName },
            createdAt = System.currentTimeMillis(),
            submissionOrder = submission.order,
            conversationId = outgoing.conversationId.ifBlank { capturedPendingChatId },
        )
        (context.applicationContext as DshApplication).applicationScope.launch {
            activeSends.incrementAndGet()
            runtimeUi.isSending = true
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        journal.put(request)
                        if (replacing != null) journal.remove(replacing)
                    }
                }
                kotlinx.coroutines.withTimeoutOrNull(DELIVER_QUEUE_WAIT_MS) {
                    submission.previous?.await()
                }
                val outcome = kotlinx.coroutines.withTimeoutOrNull(DELIVER_TIMEOUT_MS) {
                    deliver(request, request.id) to true
                }
                val error = if (outcome == null) {
                    com.dsh.core.model.Tr.t("Request timed out. Retry.", "Истекло время отправки. Повторите.")
                } else {
                    outcome.first
                }
                if (error != null) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching {
                            journal.update(request.id) { it.copy(status = com.dsh.core.model.RunStatus.FAILED, error = error) }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                // The application-owned journal survives Activity recreation and process death.
                throw cancelled
            } catch (error: Exception) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                    // Перехватываем возможный IOException при записи в журнал на полном диске (DSH-049).
                    runCatching {
                        journal.update(request.id) { it.copy(status = com.dsh.core.model.RunStatus.FAILED, error = friendlySendError(error.message.orEmpty())) }
                    }
                }
            } finally {
                if (activeSends.decrementAndGet() <= 0) runtimeUi.isSending = false
                submission.completion.complete(Unit)
            }
        }
    }

    /** Отправить; null — Host принял prompt, иначе причина отказа. */
    private suspend fun deliver(outgoing: SavedPrompt, localId: String): String? {
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        val network = connectivity?.activeNetwork
        val caps = network?.let { connectivity.getNetworkCapabilities(it) }
        val hasInternet = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val hasLanOrVpn = caps != null && (
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
            )
        if (!hasUsableTransport(network != null, hasInternet, hasLanOrVpn)) {
            return com.dsh.core.model.Tr.t("No network connection. Connect and retry.", "Нет подключения к сети. Подключитесь и повторите.")
        }
        var sid = outgoing.sessionId ?: journal.sessionForConversation(outgoing.hostId, outgoing.conversationId)
        var createdSession = false
        // Открытая сессия используется всегда. liveSessionIds значит только
        // «идёт ход» и пустеет после хода: раньше по нему каждое второе сообщение
        // создавало новую сессию (казалось, что сессия меняется, а ответа нет).
        if (sid == null) {
            val isLocalHost = outgoing.hostId == com.dsh.core.model.HostDescriptor.Local().id
            suspend fun createOnce(): Result<com.dsh.core.model.SessionInfo> = repository.createSession(
                outgoing.hostId,
                sessionTitle(outgoing.text),
                "/workspace/${outgoing.workspaceName}",
                (ui.pendingAgentPreset ?: ui.currentAppSettings.transcriptView).takeIf { it.isNotBlank() },
            )
            var createResult = createOnce()
            sid = createResult.getOrNull()?.sessionId
            if (sid == null && isLocalHost) {
                // Только для локального Host: один перезапуск и реактивное ожидание статуса (DSH-051).
                runtimeManager.start(outgoing.workspace)
                val flow = hostStatusFlow
                if (flow != null) {
                    withTimeoutOrNull(HOST_RESTART_WAIT_MS) {
                        flow.first { it.phase == RuntimePhase.RUNNING || it.phase == RuntimePhase.ERROR }
                    }
                }
                createResult = createOnce()
                sid = createResult.getOrNull()?.sessionId
            }
            if (sid == null) {
                val err = createResult.exceptionOrNull()?.message
                return if (!isLocalHost && !err.isNullOrBlank()) friendlySendError(err)
                else context.getString(R.string.session_create_failed)
            }
            // Валидируем sid против path traversal и создаём локальную папку сессии только для локального Host (DSH-051).
            val safeSid = sid
            if (!com.dsh.core.model.WorkspacePathGuard.isSafeSegment(safeSid)) {
                return context.getString(R.string.session_create_failed)
            }
            if (isLocalHost) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val baseDir = File(context.filesDir, "$HOST_SESSIONS_DIR/${workspaceSessionDirName(outgoing.workspaceName)}")
                    baseDir.mkdirs()
                    com.dsh.core.model.WorkspacePathGuard.resolveInside(baseDir, safeSid, allowRoot = false)?.mkdirs()
                }
            }
            createdSession = true
            val created = sid
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { journal.bindConversation(outgoing.hostId, outgoing.conversationId, created) }
            }
            // Не перебиваем ручной переход пользователя в другую существующую сессию (DSH-171).
            ui.bindPendingSession(outgoing.conversationId, sid)
        }
        val targetSession = sid
        // The previous queued request may have created the session but failed model setup.
        // Sharing its session ID is not evidence that the selected model reached the Host.
        val needsModelSelection = createdSession || outgoing.requiresModelSelection || journal.records.value.any {
            it.hostId == outgoing.hostId && it.sessionId == targetSession && it.requiresModelSelection
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                journal.update(localId) { it.copy(sessionId = targetSession, requiresModelSelection = needsModelSelection) }
            }
        }
        // Выбор модели в modelSelection пишется только для новой сессии;
        // у существующей не перезаписывается (раньше провайдер каждый раз брался
        // из аккаунта, у Kimi и моделей подписки он ломался, и ответ был пустым).
        if (needsModelSelection) {
            // Модель, уровень рассуждений и права, выбранные до первого сообщения (G-23): раньше выбор без
            // сессии молча пропадал, и новая сессия шла с правами по умолчанию. Отказ — видимое сообщение.
            val selected = repository.selectModel(outgoing.hostId, sid, outgoing.model.modelId, outgoing.model.providerId, outgoing.model.reasoningEffort)
            if (selected.isFailure) return context.getString(R.string.model_switch_failed, selected.exceptionOrNull()?.message.orEmpty())
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { journal.modelSelected(outgoing.hostId, targetSession) }
            }
        }
        // Права новой сессии применяются всегда явно: без подтверждённого пресета prompt не уходит.
        val effectivePreset = outgoing.permission ?: if (createdSession) {
            val layout = (context.applicationContext as DshApplication).runtimeLayout
            val cloned = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.dsh.runtime.host.ClonedProjects.contains(layout, outgoing.workspaceName)
            }
            val resolved = clonedProjectPreset(cloned, sessionId = null, pending = null)
                ?: com.dsh.feature.settings.HostPermissionPreset.current?.takeIf { it.isNotBlank() }
                ?: DEFAULT_PERMISSION_PRESET
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { journal.update(localId) { it.copy(permission = resolved) } }
            }
            resolved
        } else null
        effectivePreset?.let { preset ->
            if (!repository.selectPermissionPreset(outgoing.hostId, sid, preset)) return context.getString(R.string.perm_switch_failed)
            if (ui.pendingPermissionPreset == preset) ui.pendingPermissionPreset = null
        }
        val encodedImages = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val wsRoot = outgoing.workspace.takeIf { it.isNotBlank() }?.let(::File) ?: workspaceRoot()
            var totalInlineBytes = 0L
            outgoing.images.map { image ->
                val resolved = resolveAttachmentFile(image.path, wsRoot, outgoing.workspaceName, image.localPath)
                when (val encoded = PromptImageEncoder.encodeResult(resolved, image.mediaType, image.name)) {
                    is PromptImageEncoder.EncodeResult.Ok -> {
                        totalInlineBytes += PromptImageEncoder.estimatedPayloadBytes(encoded.part)
                        if (totalInlineBytes > PromptImageEncoder.MAX_REQUEST_INLINE_IMAGE_BYTES) {
                            error(context.getString(R.string.send_image_too_large))
                        }
                        encoded.part
                    }
                    is PromptImageEncoder.EncodeResult.Missing -> error(context.getString(R.string.send_attachment_missing))
                    is PromptImageEncoder.EncodeResult.TooLarge -> error(context.getString(R.string.send_image_too_large))
                    is PromptImageEncoder.EncodeResult.Unsupported -> error(context.getString(R.string.send_image_invalid))
                }
            }
        }
        snapshotBefore(outgoing, sid, localId)
        return repository.sendMessage(outgoing.hostId, sid, outgoing.prompt, encodedImages, requestId = localId, mode = outgoing.deliveryMode)
            .exceptionOrNull()?.let { friendlySendError(it.message.orEmpty(), (it as? com.dsh.core.data.HostRequestException)?.code) }
    }

    /**
     * Точка возврата файлов перед сообщением.
     * - Использует проект, зафиксированный в момент постановки `SavedPrompt` в очередь (DSH-059).
     * - Либо дожидается завершения снимка до `sendMessage`, либо отменяет и полностью останавливает его,
     *   чтобы фоновый `snapshot` никогда не захватил начавшиеся правки агента (DSH-050).
     */
    private suspend fun snapshotBefore(outgoing: SavedPrompt, sid: String, requestId: String) {
        val wsRoot = outgoing.workspace.takeIf { it.isNotBlank() }?.let(::File) ?: workspaceRoot()
        val cp = checkpointsForWorkspace?.invoke(wsRoot, outgoing.workspaceName) ?: checkpoints() ?: return
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val job = scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            cp.snapshot(
                session = sid,
                text = outgoing.prompt,
                requestId = requestId,
                cancelCheck = { cancelled.get() },
            )
        }
        val completed = kotlinx.coroutines.withTimeoutOrNull(SNAPSHOT_WAIT_MS) { job.join() } != null
        if (!completed) {
            cancelled.set(true)
            job.cancel()
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                kotlinx.coroutines.withTimeoutOrNull(1_500L) { job.join() }
            }
        }
    }

    private fun toast(text: String, long: Boolean = false) {
        val show = {
            android.widget.Toast.makeText(
                context, text, if (long) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
        val mainLooper = android.os.Looper.getMainLooper()
        if (mainLooper != null && android.os.Looper.myLooper() != mainLooper) {
            android.os.Handler(mainLooper).post(show)
        } else {
            show()
        }
    }
}

private val SESSION_ONLY_SLASH_COMMANDS = setOf("/compact", "/feedback", "/export")
private const val SNAPSHOT_WAIT_MS = 2_000L
private const val HOST_RESTART_WAIT_MS = 10_000L
private const val DELIVER_QUEUE_WAIT_MS = 60_000L
private const val DELIVER_TIMEOUT_MS = 90_000L

/** Доступность транспорта: обычный интернет либо локальная LAN/VPN сеть (без жёсткого NET_CAPABILITY_INTERNET). */
internal fun hasUsableTransport(
    hasActiveNetwork: Boolean,
    hasInternet: Boolean,
    hasLanOrVpn: Boolean,
): Boolean = hasActiveNetwork && (hasInternet || hasLanOrVpn)

internal fun resolveAttachmentFile(
    path: String,
    workspaceRoot: File,
    workspaceName: String,
    localPath: String = "",
): File = listOfNotNull(
    // Сначала точный localPath импорта, затем папка проекта <workspaceRoot>/<workspaceName>, и лишь затем корень (DSH-143).
    localPath.takeIf { it.isNotBlank() }?.let(::File),
    File(path).takeIf { it.isAbsolute },
    workspaceName.takeIf { it.isNotBlank() }?.let { File(File(workspaceRoot, it), path) },
    File(workspaceRoot, path),
).firstOrNull { it.isFile } ?: workspaceName.takeIf { it.isNotBlank() }?.let { File(File(workspaceRoot, it), path) } ?: File(workspaceRoot, path)

/** Тип картинки, которая уходит частью image внутри prompt; null — файл уходит ссылкой @. */
private fun imageTypeOf(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    else -> null
}

/** Keep complete words in generated session titles; the UI handles visual ellipsis. */
internal fun sessionTitle(text: String): String {
    return text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
}

internal fun friendlySendError(raw: String, code: String? = null): String = if (code?.startsWith("dsh/auth/") == true) raw
else if (Regex("transport|network|connect|timeout|socket", RegexOption.IGNORE_CASE).containsMatchIn(raw))
    com.dsh.core.model.Tr.t("Could not reach the Host or model. Check the connection and retry.", "Нет связи с Host или моделью. Проверьте соединение и повторите.")
else raw.ifBlank { com.dsh.core.model.Tr.t("The request was not sent. You can retry it.", "Запрос не отправлен. Его можно повторить.") }
