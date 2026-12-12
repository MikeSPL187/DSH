package com.dsh

import com.dsh.core.data.DshRepository
import com.dsh.core.data.getResolvedBranchMessages
import com.dsh.core.data.observeActiveBranchByParent
import com.dsh.core.model.BranchTreeResolver
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.MessageRole
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.model.visibleText
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.RuntimePhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Эскалация обычного Direct/Incognito диалога в полноценный режим Linux Агента (`ChatMode.AGENT`):
 * - собирает и очищает историю через [SecretScrubber];
 * - прогревает `runtimeManager.warmUp(workspacePath)` на [Dispatchers.IO];
 * - создаёт Host-сессию (либо подставляет очищенный контекст в композицию, пока Linux стартует);
 * - переводит [AppUiState.chatMode] в [ChatMode.AGENT], ставит `escalatedToAgent = true`,
 *   и при переходе из Инкогнито бесследно очищает [IncognitoStore].
 */
object DirectEscalation {

    data class EscalationOutcome(
        val createdSessionId: String?,
        val scrubbedContext: String,
    )

    internal fun buildScrubbedContext(messages: List<ChatMessage>): String {
        val relevant = messages
            .filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
            .takeLast(MAX_CONTEXT_MESSAGES)
        if (relevant.isEmpty()) return ""
        val raw = buildString {
            appendLine("[Context from Direct chat]")
            for (msg in relevant) {
                val label = if (msg.role == MessageRole.USER) "User" else "Assistant"
                val text = msg.visibleText().trim().take(MAX_MSG_CHARS)
                if (text.isNotEmpty()) {
                    appendLine("$label: $text")
                }
            }
        }.trim()
        return SecretScrubber.scrub(raw).take(MAX_TOTAL_CONTEXT_CHARS)
    }

    suspend fun escalate(
        ui: AppUiState,
        runtimeUi: AppRuntimeUiState,
        repository: DshRepository,
        runtimeManager: HostRuntimeManager,
        workspaceRoot: File,
        directHostId: String = ui.activeHostId,
    ): EscalationOutcome {
        val wasIncognito = ui.chatMode == ChatMode.INCOGNITO
        val sourceMessages: List<ChatMessage> = if (wasIncognito) {
            val inc = IncognitoStore.state.value
            BranchTreeResolver.resolve(inc.messages, inc.activeBranchByParent).map { it.message }
        } else {
            val sid = ui.selectedSessionId
            if (sid.isNullOrBlank()) {
                emptyList()
            } else {
                val active = repository.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first()
                repository.getResolvedBranchMessages(DIRECT_HOST_ID, sid, active).map { it.message }
            }
        }

        val scrubbedContext = buildScrubbedContext(sourceMessages)
        val firstUserTitle = sourceMessages
            .firstOrNull { it.role == MessageRole.USER }
            ?.visibleText()
            ?.let(::sessionTitle)
            ?.takeIf { it.isNotBlank() }
            ?: "Agent session"

        val targetHostId = directHostId
            .takeIf { it != DIRECT_HOST_ID && it != com.dsh.core.model.INCOGNITO_HOST_ID }
            ?: HostDescriptor.Local().id
        val workspacePath = "/workspace/${runtimeUi.activeWorkspaceName}"

        var localRuntimeReady = true
        if (targetHostId == HostDescriptor.Local().id) {
            val installed = withContext(Dispatchers.IO) {
                runSuspendCatching { runtimeManager.isRootfsInstalled() }.getOrDefault(false)
            }
            if (!installed) {
                ui.activeHostId = targetHostId
                ui.chatMode = ChatMode.AGENT
                ui.escalatedToAgent = true
                ui.selectedSessionId = null
                if (scrubbedContext.isNotBlank()) {
                    ui.pendingComposerText = scrubbedContext
                }
                runtimeUi.forceRootfsInstall = true
                if (wasIncognito) {
                    IncognitoStore.clear()
                }
                return EscalationOutcome(
                    createdSessionId = null,
                    scrubbedContext = scrubbedContext,
                )
            }
            withContext(Dispatchers.IO) {
                runSuspendCatching { runtimeManager.warmUp(workspaceRoot.absolutePath) }
            }
            localRuntimeReady = awaitRuntimeRunning(runtimeManager)
        }

        ui.activeHostId = targetHostId
        ui.chatMode = ChatMode.AGENT
        ui.escalatedToAgent = true

        val created = if (localRuntimeReady) {
            runSuspendCatching {
                repository.createSession(
                    hostId = targetHostId,
                    title = firstUserTitle,
                    workspacePath = workspacePath,
                    agentPreset = (ui.pendingAgentPreset ?: ui.currentAppSettings.transcriptView).takeIf { it.isNotBlank() },
                ).getOrNull()
            }.getOrNull()
        } else {
            null
        }

        if (created != null) {
            ui.selectedSessionId = created.sessionId
            if (scrubbedContext.isNotBlank()) {
                ui.pendingComposerText = scrubbedContext
            }
        } else {
            ui.selectedSessionId = null
            if (scrubbedContext.isNotBlank()) {
                ui.pendingComposerText = scrubbedContext
            }
        }

        if (wasIncognito) {
            IncognitoStore.clear()
        }

        return EscalationOutcome(
            createdSessionId = created?.sessionId,
            scrubbedContext = scrubbedContext,
        )
    }

    private suspend fun awaitRuntimeRunning(
        runtimeManager: HostRuntimeManager,
        timeoutMs: Long = WARMUP_TIMEOUT_MS,
        pollIntervalMs: Long = WARMUP_POLL_MS,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val phase = runSuspendCatching { runtimeManager.getStatus().phase }.getOrNull()
            when (phase) {
                RuntimePhase.RUNNING -> return true
                RuntimePhase.UNINSTALLED, RuntimePhase.ERROR -> return false
                else -> Unit
            }
            if (System.currentTimeMillis() >= deadline) return false
            delay(pollIntervalMs)
        }
    }

    private const val MAX_CONTEXT_MESSAGES = 12
    private const val MAX_MSG_CHARS = 1500
    private const val MAX_TOTAL_CONTEXT_CHARS = 8000
    private const val WARMUP_TIMEOUT_MS = 18_000L
    private const val WARMUP_POLL_MS = 300L
}
