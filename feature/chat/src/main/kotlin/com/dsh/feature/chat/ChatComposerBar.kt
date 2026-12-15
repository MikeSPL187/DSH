package com.dsh.feature.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot
import com.dsh.core.data.ClaudeCodeBandSnapshot
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.model.GoalInfo
import com.dsh.core.model.QueuedMessageInfo
import com.dsh.core.model.ReferenceCandidate
import com.dsh.core.model.SubagentInfo
import com.dsh.core.model.TodoEntryInfo
import com.dsh.plugin.nativehost.NativeSlotInline
import com.dsh.plugin.nativehost.OfficialSlot
import com.dsh.plugin.nativehost.SlotArrangement
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val MULTI_SPACE_REGEX = Regex(" {2,}")

/** Название текстовой слэш-команды на языке интерфейса (для метки в поле ввода); не текстовая — null. */
internal fun commandLabelRes(token: String): Int? = when (token) {
    "goal" -> R.string.cmd_goal
    "feedback" -> R.string.cmd_feedback
    "compact" -> R.string.cmd_compact
    "export" -> R.string.cmd_export
    else -> null
}

/** Подсказка аргумента текстовой слэш-команды (placeholder после выбора команды). */
internal fun commandHintRes(token: String): Int? = when (token) {
    "goal" -> R.string.cmd_goal_hint
    "feedback" -> R.string.cmd_feedback_hint
    "compact" -> R.string.cmd_compact_hint
    "export" -> R.string.cmd_export_hint
    else -> null
}

@Composable
internal fun ChatComposerArea(
    modifier: Modifier,
    listState: LazyListState,
    hasMessages: Boolean,
    readerSpeaking: Boolean,
    onStopReading: () -> Unit,
    onJumpBottom: () -> Unit,
    queuedMessages: List<QueuedMessageInfo>,
    isThinking: Boolean,
    onQueueAction: (id: String, kind: String, text: String?) -> Unit,
    goal: GoalInfo?,
    todos: List<TodoEntryInfo>,
    onGoalAction: suspend (GoalAction, String?) -> Result<Unit>,
    composerFocused: Boolean,
    onComposerFocusChange: (Boolean) -> Unit,
    filesBadge: Int,
    dockCompact: Boolean,
    onOpenFiles: () -> Unit,
    onOpenTerminal: (() -> Unit)?,
    subagentsCount: Int,
    onOpenSubagents: () -> Unit,
    destructive: Boolean,
    pendingApproval: ChatApproval?,
    dangerInfo: DangerInfo?,
    onDecide: (ChatApproval, Boolean) -> Unit,
    subagentView: SubagentView?,
    btwState: BtwState?,
    onDismissBtw: () -> Unit,
    planMode: Boolean,
    onPlanModeChange: (Boolean) -> Unit,
    bandSnapshot: ClaudeCodeBandSnapshot?,
    bandPressing: Boolean,
    onBandPress: (Long, String) -> Unit,
    voiceEnabled: Boolean,
    voiceRecording: Boolean,
    voiceSeconds: Int,
    voiceLevel: Float,
    voiceBusy: Boolean,
    voiceError: String?,
    onVoiceStart: () -> Unit,
    onVoiceStop: () -> Unit,
    onVoiceCancel: () -> Unit,
    inputValue: TextFieldValue,
    onUpdateInputValue: (TextFieldValue) -> Unit,
    onUpdateInputText: (String) -> Unit,
    canSend: Boolean,
    onPlus: () -> Unit,
    onSend: () -> Unit,
    onStopClick: () -> Unit,
    composerFocusTick: Int,
    activeCommandToken: String?,
    onClearActiveCommand: () -> Unit,
    mention: MentionQuery?,
    mentionUi: MentionUi,
    onRetryMention: () -> Unit,
    attachments: List<ChatAttachment>,
    onRemoveAttachment: (ChatAttachment) -> Unit,
    availableModels: List<String>,
    selectedModel: String,
    selectedModelId: String,
    selectedReasoningId: String,
    reasoningLevel: ReasoningLevel,
    effortLabelOverride: String?,
    currentPermission: PermissionPreset,
    agentPresetLabel: String,
    onOpenModelMenu: () -> Unit,
    onOpenPermissionMenu: () -> Unit,
    onOpenAgentPresetMenu: () -> Unit,
    onComposerHeightChanged: (Int) -> Unit,
    wave6State: ChatWave6State = ChatWave6State(),
    wave6Actions: ChatWave6Actions = ChatWave6Actions(),
    onOpenArenaPicker: () -> Unit = {},
    onOpenImageGen: () -> Unit = {},
    onMarkupAttachment: (ChatAttachment) -> Unit = wave6Actions.onMarkupAttachment,
) {
    val activeCommandLabel = activeCommandToken?.let { token -> commandLabelRes(token)?.let { stringResource(it) } }
    val activeCommandHint = activeCommandToken?.let { token -> commandHintRes(token)?.let { stringResource(it) } }
    val c = Dsh.colors
    val localContext = LocalContext.current
    val compactHeight = LocalConfiguration.current.screenHeightDp < 480
    val isScreenLocked = LocalScreenLocked.current
    val latestInputValue by rememberUpdatedState(inputValue)
    val latestMention by rememberUpdatedState(mention)
    val latestCanSend by rememberUpdatedState(canSend)
    val latestIsThinking by rememberUpdatedState(isThinking)
    val latestVoiceEnabled by rememberUpdatedState(voiceEnabled)
    val latestScreenLocked by rememberUpdatedState(isScreenLocked)
    val latestOnSend by rememberUpdatedState(onSend)
    val latestOnStopClick by rememberUpdatedState(onStopClick)
    val latestOnVoiceStart by rememberUpdatedState(onVoiceStart)
    val latestOnUpdateInputValue by rememberUpdatedState(onUpdateInputValue)
    val latestOnUpdateInputText by rememberUpdatedState(onUpdateInputText)
    val defaultQuickChips = remember(localContext) { defaultQuickPromptChips(localContext) }
    val resolvedQuickChips = if (wave6State.quickPromptChips.isNotEmpty()) wave6State.quickPromptChips else defaultQuickChips
    var quickPromptsDialogOpen by remember { mutableStateOf(false) }
    var localFocusTick by remember { mutableIntStateOf(0) }
    val mentionStyles = remember(c) {
        MentionTransformation(
            fileStyle = SpanStyle(color = c.accent),
            sessionStyle = SpanStyle(color = c.ok, fontWeight = FontWeight.Medium),
        )
    }

    val showJump by remember(listState) {
        derivedStateOf {
            val li = listState.layoutInfo
            val last = li.visibleItemsInfo.lastOrNull()
            when {
                li.totalItemsCount == 0 || last == null -> false
                last.index < li.totalItemsCount - 1 -> true
                else -> last.offset + last.size - li.viewportEndOffset > (li.viewportEndOffset - li.viewportStartOffset) / 2
            }
        }
    }
    val jumpScope = rememberCoroutineScope()

    Column(
        modifier
            .fillMaxWidth()
            .testTag("chat-composer")
            .onSizeChanged { onComposerHeightChanged(it.height) }
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Vertical)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val showJumpOrReader = readerSpeaking || (showJump && hasMessages)
        Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = if (showJumpOrReader) 10.dp else 0.dp)) {
            androidx.compose.animation.AnimatedVisibility(
                visible = readerSpeaking,
                modifier = Modifier.align(Alignment.CenterStart),
                enter = fadeIn() + scaleIn(DshMotion.snappy(), initialScale = 0.9f),
                exit = fadeOut() + scaleOut(DshMotion.snappy(), targetScale = 0.9f),
            ) { ReadingPill(onStop = onStopReading) }
            androidx.compose.animation.AnimatedVisibility(
                visible = showJump && hasMessages,
                modifier = Modifier.align(Alignment.CenterEnd),
                enter = fadeIn() + scaleIn(DshMotion.snappy(), initialScale = 0.9f) + slideInVertically { it / 4 },
                exit = fadeOut() + scaleOut(DshMotion.snappy(), targetScale = 0.9f) + slideOutVertically { it / 4 },
            ) {
                JumpButton(onClick = {
                    onJumpBottom()
                    jumpScope.launch {
                        listState.animateScrollToItem(listState.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1, Int.MAX_VALUE / 2)
                    }
                })
            }
        }
        if (queuedMessages.isNotEmpty()) {
            QueuedMessagesDock(
                messages = queuedMessages,
                running = isThinking,
                onEdit = { message, text -> onQueueAction(message.id, "edit", text) },
                onRemove = { message -> onQueueAction(message.id, "remove", null) },
                onSteer = { message -> onQueueAction(message.id, "steer", null) },
            )
        }
        if (wave6State.isCodingMode && (goal != null || todos.isNotEmpty())) PlanDock(goal, todos, onGoalAction)
        AnimatedVisibility(
            visible = wave6State.isCodingMode && !composerFocused && !compactHeight,
            enter = fadeIn() + scaleIn(DshMotion.snappy(), initialScale = 0.94f) + slideInVertically { it / 3 },
            exit = fadeOut() + scaleOut(DshMotion.snappy(), targetScale = 0.94f) + slideOutVertically { it / 3 },
        ) {
            ChatDock(
                filesBadge = filesBadge,
                compact = dockCompact,
                onFiles = onOpenFiles,
                onTerminal = onOpenTerminal,
                agents = subagentsCount,
                onAgents = onOpenSubagents,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }
        Box(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = if (compactHeight) 6.dp else 10.dp)) {
            AnimatedContent(
                targetState = if (destructive) pendingApproval else null,
                transitionSpec = {
                    (fadeIn(DshMotion.lively()) + slideInVertically { it / 4 }) togetherWith
                        (fadeOut(DshMotion.snappy()) + slideOutVertically { it / 4 })
                },
                label = "decide",
            ) { a ->
                if (a != null) DecidePanel(a, dangerInfo, onDecided = { allowed -> onDecide(a, allowed) })
                else if (subagentView != null && subagentView.mode != SubagentInfo.Mode.CONTINUABLE) ReadOnlyComposer(stringResource(R.string.subagents_read_only))
                else Column {
                    if (btwState != null) {
                        val btwCtx = LocalContext.current
                        val btwCopied = stringResource(R.string.ck_copied)
                        BtwOverlayCard(
                            state = btwState,
                            onCopy = {
                                (btwCtx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("btw", btwState.answer))
                                android.widget.Toast.makeText(btwCtx, btwCopied, android.widget.Toast.LENGTH_SHORT).show()
                            },
                            onDismiss = onDismissBtw,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    if (wave6State.isCodingMode && planMode) PlanModeBar(onExit = { onPlanModeChange(false) })
                    if (wave6State.isCodingMode) ClaudeCodeModsPluginUi.BandView(snapshot = bandSnapshot, pressing = bandPressing, onPress = onBandPress)
                    if (!compactHeight || !hasMessages) {
                        ChatWave6ComposerStrip(
                            state = wave6State,
                            hasMessages = hasMessages,
                            actions = wave6Actions,
                            onOpenArenaPicker = onOpenArenaPicker,
                            onOpenImageGen = onOpenImageGen,
                            modifier = Modifier.padding(bottom = 4.dp),
                            voiceEnabled = voiceEnabled && wave6State.isCodingMode,
                        )
                    }
                    val filteredQuickChips = remember(resolvedQuickChips, wave6State.isCodingMode) {
                        if (wave6State.isCodingMode) resolvedQuickChips
                        else resolvedQuickChips.filterNot { it.id in setOf("diff", "fix", "tests") }
                    }
                    if (mention == null && !composerFocused && !isThinking && !compactHeight) {
                        QuickPromptChipsBar(
                            enabled = wave6State.quickPromptsEnabled,
                            chips = filteredQuickChips,
                            onInsertPrompt = { chipPrompt ->
                                latestOnUpdateInputValue(insertTextAtSelection(latestInputValue, chipPrompt))
                                onComposerFocusChange(true)
                                localFocusTick++
                            },
                            onOpenCustomize = { quickPromptsDialogOpen = true },
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    if (quickPromptsDialogOpen) {
                        QuickPromptChipsDialog(
                            enabled = wave6State.quickPromptsEnabled,
                            chips = resolvedQuickChips,
                            defaultChips = defaultQuickChips,
                            onDismiss = { quickPromptsDialogOpen = false },
                            onSave = { nextEnabled, nextChips ->
                                wave6Actions.onUpdateQuickPrompts(nextEnabled && nextChips.isNotEmpty(), nextChips)
                            },
                        )
                    }
                    if (wave6State.voiceDuplexActive) {
                        DuplexVoiceBar(
                            state = wave6State,
                            fallbackLevel = voiceLevel,
                            onStop = wave6Actions.onToggleVoiceDuplex,
                        )
                    }
                    if (voiceRecording && !wave6State.voiceDuplexActive) {
                        VoiceBar(voiceSeconds, voiceLevel, voiceBusy, onVoiceCancel, onVoiceStop)
                    }
                    if (voiceEnabled && voiceError != null) {
                        Text(voiceError, style = ckBody(12.sp), color = c.danger, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
                    }
                    OfficialSlot(slot = NativeSlot.COMPOSER_BAR, arrangement = SlotArrangement.BLOCK) {
                        ChatComposer(
                            text = inputValue.text,
                            onText = { latestOnUpdateInputText(it) },
                            textFieldValue = inputValue,
                            onTextFieldValueChange = { latestOnUpdateInputValue(it) },
                            modifier = Modifier.onPreviewKeyEvent { keyEvent ->
                                if (isCtrlOrCmdEnterSend(keyEvent, latestScreenLocked, latestCanSend)) {
                                    latestOnSend()
                                    true
                                } else {
                                    false
                                }
                            },
                            placeholder = activeCommandHint
                                ?: if (subagentView != null) stringResource(R.string.subagents_placeholder)
                                else if (wave6State.isCodingMode && planMode) stringResource(R.string.chat_input_placeholder_plan)
                                else stringResource(R.string.ck_placeholder),
                            mode = when {
                                isThinking && !canSend -> SendMode.Stop
                                canSend -> SendMode.Send
                                voiceEnabled && !voiceRecording && !voiceBusy -> SendMode.Mic
                                else -> SendMode.Idle
                            },
                            onPlus = onPlus,
                            onSend = {
                                when {
                                    latestIsThinking && !latestCanSend -> latestOnStopClick()
                                    latestCanSend -> latestOnSend()
                                    latestVoiceEnabled -> latestOnVoiceStart()
                                }
                            },
                            chipsOpen = mention == null,
                            visualTransformation = mentionStyles,
                            focusRequest = composerFocusTick + localFocusTick,
                            onFocus = onComposerFocusChange,
                            chips = {
                                OfficialSlot(slot = NativeSlot.COMPOSER_MODEL) {
                                    ComposerChip(
                                        text = when {
                                            availableModels.isEmpty() -> selectedModel.ifBlank { stringResource(R.string.chat_select_model) }
                                            !wave6State.isCodingMode -> selectedModel.ifBlank { stringResource(R.string.chat_select_model) }
                                            else -> listOf(selectedModel, effortLabelOverride ?: stringResource(reasoningLevel.labelResId))
                                                .filter { it.isNotBlank() }.joinToString(" · ")
                                        },
                                        icon = DshGlyphs.Cpu,
                                        accent = true,
                                        chevron = true,
                                        onClick = onOpenModelMenu,
                                    )
                                }
                                if (wave6State.isCodingMode) {
                                    OfficialSlot(slot = NativeSlot.COMPOSER_PERMISSION) {
                                        ComposerChip(stringResource(currentPermission.titleResId), DshGlyphs.Shield, onClick = onOpenPermissionMenu)
                                    }
                                    ComposerChip(agentPresetLabel, DshGlyphs.Spark, onClick = onOpenAgentPresetMenu)
                                }
                                NativeSlotInline(
                                    slot = NativeSlot.COMPOSER_RIGHT,
                                    spec = buildJsonObject {
                                        put("modelId", selectedModelId)
                                        put("reasoningEffort", selectedReasoningId)
                                    },
                                )
                                OfficialSlot(slot = NativeSlot.COMPOSER_PLAN) {}
                            },
                            above = {
                                AnimatedVisibility(
                                    visible = mention != null && composerFocused,
                                    enter = expandVertically(DshMotion.snappy()) + fadeIn(),
                                    exit = shrinkVertically(DshMotion.snappy()) + fadeOut(),
                                ) {
                                    val q = mention
                                    if (q != null) Column {
                                        MentionPanel(
                                            query = q,
                                            state = mentionUi,
                                            onPick = { candidate ->
                                                val liveQ = latestMention ?: return@MentionPanel
                                                if (candidate.kind == ReferenceCandidate.Kind.CLIPBOARD) {
                                                    val clipText = readClipboardMentionOnce(localContext)
                                                    wave6Actions.onCaptureClipboardMention(clipText)
                                                }
                                                latestOnUpdateInputValue(applyMention(latestInputValue, liveQ, candidate))
                                            },
                                            onDrill = { dir ->
                                                val liveQ = latestMention ?: return@MentionPanel
                                                latestOnUpdateInputValue(drillMention(latestInputValue, liveQ, dir))
                                            },
                                            onRetry = onRetryMention,
                                        )
                                        Box(Modifier.fillMaxWidth().padding(bottom = 4.dp).height(1.dp).background(c.line))
                                    }
                                }
                                val secrets = remember(inputValue.text) { SecretMask.ranges(inputValue.text) }
                                if (secrets.isNotEmpty()) SecretWarning(SecretMask.shown(inputValue.text.substring(secrets.first()))) {
                                    var t = latestInputValue.text
                                    SecretMask.ranges(t).reversed().forEach { r -> t = t.removeRange(r) }
                                    latestOnUpdateInputText(t.replace(MULTI_SPACE_REGEX, " "))
                                }
                                if (activeCommandLabel != null) Row(Modifier.padding(start = 6.dp, top = 4.dp, bottom = 2.dp)) {
                                    ComposerChip("/$activeCommandLabel", DshGlyphs.X, accent = true, onClick = onClearActiveCommand)
                                }
                                if (wave6State.activeQuote != null) {
                                    QuotedReplyBanner(
                                        quote = wave6State.activeQuote,
                                        onClear = { wave6Actions.onQuoteSelection(null) },
                                    )
                                }
                                if (attachments.isNotEmpty()) {
                                    AttachmentRail(attachments, onRemoveAttachment)
                                    Wave6AttachmentActionsRow(
                                        attachments = attachments,
                                        onMarkupAttachment = onMarkupAttachment,
                                        onAnalyzeAttachment = wave6Actions.onAnalyzeAttachment,
                                    )
                                }
                            },
                            leading = {
                                OfficialSlot(slot = NativeSlot.COMPOSER_LEFT) {}
                                OfficialSlot(slot = NativeSlot.COMPOSER_ATTACHMENTS) {}
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Полоса записи голоса: уровень, время, «Отмена» и «Распознать». */
@Composable
internal fun VoiceBar(seconds: Int, level: Float, busy: Boolean, onCancel: () -> Unit, onStop: () -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .floatShadow(shape, c.isDark)
            .clip(shape)
            .background(c.glass.compositeOn(c.bg))
            .border(1.dp, c.glassLine, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            repeat(8) { index ->
                val on = level >= (index + 1) / 8f
                Box(Modifier.width(3.dp).height(if (on) 16.dp else 8.dp).clip(RoundedCornerShape(2.dp)).background(if (on) c.accent else c.line))
            }
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.chat_recording, seconds),
                style = Dsh.type.footnote,
                color = c.soft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(c.low)
                    .clickable(role = Role.Button, onClick = onCancel)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.action_cancel),
                    style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                    color = c.soft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .weight(1.6f)
                    .heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(c.primaryBtn)
                    .clickable(enabled = !busy, role = Role.Button, onClick = onStop)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (busy) R.string.chat_voice_recognizing else R.string.chat_voice_stop_recognize),
                    style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                    color = androidx.compose.ui.graphics.Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private const val MAX_CLIPBOARD_MENTION_CHARS = 8_000

internal fun isCtrlOrCmdEnterSend(
    event: KeyEvent,
    screenLocked: Boolean,
    canSend: Boolean,
): Boolean {
    if (screenLocked || ScreenLockState.locked || !canSend) return false
    if (event.type != KeyEventType.KeyDown) return false
    if (event.key != Key.Enter && event.key != Key.NumPadEnter) return false
    return (event.isCtrlPressed || event.isMetaPressed) && !event.isShiftPressed && !event.isAltPressed
}

private fun readClipboardMentionOnce(context: android.content.Context): String {
    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
    return runCatching {
        val clip = cm?.primaryClip
        if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().take(MAX_CLIPBOARD_MENTION_CHARS)
        } else {
            ""
        }
    }.getOrDefault("")
}
