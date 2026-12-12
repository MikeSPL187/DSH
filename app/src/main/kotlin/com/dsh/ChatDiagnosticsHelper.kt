package com.dsh

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dsh.core.model.ChatMode
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.ChangesSummaryInfo
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.runtime.host.LspServers
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.WorkspaceCodeIntel
import com.dsh.runtime.host.WorkspaceDiagnosticsTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

internal class ChatDiagnosticsController(
    val errorCount: Int,
    val formattedErrors: String,
    val onManualUserSend: () -> Unit,
    val onSendErrorsToAgent: () -> Unit,
)

/**
 * Контроллер свежих LSP `ERROR`-диагностик для чата:
 * - синхронизирует [WorkspaceDiagnosticsTracker] с активной папкой проекта;
 * - после завершения хода агента обновляет диагностики по изменённым файлам (до 5 файлов `<= 256 КБ` на `Dispatchers.IO`);
 * - предоставляет действие кнопки «Отправить ошибки (N) агенту»;
 * - при включённом `DshUserPrefs.lspAutoFeedErrors` безопасно от зацикливания отправляет новые ошибки
 *   не более `MAX_AUTO_FEEDS_PER_MANUAL_TURN = 1` раза между ручными сообщениями пользователя и дедуплицирует по SHA-256 fingerprint.
 */
@Composable
internal fun rememberChatDiagnosticsController(
    layout: RuntimeLayout,
    workspaceRoot: File,
    projectName: String,
    projectDir: File,
    chatMode: ChatMode,
    sessionId: String?,
    agentRunning: Boolean,
    changes: ChangesSummaryInfo?,
    onSendPrompt: (String) -> Unit,
): ChatDiagnosticsController {
    val context = LocalContext.current
    val latestSend by rememberUpdatedState(onSendPrompt)
    val snapshot by WorkspaceDiagnosticsTracker.snapshotFlow.collectAsState()
    val projectKey = remember(projectName) { projectName.trim() }

    LaunchedEffect(projectKey) {
        WorkspaceDiagnosticsTracker.clearProjectIfDifferent(projectKey)
    }

    var lastAutoFedFingerprint by remember(projectKey) { mutableStateOf("") }
    var autoFeedsSinceManualSend by remember(projectKey) { mutableIntStateOf(0) }

    val changedPathsKey = remember(changes) {
        changes?.files?.take(5)?.joinToString("|") { "${it.path}:${it.added}:${it.deleted}" }.orEmpty()
    }

    LaunchedEffect(agentRunning, changedPathsKey, projectDir.absolutePath) {
        if (agentRunning || changedPathsKey.isEmpty()) return@LaunchedEffect
        val paths = changes?.files?.map { it.path }.orEmpty().take(5)
        if (paths.isEmpty()) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val lspServers = LspServers(layout)
            val eligible = paths.filter { lspServers.serverForPath(it) != null }
            if (eligible.isEmpty()) return@withContext
            val intel = WorkspaceCodeIntel(layout, workspaceRoot, projectName)
            try {
                for (rel in eligible) {
                    val file = WorkspacePathGuard.resolveInside(projectDir, rel, allowRoot = false) ?: continue
                    if (!file.isFile || WorkspacePathGuard.isSymlink(file) || file.length() > 256 * 1024) continue
                    val content = runCatching { file.readText() }.getOrNull() ?: continue
                    withTimeoutOrNull(3_000L) {
                        runSuspendCatching { intel.diagnostics(rel, content) }
                    }
                }
            } finally {
                runCatching { intel.close() }
            }
        }
    }

    val autoFeedEnabled = DshUserPrefs.lspAutoFeedErrors
    LaunchedEffect(
        autoFeedEnabled,
        chatMode,
        sessionId,
        agentRunning,
        snapshot.fingerprint,
        snapshot.totalErrors,
        autoFeedsSinceManualSend,
    ) {
        if (!autoFeedEnabled) return@LaunchedEffect
        if (chatMode != ChatMode.AGENT || sessionId.isNullOrBlank() || agentRunning) return@LaunchedEffect
        if (snapshot.project != projectKey || snapshot.totalErrors <= 0 || snapshot.fingerprint.isBlank()) return@LaunchedEffect
        if (snapshot.fingerprint == lastAutoFedFingerprint) return@LaunchedEffect
        if (autoFeedsSinceManualSend >= MAX_AUTO_FEEDS_PER_MANUAL_TURN) return@LaunchedEffect

        val prompt = buildLspErrorsPrompt(context, snapshot)
        if (prompt.isNotBlank()) {
            lastAutoFedFingerprint = snapshot.fingerprint
            autoFeedsSinceManualSend += 1
            latestSend(prompt)
        }
    }

    val activeErrorCount = if (snapshot.project == projectKey) snapshot.totalErrors else 0
    val formatted = remember(snapshot, projectKey) {
        if (snapshot.project == projectKey && snapshot.totalErrors > 0) snapshot.formatAgentPrompt() else ""
    }

    return ChatDiagnosticsController(
        errorCount = activeErrorCount,
        formattedErrors = formatted,
        onManualUserSend = {
            autoFeedsSinceManualSend = 0
        },
        onSendErrorsToAgent = {
            val current = WorkspaceDiagnosticsTracker.current
            if (current.totalErrors > 0) {
                val prompt = buildLspErrorsPrompt(context, current)
                if (prompt.isNotBlank()) {
                    lastAutoFedFingerprint = current.fingerprint
                    latestSend(prompt)
                }
            }
        },
    )
}

internal fun buildLspErrorsPrompt(
    context: Context,
    snapshot: WorkspaceDiagnosticsTracker.Snapshot,
): String {
    if (snapshot.totalErrors <= 0) return ""
    val body = snapshot.formatAgentPrompt()
    if (body.isBlank()) return ""
    val intro = context.getString(R.string.lsp_errors_prompt_intro, snapshot.totalErrors)
    return "$intro\n\n$body"
}

private const val MAX_AUTO_FEEDS_PER_MANUAL_TURN = 1
