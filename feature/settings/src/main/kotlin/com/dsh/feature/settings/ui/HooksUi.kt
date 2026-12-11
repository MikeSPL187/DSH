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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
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
import com.dsh.feature.settings.logic.HookEventName
import com.dsh.feature.settings.logic.HookRule
import kotlinx.coroutines.launch

@Immutable
data class HookRow(
    val index: Int,
    val event: HookEventName,
    val scope: ConfigScope,
    val matcher: String,
    val command: String,
    val timeoutSeconds: Int? = null,
) {
    fun toRule(): HookRule = HookRule(event, scope, matcher, command, timeoutSeconds)
}

@Immutable
data class HooksUi(
    val projectName: String = "",
    val rules: List<HookRow> = emptyList(),
)

@Composable
internal fun hooksCount(ui: HooksUi): String =
    if (ui.rules.isEmpty()) stringResource(R.string.st_hooks_none)
    else pluralStringResource(R.plurals.st_hooks_count, ui.rules.size, ui.rules.size)

@Composable
internal fun HooksPage(
    ui: HooksUi,
    onEdit: (HookRow) -> Unit,
    onAdd: () -> Unit,
) {
    val projectRules = ui.rules.filter { it.scope == ConfigScope.PROJECT }
    val globalRules = ui.rules.filter { it.scope == ConfigScope.GLOBAL }
    FsView {
        GLabel(stringResource(R.string.st_scope_project_named, ui.projectName.ifBlank { "project" }), top = 4.dp)
        if (projectRules.isEmpty()) {
            FsEmpty(stringResource(R.string.st_hooks_empty_project))
        } else {
            Gl {
                projectRules.forEach { rule ->
                    row {
                        StRow(
                            title = rule.event.wireName + if (rule.matcher.isNotBlank()) " · ${rule.matcher}" else "",
                            icon = DshGlyphs.Bolt,
                            tile = Si.c4,
                            sub = rule.command,
                            chevron = true,
                            onClick = { onEdit(rule) },
                        )
                    }
                }
            }
        }
        GLabel(stringResource(R.string.st_scope_global))
        if (globalRules.isEmpty()) {
            FsEmpty(stringResource(R.string.st_hooks_empty_global))
        } else {
            Gl {
                globalRules.forEach { rule ->
                    row {
                        StRow(
                            title = rule.event.wireName + if (rule.matcher.isNotBlank()) " · ${rule.matcher}" else "",
                            icon = DshGlyphs.Flow,
                            tile = Si.c7,
                            sub = rule.command,
                            chevron = true,
                            onClick = { onEdit(rule) },
                        )
                    }
                }
            }
        }
        Gl(Modifier.padding(top = 12.dp)) {
            row {
                StRow(
                    stringResource(R.string.st_hooks_add),
                    icon = DshGlyphs.Plus,
                    tile = Si.c1,
                    chevron = true,
                    onClick = onAdd,
                )
            }
        }
        SubNote(stringResource(R.string.st_hooks_note))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.HookEditorSheet(
    editing: HookRow?,
    a: SettingsActions,
    toast: ToastState,
    close: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var targetScope by remember(editing) { mutableStateOf(editing?.scope ?: ConfigScope.PROJECT) }
    var event by remember(editing) { mutableStateOf(editing?.event ?: HookEventName.PRE_TOOL_USE) }
    var matcher by remember(editing) { mutableStateOf(editing?.matcher.orEmpty()) }
    var command by remember(editing) { mutableStateOf(editing?.command.orEmpty()) }
    var timeoutText by remember(editing) { mutableStateOf(editing?.timeoutSeconds?.toString().orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var armedDelete by remember(editing) { mutableStateOf(false) }

    val savedMsg = stringResource(R.string.st_hooks_saved)
    val failedMsg = stringResource(R.string.st_hooks_save_failed)
    val deletedMsg = stringResource(R.string.st_hooks_deleted)

    Column(
        modifier = Modifier.fillMaxWidth().imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetTitle(stringResource(if (editing == null) R.string.st_hooks_new else R.string.st_hooks_edit))
        if (editing == null) {
            StChips(
                listOf(stringResource(R.string.st_scope_project), stringResource(R.string.st_scope_global)),
                if (targetScope == ConfigScope.PROJECT) 0 else 1,
                { targetScope = if (it == 0) ConfigScope.PROJECT else ConfigScope.GLOBAL },
            )
        }
        Text(stringResource(R.string.st_hooks_event), style = small(12.5.sp, 17.sp), color = c.t2)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            HookEventName.entries.forEach { ev ->
                val selected = ev == event
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) c.accentSoft else c.s2)
                        .border(1.dp, if (selected) c.accent.copy(alpha = 0.4f) else c.line, RoundedCornerShape(12.dp))
                        .clickable(role = Role.RadioButton) { event = ev }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(ev.wireName, style = body(12.5.sp, 16.sp, if (selected) FontWeight.SemiBold else FontWeight.Normal), color = if (selected) c.accent else c.t2)
                }
            }
        }
        ObField(stringResource(R.string.st_hooks_matcher), matcher, { matcher = it.take(120) }, "bash|write_file", mono = true)
        ObField(stringResource(R.string.st_hooks_cmd), command, { command = it }, "python3 .dsh/check.py", mono = true)
        ObField(stringResource(R.string.st_hooks_timeout), timeoutText, { timeoutText = it.filter(Char::isDigit).take(4) }, "30", keyboard = KeyboardType.Number)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (editing != null) {
                KBtn(
                    stringResource(if (armedDelete) R.string.st_mcp_delete_confirm else R.string.st_mcp_delete),
                    {
                        if (!armedDelete) { armedDelete = true; return@KBtn }
                        busy = true
                        scope.launch {
                            val ok = a.deleteHook(editing.index, editing.scope)
                            busy = false
                            if (ok) { close(); toast.show(deletedMsg) } else toast.show(failedMsg)
                        }
                    },
                    Modifier.weight(1f),
                    kind = BtnKind.Ghost,
                    ink = c.danger,
                    height = 50.dp,
                    radius = 16.dp,
                    enabled = !busy,
                    busy = busy,
                )
            }
            KBtn(
                stringResource(R.string.st_save),
                {
                    busy = true
                    scope.launch {
                        val rule = HookRule(
                            event = event,
                            scope = targetScope,
                            matcher = matcher.trim(),
                            command = command.trim(),
                            timeoutSeconds = timeoutText.toIntOrNull()?.takeIf { it > 0 },
                        )
                        val ok = a.saveHook(editing?.index, rule)
                        busy = false
                        if (ok) { close(); toast.show(savedMsg) } else toast.show(failedMsg)
                    }
                },
                Modifier.weight(1.35f),
                kind = BtnKind.Primary,
                height = 50.dp,
                radius = 16.dp,
                enabled = command.isNotBlank() && !busy,
                busy = busy,
            )
        }
    }
}
