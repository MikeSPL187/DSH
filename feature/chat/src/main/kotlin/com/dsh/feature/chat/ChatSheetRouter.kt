package com.dsh.feature.chat

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dsh.core.data.AgentMemory
import com.dsh.core.data.MemoryState
import com.dsh.core.data.MemoryIssue
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.MemoryFactSheet
import com.dsh.core.designsystem.kit.MemoryFieldIssue
import com.dsh.core.model.AgentPresetGroupInfo
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.ComposerStats
import com.dsh.core.model.HostCommandInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.PromptDeliveryMode
import com.dsh.core.model.QuotedReply
import com.dsh.core.model.SkillInfo
import com.dsh.core.model.SubagentInfo
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.ChangesSummaryInfo
import kotlinx.coroutines.launch

/** Построитель активного нижнего листа для [ModernChatScreen]. */
internal fun resolveChatSheet(
    sheets: ChatSheetHolder,
    modelGroups: List<ModelProviderGroup>,
    availableModels: List<String>,
    selectedModel: String,
    selectedModelId: String,
    selectedProviderId: String = "",
    defaultModelId: String?,
    reasoningOptions: List<ReasoningOption>,
    selectedReasoningId: String,
    onModelSelected: (provider: String, modelId: String, name: String) -> Unit,
    onReasoningSelected: (ReasoningOption) -> Unit,
    currentPermission: PermissionPreset,
    onPermissionCommitted: (PermissionPreset) -> Unit,
    changes: ChangesSummaryInfo?,
    messages: List<ChatMessage>,
    sessionTitle: String?,
    services: ChatServices,
    onSendMessage: (String) -> Unit,
    onTakePhoto: (() -> Unit)?,
    onPickPhotos: () -> Unit,
    onPickAttachments: () -> Unit,
    onPickProjectFile: (() -> Unit)? = null,
    terminalContext: ChatTerminalContext?,
    planMode: Boolean,
    onPlanModeChange: (Boolean) -> Unit,
    sheetSkills: List<SkillInfo>,
    hostCommands: List<HostCommandInfo>,
    onAppendToComposer: (String) -> Unit,
    onInsertReference: () -> Unit,
    onSetActiveCommand: (String) -> Unit,
    memory: MemoryState,
    memProject: String?,
    reader: SpeechReader,
    subagents: List<SubagentInfo>,
    runningSessionIds: Set<String>,
    onOpenSubagent: (SubagentInfo) -> Unit,
    stats: ComposerStats,
    spentToday: String?,
    onOpenSpending: () -> Unit,
    onCompactNow: () -> Unit,
    agentPresetSelectedId: String,
    agentPresets: List<AgentPresetGroupInfo>,
    onSelectAgentPreset: (String) -> Unit,
    wave6State: ChatWave6State,
    wave6Actions: ChatWave6Actions,
    onConfirmRunningSend: (String, PromptDeliveryMode) -> Unit = { text, _ -> onSendMessage(text) },
): (@Composable ColumnScope.() -> Unit)? = when {
    sheets.pendingRunningSend != null -> {
        val draftText = sheets.pendingRunningSend!!
        {
            QueueOrSteerSheetBody(
                initialText = draftText,
                onConfirm = { edited, mode ->
                    sheets.pendingRunningSend = null
                    onConfirmRunningSend(edited, mode)
                },
                onDismiss = { sheets.pendingRunningSend = null },
            )
        }
    }
    sheets.modeSheetOpen -> {
        {
            ModeSheetBody(
                currentMode = wave6State.chatMode,
                isCodingMode = wave6State.isCodingMode,
                webSearchEnabled = wave6State.webSearchEnabled,
                deepResearchEnabled = wave6State.deepResearchEnabled,
                onSelectMode = { mode ->
                    sheets.modeSheetOpen = false
                    wave6Actions.onSelectChatMode(mode)
                },
                onToggleWebSearch = wave6Actions.onToggleWebSearch,
                onToggleDeepResearch = wave6Actions.onToggleDeepResearch,
                onDismiss = { sheets.modeSheetOpen = false },
            )
        }
    }
    sheets.modelMenuOpen -> {
        {
            ModelSheetBody(
                groups = remember(modelGroups) {
                    modelGroups.sortedBy { when (it.id) { "deepseek-account" -> 0; "deepseek-official" -> 1; else -> 2 } }
                },
                flatModels = availableModels.distinct(),
                selectedModel = selectedModel,
                reasoningOptions = reasoningOptions,
                selectedReasoningId = selectedReasoningId,
                onModel = onModelSelected,
                onReasoning = onReasoningSelected,
                defaultModelId = defaultModelId,
                selectedModelId = selectedModelId,
                selectedProviderId = selectedProviderId,
                onOpenSettings = {
                    sheets.modelMenuOpen = false
                    onOpenSpending()
                },
            )
        }
    }
    sheets.permissionMenuOpen -> {
        {
            PermissionSheetBody(currentPermission) { preset ->
                sheets.permissionMenuOpen = false
                if (preset.confirmTitleResId != null) sheets.pendingConfirm = preset
                else onPermissionCommitted(preset)
            }
        }
    }
    sheets.toolDetail != null -> {
        val detail = sheets.toolDetail!!
        { ToolDetailBody(detail) }
    }
    sheets.changeDiffIndex != null -> {
        val file = changes?.files?.getOrNull(sheets.changeDiffIndex!!)
        val diff = sheets.changeDiff
        val loading = sheets.changeDiffLoading
        { ChangeDiffBody(file?.display.orEmpty(), diff, loading) }
    }
    sheets.commandSheetOpen -> {
        {
            val ctx = LocalContext.current
            val noLink = stringResource(R.string.ck_no_link)
            val empty = stringResource(R.string.ck_clipboard_empty)
            fun clip(): String? = (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            fun command(token: String) {
                sheets.commandSheetOpen = false
                if (token == "export") { services.exportSession(); return }
                if (commandLabelRes(token) != null) onSetActiveCommand(token) else onAppendToComposer("/$token ")
            }
            PlusSheetBody(
                onCamera = onTakePhoto?.let { f -> { sheets.commandSheetOpen = false; f() } },
                onPhotos = { sheets.commandSheetOpen = false; onPickPhotos() },
                onFile = { sheets.commandSheetOpen = false; onPickAttachments() },
                onProject = {
                    sheets.commandSheetOpen = false
                    if (onPickProjectFile != null) onPickProjectFile() else onAppendToComposer("@")
                },
                onPaste = {
                    sheets.commandSheetOpen = false
                    clip()?.let(onAppendToComposer) ?: android.widget.Toast.makeText(ctx, empty, android.widget.Toast.LENGTH_SHORT).show()
                },
                onLink = {
                    sheets.commandSheetOpen = false
                    clip()?.takeIf { android.util.Patterns.WEB_URL.matcher(it).matches() }?.let(onAppendToComposer)
                        ?: android.widget.Toast.makeText(ctx, noLink, android.widget.Toast.LENGTH_SHORT).show()
                },
                terminal = terminalContext,
                onReference = { sheets.commandSheetOpen = false; onInsertReference() },
                onTerminal = {
                    sheets.commandSheetOpen = false
                    terminalContext?.let { t -> onAppendToComposer("\n```\n$ ${t.command}\n${t.output.takeLast(3000)}\n```\n") }
                },
                planMode = planMode,
                onPlan = { sheets.commandSheetOpen = false; onPlanModeChange(!planMode) },
                onGoal = { command("goal") },
                onCompact = { command("compact") },
                isCodingMode = wave6State.isCodingMode,
                commands = buildList {
                    add(PlusCommand(DshGlyphs.Cpu, stringResource(R.string.cmd_model), stringResource(R.string.cmd_model_desc)) { sheets.commandSheetOpen = false; sheets.modelMenuOpen = true })
                    if (wave6State.isCodingMode) {
                        add(PlusCommand(DshGlyphs.Shield, stringResource(R.string.cmd_permission), stringResource(R.string.cmd_permission_desc)) { sheets.commandSheetOpen = false; sheets.permissionMenuOpen = true })
                    }
                    add(PlusCommand(DshGlyphs.Search, stringResource(R.string.w6_cmd_search_chat), null) { sheets.commandSheetOpen = false; wave6Actions.onToggleSearch() })
                    if (messages.any { it.role == MessageRole.USER }) {
                        add(PlusCommand(DshGlyphs.Tasks, stringResource(R.string.w6_cmd_outline), null) { sheets.commandSheetOpen = false; sheets.wave6Sheet = ChatWave6SheetTarget.Outline; wave6Actions.onOpenOutline() })
                    }
                    if (wave6State.chatMode != ChatMode.AGENT) {
                        add(PlusCommand(DshGlyphs.Image, stringResource(R.string.w6_cmd_gen_image), null) { sheets.commandSheetOpen = false; sheets.wave6Sheet = ChatWave6SheetTarget.ImageGenPrompt() })
                    }
                    if (wave6State.isCodingMode) {
                        add(PlusCommand(DshGlyphs.Msg, stringResource(R.string.cmd_feedback), stringResource(R.string.cmd_feedback_desc)) { command("feedback") })
                    }
                    if (messages.any { it.role == MessageRole.USER }) {
                        add(PlusCommand(DshGlyphs.Share, stringResource(R.string.sh_title), stringResource(R.string.dw_share_sub_chat)) { sheets.commandSheetOpen = false; sheets.shareOpen = true })
                    }
                    if (wave6State.chatMode == ChatMode.AGENT && messages.isNotEmpty()) {
                        add(PlusCommand(DshGlyphs.Down, stringResource(R.string.cmd_export), stringResource(R.string.cmd_export_desc)) { command("export") })
                    }
                    if (wave6State.isCodingMode) {
                        sheetSkills.forEach { sk ->
                            add(PlusCommand(DshGlyphs.Spark, "/${sk.name}", sk.description.ifBlank { null }) { sheets.commandSheetOpen = false; onAppendToComposer("/${sk.name} ") })
                        }
                        hostCommands.forEach { hc ->
                            add(PlusCommand(DshGlyphs.Slash, "/${hc.name}", hc.description.ifBlank { null }) { command(hc.name) })
                        }
                    }
                },
            )
        }
    }
    sheets.pendingConfirm != null -> {
        val confirm = sheets.pendingConfirm!!
        { RiskSheetBody(confirm, onCancel = { sheets.pendingConfirm = null }) { onPermissionCommitted(confirm); sheets.pendingConfirm = null } }
    }
    sheets.variantFor != null -> {
        val target = sheets.variantFor!!
        {
            VariantSheetBody(target, services, onCancel = { sheets.variantFor = null }) { withPoint ->
                sheets.variantFor = null
                if (withPoint) {
                    // Тост `vr_started` показывается внутри AppChatServices только после успешного создания развилки (DSH-179).
                    services.startVariant(target)
                } else onSendMessage(target.content)
            }
        }
    }
    sheets.variantsOpen -> {
        { VariantsSheetBody(services, onClose = { sheets.variantsOpen = false }) { i -> sheets.variantsOpen = false; services.keepVariant(i) } }
    }
    sheets.shareOpen -> {
        {
            val ctx = LocalContext.current
            val copiedText = stringResource(R.string.sh_copied)
            val title = sessionTitle?.takeIf { it.isNotBlank() } ?: stringResource(R.string.sh_title)
            val date = remember { java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.getDefault())) }
            ShareSessionSheetBody(
                title,
                "DSH · $date",
                messages,
                onCopy = { text ->
                    (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText(title, text))
                    android.widget.Toast.makeText(ctx, copiedText, android.widget.Toast.LENGTH_SHORT).show()
                    sheets.shareOpen = false
                },
                onShare = { text, name -> sheets.shareOpen = false; services.shareText(title, text, name) },
            )
        }
    }
    sheets.rewindMessage != null -> {
        val msg = sheets.rewindMessage!!
        {
            val ctx = LocalContext.current
            RewindSheetBody(msg, services) { text ->
                sheets.rewindMessage = null
                text?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_SHORT).show() }
            }
        }
    }
    sheets.rememberText != null -> {
        val initText = sheets.rememberText!!
        {
            val ctx = LocalContext.current
            val saved = stringResource(R.string.mem_saved)
            val memScope = androidx.compose.runtime.rememberCoroutineScope()
            MemoryFactSheet(
                initial = AgentMemory.normalize(initText),
                isNew = true,
                scopes = if (memProject != null) listOf(
                    stringResource(com.dsh.core.designsystem.R.string.ds_mem_scope_all),
                    stringResource(com.dsh.core.designsystem.R.string.ds_mem_scope_here),
                ) else emptyList(),
                issue = { text, scope ->
                    (AgentMemory.issue(text, memory.facts, project = if (scope == 1) memProject else null)
                        ?: if (memory.facts.size >= AgentMemory.MAX_FACTS) MemoryIssue.TOO_LONG else null)
                        ?.let { MemoryFieldIssue.valueOf(it.name) }
                },
                onSave = { text, scope ->
                    val proj = if (scope == 1) memProject else null
                    memScope.launch {
                        val err = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            AgentMemory.add(text, fromChat = true, project = proj)
                        }
                        if (err == null) {
                            sheets.rememberText = null
                            android.widget.Toast.makeText(ctx, saved, android.widget.Toast.LENGTH_SHORT).show()
                        } else {
                            android.widget.Toast.makeText(ctx, memoryIssueMessage(ctx, err), android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onCancel = { sheets.rememberText = null },
            )
        }
    }
    sheets.selectText != null -> {
        val rawText = sheets.selectText!!
        val sourceMsg = sheets.selectTextMessage
        {
            val authorLabel = stringResource(
                if (sourceMsg?.role == MessageRole.USER) R.string.w6_author_you else R.string.w6_author_assistant,
            )
            SelectTextBody(
                text = rawText,
                onQuoteFragment = { fragment ->
                    sheets.selectText = null
                    sheets.selectTextMessage = null
                    wave6Actions.onQuoteSelection(
                        QuotedReply(
                            sourceMessageId = sourceMsg?.messageId.orEmpty(),
                            authorLabel = authorLabel,
                            excerpt = fragment,
                        ),
                    )
                },
            )
        }
    }
    sheets.actionMessage != null -> {
        val msg = sheets.actionMessage!!
        {
            val ctx = LocalContext.current
            val copied = stringResource(R.string.ck_copied)
            val canUndo = services.canUndoRewind()
            val undoScope = rememberCoroutineScope()
            MessageActionsBody(
                message = msg,
                onCopy = { text ->
                    (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("message", text))
                    android.widget.Toast.makeText(ctx, copied, android.widget.Toast.LENGTH_SHORT).show()
                },
                onFork = if (wave6State.chatMode == ChatMode.AGENT) services::forkAt else null,
                onDismiss = { sheets.actionMessage = null },
                onRewind = if (wave6State.chatMode == ChatMode.AGENT) ({ sheets.actionMessage = null; sheets.rewindMessage = msg }) else null,
                onEdit = when {
                    wave6State.chatMode != ChatMode.AGENT && msg.role == MessageRole.USER -> ({
                        sheets.actionMessage = null
                        sheets.wave6Sheet = ChatWave6SheetTarget.EditUserBranch(msg)
                    })
                    wave6State.chatMode == ChatMode.AGENT && msg.seq > 0L -> ({
                        sheets.actionMessage = null
                        undoScope.launch {
                            if (!services.rewindConversation(msg)) {
                                android.widget.Toast.makeText(ctx, ctx.getString(R.string.vr_failed), android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    })
                    else -> null
                },
                onSelect = {
                    sheets.actionMessage = null
                    sheets.selectTextMessage = msg
                    sheets.selectText = msg.visibleText()
                },
                onRemember = if (memory.on && !wave6State.isIncognito) ({ sheets.actionMessage = null; sheets.rememberText = msg.visibleText() }) else null,
                onSpeak = {
                    sheets.actionMessage = null
                    if (reader.speaking) reader.stop()
                    else reader.speak(msg.visibleText()) {
                        android.widget.Toast.makeText(ctx, ctx.getString(R.string.tts_unavailable), android.widget.Toast.LENGTH_LONG).show()
                    }
                },
                speaking = reader.speaking,
                onQuote = { quote -> wave6Actions.onQuoteSelection(quote) },
                isBookmarked = msg.messageId in wave6State.bookmarkedMessageIds || hostMessageIdOf(msg.messageId) in wave6State.bookmarkedMessageIds,
                onToggleBookmark = if (!wave6State.isIncognito) ({ wave6Actions.onToggleBookmark(msg) }) else null,
                onUndo = if (canUndo) ({
                    sheets.actionMessage = null
                    undoScope.launch {
                        val r = services.undoRewind()
                        val text = r.fold({ n -> ctx.resources.getQuantityString(R.plurals.rw_undone, n, n) }, { ctx.getString(R.string.rw_failed) })
                        android.widget.Toast.makeText(ctx, text, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }) else null,
            )
        }
    }
    sheets.subagentsOpen -> {
        { SubagentsSheetBody(subagents, runningSessionIds) { s -> sheets.subagentsOpen = false; onOpenSubagent(s) } }
    }
    sheets.contextOpen -> {
        {
            ContextSheetBody(
                stats,
                spentToday,
                onMoney = { sheets.contextOpen = false; onOpenSpending() },
                onCompact = { sheets.contextOpen = false; onCompactNow() },
            )
        }
    }
    sheets.trajectoryOpen -> {
        { TrajectoryBody() }
    }
    sheets.agentPresetMenuOpen -> {
        { PresetSheetBody(agentPresetSelectedId, agentPresets) { id -> sheets.agentPresetMenuOpen = false; onSelectAgentPreset(id) } }
    }
    else -> null
}
