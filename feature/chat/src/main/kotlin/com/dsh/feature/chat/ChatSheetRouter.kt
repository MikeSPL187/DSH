package com.dsh.feature.chat

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dsh.core.data.AgentMemory
import com.dsh.core.data.MemoryIssue
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.MemoryFactSheet
import com.dsh.core.designsystem.kit.MemoryFieldIssue
import com.dsh.core.model.AgentPresetGroupInfo
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ComposerStats
import com.dsh.core.model.HostCommandInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.SkillInfo
import com.dsh.core.model.SubagentInfo
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.ChangesDiffInfo
import com.dsh.core.protocol.ChangesSummaryInfo
import kotlinx.coroutines.launch

/** Построитель активного нижнего листа для [ModernChatScreen]. */
internal fun resolveChatSheet(
    modelMenuOpen: Boolean,
    permissionMenuOpen: Boolean,
    toolDetail: ToolDetailData?,
    changeDiffIndex: Int?,
    changeDiff: ChangesDiffInfo?,
    changeDiffLoading: Boolean,
    commandSheetOpen: Boolean,
    pendingConfirm: PermissionPreset?,
    variantFor: ChatMessage?,
    variantsOpen: Boolean,
    shareOpen: Boolean,
    rewindMessage: ChatMessage?,
    rememberText: String?,
    selectText: String?,
    actionMessage: ChatMessage?,
    subagentsOpen: Boolean,
    contextOpen: Boolean,
    trajectoryOpen: Boolean,
    agentPresetMenuOpen: Boolean,
    modelGroups: List<ModelProviderGroup>,
    availableModels: List<String>,
    selectedModel: String,
    selectedModelId: String,
    defaultModelId: String?,
    reasoningOptions: List<ReasoningOption>,
    selectedReasoningId: String,
    onModelSelected: (provider: String, modelId: String, name: String) -> Unit,
    onReasoningSelected: (ReasoningOption) -> Unit,
    currentPermission: PermissionPreset,
    onSelectPermissionDirect: (PermissionPreset) -> Unit,
    onRequestPermissionConfirm: (PermissionPreset) -> Unit,
    onConfirmPermission: (PermissionPreset) -> Unit,
    onCancelConfirm: () -> Unit,
    changes: ChangesSummaryInfo?,
    messages: List<ChatMessage>,
    sessionTitle: String?,
    services: ChatServices,
    onSendMessage: (String) -> Unit,
    onCloseCommandSheet: () -> Unit,
    onOpenModelMenu: () -> Unit,
    onOpenPermissionMenu: () -> Unit,
    onOpenShareSheet: () -> Unit,
    onTakePhoto: (() -> Unit)?,
    onPickPhotos: () -> Unit,
    onPickAttachments: () -> Unit,
    terminalContext: ChatTerminalContext?,
    planMode: Boolean,
    onPlanModeChange: (Boolean) -> Unit,
    sheetSkills: List<SkillInfo>,
    hostCommands: List<HostCommandInfo>,
    onAppendToComposer: (String) -> Unit,
    onInsertReference: () -> Unit,
    onSetActiveCommand: (String) -> Unit,
    onCloseVariantFor: () -> Unit,
    onCloseVariants: () -> Unit,
    onCloseShare: () -> Unit,
    onCloseRewind: () -> Unit,
    memory: AgentMemory.State,
    memProject: String?,
    onCloseRemember: () -> Unit,
    onCloseActionMessage: () -> Unit,
    onOpenRewindFor: (ChatMessage) -> Unit,
    onOpenSelectText: (String) -> Unit,
    onOpenRememberText: (String) -> Unit,
    reader: SpeechReader,
    subagents: List<SubagentInfo>,
    runningSessionIds: Set<String>,
    onOpenSubagent: (SubagentInfo) -> Unit,
    onCloseSubagents: () -> Unit,
    stats: ComposerStats,
    spentToday: String?,
    onOpenSpending: () -> Unit,
    onCompactNow: () -> Unit,
    onCloseContext: () -> Unit,
    agentPresetSelectedId: String,
    agentPresets: List<AgentPresetGroupInfo>,
    onSelectAgentPreset: (String) -> Unit,
): (@Composable ColumnScope.() -> Unit)? = when {
    modelMenuOpen -> {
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
            )
        }
    }
    permissionMenuOpen -> {
        {
            PermissionSheetBody(currentPermission) { preset ->
                if (preset.confirmTitleResId != null) onRequestPermissionConfirm(preset)
                else onSelectPermissionDirect(preset)
            }
        }
    }
    toolDetail != null -> {
        { ToolDetailBody(toolDetail) }
    }
    changeDiffIndex != null -> {
        val file = changes?.files?.getOrNull(changeDiffIndex)
        { ChangeDiffBody(file?.display.orEmpty(), changeDiff, changeDiffLoading) }
    }
    commandSheetOpen -> {
        {
            val ctx = LocalContext.current
            val noLink = stringResource(R.string.ck_no_link)
            val empty = stringResource(R.string.ck_clipboard_empty)
            fun clip(): String? = (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            fun command(token: String) {
                onCloseCommandSheet()
                if (token == "export") { services.exportSession(); return }
                if (commandLabelRes(token) != null) onSetActiveCommand(token) else onAppendToComposer("/$token ")
            }
            PlusSheetBody(
                onCamera = onTakePhoto?.let { f -> { onCloseCommandSheet(); f() } },
                onPhotos = { onCloseCommandSheet(); onPickPhotos() },
                onFile = { onCloseCommandSheet(); onPickAttachments() },
                onProject = { onCloseCommandSheet(); onAppendToComposer("@") },
                onPaste = {
                    onCloseCommandSheet()
                    clip()?.let(onAppendToComposer) ?: android.widget.Toast.makeText(ctx, empty, android.widget.Toast.LENGTH_SHORT).show()
                },
                onLink = {
                    onCloseCommandSheet()
                    clip()?.takeIf { android.util.Patterns.WEB_URL.matcher(it).matches() }?.let(onAppendToComposer)
                        ?: android.widget.Toast.makeText(ctx, noLink, android.widget.Toast.LENGTH_SHORT).show()
                },
                terminal = terminalContext,
                onReference = {
                    onCloseCommandSheet()
                    onInsertReference()
                },
                onTerminal = {
                    onCloseCommandSheet()
                    terminalContext?.let { t -> onAppendToComposer("\n```\n$ ${t.command}\n${t.output.takeLast(3000)}\n```\n") }
                },
                planMode = planMode,
                onPlan = { onCloseCommandSheet(); onPlanModeChange(!planMode) },
                onGoal = { command("goal") },
                onCompact = { command("compact") },
                commands = buildList {
                    add(PlusCommand(DshGlyphs.Cpu, stringResource(R.string.cmd_model), stringResource(R.string.cmd_model_desc)) { onCloseCommandSheet(); onOpenModelMenu() })
                    add(PlusCommand(DshGlyphs.Shield, stringResource(R.string.cmd_permission), stringResource(R.string.cmd_permission_desc)) { onCloseCommandSheet(); onOpenPermissionMenu() })
                    add(PlusCommand(DshGlyphs.Msg, stringResource(R.string.cmd_feedback), stringResource(R.string.cmd_feedback_desc)) { command("feedback") })
                    if (messages.any { it.role == MessageRole.USER }) {
                        add(PlusCommand(DshGlyphs.Share, stringResource(R.string.sh_title), stringResource(R.string.dw_share_sub_chat)) { onCloseCommandSheet(); onOpenShareSheet() })
                    }
                    add(PlusCommand(DshGlyphs.Down, stringResource(R.string.cmd_export), stringResource(R.string.cmd_export_desc)) { command("export") })
                    sheetSkills.forEach { sk ->
                        add(PlusCommand(DshGlyphs.Spark, "/${sk.name}", sk.description.ifBlank { null }) { onCloseCommandSheet(); onAppendToComposer("/${sk.name} ") })
                    }
                    hostCommands.forEach { hc ->
                        add(PlusCommand(DshGlyphs.Slash, "/${hc.name}", hc.description.ifBlank { null }) { command(hc.name) })
                    }
                },
            )
        }
    }
    pendingConfirm != null -> {
        { RiskSheetBody(pendingConfirm, onCancel = onCancelConfirm) { onConfirmPermission(pendingConfirm) } }
    }
    variantFor != null -> {
        {
            val ctx = LocalContext.current
            VariantSheetBody(variantFor, services, onCancel = onCloseVariantFor) { withPoint ->
                onCloseVariantFor()
                if (withPoint) {
                    services.startVariant(variantFor)
                    val n = (services.variantsInfo()?.count ?: 1) + 1
                    android.widget.Toast.makeText(ctx, ctx.getString(R.string.vr_started, n), android.widget.Toast.LENGTH_SHORT).show()
                } else onSendMessage(variantFor.content)
            }
        }
    }
    variantsOpen -> {
        { VariantsSheetBody(services) { i -> onCloseVariants(); services.keepVariant(i) } }
    }
    shareOpen -> {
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
                    onCloseShare()
                },
                onShare = { text, name -> onCloseShare(); services.shareText(title, text, name) },
            )
        }
    }
    rewindMessage != null -> {
        {
            val ctx = LocalContext.current
            RewindSheetBody(rewindMessage, services) { text ->
                onCloseRewind()
                text?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_SHORT).show() }
            }
        }
    }
    rememberText != null -> {
        {
            val ctx = LocalContext.current
            val saved = stringResource(R.string.mem_saved)
            MemoryFactSheet(
                initial = AgentMemory.normalize(rememberText),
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
                    if (AgentMemory.add(text, fromChat = true, project = if (scope == 1) memProject else null) == null) {
                        onCloseRemember()
                        android.widget.Toast.makeText(ctx, saved, android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
                onCancel = onCloseRemember,
            )
        }
    }
    selectText != null -> {
        { SelectTextBody(selectText) }
    }
    actionMessage != null -> {
        {
            val ctx = LocalContext.current
            val copied = stringResource(R.string.ck_copied)
            val canUndo = services.canUndoRewind()
            val undoScope = rememberCoroutineScope()
            MessageActionsBody(
                message = actionMessage,
                onCopy = { text ->
                    (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("message", text))
                    android.widget.Toast.makeText(ctx, copied, android.widget.Toast.LENGTH_SHORT).show()
                },
                onFork = services::forkAt,
                onDismiss = onCloseActionMessage,
                onRewind = { onCloseActionMessage(); onOpenRewindFor(actionMessage) },
                onEdit = if (actionMessage.seq > 0L) ({ onCloseActionMessage(); services.rewindConversation(actionMessage) }) else null,
                onSelect = { onCloseActionMessage(); onOpenSelectText(actionMessage.visibleText()) },
                onRemember = if (memory.on) ({ onCloseActionMessage(); onOpenRememberText(actionMessage.visibleText()) }) else null,
                onSpeak = {
                    onCloseActionMessage()
                    if (reader.speaking) reader.stop()
                    else reader.speak(actionMessage.visibleText()) {
                        android.widget.Toast.makeText(ctx, ctx.getString(R.string.tts_unavailable), android.widget.Toast.LENGTH_LONG).show()
                    }
                },
                speaking = reader.speaking,
                onUndo = if (canUndo) ({
                    onCloseActionMessage()
                    undoScope.launch {
                        val r = services.undoRewind()
                        val text = r.fold({ n -> ctx.resources.getQuantityString(R.plurals.rw_undone, n, n) }, { ctx.getString(R.string.rw_failed) })
                        android.widget.Toast.makeText(ctx, text, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }) else null,
            )
        }
    }
    subagentsOpen -> {
        { SubagentsSheetBody(subagents, runningSessionIds) { s -> onCloseSubagents(); onOpenSubagent(s) } }
    }
    contextOpen -> {
        {
            ContextSheetBody(
                stats,
                spentToday,
                onMoney = { onCloseContext(); onOpenSpending() },
                onCompact = { onCloseContext(); onCompactNow() },
            )
        }
    }
    trajectoryOpen -> {
        { TrajectoryBody() }
    }
    agentPresetMenuOpen -> {
        { PresetSheetBody(agentPresetSelectedId, agentPresets, onSelectAgentPreset) }
    }
    else -> null
}
