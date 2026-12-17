package com.dsh.feature.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced

// Листы чата DS 2.0: модель и рассуждение (`07-2`), режим разрешений (`09-1`), пресет агента, «+» (`07-1`).

/** Строка выбора `.model`: радио 20dp, название `rowTitle`, описание `footnote`; выбранная — на `blueSoft`. */
@Composable
internal fun ModelRadio(title: String, sub: String?, selected: Boolean, tag: String? = null, onClick: () -> Unit) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val bg by animateColorAsState(if (selected) c.blueSoft else Color.Transparent, DshMotion.swapSpec(reduced), label = "model")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(DshSpace.buttonRadius)).background(bg)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier.padding(top = 2.dp).size(20.dp).clip(CircleShape).border(1.75.dp, if (selected) c.accent else c.muted, CircleShape),
            contentAlignment = Alignment.Center,
        ) { if (selected) Box(Modifier.size(10.dp).clip(CircleShape).background(c.accent)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = title,
                    style = Dsh.type.rowTitle,
                    color = c.ink,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (tag != null) {
                    DshTag(text = tag, bg = c.blueSoft, ink = c.accent)
                }
            }
            if (!sub.isNullOrBlank()) Text(sub, style = Dsh.type.footnote, color = c.soft)
        }
    }
}

/**
 * Лист «Модель»: модели из каталога Host (по провайдерам), уровни рассуждения модели
 * переключателем `.segm` с полосками и описание выбранного уровня.
 */
@Composable
fun ColumnScope.ModelSheetBody(
    groups: List<com.dsh.core.model.ModelProviderGroup>,
    flatModels: List<String>,
    selectedModel: String,
    reasoningOptions: List<ReasoningOption>,
    selectedReasoningId: String,
    onModel: (provider: String, modelId: String, name: String) -> Unit,
    onReasoning: (ReasoningOption) -> Unit,
    defaultModelId: String? = null,
    selectedModelId: String = "",
    selectedProviderId: String = "",
    onOpenSettings: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val hasIdMatch = remember(groups, selectedModelId, selectedProviderId) {
        selectedModelId.isNotBlank() && groups.any { grp ->
            grp.models.any {
                if (selectedProviderId.isNotBlank()) grp.id == selectedProviderId && it.id == selectedModelId
                else it.id == selectedModelId || "${grp.id}/${it.id}" == selectedModelId
            }
        }
    }
    DshSheetTitle(stringResource(R.string.model_menu_model))
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (groups.isEmpty() && flatModels.isEmpty()) {
            Text(stringResource(R.string.model_none_available), style = Dsh.type.callout, color = c.muted, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
            if (onOpenSettings != null) {
                Spacer(Modifier.height(6.dp))
                DshButton(
                    text = stringResource(R.string.cmd_model),
                    onClick = onOpenSettings,
                    kind = DshButtonKind.Primary,
                    icon = DshGlyphs.Key,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (groups.isEmpty()) flatModels.forEach { name ->
            val selected = (selectedModelId.isNotBlank() && name == selectedModelId) || name == selectedModel
            ModelRadio(name, null, selected) { onModel("", name, name) }
        } else groups.forEach { g ->
            if (groups.size > 1) DshSectionLabel(
                text = g.name,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
            )
            g.models.forEach { m ->
                val selected = if (hasIdMatch) {
                    if (selectedProviderId.isNotBlank()) g.id == selectedProviderId && m.id == selectedModelId
                    else m.id == selectedModelId || "${g.id}/${m.id}" == selectedModelId
                } else {
                    m.name == selectedModel
                }
                ModelRadio(
                    m.name, m.description, selected,
                    tag = if (m.id == defaultModelId) stringResource(R.string.ck_model_default) else null,
                ) { onModel(g.id, m.id, m.name) }
            }
        }
    }
    if (reasoningOptions.isNotEmpty()) {
        Spacer(Modifier.height(18.dp))
        DshSheetTitle(stringResource(R.string.ck_reasoning), onClose = null)
        val sel = reasoningOptions.indexOfFirst { it.id == selectedReasoningId }.coerceAtLeast(0)
        if (reasoningOptions.size <= 3) EffortSegm(reasoningOptions, sel, onReasoning)
        else Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            reasoningOptions.forEachIndexed { i, o -> ModelRadio(o.label, o.description, i == sel) { onReasoning(o) } }
        }
        val cur = reasoningOptions[sel]
        if (reasoningOptions.size <= 3) DshBox(
            modifier = Modifier.padding(top = 10.dp),
            padding = 14.dp,
        ) {
            Text(cur.label, style = Dsh.type.rowTitle, color = c.ink)
            if (!cur.description.isNullOrBlank()) Text(cur.description, style = Dsh.type.footnote, color = c.soft)
        }
    }
}

/** `.segm` DS 2.0: три равные кнопки 40 dp, «бегунок» `bg` на подложке `low`, полоски уровня `.bars`. */
@Composable
private fun EffortSegm(options: List<ReasoningOption>, selected: Int, onSelect: (ReasoningOption) -> Unit) {
    if (options.isEmpty()) return
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val count = options.size.coerceAtLeast(1)
    val clampedSelected = selected.coerceIn(0, count - 1)
    BoxWithConstraints(
        Modifier.padding(top = 6.dp, bottom = 4.dp).fillMaxWidth().clip(RoundedCornerShape(DshSpace.inputRadius)).background(c.low).padding(3.dp).selectableGroup(),
    ) {
        val w = maxWidth / count
        val x by animateDpAsState(w * clampedSelected, DshMotion.swapSpec(reduced), label = "thumb")
        Box(
            Modifier.offset(x = x).width(w).height(40.dp)
                .shadow(2.dp, RoundedCornerShape(10.dp), ambientColor = c.shade, spotColor = c.shade)
                .clip(RoundedCornerShape(10.dp)).background(c.bg),
        )
        Row {
            options.forEachIndexed { i, o ->
                val on = i == clampedSelected
                Row(
                    Modifier.width(w).height(40.dp).clip(RoundedCornerShape(10.dp))
                        .selectable(on, role = Role.RadioButton) { onSelect(o) }
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Bars(level = if (count == 3) i + 1 else ((i + 1) * 3 / count).coerceIn(1, 3), color = if (on) c.accent else c.soft)
                    Text(o.label, style = Dsh.type.callout.copy(fontWeight = if (on) FontWeight.Medium else FontWeight.Normal), color = if (on) c.ink else c.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** `.bars`: три столбика 5 / 8,5 / 12, горят первые [level]. */
@Composable
private fun Bars(level: Int, color: Color) {
    Row(Modifier.height(12.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        listOf(5f, 8.5f, 12f).forEachIndexed { i, h ->
            Box(Modifier.width(3.dp).height(h.dp).clip(RoundedCornerShape(1.5.dp)).background(color.copy(alpha = if (i < level) 1f else 0.25f)))
        }
    }
}

/** Лист «Режим работы»: что агенту можно без вопроса. */
@Composable
fun ColumnScope.PermissionSheetBody(current: PermissionPreset, onSelect: (PermissionPreset) -> Unit) {
    DshSheetTitle(stringResource(R.string.ck_permission_title))
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PermissionPreset.entries.forEach { p ->
            ModelRadio(
                stringResource(p.titleResId), stringResource(p.descResId), p == current,
                tag = p.badgeResId?.let { stringResource(it) },
            ) { onSelect(p) }
        }
    }
}

/** Лист «Пресет агента»: встроенные режимы и динамические субагенты из `.dsh/agents/<id>.md`. */
@Composable
fun ColumnScope.PresetSheetBody(
    currentId: String,
    customPresets: List<com.dsh.core.model.AgentPresetGroupInfo> = emptyList(),
    onSelect: (String) -> Unit,
) {
    DshSheetTitle(stringResource(R.string.ck_preset_title))
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val brokenIds = customPresets.filter { it.broken != null }.map { it.id }.toSet()
        val builtins = listOf(
            Triple("standard", R.string.preset_standard_title, R.string.preset_standard_desc),
            Triple("cordis", R.string.preset_creative_title, R.string.preset_creative_desc),
            Triple("ptc", R.string.preset_ptc_title, R.string.preset_ptc_desc),
            Triple("minimal", R.string.preset_minimal_title, R.string.preset_minimal_desc),
        )
        builtins.filter { (id, _, _) -> id !in brokenIds }.forEach { (id, t, d) ->
            ModelRadio(stringResource(t), stringResource(d), id == currentId) { onSelect(id) }
        }
        val builtinIds = setOf("standard", "cordis", "ptc", "minimal")
        customPresets.filter { it.id !in builtinIds && it.broken == null }.forEach { preset ->
            ModelRadio(
                title = preset.name.ifBlank { preset.id },
                sub = preset.description,
                selected = preset.id == currentId,
                tag = preset.id,
            ) { onSelect(preset.id) }
        }
    }
}

/** Вывод последней команды терминала с ошибкой — можно приложить к сообщению. */
data class ChatTerminalContext(val command: String, val code: Int?, val output: String)

/** Строка листа «+»: команда или навык. */
data class PlusCommand(val icon: androidx.compose.ui.graphics.vector.ImageVector, val title: String, val sub: String?, val onClick: () -> Unit)

/**
 * Лист «+» `#sheet-plus`: камера и фото, источники (файл, проект, вставить, ссылка),
 * вывод терминала, режимы и команды агента.
 */
@Composable
fun ColumnScope.PlusSheetBody(
    onCamera: (() -> Unit)?,
    onPhotos: () -> Unit,
    onFile: () -> Unit,
    onProject: () -> Unit,
    onPaste: () -> Unit,
    onLink: () -> Unit,
    terminal: ChatTerminalContext?,
    onTerminal: () -> Unit,
    onReference: () -> Unit,
    planMode: Boolean,
    onPlan: () -> Unit,
    onGoal: () -> Unit,
    onCompact: () -> Unit,
    commands: List<PlusCommand>,
    isCodingMode: Boolean = true,
) {
    val c = Dsh.colors
    // `.recent` / `.pick2`: камера и системный выбор фото — две широкие плитки на всю строку (без доступа к галерее).
    Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onCamera != null) PhotoTile(com.dsh.core.designsystem.DshGlyphs.Camera, stringResource(R.string.ck_camera), onCamera, Modifier.weight(1f))
        PhotoTile(com.dsh.core.designsystem.DshGlyphs.Image, stringResource(R.string.ck_photos), onPhotos, Modifier.weight(1f))
    }
    if (isCodingMode) {
        com.dsh.core.designsystem.DshSourceTiles(
            listOf(
                com.dsh.core.designsystem.DshGlyphs.File to stringResource(R.string.ck_src_file),
                com.dsh.core.designsystem.DshGlyphs.Folder to stringResource(R.string.ck_src_project),
                com.dsh.core.designsystem.DshGlyphs.Copy to stringResource(R.string.ck_src_paste),
                com.dsh.core.designsystem.DshGlyphs.Link to stringResource(R.string.ck_src_link),
            ),
            onClick = { i -> when (i) { 0 -> onFile(); 1 -> onProject(); 2 -> onPaste(); else -> onLink() } },
        )
        // `.ctx` / `.crow2`: «Файл или сессия» — начать ссылку «@» в поле ввода.
        Row(
            Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(DshSpace.buttonRadius)).background(c.low)
                .clickable(role = Role.Button, onClick = onReference).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            androidx.compose.material3.Icon(DshGlyphs.At, null, tint = c.soft, modifier = Modifier.size(19.dp))
            Text(stringResource(R.string.plus_reference), style = Dsh.type.rowTitle, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (terminal != null) {
            Row(
                Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(DshSpace.buttonRadius)).background(c.low)
                    .clickable(role = Role.Button, onClick = onTerminal).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                androidx.compose.material3.Icon(DshGlyphs.Term, null, tint = c.soft, modifier = Modifier.size(19.dp))
                Text(stringResource(R.string.ck_terminal_output), style = Dsh.type.rowTitle, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (terminal.code != null && terminal.code != 0) {
                    DshTag(text = stringResource(R.string.ck_code_n, terminal.code), bg = c.amberSoft, ink = c.warn)
                }
            }
        }
        // `.modes`
        Row(Modifier.padding(top = 10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ModeChip(DshGlyphs.Tasks, stringResource(R.string.ck_mode_plan), planMode, Modifier.weight(1f), onPlan)
            ModeChip(DshGlyphs.Flow, stringResource(R.string.ck_mode_goal), false, Modifier.weight(1f), onGoal)
            ModeChip(DshGlyphs.Box, stringResource(R.string.ck_mode_compact), false, Modifier.weight(1f), onCompact)
        }
        Text(
            stringResource(if (planMode) R.string.ck_plan_hint else R.string.ck_plus_hint),
            style = Dsh.type.footnote, color = c.muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 10.dp, bottom = 2.dp),
        )
    } else {
        com.dsh.core.designsystem.DshSourceTiles(
            listOf(
                DshGlyphs.File to stringResource(R.string.ck_src_file),
                DshGlyphs.Copy to stringResource(R.string.ck_src_paste),
                DshGlyphs.Link to stringResource(R.string.ck_src_link),
            ),
            onClick = { i -> when (i) { 0 -> onFile(); 1 -> onPaste(); else -> onLink() } },
        )
    }
    if (commands.isNotEmpty()) {
        DshSectionLabel(
            text = stringResource(R.string.ck_commands),
            modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
        )
        com.dsh.core.designsystem.DshSheetList {
            commands.forEachIndexed { i, cmd ->
                com.dsh.core.designsystem.DshSheetItem(cmd.icon, cmd.title, cmd.onClick, first = i == 0, sub = cmd.sub)
            }
        }
    }
}

/** Плитка `.ph` DS 2.0: камера или фото (`low`, радиус `15dp`). */
@Composable
private fun PhotoTile(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val ia = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(
        modifier.height(60.dp).pressScale(ia, 0.97f).clip(RoundedCornerShape(DshSpace.buttonRadius)).background(c.low)
            .border(1.dp, c.line, RoundedCornerShape(DshSpace.buttonRadius))
            .clickable(ia, androidx.compose.material3.ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        androidx.compose.material3.Icon(icon, null, tint = c.ink, modifier = Modifier.size(21.dp))
        Text(label, style = Dsh.type.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Режим `.mchip` DS 2.0: 40 dp, обводка `line`; включённый — на `blueSoft`. */
@Composable
private fun ModeChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val ia = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val bg by animateColorAsState(if (on) c.blueSoft else Color.Transparent, DshMotion.swapSpec(reduced), label = "mc")
    Row(
        modifier.height(40.dp).pressScale(ia, 0.96f).clip(RoundedCornerShape(DshSpace.inputRadius)).background(bg)
            .border(1.dp, if (on) Color.Transparent else c.line, RoundedCornerShape(DshSpace.inputRadius))
            .clickable(ia, androidx.compose.material3.ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Icon(icon, null, tint = if (on) c.accent else c.soft, modifier = Modifier.size(18.dp))
        Text(label, style = Dsh.type.callout.copy(fontWeight = if (on) FontWeight.Medium else FontWeight.Normal), color = if (on) c.accent else c.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Лист подтверждения опасного режима (полный доступ, автопроверка): что это значит,
 * галочка «понимаю риск» и «Включить», доступная только после неё.
 */
@Composable
fun ColumnScope.RiskSheetBody(preset: PermissionPreset, onCancel: () -> Unit, onConfirm: () -> Unit) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    var ack by androidx.compose.runtime.remember(preset) { androidx.compose.runtime.mutableStateOf(false) }
    DshCircleBadge(size = 46.dp, bg = c.redSoft, ink = c.danger, modifier = Modifier.padding(bottom = 12.dp)) {
        androidx.compose.material3.Icon(DshGlyphs.Alert, null, modifier = Modifier.size(22.dp))
    }
    DshSheetTitle(stringResource(preset.confirmTitleResId ?: preset.titleResId))
    DshNote(
        text = stringResource(preset.confirmDescResId ?: preset.descResId),
        kind = DshNoteKind.Danger,
        modifier = Modifier.padding(bottom = 14.dp),
    )
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(DshSpace.buttonRadius)).background(c.low)
            .selectable(ack, role = Role.Checkbox) { ack = !ack }.padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val bg by animateColorAsState(if (ack) c.accent else Color.Transparent, DshMotion.swapSpec(reduced), label = "cb")
        Box(Modifier.size(24.dp).clip(RoundedCornerShape(8.dp)).background(bg).border(1.75.dp, if (ack) c.accent else c.muted, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            if (ack) androidx.compose.material3.Icon(DshGlyphs.Check, null, tint = Color.White, modifier = Modifier.size(15.dp))
        }
        Text(stringResource(preset.confirmAckResId ?: preset.titleResId), style = Dsh.type.callout, color = c.ink, modifier = Modifier.weight(1f))
    }
    val cancelLabel = stringResource(R.string.action_cancel)
    val confirmLabel = stringResource(preset.confirmEnableResId ?: preset.titleResId)
    com.dsh.core.designsystem.DshAdaptiveButtonPair(
        firstLabel = cancelLabel,
        secondLabel = confirmLabel,
        modifier = Modifier.padding(top = 14.dp),
        firstWeight = 1f,
        secondWeight = 1.35f,
        first = { mod -> DshButton(cancelLabel, onClick = onCancel, kind = DshButtonKind.Ghost, modifier = mod) },
        second = { mod -> DshButton(confirmLabel, onClick = onConfirm, kind = DshButtonKind.Danger, enabled = ack, modifier = mod) },
    )
}

/** Строка множественного выбора: чекбокс 20 dp + `toggleable(Role.Checkbox)`. */
@Composable
private fun ModelCheckbox(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val bg by animateColorAsState(if (checked) c.blueSoft else Color.Transparent, DshMotion.swapSpec(reduced), label = "chk")
    val boxBg by animateColorAsState(if (checked) c.accent else Color.Transparent, DshMotion.swapSpec(reduced), label = "chkBox")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(DshSpace.buttonRadius)).background(bg)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(20.dp).clip(RoundedCornerShape(6.dp)).background(boxBg)
                .border(1.75.dp, if (checked) c.accent else c.muted, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) androidx.compose.material3.Icon(DshGlyphs.Check, null, tint = Color.White, modifier = Modifier.size(13.dp))
        }
        Text(title, style = Dsh.type.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
    }
}

private val SelectionMapSaver: Saver<SnapshotStateMap<String, Set<String>>, HashMap<String, ArrayList<String>>> = Saver(
    save = { map ->
        HashMap<String, ArrayList<String>>(map.size).apply {
            map.forEach { (k, v) -> put(k, ArrayList(v)) }
        }
    },
    restore = { saved ->
        mutableStateMapOf<String, Set<String>>().apply {
            saved.forEach { (k, v) -> put(k, v.toSet()) }
        }
    },
)

private val CustomMapSaver: Saver<SnapshotStateMap<String, String>, HashMap<String, String>> = Saver(
    save = { map -> HashMap(map) },
    restore = { saved -> mutableStateMapOf<String, String>().apply { putAll(saved) } },
)

/** Вопрос агента (user-questions/request): текст, пояснение, варианты; без вариантов — свой ответ. */
data class AgentQuestion(val id: String, val text: String, val detail: String?, val options: List<String>, val multi: Boolean)

/**
 * Лист «Вопрос агента» поверх всего приложения: метка, вопросы с вариантами
 * (один или несколько), поле для своего ответа; «Ответить» — когда на всё есть ответ.
 *
 * @param onSubmit выбранные варианты и свой ответ по id вопроса.
 */
@Composable
fun AgentQuestionSheet(
    questions: List<AgentQuestion>,
    onSubmit: (selected: Map<String, Set<String>>, custom: Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    val questionsKey = remember(questions) { questions.joinToString("|") { "${it.id}:${it.text}" } }
    val selection = rememberSaveable(questionsKey, saver = SelectionMapSaver) { mutableStateMapOf<String, Set<String>>() }
    val custom = rememberSaveable(questionsKey, saver = CustomMapSaver) { mutableStateMapOf<String, String>() }
    val ready = questions.isNotEmpty() && questions.all { !selection[it.id].isNullOrEmpty() || !custom[it.id].isNullOrBlank() }
    com.dsh.core.designsystem.DshHeadlessModal(onDismiss = onDismiss) {
        Box(Modifier.padding(bottom = 10.dp)) { Tier(stringResource(R.string.ck_agent_question), DshGlyphs.Msg) }
        questions.forEach { q ->
            Text(q.text, style = Dsh.type.title, color = c.ink, modifier = Modifier.padding(bottom = 4.dp))
            q.detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = Dsh.type.callout, color = c.soft, modifier = Modifier.padding(bottom = 6.dp)) }
            val sel = selection[q.id].orEmpty()
            Column(
                modifier = if (q.multi) Modifier else Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                q.options.forEach { label ->
                    if (q.multi) {
                        ModelCheckbox(label, label in sel) { checked ->
                            selection[q.id] = if (checked) sel + label else sel - label
                        }
                    } else {
                        ModelRadio(label, null, label in sel) {
                            selection[q.id] = setOf(label)
                        }
                    }
                }
            }
            val draft = custom[q.id].orEmpty()
            val placeholderText = stringResource(if (q.options.isEmpty()) R.string.ck_your_answer else R.string.ck_or_your_answer)
            DshTextInput(
                value = draft,
                onValueChange = { custom[q.id] = it },
                placeholder = placeholderText,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DshButton(stringResource(R.string.action_cancel), onClick = onDismiss, kind = DshButtonKind.Ghost, modifier = Modifier.weight(1f))
            DshButton(
                text = stringResource(R.string.ck_answer),
                onClick = { onSubmit(selection.toMap(), custom.toMap()) },
                kind = DshButtonKind.Primary,
                enabled = ready,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
