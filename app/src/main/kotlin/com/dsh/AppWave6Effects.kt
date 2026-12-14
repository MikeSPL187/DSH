package com.dsh

import android.app.KeyguardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.dsh.core.data.DshRepository
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.protocol.ForwardedWaterfall
import com.dsh.core.model.ChatMode
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.TodoEntryInfo
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.runtime.host.RuntimeLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

internal data class LiveProgressNotificationState(
    val active: Boolean,
    val hostId: String = "",
    val sessionId: String? = null,
    val title: String = "",
    val statusText: String = "",
    val approvalEventId: String? = null,
    val approvalToolName: String? = null,
    val screenLocked: Boolean = false,
    val activeRunning: Boolean = false,
)

/**
 * Чистое вычисление состояния Live Progress Notification (ID 1950):
 * учитывает интерактивные одобрения, активные сессии, [DshUserPrefs.biometric],
 * [BiometricLock.locked], системный Keyguard, прогресс шагов из `todos` и имя активного инструмента.
 */
internal fun resolveLiveProgressState(
    notificationsEnabled: Boolean,
    activeHostId: String,
    selectedSessionId: String?,
    runningSessionIds: Set<String>,
    pendingApprovals: List<ForwardedWaterfall>,
    pendingQuestions: List<ForwardedWaterfall>,
    sessions: List<SessionInfo>,
    isAutomationSession: (hostId: String, sessionId: String?) -> Boolean,
    screenLocked: Boolean,
    defaultRunningTitle: String,
    defaultQuestionStatus: String,
    todos: List<TodoEntryInfo> = emptyList(),
    activeToolName: String? = null,
    stepFormat: (current: Int, total: Int) -> String = { cur, total -> "$cur/$total" },
    waitingReplyLabel: String = defaultQuestionStatus,
    notifAskEnabled: Boolean = true,
): LiveProgressNotificationState {
    if (!notificationsEnabled) return LiveProgressNotificationState(active = false)

    if (notifAskEnabled) {
        val interactiveApproval = pendingApprovals.firstOrNull { w ->
            !isAutomationSession(w.hostId, w.agentId)
        }
        if (interactiveApproval != null) {
            val tool = (interactiveApproval.request["toolName"] as? JsonPrimitive)?.content
                ?.takeIf { it.isNotBlank() }
            val reason = (interactiveApproval.request["reason"] as? JsonPrimitive)?.content.orEmpty()
            val sid = interactiveApproval.agentId ?: selectedSessionId
            val title = sessions.firstOrNull { it.sessionId == sid }?.title.orEmpty()
            return LiveProgressNotificationState(
                active = true,
                hostId = interactiveApproval.hostId,
                sessionId = sid,
                title = title,
                statusText = reason,
                approvalEventId = interactiveApproval.eventId,
                approvalToolName = tool,
                screenLocked = screenLocked,
                activeRunning = false,
            )
        }

        val interactiveQuestion = pendingQuestions.firstOrNull { q ->
            !isAutomationSession(q.hostId, q.agentId)
        }
        if (interactiveQuestion != null) {
            val sid = interactiveQuestion.agentId ?: selectedSessionId
            val title = sessions.firstOrNull { it.sessionId == sid }?.title.orEmpty()
                .ifBlank { defaultRunningTitle }
            return LiveProgressNotificationState(
                active = true,
                hostId = interactiveQuestion.hostId,
                sessionId = sid,
                title = title,
                statusText = waitingReplyLabel,
                screenLocked = screenLocked,
                activeRunning = false,
            )
        }
    }

    val activeRunningSid = selectedSessionId?.takeIf { it in runningSessionIds }
        ?: runningSessionIds.firstOrNull()
    if (activeRunningSid != null) {
        val title = sessions.firstOrNull { it.sessionId == activeRunningSid }?.title.orEmpty()
            .ifBlank { defaultRunningTitle }
        val stepPart = if (todos.isNotEmpty()) {
            val completed = todos.count { it.status == "completed" }
            val currentStep = (completed + 1).coerceAtMost(todos.size)
            val currentLabel = todos.firstOrNull { it.status == "in_progress" }?.content
                ?.trim()
                ?.take(60)
                ?.takeIf { it.isNotBlank() }
            listOfNotNull(stepFormat(currentStep, todos.size), currentLabel).joinToString(" · ")
        } else {
            null
        }
        val toolPart = activeToolName?.trim()?.takeIf { it.isNotBlank() }
        val richStatus = listOfNotNull(stepPart, toolPart)
            .joinToString(" · ")
            .ifBlank { defaultRunningTitle }
        return LiveProgressNotificationState(
            active = true,
            hostId = activeHostId,
            sessionId = activeRunningSid,
            title = title,
            statusText = richStatus,
            screenLocked = screenLocked,
            activeRunning = true,
        )
    }

    return LiveProgressNotificationState(active = false)
}

/**
 * До-воротные эффекты Wave 6:
 * - мгновенное переключение режима из [IncomingShare] (`VOICE`, `INCOGNITO`, `CODE`, `NEW_CHAT`, `TERMINAL`, `FILES`),
 *   чтобы не блокироваться экраном загрузки Linux при 0ms входе;
 * - фоновое определение кодового проекта через [WorkspaceDetector] для «Хамелеона»;
 * - управление Live Progress Notification ([DshNotifications.showLiveProgress] / [cancelProgress]).
 */
@Composable
internal fun AppWave6PreGateEffects(
    context: Context,
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    layout: RuntimeLayout,
    activeWorkspace: File,
    sessions: List<SessionInfo>,
    runningSessionIds: Set<String>,
    pendingApprovalWaterfalls: List<ForwardedWaterfall>,
    pendingQuestions: List<ForwardedWaterfall>,
    todos: List<TodoEntryInfo> = emptyList(),
    activeToolName: String? = null,
) {
    val screenLocked = LocalScreenLocked.current || ScreenLockState.locked
    val incomingQueue by IncomingShare.pendingQueue.collectAsState()
    val incomingSingle by IncomingShare.pending.collectAsState()
    val incoming = incomingQueue.firstOrNull() ?: incomingSingle
    LaunchedEffect(incoming, runtimeUi.showOnboarding, screenLocked) {
        if (runtimeUi.showOnboarding || screenLocked) return@LaunchedEffect
        val inc = incoming ?: return@LaunchedEffect
        when (inc.target) {
            Incoming.Target.VOICE -> {
                IncomingShare.consume(inc)
                ui.selectedSessionId = null
                ui.chatMode = ChatMode.DIRECT
                ui.escalatedToAgent = false
                ui.activePage = ActivePage.CHAT
                ui.pendingVoiceRecord = true
                if (!inc.text.isNullOrBlank()) ui.pendingComposerText = inc.text
            }
            Incoming.Target.CAMERA -> {
                IncomingShare.consume(inc)
                if (ui.selectedSessionId?.startsWith("direct-") != true) ui.selectedSessionId = null
                ui.chatMode = ChatMode.DIRECT
                ui.escalatedToAgent = false
                ui.activePage = ActivePage.CHAT
                ui.pendingCameraCapture = true
                if (!inc.text.isNullOrBlank()) ui.pendingComposerText = inc.text
            }
            Incoming.Target.INCOGNITO -> {
                IncomingShare.consume(inc)
                ui.selectedSessionId = null
                ui.chatMode = ChatMode.INCOGNITO
                ui.escalatedToAgent = false
                ui.activePage = ActivePage.CHAT
                if (!inc.text.isNullOrBlank()) ui.pendingComposerText = inc.text
            }
            Incoming.Target.CODE -> {
                IncomingShare.consume(inc)
                ui.selectedSessionId = null
                ui.chatMode = ChatMode.AGENT
                ui.escalatedToAgent = true
                ui.activePage = ActivePage.CHAT
                if (!inc.text.isNullOrBlank()) ui.pendingComposerText = inc.text
            }
            Incoming.Target.TERMINAL -> {
                IncomingShare.consume(inc)
                ui.activePage = ActivePage.TERMINAL
            }
            Incoming.Target.FILES -> {
                IncomingShare.consume(inc)
                ui.activePage = ActivePage.FILES
            }
            Incoming.Target.DEVTOOLS_CONTEXT -> {
                IncomingShare.consume(inc)
                ui.activePage = ActivePage.CHAT
                if (!inc.text.isNullOrBlank()) ui.pendingComposerText = inc.text
            }
            Incoming.Target.NEW_CHAT -> {
                if (ui.selectedSessionId != null) ui.selectedSessionId = null
                ui.chatMode = ChatMode.DIRECT
                ui.escalatedToAgent = false
                ui.activePage = ActivePage.CHAT
                if (inc.files.isEmpty() && inc.skipped.isEmpty()) {
                    IncomingShare.consume(inc)
                    if (!inc.text.isNullOrBlank()) {
                        val prev = ui.pendingComposerText
                        ui.pendingComposerText = if (prev.isNullOrBlank()) inc.text else "$prev\n\n${inc.text}"
                    }
                }
            }
        }
    }

    LaunchedEffect(ui.filesDir, activeWorkspace, runtimeUi.activeWorkspaceName, runtimeUi.workspaceRevision) {
        val folderDir = File(activeWorkspace, runtimeUi.activeWorkspaceName)
        val detected = withContext(Dispatchers.IO) {
            WorkspaceDetector.isCodingWorkspace(ui.filesDir) ||
                WorkspaceDetector.isCodingWorkspace(folderDir)
        }
        ui.isCodingWorkspace = detected
    }

    val biometricLocked = DshUserPrefs.biometric && BiometricLock.isLockedNow()
    val notifAskEnabled = DshUserPrefs.notifAsk
    LaunchedEffect(
        ui.currentAppSettings.notificationsEnabled,
        notifAskEnabled,
        ui.activeHostId,
        ui.selectedSessionId,
        runningSessionIds,
        pendingApprovalWaterfalls,
        pendingQuestions,
        sessions,
        todos,
        activeToolName,
        biometricLocked,
    ) {
        val keyguardLocked = runCatching {
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        }.getOrDefault(false)
        val state = resolveLiveProgressState(
            notificationsEnabled = ui.currentAppSettings.notificationsEnabled,
            activeHostId = ui.activeHostId,
            selectedSessionId = ui.selectedSessionId,
            runningSessionIds = runningSessionIds,
            pendingApprovals = pendingApprovalWaterfalls,
            pendingQuestions = pendingQuestions,
            sessions = sessions,
            isAutomationSession = AutomationRunner::ownsSession,
            screenLocked = biometricLocked || keyguardLocked,
            defaultRunningTitle = context.getString(R.string.notify_progress_running),
            defaultQuestionStatus = context.getString(R.string.notify_progress_approval_title),
            todos = todos,
            activeToolName = activeToolName,
            stepFormat = { cur, total -> context.getString(R.string.notify_progress_step, cur, total) },
            waitingReplyLabel = context.getString(R.string.notify_progress_waiting_reply),
            notifAskEnabled = notifAskEnabled,
        )
        if (state.active) {
            DshNotifications.showLiveProgress(
                context = context,
                hostId = state.hostId,
                sessionId = state.sessionId,
                title = state.title,
                statusText = state.statusText,
                approvalEventId = state.approvalEventId,
                approvalToolName = state.approvalToolName,
                screenLocked = state.screenLocked,
                activeRunning = state.activeRunning,
            )
        } else {
            DshNotifications.cancelProgress(context)
        }
    }
}

/**
 * Пост-воротные эффекты Wave 6:
 * - автозапуск голосовой записи по `ui.pendingVoiceRecord` (с виджета / ярлыка);
 * - автозапуск камеры чата по `ui.pendingCameraCapture` (с виджета);
 * - импорт файловых вложений из `ACTION_SEND` / `ACTION_SEND_MULTIPLE`.
 */
@Composable
internal fun AppWave6PostGateEffects(
    context: Context,
    ui: AppUiState,
    voice: VoiceInput,
    voiceEnabled: Boolean,
    importAttachments: (List<Uri>, () -> Unit) -> Unit,
    onLaunchCamera: (() -> Unit)? = null,
) {
    val screenLocked = LocalScreenLocked.current || ScreenLockState.locked
    LaunchedEffect(ui.pendingVoiceRecord, ui.activePage, voiceEnabled, screenLocked) {
        if (screenLocked || !ui.pendingVoiceRecord || ui.activePage != ActivePage.CHAT) return@LaunchedEffect
        ui.pendingVoiceRecord = false
        if (voiceEnabled) {
            voice.start()
        } else {
            Toast.makeText(context, context.getString(R.string.voice_service_unavailable), Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(ui.pendingCameraCapture, ui.activePage, onLaunchCamera, screenLocked) {
        if (screenLocked || !ui.pendingCameraCapture || ui.activePage != ActivePage.CHAT) return@LaunchedEffect
        ui.pendingCameraCapture = false
        val launch = onLaunchCamera
        if (launch != null) {
            launch()
        } else {
            Toast.makeText(context, context.getString(R.string.camera_unavailable), Toast.LENGTH_SHORT).show()
        }
    }

    val incomingQueue by IncomingShare.pendingQueue.collectAsState()
    val incomingSingle by IncomingShare.pending.collectAsState()
    val fileShareBatch = remember(incomingQueue, incomingSingle) {
        val queued = incomingQueue.filter { it.target == Incoming.Target.NEW_CHAT && (it.files.isNotEmpty() || it.skipped.isNotEmpty()) }
        if (queued.isNotEmpty()) queued
        else listOfNotNull(incomingSingle?.takeIf { it.target == Incoming.Target.NEW_CHAT && (it.files.isNotEmpty() || it.skipped.isNotEmpty()) })
    }
    LaunchedEffect(fileShareBatch, screenLocked) {
        if (screenLocked || fileShareBatch.isEmpty()) return@LaunchedEffect
        // Склеиваем одновременные NEW_CHAT элементы в один пакет, не вращая pendingChatId посреди импорта (DSH-060, DSH-139).
        fileShareBatch.forEach { IncomingShare.consume(it) }
        if (ui.selectedSessionId != null) ui.selectedSessionId = null
        ui.chatMode = ChatMode.DIRECT
        ui.activePage = ActivePage.CHAT
        val allFiles = fileShareBatch.flatMap { it.files }
        val allTexts = fileShareBatch.mapNotNull { it.text?.takeIf { t -> t.isNotBlank() } }
        val allSkipped = fileShareBatch.flatMap { it.skipped }
        if (allFiles.isNotEmpty()) {
            importAttachments(allFiles.map { Uri.fromFile(it) }) {
                allFiles.forEach { it.delete() }
            }
        }
        if (allTexts.isNotEmpty()) {
            val joined = allTexts.joinToString("\n\n")
            val prev = ui.pendingComposerText
            ui.pendingComposerText = if (prev.isNullOrBlank()) joined else "$prev\n\n$joined"
        }
        if (allSkipped.isNotEmpty()) {
            Toast.makeText(
                context,
                context.resources.getQuantityString(R.plurals.share_skipped, allSkipped.size, allSkipped.size),
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}
