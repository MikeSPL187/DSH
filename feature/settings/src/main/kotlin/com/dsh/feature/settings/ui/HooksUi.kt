package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
    val fingerprint: String = "",
    val occurrence: Int = 0,
    val scopeRevision: String = "",
) {
    fun toRule(): HookRule = HookRule(event, scope, matcher, command, timeoutSeconds)
}

@Immutable
data class HooksUi(
    val projectName: String = "",
    val rules: List<HookRow> = emptyList(),
    val projectTrust: ProjectHooksTrustUi? = null,
    val restartNeeded: Boolean = false,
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
    a: SettingsActions = NoActions,
    toast: ToastState? = null,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var restarting by remember { mutableStateOf(false) }
    val restartedMsg = stringResource(R.string.st_mcp_restarted)
    val restartFailedMsg = stringResource(R.string.st_mcp_restart_failed)
    val projectRules = ui.rules.filter { it.scope == ConfigScope.PROJECT }
    val globalRules = ui.rules.filter { it.scope == ConfigScope.GLOBAL }
    FsView {
        if (ui.restartNeeded || restarting) {
            Row(
                Modifier
                    .padding(bottom = 8.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.warnSoft)
                    .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.st_mcp_restart_note),
                    style = body(14.sp, 19.6.sp),
                    color = c.warn,
                    modifier = Modifier.weight(1f),
                )
                KBtn(
                    stringResource(if (restarting) R.string.st_mcp_restarting else R.string.st_mcp_restart),
                    {
                        restarting = true
                        scope.launch {
                            val ok = a.restartHost()
                            restarting = false
                            toast?.show(if (ok) restartedMsg else restartFailedMsg)
                        }
                    },
                    kind = BtnKind.Primary,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 14.sp,
                    horizontal = 14.dp,
                    enabled = !restarting,
                    busy = restarting,
                )
            }
        }
        ui.projectTrust?.takeIf { it.commandCount > 0 || it.trusted }?.let { proj ->
            val trustedToast = stringResource(R.string.w6_st_hooks_trusted_toast)
            val revokedToast = stringResource(R.string.w6_st_hooks_revoked_toast)
            val failedSave = stringResource(R.string.st_hooks_save_failed)
            var projBusy by remember(proj.sha256, proj.trusted) { mutableStateOf(false) }
            GLabel(stringResource(R.string.w6_st_hooks_project_title), top = 4.dp)
            Column(
                Modifier
                    .padding(bottom = 8.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.s1)
                    .border(1.dp, c.line, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(DshGlyphs.Shield, null, tint = if (proj.trusted) c.ok else c.warn, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(
                            if (proj.trusted) R.string.w6_st_hooks_project_trusted else R.string.w6_st_hooks_project_untrusted,
                            proj.commandCount,
                        ),
                        style = body(14.sp, 18.sp, FontWeight.SemiBold),
                        color = if (proj.trusted) c.ok else c.warn,
                    )
                }
                Text(
                    text = "SHA-256: ${proj.sha256.take(16)}…",
                    style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 16.sp),
                    color = c.t3,
                )
                proj.previewCommands.forEach { preview ->
                    Text(
                        text = "• $preview",
                        style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 16.5.sp),
                        color = c.t2,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!proj.trusted) {
                        KBtn(
                            stringResource(R.string.w6_st_hooks_trust_btn),
                            {
                                projBusy = true
                                scope.launch {
                                    val ok = try {
                                        a.hooksTrustProject(proj.sha256)
                                    } finally {
                                        projBusy = false
                                    }
                                    toast?.show(if (ok) trustedToast else failedSave)
                                }
                            },
                            Modifier.weight(1f),
                            kind = BtnKind.Primary,
                            height = 42.dp,
                            radius = 12.dp,
                            enabled = !projBusy,
                            busy = projBusy,
                        )
                    } else {
                        KBtn(
                            stringResource(R.string.w6_st_hooks_revoke_btn),
                            {
                                projBusy = true
                                scope.launch {
                                    val ok = try {
                                        a.hooksRevokeProject()
                                    } finally {
                                        projBusy = false
                                    }
                                    toast?.show(if (ok) revokedToast else failedSave)
                                }
                            },
                            Modifier.weight(1f),
                            kind = BtnKind.Ghost,
                            ink = c.danger,
                            height = 42.dp,
                            radius = 12.dp,
                            enabled = !projBusy,
                            busy = projBusy,
                        )
                    }
                }
            }
        }
        GLabel(
            if (ui.projectName.isBlank()) stringResource(R.string.st_scope_project)
            else stringResource(R.string.st_scope_project_named, ui.projectName),
            top = 4.dp,
        )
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
    var targetScopeName by rememberSaveable(editing?.scope, editing?.index, editing?.fingerprint) {
        mutableStateOf((editing?.scope ?: ConfigScope.PROJECT).name)
    }
    val targetScope = runCatching { ConfigScope.valueOf(targetScopeName) }.getOrDefault(ConfigScope.PROJECT)
    var eventName by rememberSaveable(editing?.scope, editing?.index, editing?.fingerprint) {
        mutableStateOf((editing?.event ?: HookEventName.PRE_TOOL_USE).name)
    }
    val event = runCatching { HookEventName.valueOf(eventName) }.getOrDefault(HookEventName.PRE_TOOL_USE)
    var matcher by rememberSaveable(editing?.scope, editing?.index, editing?.fingerprint) { mutableStateOf(editing?.matcher.orEmpty()) }
    var command by rememberSaveable(editing?.scope, editing?.index, editing?.fingerprint) { mutableStateOf(editing?.command.orEmpty()) }
    var timeoutText by rememberSaveable(editing?.scope, editing?.index, editing?.fingerprint) {
        mutableStateOf(editing?.timeoutSeconds?.toString().orEmpty())
    }
    var saving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val busy = saving || deleting
    var armedDelete by remember(editing?.scope, editing?.index, editing?.fingerprint) { mutableStateOf(false) }

    val savedMsg = stringResource(R.string.st_hooks_saved)
    val failedMsg = stringResource(R.string.st_hooks_save_failed)
    val deletedMsg = stringResource(R.string.st_hooks_deleted)
    val deleteFailedMsg = stringResource(R.string.st_hooks_delete_failed)

    Column(
        modifier = Modifier.fillMaxWidth().imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetTitle(stringResource(if (editing == null) R.string.st_hooks_new else R.string.st_hooks_edit))
        if (editing == null) {
            StChips(
                listOf(stringResource(R.string.st_scope_project), stringResource(R.string.st_scope_global_short)),
                if (targetScope == ConfigScope.PROJECT) 0 else 1,
                { targetScopeName = (if (it == 0) ConfigScope.PROJECT else ConfigScope.GLOBAL).name },
            )
        }
        Text(stringResource(R.string.st_hooks_event), style = small(12.5.sp, 17.sp), color = c.t2)
        FlowRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HookEventName.entries.forEach { ev ->
                val selected = ev == event
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) c.accentSoft else c.s2)
                        .border(1.dp, if (selected) c.accent.copy(alpha = 0.4f) else c.line, RoundedCornerShape(12.dp))
                        .selectable(selected = selected, role = Role.RadioButton) { eventName = ev.name }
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
                        deleting = true
                        scope.launch {
                            val ok = try {
                                a.deleteHook(
                                    index = editing.index,
                                    scope = editing.scope,
                                    expectedFingerprint = editing.fingerprint.ifBlank { null },
                                    expectedOccurrence = editing.occurrence,
                                    expectedRevision = editing.scopeRevision.ifBlank { null },
                                )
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
                    saving = true
                    scope.launch {
                        val ok = try {
                            val rule = HookRule(
                                event = event,
                                scope = targetScope,
                                matcher = matcher.trim(),
                                command = command.trim(),
                                timeoutSeconds = timeoutText.toIntOrNull()?.takeIf { it > 0 },
                            )
                            a.saveHook(
                                editIndex = editing?.index,
                                rule = rule,
                                expectedFingerprint = editing?.fingerprint?.ifBlank { null },
                                expectedOccurrence = editing?.occurrence ?: 0,
                                expectedRevision = editing?.scopeRevision?.ifBlank { null },
                            )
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
                enabled = command.isNotBlank() && !busy,
                busy = saving,
            )
        }
    }
}
