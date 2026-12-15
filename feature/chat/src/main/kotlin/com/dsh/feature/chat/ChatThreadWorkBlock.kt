package com.dsh.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Ход работы одного запроса `.work`: шапка с орбом и шаги — карточки инструментов,
 * рассуждения и промежуточные ответы. Пока агент работает, шаги раскрыты; готово — свёрнуто.
 */
@Composable
internal fun WorkBlock(
    items: List<ChatMessage>,
    done: Boolean,
    durationMs: Long,
    expanded: Boolean,
    onToggle: () -> Unit,
    liveReasoning: String = "",
    liveReasoningFlow: StateFlow<String>? = null,
    translate: (suspend (String) -> Result<String>)? = null,
    onOpenDetail: (ToolDetailData) -> Unit = {},
    askContent: @Composable (ToolMsg) -> Unit = {},
    approval: ChatApproval? = null,
    dangerInfo: DangerInfo? = null,
    decided: Map<String, Pair<Boolean, Boolean>> = emptyMap(),
    onDecided: (ChatApproval, Boolean) -> Unit = { _, _ -> },
    onOpenDanger: () -> Unit = {},
    onLongPress: (() -> Unit)? = null,
) {
    val tools = remember(items) { items.mapNotNull { parseTool(it) } }
    val running = tools.lastOrNull { it.status == "running" }
    val hasLiveReasoning by remember(liveReasoningFlow, liveReasoning, done) {
        when {
            done -> flowOf(false)
            liveReasoningFlow != null -> liveReasoningFlow.map { it.isNotBlank() }.distinctUntilChanged()
            else -> flowOf(liveReasoning.isNotBlank())
        }
    }.collectAsState(initial = !done && (liveReasoningFlow?.value?.isNotBlank() ?: liveReasoning.isNotBlank()))
    val label = when {
        approval != null && !done -> stringResource(R.string.ck_h_wait)
        done && tools.isNotEmpty() -> stringResource(R.string.ck_work_done, pluralStringResource(R.plurals.ck_steps, tools.size, tools.size), ckDuration(durationMs))
        done -> stringResource(R.string.ck_work_done_short, ckDuration(durationMs))
        else -> ckHeadLabel(running?.name)
    }
    Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 18.dp)) {
        WorkHead(if (done) WorkState.Done else WorkState.Running, label, collapsed = !expanded, onToggle = onToggle, onLongPress = onLongPress)
        AnimatedVisibility(expanded, enter = expandVertically(DshMotion.smooth()) + fadeIn(), exit = shrinkVertically(DshMotion.snappy()) + fadeOut()) {
            val steps = mutableListOf<Pair<StepState, @Composable () -> Unit>>()
            items.forEach { m ->
                val t = parseTool(m)
                when {
                    // Вызов, который ждёт одобрения, показан карточкой решения ниже.
                    t != null && approval != null && t.callId.isNotBlank() && t.callId == approval.callId && t.status == "running" -> Unit
                    t != null -> steps += when (t.status) {
                        "running" -> StepState.Running
                        "error" -> StepState.Warn
                        else -> StepState.Ok
                    } to {
                        val lowerName = t.name.lowercase()
                        val shell = lowerName.contains("bash") || lowerName.contains("shell") || lowerName.contains("exec")
                        val summary = remember(t) { toolSummary(t.name, t.args, t.body, t.status) }
                        decided[t.callId]?.let { (allowed, destructive) -> DecisionResult(allowed, destructive) }
                        ToolCard(
                            icon = toolGlyph(t.name),
                            title = ckToolTitle(t.name),
                            sub = summary,
                            log = if (shell) remember(t.body) { t.body.lines().filter { it.isNotBlank() }.takeLast(6) } else emptyList(),
                            error = t.status == "error",
                            onClick = { onOpenDetail(ToolDetailData(t.callId, t.name, t.status, t.args, t.body)) },
                        ) {
                            // tool.call.toolview: плагин может нарисовать результат инструмента сам.
                            com.dsh.plugin.nativehost.NativeSlot(
                                slot = com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot.TOOL_VIEW_SHEET,
                                spec = buildJsonObject {
                                    put("name", JsonPrimitive(t.name))
                                    put("status", JsonPrimitive(t.status))
                                    put("args", JsonPrimitive(t.args))
                                },
                            )
                            if (lowerName.contains("ask_user_question") && t.status == "running") askContent(t)
                        }
                    }
                    m.role == MessageRole.ASSISTANT -> {
                        val blocks = MessageBlocksCodec.let { m.blocks.ifEmpty { it.decode(m.content, m.role) } }
                        blocks.forEach { block ->
                            when (block) {
                                is MessageBlock.Thinking ->
                                    if (block.text.isNotBlank()) steps += StepState.Plain to { ReasoningStep(block.text, translate) }
                                is MessageBlock.Text ->
                                    if (block.text.isNotBlank()) steps += StepState.Plain to { Text(block.text, style = Dsh.type.body, color = Dsh.colors.ink, modifier = Modifier.padding(vertical = 4.dp)) }
                                is MessageBlock.Artifact ->
                                    if (block.path.isNotBlank()) steps += StepState.Ok to {
                                        Text(
                                            block.description?.takeIf { it.isNotBlank() }?.let { "${block.path} — $it" } ?: block.path,
                                            style = Dsh.type.code,
                                            color = Dsh.colors.soft,
                                            modifier = Modifier.padding(vertical = 4.dp),
                                        )
                                    }
                                else -> Unit
                            }
                        }
                    }
                }
            }
            if (hasLiveReasoning) {
                steps += StepState.Running to { StreamingReasoningLeaf(liveReasoningFlow, liveReasoning) }
            }
            if (approval != null && !done) steps += if (approval.tier == ApprovalTier.DESTRUCTIVE) {
                StepState.Danger to { DangerAskCard(approval, dangerInfo, onOpenDanger) }
            } else {
                StepState.Running to { ApproveCard(approval) { allowed -> onDecided(approval, allowed) } }
            }
            if (steps.isNotEmpty()) Steps(steps)
        }
    }
}

/** Листовой компонент живых рассуждений: собирает [flow] локально без рекомпозиции всей ленты. */
@Composable
private fun StreamingReasoningLeaf(
    flow: StateFlow<String>?,
    fallback: String,
) {
    val text = if (flow != null) flow.collectAsState().value else fallback
    if (text.isNotBlank()) {
        ReasoningStep(text, null)
    }
}

/** Служебное сообщение (сжатие контекста, смена модели): мелко и по центру. */
@Composable
internal fun SystemNote(text: String) {
    Text(
        text, style = Dsh.type.footnote, color = Dsh.colors.muted,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/**
 * Вопрос агента (ask_user_question) — карточка в стиле `.approve`: метка «Вопрос»,
 * формулировка и варианты (либо свободный ввод, если вариантов нет); выбор сразу уходит агенту.
 */
@Composable
internal fun AskCard(callId: String, body: String, onAnswer: (callId: String, questionId: String, selected: String) -> Unit) {
    val c = Dsh.colors
    val questions = remember(body) { parseAskQuestions(body) }
    if (questions.isEmpty()) return
    val selectedByQuestion = remember(callId, body) { mutableStateMapOf<String, String>() }
    val draftByQuestion = remember(callId, body) { mutableStateMapOf<String, String>() }
    Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        questions.forEach { q ->
            val picked = selectedByQuestion[q.id]
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.bg)
                    .border(1.dp, lerp(c.line, c.accent, 0.35f), RoundedCornerShape(18.dp)).padding(14.dp),
            ) {
                Tier(q.header.ifBlank { stringResource(R.string.ck_question) }, DshGlyphs.Msg)
                Text(q.question, style = Dsh.type.itemTitle, color = c.ink, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                if (q.options.isNotEmpty()) {
                    q.options.forEach { o ->
                        ModelRadio(o.label, o.description.ifBlank { null }, picked == o.label) {
                            selectedByQuestion[q.id] = o.label
                            if (callId.isNotBlank()) onAnswer(callId, q.id, o.label)
                        }
                    }
                } else {
                    val draft = draftByQuestion[q.id].orEmpty()
                    val placeholder = stringResource(R.string.ck_your_answer)
                    val fieldShape = RoundedCornerShape(13.dp)
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(fieldShape).background(c.low)
                            .border(1.dp, c.line, fieldShape).padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (draft.isEmpty()) {
                            Text(placeholder, style = Dsh.type.callout, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        BasicTextField(
                            value = draft,
                            onValueChange = { draftByQuestion[q.id] = it },
                            textStyle = Dsh.type.callout.copy(color = c.ink),
                            cursorBrush = SolidColor(c.accent),
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                        val trimmed = draft.trim()
                        val canSubmit = trimmed.isNotEmpty() && callId.isNotBlank()
                        Box(
                            Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(13.dp))
                                .background(if (canSubmit) c.primaryBtn else c.low)
                                .clickable(enabled = canSubmit, role = Role.Button) {
                                    selectedByQuestion[q.id] = trimmed
                                    onAnswer(callId, q.id, trimmed)
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.ck_answer),
                                style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                                color = if (canSubmit) androidx.compose.ui.graphics.Color.White else c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Метка уровня `.tier`: 11,5 / 600, прописные, на accent-soft (или danger-soft). */
@Composable
internal fun Tier(text: String, icon: ImageVector, danger: Boolean = false) {
    val c = Dsh.colors
    val fg = if (danger) c.danger else c.accent
    Row(
        Modifier.clip(CircleShape).background(if (danger) c.dangerSoft else c.accentSoft).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(15.dp))
        Text(text.uppercase(), style = ckBody(11.5.sp, 14.sp, FontWeight.SemiBold).copy(letterSpacing = TextUnit(0.04f, TextUnitType.Em)), color = fg)
    }
}
