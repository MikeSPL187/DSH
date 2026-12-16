package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsSec
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gic
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.Gr
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.Rad
import com.dsh.core.designsystem.kit.RadNever
import com.dsh.core.designsystem.kit.Segm
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.rememberArm
import com.dsh.core.designsystem.kit.rowClick
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import com.dsh.feature.settings.logic.AutoFreq
import com.dsh.feature.settings.logic.AutoRun
import com.dsh.feature.settings.logic.Automation

/**
 * Страница создания и редактирования автоматизации (`24-2`, `24-3`):
 * расписание (`24-4`), время (`73-4`), условия, права, уведомления,
 * проект (`63-1`), модель (`63-2`) и журнал запусков (`25-3`/`25-4`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AutoEdit(
    x: Automation,
    isNew: Boolean,
    projects: List<AutoProject>,
    now: Long,
    a: AutomationActions,
    toast: ToastState,
    onTextChange: ((Automation) -> Automation) -> Unit,
    onImmediateChange: ((Automation) -> Automation) -> Unit,
    onSheet: (String) -> Unit,
    onOpenRun: (AutoRun) -> Unit,
    onDuplicate: (Automation) -> Unit,
    onDeleted: () -> Unit,
    onBeforeRun: () -> Unit = {},
    onBeforeDelete: () -> Unit = {},
) {
    val c = Dsh.colors
    val arm = rememberArm()
    val whenFmt = whenText()
    val running = x.history.firstOrNull()?.status == "run"
    val doneMsg = stringResource(R.string.au_deleted, x.name)
    val copySuffix = stringResource(R.string.au_copy_suffix)
    val freqs = listOf(AutoFreq.Daily, AutoFreq.Work, AutoFreq.Week, AutoFreq.Hour)
    val freqLabels = stringArrayResource(R.array.au_freqs).toList()
    val currentFreqLabel = freqLabels.getOrElse(freqs.indexOf(x.freq).coerceAtLeast(0)) { "" }

    FsView {
        var nameDraft by remember(x.id) { mutableStateOf(x.name) }
        LaunchedEffect(x.name) {
            if (x.name != nameDraft.trim() && x.name.isNotBlank()) nameDraft = x.name
        }
        val shownName = if (isNew) x.name else nameDraft
        if ((isNew && (x.name.isBlank() || x.prompt.isBlank())) || (!isNew && nameDraft.isBlank())) {
            Text(stringResource(R.string.au_required_fields), style = small(), color = c.soft, modifier = Modifier.padding(bottom = 12.dp))
        }
        Input(
            value = shownName,
            onChange = { raw ->
                val clipped = raw.take(40)
                if (isNew) {
                    onTextChange { it.copy(name = clipped) }
                } else {
                    nameDraft = clipped
                    val trimmed = clipped.trim()
                    if (trimmed.isNotEmpty()) onTextChange { it.copy(name = trimmed) }
                }
            },
            placeholder = stringResource(R.string.au_name_ph),
            single = true,
        )

        GLabel(stringResource(R.string.au_what))
        Input(
            value = x.prompt,
            onChange = { nextPrompt -> onTextChange { it.copy(prompt = nextPrompt) } },
            placeholder = stringResource(R.string.au_prompt_ph),
            single = false,
        )
        val hints = stringArrayResource(R.array.au_hints)
        val adds = stringArrayResource(R.array.au_hint_adds)
        FlowRow(
            modifier = Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            hints.forEachIndexed { i, h ->
                Box(
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .background(c.low)
                        .rowClick { onTextChange { cur -> cur.copy(prompt = (cur.prompt.trimEnd() + adds[i]).trim()) } }
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(h, style = body(13.sp, 17.sp), color = c.soft)
                }
            }
        }

        GLabel(stringResource(R.string.au_when))
        Gl {
            row {
                Gr(
                    title = stringResource(R.string.au_schedule_sheet_title),
                    leading = { Gic(DshGlyphs.Repeat) },
                    value = currentFreqLabel,
                    chevron = true,
                    onClick = { onSheet("schedule") },
                )
            }
            if (x.freq != AutoFreq.Hour) {
                row {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = DshSpace.rowMin).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Gic(DshGlyphs.Clock)
                        Text(stringResource(R.string.au_time), style = Dsh.type.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
                        TimePillButton(x.time) { onSheet("time") }
                    }
                }
            }
        }
        if (!isNew) a.scheduleStatus(x.id).takeIf { it.isNotBlank() }?.let {
            Text(it, style = small(13.sp, 18.sp), color = c.soft, modifier = Modifier.padding(top = 6.dp))
        }
        val cs = conds(x, short = false)
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = c.ink, fontWeight = FontWeight.Medium)) { append(whenFmt(x)) }
                if (cs.isNotEmpty()) append(", $cs")
            },
            style = small(13.sp, 18.sp),
            color = c.soft,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 8.dp),
        )

        Gl(Modifier.padding(top = 12.dp)) {
            row {
                Gr(
                    title = stringResource(R.string.au_charge),
                    sub = stringResource(R.string.au_charge_sub),
                    leading = { Gic(DshGlyphs.Bolt) },
                    onClick = { onImmediateChange { cur -> cur.copy(charge = !cur.charge) } },
                ) {
                    DshSwitch(
                        checked = x.charge,
                        onCheckedChange = { on -> onImmediateChange { cur -> cur.copy(charge = on) } },
                        contentDescription = stringResource(R.string.au_charge),
                    )
                }
            }
            row {
                Gr(
                    title = stringResource(R.string.au_wifi),
                    sub = stringResource(R.string.au_wifi_sub),
                    leading = { Gic(DshGlyphs.Globe) },
                    onClick = { onImmediateChange { cur -> cur.copy(wifi = !cur.wifi) } },
                ) {
                    DshSwitch(
                        checked = x.wifi,
                        onCheckedChange = { on -> onImmediateChange { cur -> cur.copy(wifi = on) } },
                        contentDescription = stringResource(R.string.au_wifi),
                    )
                }
            }
        }

        GLabel(stringResource(R.string.au_may))
        Gl(Modifier.selectableGroup()) {
            row { Rad(stringResource(R.string.au_p_read), stringResource(R.string.au_p_read_sub), x.perm == "read") { onImmediateChange { cur -> cur.copy(perm = "read") } } }
            row { Rad(stringResource(R.string.au_p_edit), stringResource(R.string.au_p_edit_sub), x.perm == "edit") { onImmediateChange { cur -> cur.copy(perm = "edit") } } }
            row { RadNever(stringResource(R.string.au_p_never), stringResource(R.string.au_p_never_sub)) }
        }

        GLabel(stringResource(R.string.au_notify))
        val notes = listOf("always", "err", "changes")
        Segm(stringArrayResource(R.array.au_notify).toList(), notes.indexOf(x.notify), { i -> onImmediateChange { cur -> cur.copy(notify = notes[i]) } })

        GLabel(stringResource(R.string.au_where))
        Gl {
            row {
                Gr(
                    title = stringResource(R.string.au_project),
                    leading = { Gic(DshGlyphs.Folder) },
                    value = projects.firstOrNull { it.path == x.project }?.name ?: x.project.substringAfterLast('/').ifBlank { "—" },
                    chevron = true,
                    onClick = { onSheet("project") },
                )
            }
            row {
                Gr(
                    title = stringResource(R.string.au_model),
                    leading = { Gic(DshGlyphs.Cpu) },
                    value = x.model.ifBlank { stringResource(R.string.au_model_unset) },
                    chevron = true,
                    onClick = { onSheet("model") },
                )
            }
        }

        if (!isNew) {
            KBtn(
                text = stringResource(if (running) R.string.au_running else R.string.au_run_now),
                onClick = { onBeforeRun(); a.runNow(x.id) },
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
                kind = BtnKind.Primary,
                icon = DshGlyphs.Play,
                busy = running,
            )
            FsSec(stringResource(R.string.au_history), count = x.history.size.toString())
            if (x.history.isEmpty()) {
                Gl { row { Gr(stringResource(R.string.au_history_empty), sub = stringResource(R.string.au_history_empty_sub)) } }
            } else {
                Gl {
                    x.history.forEach { r ->
                        row { HistoryRow(r, now) { onOpenRun(r) } }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                KBtn(
                    text = stringResource(R.string.au_duplicate),
                    onClick = {
                        onDuplicate(
                            x.copy(
                                id = "au" + System.currentTimeMillis(),
                                name = (x.name + copySuffix).take(40),
                                history = emptyList(),
                                createdAt = System.currentTimeMillis(),
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                    kind = BtnKind.Surface,
                    icon = DshGlyphs.Copy,
                    fontSize = 14.sp,
                    horizontal = 6.dp,
                )
                KBtn(
                    text = stringResource(if (arm.armed) R.string.au_delete_arm else R.string.au_delete),
                    onClick = { arm.tap { onBeforeDelete(); a.delete(x.id); toast.show(doneMsg); onDeleted() } },
                    modifier = Modifier.weight(1f),
                    kind = BtnKind.Surface,
                    icon = DshGlyphs.Trash,
                    fontSize = 14.sp,
                    ink = c.danger,
                    horizontal = 6.dp,
                )
            }
        }
    }
}
