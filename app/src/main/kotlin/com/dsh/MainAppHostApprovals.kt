package com.dsh

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import com.dsh.core.data.DshRepository
import com.dsh.core.protocol.ForwardedWaterfall
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.chat.ApprovalGrant
import com.dsh.feature.chat.ChatApproval
import com.dsh.feature.chat.PlanReviewScreen
import com.dsh.feature.chat.isShellTool
import com.dsh.feature.settings.logic.SessionApprovalGrants
import com.dsh.feature.settings.logic.ToolPolicy
import com.dsh.runtime.host.RuntimeLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.Locale

internal data class ResolvedApprovals(
    val chatApproval: ChatApproval?,
    val bannerWaterfall: ForwardedWaterfall?,
)

/**
 * Разрешение активного запроса одобрения (`approval/request`) строго для `(ui.activeHostId, ui.selectedSessionId)`
 * и вычисление фоновой плашки ожидания, если запрос пришёл в другой сессии или на другой странице.
 */
@Composable
internal fun rememberResolvedApprovals(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    dshRepository: DshRepository,
    layout: RuntimeLayout,
    activeWorkspace: File,
    sessions: List<SessionInfo>,
    messages: List<ChatMessage>,
    pendingApprovalWaterfalls: List<ForwardedWaterfall>,
    scope: CoroutineScope,
): ResolvedApprovals {
    val currentLanguage = LocalConfiguration.current.locales[0]?.language ?: Locale.getDefault().language
    val interactiveApprovals = pendingApprovalWaterfalls.filterNot { AutomationRunner.ownsSession(it.hostId, it.agentId) }
    val activeApprovalWaterfall = interactiveApprovals.firstOrNull { w ->
        w.hostId == ui.activeHostId && (w.agentId == null || w.agentId == ui.selectedSessionId)
    }
    val backgroundApprovalWaterfall = interactiveApprovals.firstOrNull { it != activeApprovalWaterfall }
    val chatApproval: ChatApproval? = activeApprovalWaterfall?.let { waterfall ->
        fun str(k: String) = (waterfall.request[k] as? JsonPrimitive)?.content
        val toolName = str("toolName").orEmpty().ifBlank { "tool" }
        val localizedReason = (waterfall.request["displayReason"] as? JsonObject)?.let { map ->
            ((map[currentLanguage] ?: map["en"]) as? JsonPrimitive)?.content
        } ?: str("reason")
        val callId = str("callId")
        val sameSession = waterfall.agentId == null || waterfall.agentId == ui.selectedSessionId
        val callArgs = remember(waterfall.hostId, waterfall.agentId, callId, waterfall.request, if (sameSession) messages else emptyList()) {
            toolArgsText(waterfall.request["args"] ?: waterfall.request["arguments"])
                ?: dshRepository.findToolArgs(waterfall.hostId, waterfall.agentId, callId)
                ?: if (!sameSession || callId.isNullOrBlank()) null else messages.asReversed().firstNotNullOfOrNull { m ->
                    if (m.role != MessageRole.TOOL) return@firstNotNullOfOrNull null
                    val blocks = m.blocks.ifEmpty { MessageBlocksCodec.decode(m.content, m.role) }
                    blocks.firstNotNullOfOrNull { block ->
                        when (block) {
                            is MessageBlock.ToolCall -> block.arguments.takeIf { block.callId == callId && it.isNotBlank() }
                            is MessageBlock.ToolResult -> block.arguments.takeIf { block.callId == callId && it.isNotBlank() }
                            else -> null
                        }
                    }
                }
        }
        val local = waterfall.hostId == HostDescriptor.Local().id
        val workspacePath = sessions.find { it.hostId == waterfall.hostId && it.sessionId == waterfall.agentId }?.workspacePath
            ?: dshRepository.sessionProjectKey(waterfall.hostId, waterfall.agentId)
            ?: if (sameSession && runtimeUi.activeWorkspaceName.isNotBlank()) "/workspace/${runtimeUi.activeWorkspaceName}" else null
        ChatApproval(
            eventId = waterfall.eventId,
            toolName = toolName,
            reason = localizedReason,
            args = callArgs,
            callId = callId,
            hostId = waterfall.hostId,
            agentId = waterfall.agentId,
            projectKey = workspacePath,
            onAllowGrant = { grant ->
                when (grant) {
                    ApprovalGrant.Once -> Unit
                    ApprovalGrant.Session -> {
                        if (!isShellTool(toolName) && waterfall.agentId != null) {
                            SessionApprovalGrants.grant(waterfall.hostId, waterfall.agentId!!, toolName)
                        }
                    }
                    is ApprovalGrant.ProjectPrefix -> {
                        if (!workspacePath.isNullOrBlank()) {
                            ToolPolicy.allowProjectPrefix(workspacePath, toolName, grant.prefix)
                        }
                    }
                }
                scope.launch { dshRepository.approvals.respondApprovalWaterfall(waterfall.hostId, waterfall.eventId, true) }
            },
            onReject = { scope.launch { dshRepository.approvals.respondApprovalWaterfall(waterfall.hostId, waterfall.eventId, false) } },
            inspect = if (local && workspacePath != null) ({ paths -> inspectDeletion(layout.rootfsDir, activeWorkspace, workspacePath, paths) }) else null,
        )
    }
    val bannerWaterfall = when {
        activeApprovalWaterfall != null && ui.activePage != ActivePage.CHAT -> activeApprovalWaterfall
        backgroundApprovalWaterfall != null -> backgroundApprovalWaterfall
        else -> null
    }
    return ResolvedApprovals(chatApproval = chatApproval, bannerWaterfall = bannerWaterfall)
}

/**
 * Оверлеи одобрения и вопросов агента (`approval/request` плашка, `PlanReviewScreen`, `UserQuestionDialog`).
 */
@Composable
internal fun MainAppHostApprovalOverlays(
    context: Context,
    ui: AppUiState,
    dshRepository: DshRepository,
    sessions: List<SessionInfo>,
    bannerWaterfall: ForwardedWaterfall?,
    pendingQuestions: List<ForwardedWaterfall>,
    scope: CoroutineScope,
    onSwitchHost: (String, (() -> Unit)?) -> Unit = { id, after ->
        ui.activeHostId = id
        after?.invoke()
    },
    bottomNavVisible: Boolean = false,
) {
    val screenLocked = LocalScreenLocked.current || ScreenLockState.locked
    if (bannerWaterfall != null && !screenLocked) {
        Popup(alignment = Alignment.BottomCenter) {
            val c = Dsh.colors
            val shape = RoundedCornerShape(DshSpace.composerRadius)
            val bottomClearance = when {
                ui.activePage == ActivePage.CHAT && bottomNavVisible -> 160.dp
                ui.activePage == ActivePage.CHAT -> 96.dp
                bottomNavVisible -> 80.dp
                else -> 16.dp
            }
            Row(
                Modifier
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = bottomClearance)
                    .shadow(6.dp, shape, ambientColor = c.shade, spotColor = c.shade)
                    .clip(shape)
                    .background(c.ink)
                    .clickable(role = Role.Button) {
                        val openSession = {
                            bannerWaterfall.agentId?.let { ui.selectedSessionId = it }
                            ui.chatMode = com.dsh.core.model.ChatMode.AGENT
                            ui.escalatedToAgent = true
                            ui.activePage = ActivePage.CHAT
                        }
                        if (bannerWaterfall.hostId != ui.activeHostId) {
                            onSwitchHost(bannerWaterfall.hostId, openSession)
                        } else {
                            openSession()
                        }
                    }
                    .padding(start = 16.dp, end = 18.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(DshGlyphs.ShieldAlert, contentDescription = null, tint = c.warn, modifier = Modifier.size(18.dp))
                Text(
                    stringResource(R.string.approval_waiting_banner),
                    color = c.bg,
                    style = Dsh.type.callout,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    // user-questions/request: строго для (ui.activeHostId, ui.selectedSessionId), ответ уходит в waterfall.hostId.
    pendingQuestions.firstOrNull { w ->
        w.hostId == ui.activeHostId && (w.agentId == null || w.agentId == ui.selectedSessionId) && !AutomationRunner.ownsSession(w.hostId, w.agentId)
    }?.let { waterfall ->
        val questions = waterfall.request["questions"] as? JsonArray ?: JsonArray(emptyList())
        val review = remember(waterfall.eventId) { planReviewOf(waterfall.eventId, questions) }
        if (review != null) {
            var planSubmitting by remember(review.eventId) { mutableStateOf(false) }
            val sendFailedMsg = stringResource(R.string.plan_review_send_failed)
            fun submitPlan(feedbackText: String?) {
                if (planSubmitting) return
                planSubmitting = true
                scope.launch {
                    val ok = runSuspendCatching {
                        dshRepository.approvals.respondUserQuestion(
                            waterfall.hostId,
                            review.eventId,
                            planReviewAnswer(review, feedbackText),
                        )
                    }.isSuccess
                    if (!ok) {
                        planSubmitting = false
                        Toast.makeText(context, sendFailedMsg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            AnimatedVisibility(
                visible = ui.hiddenPlanReview != review.eventId,
                enter = slideInHorizontally(DshMotion.smooth()) { it },
                exit = slideOutHorizontally(DshMotion.smooth()) { it },
            ) {
                PlanReviewScreen(
                    review = review,
                    session = sessions.find { it.hostId == waterfall.hostId && it.sessionId == waterfall.agentId }?.title,
                    onBack = { ui.hiddenPlanReview = review.eventId; ui.activePage = ActivePage.CHAT },
                    onApprove = { submitPlan(null) },
                    onFeedback = { text -> submitPlan(text) },
                    submitting = planSubmitting,
                )
            }
        } else {
            UserQuestionDialog(
                questions = questions,
                onSubmit = { answers ->
                    scope.launch { dshRepository.approvals.respondUserQuestion(waterfall.hostId, waterfall.eventId, answers) }
                },
                onDismiss = {
                    scope.launch { dshRepository.approvals.respondUserQuestion(waterfall.hostId, waterfall.eventId, "{\"answers\":[]}") }
                },
            )
        }
    }
}
