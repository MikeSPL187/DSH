package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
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
import com.dsh.core.designsystem.kit.StToggle
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import com.dsh.feature.settings.logic.ConfigScope
import com.dsh.feature.settings.logic.SkillSpec
import com.dsh.feature.settings.logic.SkillsStore
import kotlinx.coroutines.launch

@Immutable
data class SkillRow(
    val id: String,
    val scope: ConfigScope,
    val name: String,
    val description: String = "",
    val whenToUse: String = "",
    val modelInvocable: Boolean = true,
    val body: String = "",
    val fileName: String = id,
    val extraFrontmatter: List<String> = emptyList(),
)

@Immutable
data class SkillsUi(
    val projectName: String = "",
    val items: List<SkillRow> = emptyList(),
)

@Composable
internal fun skillsCount(ui: SkillsUi): String =
    if (ui.items.isEmpty()) stringResource(R.string.st_skills_none)
    else pluralStringResource(R.plurals.st_skills_count, ui.items.size, ui.items.size)

@Composable
internal fun SkillsPage(
    ui: SkillsUi,
    onEdit: (SkillRow) -> Unit,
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
            FsEmpty(stringResource(R.string.st_skills_empty_project))
        } else {
            Gl {
                projectItems.forEach { item ->
                    row {
                        StRow(
                            title = item.name,
                            icon = DshGlyphs.Book,
                            tile = Si.c3,
                            sub = item.description.ifBlank { ".dsh/skills/${item.id}/SKILL.md" },
                            value = "/${item.id}",
                            chevron = true,
                            onClick = { onEdit(item) },
                        )
                    }
                }
            }
        }
        GLabel(stringResource(R.string.st_scope_global))
        if (globalItems.isEmpty()) {
            FsEmpty(stringResource(R.string.st_skills_empty_global))
        } else {
            Gl {
                globalItems.forEach { item ->
                    row {
                        StRow(
                            title = item.name,
                            icon = DshGlyphs.Book,
                            tile = Si.c6,
                            sub = item.description.ifBlank { "\$DSH_HOME/skills/${item.id}/SKILL.md" },
                            value = "/${item.id}",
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
                    stringResource(R.string.st_skills_add),
                    icon = DshGlyphs.Plus,
                    tile = Si.c1,
                    chevron = true,
                    onClick = onAdd,
                )
            }
        }
        SubNote(stringResource(R.string.st_skills_note))
    }
}

@Composable
internal fun ColumnScope.SkillEditorSheet(
    editing: SkillRow?,
    a: SettingsActions,
    toast: ToastState,
    existingItems: List<SkillRow> = emptyList(),
    close: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var id by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.id.orEmpty()) }
    var targetScopeName by rememberSaveable(editing?.scope, editing?.fileName) {
        mutableStateOf((editing?.scope ?: ConfigScope.PROJECT).name)
    }
    val targetScope = runCatching { ConfigScope.valueOf(targetScopeName) }.getOrDefault(ConfigScope.PROJECT)
    var name by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.name.orEmpty()) }
    var description by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.description.orEmpty()) }
    var whenToUse by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.whenToUse.orEmpty()) }
    var modelInvocable by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.modelInvocable ?: true) }
    var bodyText by rememberSaveable(editing?.scope, editing?.fileName) { mutableStateOf(editing?.body.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val busy = saving || deleting
    var armedDelete by remember(editing?.scope, editing?.fileName) { mutableStateOf(false) }

    val cleanId = id.trim().lowercase()
    val idValid = SkillsStore.validId(cleanId)
    val hasConflict = cleanId.isNotEmpty() && existingItems.any { item ->
        val isSameEditing = editing != null &&
            item.scope == editing.scope &&
            item.fileName == editing.fileName
        !isSameEditing && item.scope == targetScope && (
            item.id.equals(cleanId, ignoreCase = true) ||
                item.fileName.equals(cleanId, ignoreCase = true)
            )
    }
    val savedMsg = stringResource(R.string.st_skills_saved)
    val failedMsg = stringResource(R.string.st_skills_save_failed)
    val deletedMsg = stringResource(R.string.st_skills_deleted)
    val deleteFailedMsg = stringResource(R.string.st_skills_delete_failed)
    val conflictMsg = stringResource(R.string.st_skills_conflict)
    val badIdMsg = stringResource(R.string.st_skills_bad_id)
    val bodyLabel = stringResource(R.string.st_skills_body)

    Column(
        modifier = Modifier.fillMaxWidth().imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetTitle(stringResource(if (editing == null) R.string.st_skills_new else R.string.st_skills_edit))
        if (editing == null) {
            StChips(
                listOf(stringResource(R.string.st_scope_project), stringResource(R.string.st_scope_global_short)),
                if (targetScope == ConfigScope.PROJECT) 0 else 1,
                { targetScopeName = (if (it == 0) ConfigScope.PROJECT else ConfigScope.GLOBAL).name },
            )
            ObField(stringResource(R.string.st_skills_id), id, { id = it.lowercase().take(48) }, "release-check", mono = true)
            when {
                cleanId.isNotEmpty() && !idValid -> Text(badIdMsg, style = small(12.sp, 16.sp), color = c.danger)
                hasConflict -> Text(conflictMsg, style = small(12.sp, 16.sp), color = c.danger)
            }
        } else {
            Text(
                text = "/${editing.id} · ${editing.fileName}/SKILL.md",
                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.5.sp),
                color = c.t3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ObField(stringResource(R.string.st_skills_name), name, { name = it.take(64) }, stringResource(R.string.st_skills_name_ph))
        ObField(stringResource(R.string.st_skills_desc), description, { description = it.take(200) }, stringResource(R.string.st_skills_desc_ph))
        ObField(stringResource(R.string.st_skills_when), whenToUse, { whenToUse = it.take(200) }, stringResource(R.string.st_skills_when_ph))
        Gl {
            row {
                StToggle(
                    stringResource(R.string.st_skills_model_invocable),
                    modelInvocable,
                    { modelInvocable = it },
                    DshGlyphs.Spark,
                    Si.c2,
                )
            }
        }
        Text(bodyLabel, style = small(12.5.sp, 17.sp), color = c.t2)
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp, max = 180.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.s2)
                .border(1.dp, c.line, RoundedCornerShape(14.dp))
                .padding(12.dp),
        ) {
            if (bodyText.isEmpty()) {
                Text(stringResource(R.string.st_skills_body_hint), style = body(14.sp, 20.sp), color = c.t3)
            }
            BasicTextField(
                value = bodyText,
                onValueChange = { bodyText = it },
                textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, lineHeight = 19.sp, color = c.t1),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp)
                    .verticalScroll(rememberScrollState())
                    .semantics { contentDescription = bodyLabel },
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
                                a.deleteSkill(editing.id, editing.scope, editing.fileName)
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
                            val spec = SkillSpec(
                                id = cleanId,
                                scope = targetScope,
                                name = name.trim().ifBlank { cleanId },
                                description = description.trim(),
                                whenToUse = whenToUse.trim(),
                                modelInvocable = modelInvocable,
                                body = bodyText.trim(),
                                fileName = editing?.fileName ?: cleanId,
                                extraFrontmatter = editing?.extraFrontmatter.orEmpty(),
                            )
                            a.saveSkill(spec)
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
