package com.dsh.feature.chat

import android.util.Base64
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetList
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.model.ChatMessage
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
    onPick: (provider: String, modelId: String, label: String) -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.w6_arena_pick_model))
    if (groups.isEmpty() && flatModels.isEmpty()) {
        Text(
            text = stringResource(R.string.model_none_available),
            style = ckBody(14.sp, 20.sp),
            color = c.t3,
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
            val candidates = allEntries.filterNot { (grp, m) ->
                m.id == primaryModelId || "${grp.id}/${m.id}" == primaryModelId
            }.ifEmpty { allEntries }
            candidates.forEach { (grp, m) ->
                val isPrimary = m.id == primaryModelId || "${grp.id}/${m.id}" == primaryModelId
                com.dsh.core.designsystem.DshSheetItem(
                    icon = DshGlyphs.Cpu,
                    text = m.name,
                    onClick = { onPick(grp.id, m.id, m.name) },
                    first = itemIndex++ == 0,
                    sub = listOfNotNull(grp.name, m.description?.takeIf { it.isNotBlank() }).joinToString(" · ")
                        .let { if (isPrimary) "$it (A)" else it },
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
    var prompt by remember(editingArtifact) { mutableStateOf(editingArtifact?.prompt.orEmpty()) }
    DshSheetTitle(
        stringResource(
            if (editingArtifact != null) R.string.w6_gen_img_edit_title else R.string.w6_gen_img_sheet_title,
        ),
    )
    DshTextInput(
        value = prompt,
        onValueChange = { prompt = it },
        placeholder = stringResource(R.string.w6_gen_img_prompt_hint),
        modifier = Modifier.fillMaxWidth(),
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
            text = stringResource(R.string.w6_gen_img_create),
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
    var edited by remember(initialText) { mutableStateOf(initialText) }
    DshSheetTitle(stringResource(R.string.w6_edit_branch_title))
    Text(
        text = stringResource(R.string.w6_edit_branch_hint),
        style = ckBody(13.sp, 18.sp),
        color = c.t3,
        modifier = Modifier.padding(bottom = 10.dp),
    )
    DshTextInput(
        value = edited,
        onValueChange = { edited = it },
        placeholder = stringResource(R.string.w6_edit_branch_title),
        modifier = Modifier.fillMaxWidth(),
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
            text = stringResource(R.string.w6_edit_branch_submit),
            onClick = { val clean = edited.trim(); if (clean.isNotEmpty()) onSubmit(clean) },
            kind = DshButtonKind.Primary,
            enabled = edited.isNotBlank(),
            icon = DshGlyphs.Up,
            modifier = Modifier.weight(1.2f),
        )
    }
}
