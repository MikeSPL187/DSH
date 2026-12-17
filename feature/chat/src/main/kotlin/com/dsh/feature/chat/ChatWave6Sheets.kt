package com.dsh.feature.chat

import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSheetList
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.CitationSource
import com.dsh.core.model.GeneratedImageArtifact
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.visibleText

internal sealed interface ChatWave6SheetTarget {
    data object Outline : ChatWave6SheetTarget
    data object ArenaPicker : ChatWave6SheetTarget
    data class ImageGenPrompt(val editingArtifact: GeneratedImageArtifact? = null) : ChatWave6SheetTarget
    data class SourceDetail(val source: CitationSource) : ChatWave6SheetTarget
    data class EditUserBranch(val message: ChatMessage) : ChatWave6SheetTarget
}

internal data class ChatWave6MarkupRequest(
    val sourcePath: String? = null,
    val sourceBytes: ByteArray? = null,
    val sourceAttachment: ChatAttachment? = null,
    val sourceArtifact: GeneratedImageArtifact? = null,
)

internal fun buildMarkupRequestForArtifact(artifact: GeneratedImageArtifact): ChatWave6MarkupRequest {
    val bytes = artifact.inMemoryPngBase64?.takeIf { it.isNotBlank() }?.let { b64 ->
        runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
    }
    return ChatWave6MarkupRequest(
        sourcePath = artifact.localPath,
        sourceBytes = bytes,
        sourceArtifact = artifact,
    )
}

/**
 * Маршрутизатор нижних листов Wave 6 (Outline, Arena model picker, Image Gen prompt, Source preview).
 */
internal fun resolveWave6ChatSheet(
    target: ChatWave6SheetTarget?,
    messages: List<ChatMessage>,
    modelGroups: List<ModelProviderGroup>,
    availableModels: List<String>,
    selectedModel: String,
    selectedModelId: String,
    wave6Actions: ChatWave6Actions,
    onJumpToMessage: (String) -> Unit,
    onDismiss: () -> Unit,
    composerText: String = "",
    onClearComposer: () -> Unit = {},
    selectedProviderId: String = "",
): (@Composable ColumnScope.() -> Unit)? = when (target) {
    null -> null
    ChatWave6SheetTarget.Outline -> {
        {
            val items = remember(messages) { extractChatOutlineItems(messages) }
            ChatOutlineSheetBody(items = items) { item ->
                onDismiss()
                onJumpToMessage(item.messageId)
            }
        }
    }
    ChatWave6SheetTarget.ArenaPicker -> {
        {
            ArenaModelPickerSheetBody(
                groups = modelGroups,
                flatModels = availableModels.distinct(),
                primaryModel = selectedModel,
                primaryModelId = selectedModelId,
                primaryProviderId = selectedProviderId,
                onPick = { provider, modelId, label ->
                    onDismiss()
                    val promptOverride = composerText.trim().takeIf { it.isNotEmpty() }
                    if (promptOverride != null) onClearComposer()
                    wave6Actions.onStartArena(provider, modelId, label, promptOverride)
                },
            )
        }
    }
    is ChatWave6SheetTarget.ImageGenPrompt -> {
        {
            ImageGenPromptSheetBody(
                editingArtifact = target.editingArtifact,
                onCancel = onDismiss,
                onSubmit = { prompt ->
                    onDismiss()
                    if (target.editingArtifact != null) {
                        wave6Actions.onSubmitImageEdit(target.editingArtifact, prompt)
                    } else {
                        wave6Actions.onGenerateImage(prompt)
                    }
                },
            )
        }
    }
    is ChatWave6SheetTarget.SourceDetail -> {
        {
            SourceDetailSheetBody(
                source = target.source,
                onOpenUrl = wave6Actions.onOpenSourceUrl,
                onClose = onDismiss,
            )
        }
    }
    is ChatWave6SheetTarget.EditUserBranch -> {
        {
            EditUserBranchSheetBody(
                initialText = target.message.visibleText(),
                onCancel = onDismiss,
                onSubmit = { edited ->
                    onDismiss()
                    wave6Actions.onEditUserMessageBranch(target.message, edited)
                },
            )
        }
    }
}

@Composable
private fun ColumnScope.ArenaModelPickerSheetBody(
    groups: List<ModelProviderGroup>,
    flatModels: List<String>,
    primaryModel: String,
    primaryModelId: String,
    primaryProviderId: String = "",
    onPick: (provider: String, modelId: String, label: String) -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.w6_arena_pick_model))
    if (groups.isEmpty() && flatModels.isEmpty()) {
        Text(
            text = stringResource(R.string.model_none_available),
            style = ckBody(14.sp, 20.sp),
            color = c.muted,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
        )
        return
    }
    DshSheetList {
        if (groups.isEmpty()) {
            flatModels.forEachIndexed { idx, name ->
                val isPrimary = name == primaryModel || name == primaryModelId
                com.dsh.core.designsystem.DshSheetItem(
                    icon = DshGlyphs.Cpu,
                    text = name,
                    onClick = { onPick("", name, name) },
                    first = idx == 0,
                    sub = if (isPrimary) stringResource(R.string.ck_model_default) else null,
                )
            }
        } else {
            var itemIndex = 0
            val allEntries = groups.flatMap { grp -> grp.models.map { grp to it } }
            val duplicateIdMatches = allEntries.count { (_, m) -> m.id == primaryModelId }
            fun isPrimaryEntry(grp: ModelProviderGroup, m: com.dsh.core.model.ModelItem): Boolean = when {
                primaryProviderId.isNotBlank() -> grp.id == primaryProviderId && m.id == primaryModelId
                "${grp.id}/${m.id}" == primaryModelId -> true
                m.id == primaryModelId && duplicateIdMatches <= 1 -> true
                m.id == primaryModelId && primaryModel.isNotBlank() -> m.name == primaryModel
                else -> false
            }
            val candidates = allEntries.filterNot { (grp, m) -> isPrimaryEntry(grp, m) }.ifEmpty { allEntries }
            candidates.forEach { (grp, m) ->
                val isPrimary = isPrimaryEntry(grp, m)
                val baseSub = listOfNotNull(grp.name, m.description?.takeIf { it.isNotBlank() }).joinToString(" · ")
                com.dsh.core.designsystem.DshSheetItem(
                    icon = DshGlyphs.Cpu,
                    text = m.name,
                    onClick = { onPick(grp.id, m.id, m.name) },
                    first = itemIndex++ == 0,
                    sub = if (isPrimary) stringResource(R.string.w6_arena_primary_tag, baseSub) else baseSub,
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.ImageGenPromptSheetBody(
    editingArtifact: GeneratedImageArtifact?,
    onCancel: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var prompt by rememberSaveable(editingArtifact?.id) { mutableStateOf(editingArtifact?.prompt.orEmpty()) }
    val hint = stringResource(R.string.w6_gen_img_prompt_hint)
    DshSheetTitle(
        stringResource(
            if (editingArtifact != null) R.string.w6_gen_img_edit_title else R.string.w6_gen_img_sheet_title,
        ),
    )
    Wave6MultilineSheetInput(
        value = prompt,
        onValueChange = { prompt = it },
        placeholder = hint,
    )
    Spacer(Modifier.height(14.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DshButton(
            text = stringResource(R.string.action_cancel),
            onClick = onCancel,
            kind = DshButtonKind.Ghost,
            modifier = Modifier.weight(1f),
        )
        DshButton(
            text = stringResource(if (editingArtifact != null) R.string.w6_gen_img_apply else R.string.w6_gen_img_create),
            onClick = { val clean = prompt.trim(); if (clean.isNotEmpty()) onSubmit(clean) },
            kind = DshButtonKind.Primary,
            enabled = prompt.isNotBlank(),
            icon = DshGlyphs.Spark,
            modifier = Modifier.weight(1.2f),
        )
    }
}

@Composable
private fun ColumnScope.EditUserBranchSheetBody(
    initialText: String,
    onCancel: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    val c = Dsh.colors
    var edited by rememberSaveable(initialText) { mutableStateOf(initialText) }
    val hint = stringResource(R.string.w6_edit_branch_title)
    DshSheetTitle(hint)
    Text(
        text = stringResource(R.string.w6_edit_branch_hint),
        style = ckBody(13.sp, 18.sp),
        color = c.muted,
        modifier = Modifier.padding(bottom = 10.dp),
    )
    Wave6MultilineSheetInput(
        value = edited,
        onValueChange = { edited = it },
        placeholder = hint,
    )
    Spacer(Modifier.height(14.dp))
    val cancelLabel = stringResource(R.string.action_cancel)
    val submitLabel = stringResource(R.string.w6_edit_branch_submit)
    com.dsh.core.designsystem.DshAdaptiveButtonPair(
        firstLabel = cancelLabel,
        secondLabel = submitLabel,
        firstWeight = 1f,
        secondWeight = 1.2f,
        secondHasIcon = true,
        spacing = 8.dp,
        first = { mod ->
            DshButton(
                text = cancelLabel,
                onClick = onCancel,
                kind = DshButtonKind.Ghost,
                modifier = mod,
            )
        },
        second = { mod ->
            DshButton(
                text = submitLabel,
                onClick = { val clean = edited.trim(); if (clean.isNotEmpty()) onSubmit(clean) },
                kind = DshButtonKind.Primary,
                enabled = edited.isNotBlank(),
                icon = DshGlyphs.Up,
                modifier = mod,
            )
        },
    )
}

@Composable
private fun Wave6MultilineSheetInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 88.dp)
            .clip(shape)
            .background(c.low)
            .border(1.dp, c.line, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        if (value.isEmpty()) {
            Text(text = placeholder, style = Dsh.type.body, color = c.muted)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            minLines = 3,
            maxLines = 6,
            textStyle = Dsh.type.body.copy(color = c.ink),
            cursorBrush = SolidColor(c.accent),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = placeholder },
        )
    }
}

/** Нижний лист `06-4` («Режим работы»): Чат / Агент / Инкогнито + Веб-поиск и Глубокое исследование. */
@Composable
internal fun ColumnScope.ModeSheetBody(
    currentMode: ChatMode,
    isCodingMode: Boolean,
    webSearchEnabled: Boolean = false,
    deepResearchEnabled: Boolean = false,
    onSelectMode: (ChatMode) -> Unit,
    onToggleWebSearch: (() -> Unit)? = null,
    onToggleDeepResearch: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    val directTitle = stringResource(R.string.mode_sheet_direct_title)
    val directSub = stringResource(R.string.mode_sheet_direct_sub)
    val agentTitle = stringResource(R.string.mode_sheet_agent_title)
    val agentSub = stringResource(R.string.mode_sheet_agent_sub)
    val incognitoTitle = stringResource(R.string.mode_sheet_incognito_title)
    val incognitoSub = stringResource(R.string.mode_sheet_incognito_sub)
    val webSearchLabel = stringResource(R.string.w6_pill_search)
    val deepResearchLabel = stringResource(R.string.w6_pill_deep_research)

    DshSheetTitle(text = stringResource(R.string.mode_sheet_title), onClose = onDismiss)
    DshFlatRows(topRule = true, bottomRule = true) {
        row {
            val selected = currentMode == ChatMode.DIRECT
            DshRow2(
                title = directTitle,
                subtitle = directSub,
                icon = DshGlyphs.Spark,
                selected = selected,
                trailing = if (selected) { { Icon(DshGlyphs.Check, null, tint = c.accent) } } else null,
                onClick = { onSelectMode(ChatMode.DIRECT) },
            )
        }
        row {
            val selected = currentMode == ChatMode.AGENT
            DshRow2(
                title = agentTitle,
                subtitle = agentSub,
                icon = DshGlyphs.Bot,
                selected = selected,
                trailing = if (selected) { { Icon(DshGlyphs.Check, null, tint = c.accent) } } else null,
                onClick = { onSelectMode(ChatMode.AGENT) },
            )
        }
        row {
            val selected = currentMode == ChatMode.INCOGNITO
            DshRow2(
                title = incognitoTitle,
                subtitle = incognitoSub,
                icon = DshGlyphs.Incognito,
                selected = selected,
                trailing = if (selected) { { Icon(DshGlyphs.Check, null, tint = c.accent) } } else null,
                onClick = { onSelectMode(ChatMode.INCOGNITO) },
            )
        }
    }
    if (!isCodingMode && (onToggleWebSearch != null || onToggleDeepResearch != null)) {
        Spacer(Modifier.height(10.dp))
        DshFlatRows(topRule = false, bottomRule = true) {
            if (onToggleWebSearch != null) {
                row {
                    DshRow2(
                        title = webSearchLabel,
                        icon = DshGlyphs.Globe,
                        trailing = {
                            DshSwitch(
                                checked = webSearchEnabled,
                                onCheckedChange = { onToggleWebSearch() },
                                contentDescription = webSearchLabel,
                            )
                        },
                        onClick = onToggleWebSearch,
                    )
                }
            }
            if (onToggleDeepResearch != null) {
                row {
                    DshRow2(
                        title = deepResearchLabel,
                        icon = DshGlyphs.Search,
                        trailing = {
                            DshSwitch(
                                checked = deepResearchEnabled,
                                onCheckedChange = { onToggleDeepResearch() },
                                contentDescription = deepResearchLabel,
                            )
                        },
                        onClick = onToggleDeepResearch,
                    )
                }
            }
        }
    }
}
