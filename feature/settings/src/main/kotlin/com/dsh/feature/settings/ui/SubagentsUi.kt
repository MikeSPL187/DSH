package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.Si
import com.dsh.core.designsystem.kit.StChips
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import com.dsh.feature.settings.logic.ConfigScope
import com.dsh.feature.settings.logic.SubagentSpec
import com.dsh.feature.settings.logic.SubagentsStore
import kotlinx.coroutines.launch

@Immutable
data class SubagentRow(
    val id: String,
    val scope: ConfigScope,
    val name: String,
    val description: String = "",
    val tools: List<String> = emptyList(),
    val disallowedTools: List<String> = emptyList(),
    val prompt: String = "",
    val fileName: String = "$id.md",
    val extraFrontmatter: List<String> = emptyList(),
    val model: String = "",
) {
    fun toSpec(): SubagentSpec = SubagentSpec(
        id = id,
        scope = scope,
        name = name,
        description = description,
        tools = tools,
        disallowedTools = disallowedTools,
        prompt = prompt,
        fileName = fileName,
        extraFrontmatter = extraFrontmatter,
        model = model,
    )
}

@Immutable
data class SubagentsUi(
    val projectName: String = "",
    val items: List<SubagentRow> = emptyList(),
    val availableModels: List<String> = emptyList(),
)

@Composable
internal fun subagentsCount(ui: SubagentsUi): String =
    if (ui.items.isEmpty()) stringResource(R.string.st_subagents_none)
    else pluralStringResource(R.plurals.st_subagents_count, ui.items.size, ui.items.size)

@Composable
internal fun SubagentsPage(
    ui: SubagentsUi,
    onEdit: (SubagentRow) -> Unit,
    onAdd: () -> Unit,
) {
    val projectItems = ui.items.filter { it.scope == ConfigScope.PROJECT }
    val globalItems = ui.items.filter { it.scope == ConfigScope.GLOBAL }
    FsView {
        GLabel(
            if (ui.projectName.isBlank()) stringResource(R.string.st_scope_project)
            else stringResource(R.string.st_scope_project_named, ui.projectName),
            top = 4.dp,
        )
        if (projectItems.isEmpty()) {
            FsEmpty(stringResource(R.string.st_subagents_empty_project))
        } else {
            Gl {
                projectItems.forEach { item ->
                    row {
                        val meta = if (item.model.isNotBlank()) "${item.id} · ${item.model}" else item.id
                        val desc = item.description.ifBlank { ".dsh/agents/${item.fileName}" }
                        StRow(
                            title = item.name,
                            icon = DshGlyphs.Spark,
                            tile = Si.c2,
                            sub = if (meta.isNotBlank()) "$desc\n$meta" else desc,
                            chevron = true,
                            onClick = { onEdit(item) },
                        )
                    }
                }
            }
        }
        GLabel(stringResource(R.string.st_scope_global))
        if (globalItems.isEmpty()) {
            FsEmpty(stringResource(R.string.st_subagents_empty_global))
        } else {
            Gl {
                globalItems.forEach { item ->
                    row {
                        val meta = if (item.model.isNotBlank()) "${item.id} · ${item.model}" else item.id
                        val desc = item.description.ifBlank { "\$DSH_HOME/agents/${item.fileName}" }
                        StRow(
                            title = item.name,
                            icon = DshGlyphs.Cpu,
                            tile = Si.c6,
                            sub = if (meta.isNotBlank()) "$desc\n$meta" else desc,
                            chevron = true,
                            onClick = { onEdit(item) },
                        )
                    }
                }
            }
        }
        Gl(Modifier.padding(top = 12.dp)) {
            row {
                StRow(
                    stringResource(R.string.st_subagents_add),
                    icon = DshGlyphs.Plus,
                    tile = Si.c1,
                    chevron = true,
                    onClick = onAdd,
                )
            }
        }
        SubNote(stringResource(R.string.st_subagents_note))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.SubagentEditorSheet(
    editing: SubagentRow?,
    a: SettingsActions,
    toast: ToastState,
    existingItems: List<SubagentRow> = emptyList(),
    availableModels: List<String> = emptyList(),
    close: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val setSaver = remember { listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() }) }
    var id by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.id.orEmpty()) }
    var targetScopeName by rememberSaveable(editing?.scope, editing?.fileName) {
        mutableStateOf((editing?.scope ?: ConfigScope.PROJECT).name)
    }
    val targetScope = runCatching { ConfigScope.valueOf(targetScopeName) }.getOrDefault(ConfigScope.PROJECT)
    var name by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.name.orEmpty()) }
    var description by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.description.orEmpty()) }
    var selectedModel by rememberSaveable(editing?.scope, editing?.fileName) {
        mutableStateOf(SubagentsStore.normalizeModel(editing?.model.orEmpty()))
    }
    var allowedTools by rememberSaveable(editing?.scope, editing?.fileName, stateSaver = setSaver) {
        mutableStateOf(editing?.tools?.toSet() ?: setOf("fs", "search"))
    }
    var disallowedTools by rememberSaveable(editing?.scope, editing?.fileName, stateSaver = setSaver) {
        mutableStateOf(editing?.disallowedTools?.toSet().orEmpty())
    }
    var prompt by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.prompt.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val busy = saving || deleting
    var armedDelete by remember(editing?.scope, editing?.fileName) { mutableStateOf(false) }

    val cleanId = id.trim().lowercase()
    val idValid = SubagentsStore.validId(cleanId)
    val hasConflict = cleanId.isNotEmpty() && existingItems.any { item ->
        val isSameEditing = editing != null &&
            item.scope == editing.scope &&
            item.fileName == editing.fileName
        !isSameEditing && item.scope == targetScope && (
            item.id.equals(cleanId, ignoreCase = true) ||
                item.fileName.removeSuffix(".md").equals(cleanId, ignoreCase = true)
            )
    }
    val savedMsg = stringResource(R.string.st_subagents_saved)
    val failedMsg = stringResource(R.string.st_subagents_save_failed)
    val deletedMsg = stringResource(R.string.st_subagents_deleted)
    val deleteFailedMsg = stringResource(R.string.st_subagents_delete_failed)
    val conflictMsg = stringResource(R.string.st_subagents_conflict)
    val badIdMsg = stringResource(R.string.st_subagents_bad_id)
    val toolStateAllowed = stringResource(R.string.st_tool_state_allowed)
    val toolStateDenied = stringResource(R.string.st_tool_state_denied)
    val toolStateDefault = stringResource(R.string.st_tool_state_default)
    val promptLabel = stringResource(R.string.st_subagents_prompt)

    Column(
        modifier = Modifier.fillMaxWidth().imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetTitle(stringResource(if (editing == null) R.string.st_subagents_new else R.string.st_subagents_edit))
        if (editing == null) {
            StChips(
                listOf(stringResource(R.string.st_scope_project), stringResource(R.string.st_scope_global_short)),
                if (targetScope == ConfigScope.PROJECT) 0 else 1,
                { targetScopeName = (if (it == 0) ConfigScope.PROJECT else ConfigScope.GLOBAL).name },
            )
            ObField(stringResource(R.string.st_subagents_id), id, { id = it.lowercase().take(32) }, "code-reviewer", mono = true)
            when {
                cleanId.isNotEmpty() && !idValid -> Text(badIdMsg, style = small(12.sp, 16.sp), color = c.danger)
                hasConflict -> Text(conflictMsg, style = small(12.sp, 16.sp), color = c.danger)
            }
        } else {
            Text(
                text = "${editing.id} · ${if (editing.scope == ConfigScope.PROJECT) ".dsh/agents/${editing.fileName}" else "\$DSH_HOME/agents/${editing.fileName}"}",
                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.5.sp),
                color = c.t3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ObField(stringResource(R.string.st_subagents_name), name, { name = it.take(64) }, stringResource(R.string.st_subagents_name_ph))
        ObField(stringResource(R.string.st_subagents_desc), description, { description = it.take(200) }, stringResource(R.string.st_subagents_desc_ph))

        Text(stringResource(R.string.w6_st_subagents_model), style = small(12.5.sp, 17.sp), color = c.t2)
        val modelChoices = remember(availableModels) {
            availableModels.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(12)
        }
        FlowRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val inheritSelected = SubagentsStore.normalizeModel(selectedModel).isEmpty()
            Box(
                Modifier
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (inheritSelected) c.accentSoft else c.s2)
                    .border(1.dp, if (inheritSelected) c.accent.copy(alpha = 0.4f) else c.line, RoundedCornerShape(12.dp))
                    .selectable(selected = inheritSelected, role = Role.RadioButton) { selectedModel = "" }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.w6_st_subagents_model_default),
                    style = body(12.5.sp, 16.sp, if (inheritSelected) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (inheritSelected) c.accent else c.t2,
                )
            }
            modelChoices.forEach { m ->
                val isSelected = selectedModel.trim() == m
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) c.accentSoft else c.s2)
                        .border(1.dp, if (isSelected) c.accent.copy(alpha = 0.4f) else c.line, RoundedCornerShape(12.dp))
                        .selectable(selected = isSelected, role = Role.RadioButton) { selectedModel = m }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        m,
                        style = TextStyle(
                            fontFamily = DshFonts.mono,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) c.accent else c.t2,
                        ),
                    )
                }
            }
        }
        ObField(
            stringResource(R.string.w6_st_subagents_model_custom),
            selectedModel,
            { selectedModel = it.take(96) },
            "deepseek-reasoner",
            mono = true,
        )

        Text(stringResource(R.string.st_subagents_tools), style = small(12.5.sp, 17.sp), color = c.t2)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SubagentsStore.STANDARD_TOOLS.forEach { tool ->
                val isAllowed = tool in allowedTools
                val isBlocked = tool in disallowedTools
                val bg = when {
                    isBlocked -> c.dangerSoft
                    isAllowed -> c.accentSoft
                    else -> c.s2
                }
                val fg = when {
                    isBlocked -> c.danger
                    isAllowed -> c.accent
                    else -> c.t2
                }
                val prefix = when {
                    isBlocked -> "× "
                    isAllowed -> "✓ "
                    else -> ""
                }
                val toolState = when {
                    isBlocked -> toolStateDenied
                    isAllowed -> toolStateAllowed
                    else -> toolStateDefault
                }
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(bg)
                        .border(1.dp, if (isAllowed || isBlocked) fg.copy(alpha = 0.35f) else c.line, RoundedCornerShape(12.dp))
                        .semantics { stateDescription = toolState }
                        .clickable(role = Role.Button) {
                            when {
                                !isAllowed && !isBlocked -> allowedTools = allowedTools + tool
                                isAllowed -> {
                                    allowedTools = allowedTools - tool
                                    disallowedTools = disallowedTools + tool
                                }
                                else -> disallowedTools = disallowedTools - tool
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(prefix + tool, style = body(13.sp, 16.sp, FontWeight.Medium), color = fg)
                }
            }
        }

        Text(promptLabel, style = small(12.5.sp, 17.sp), color = c.t2)
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp, max = 180.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.s2)
                .border(1.dp, c.line, RoundedCornerShape(14.dp))
                .padding(12.dp),
        ) {
            if (prompt.isEmpty()) {
                Text(stringResource(R.string.st_subagents_prompt_hint), style = body(14.sp, 20.sp), color = c.t3)
            }
            BasicTextField(
                value = prompt,
                onValueChange = { prompt = it },
                textStyle = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, lineHeight = 20.sp, color = c.t1),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp)
                    .verticalScroll(rememberScrollState())
                    .semantics { contentDescription = promptLabel },
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (editing != null) {
                KBtn(
                    stringResource(if (armedDelete) R.string.st_mcp_delete_confirm else R.string.st_mcp_delete),
                    {
                        if (!armedDelete) { armedDelete = true; return@KBtn }
                        deleting = true
                        scope.launch {
                            val ok = try {
                                a.deleteSubagent(editing.id, editing.scope, editing.fileName)
                            } finally {
                                deleting = false
                            }
                            if (ok) { close(); toast.show(deletedMsg) } else toast.show(deleteFailedMsg)
                        }
                    },
                    Modifier.weight(1f),
                    kind = BtnKind.Ghost,
                    ink = c.danger,
                    height = 50.dp,
                    radius = 16.dp,
                    horizontal = 10.dp,
                    enabled = !busy,
                    busy = deleting,
                )
            }
            KBtn(
                stringResource(R.string.st_save),
                {
                    if (hasConflict) {
                        toast.show(conflictMsg)
                        return@KBtn
                    }
                    saving = true
                    scope.launch {
                        val ok = try {
                            val spec = SubagentSpec(
                                id = cleanId,
                                scope = targetScope,
                                name = name.trim().ifBlank { cleanId },
                                description = description.trim(),
                                tools = allowedTools.sorted(),
                                disallowedTools = disallowedTools.sorted(),
                                prompt = prompt.trim(),
                                fileName = editing?.fileName ?: "$cleanId.md",
                                extraFrontmatter = editing?.extraFrontmatter.orEmpty(),
                                model = SubagentsStore.normalizeModel(selectedModel),
                            )
                            a.saveSubagent(spec)
                        } finally {
                            saving = false
                        }
                        if (ok) { close(); toast.show(savedMsg) } else toast.show(failedMsg)
                    }
                },
                Modifier.weight(1.35f),
                kind = BtnKind.Primary,
                height = 50.dp,
                radius = 16.dp,
                enabled = idValid && !hasConflict && !busy,
                busy = saving,
            )
        }
    }
}
