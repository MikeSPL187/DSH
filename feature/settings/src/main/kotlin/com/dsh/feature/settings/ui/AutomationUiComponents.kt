package com.dsh.feature.settings.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.FsSearch
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gic
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.Rad
import com.dsh.core.designsystem.kit.Segm
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.Tone
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.display
import com.dsh.core.designsystem.kit.mono
import com.dsh.core.designsystem.kit.rowClick
import com.dsh.core.designsystem.kit.small
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.feature.settings.R
import com.dsh.feature.settings.logic.AutoFreq
import com.dsh.feature.settings.logic.AutoRun
import com.dsh.feature.settings.logic.Automation
import java.time.Instant
import java.time.ZoneId

@Composable
internal fun runDay(at: Long, now: Long, withTime: Boolean): String {
    val zone = ZoneId.systemDefault()
    val d = Instant.ofEpochMilli(at).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day = when (d.toLocalDate()) {
        today -> stringResource(R.string.au_today_cap)
        today.minusDays(1) -> stringResource(R.string.au_yesterday_cap)
        else -> java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.getDefault()).format(d).trimEnd('.')
    }
    return if (withTime) "$day, %02d:%02d".format(d.hour, d.minute) else day
}

@Composable
internal fun duration(ms: Long?): String = when {
    ms == null -> "—"
    ms < 60_000 -> stringResource(R.string.au_dur_s, (ms / 1000).coerceAtLeast(1))
    else -> if ((ms / 1000) % 60 == 0L) stringResource(R.string.au_dur_m, ms / 60_000) else stringResource(R.string.au_dur_ms, ms / 60_000, (ms / 1000) % 60)
}

@Composable
internal fun HistoryRow(r: AutoRun, now: Long, titlePrefix: String? = null, onClick: () -> Unit) {
    val c = Dsh.colors
    val (ic, tone) = when (r.status) {
        "ok" -> DshGlyphs.Check to Tone.Ok
        "err" -> DshGlyphs.X to Tone.Red
        "skip" -> DshGlyphs.Redo to Tone.Warn
        else -> DshGlyphs.Clock to Tone.Plain
    }
    val heading = if (r.status == "run") stringResource(R.string.au_now) else runDay(r.at, now, true)
    val fullHeading = if (!titlePrefix.isNullOrBlank()) "$titlePrefix · $heading" else heading
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.rowMin)
            .rowClick(onClick = onClick)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Gic(ic, tone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(fullHeading, style = Dsh.type.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(r.result, style = Dsh.type.footnote, color = if (r.status == "err") c.danger else c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(if (r.status == "run") "…" else duration(r.durationMs), style = mono(12.sp), color = c.muted)
    }
}

/** Поле `.au-name` / `.au-prompt` 2.0 (`low`, радиус `13dp`, кобальт при фокусе). */
@Composable
internal fun Input(value: String, onChange: (String) -> Unit, placeholder: String, single: Boolean, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    var focused by remember { mutableStateOf(false) }
    val border by animateColorAsState(if (focused) c.accent else c.line, DshMotion.swapSpec(reduced), label = "in")
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    val style = if (single) display(18.sp, 23.sp) else Dsh.type.body
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.low)
            .border(if (focused) 1.5.dp else 1.dp, border, shape)
            .heightIn(min = if (single) DshSpace.inputHeight else 104.dp)
            .padding(horizontal = 15.dp, vertical = if (single) 0.dp else 12.dp),
        contentAlignment = if (single) Alignment.CenterStart else Alignment.TopStart,
    ) {
        if (value.isEmpty()) Text(placeholder, style = style, color = c.muted)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = single,
            textStyle = style.copy(color = c.ink),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = placeholder },
        )
    }
}

/** Кнопка времени запуска — открывает DS 2.0 лист выбора времени `73-4`. */
@Composable
internal fun TimePillButton(time: String, onClick: () -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Row(
        modifier = Modifier
            .heightIn(min = DshSpace.touch)
            .clip(shape)
            .background(c.low)
            .border(1.dp, c.line, shape)
            .rowClick(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(DshGlyphs.Clock, null, tint = c.accent, modifier = Modifier.size(16.dp))
        Text(time, style = mono(15.sp, FontWeight.SemiBold), color = c.ink)
    }
}

/** Лист выбора времени запуска (`73-4`) в Дизайн-системе 2.0. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AutoTimePickerSheet(
    current: String,
    onPick: (String) -> Unit,
) {
    val c = Dsh.colors
    var hour by remember(current) { mutableIntStateOf(current.take(2).toIntOrNull()?.coerceIn(0, 23) ?: 9) }
    var minute by remember(current) { mutableIntStateOf(current.takeLast(2).toIntOrNull()?.coerceIn(0, 59) ?: 0) }
    val formatted = "%02d:%02d".format(java.util.Locale.ROOT, hour, minute)
    val presets = listOf("08:00", "09:00", "12:00", "18:00", "22:00")
    val minutes = listOf(0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55)

    SheetTitle(stringResource(R.string.au_time_sheet_title))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(formatted, style = Dsh.type.bigNumber, color = c.ink)
    }

    GLabel(stringResource(R.string.au_time_presets), top = 8.dp)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        presets.forEach { preset ->
            val on = preset == formatted
            TimeChip(label = preset, selected = on) {
                hour = preset.take(2).toInt()
                minute = preset.takeLast(2).toInt()
            }
        }
    }

    GLabel(stringResource(R.string.au_hours), top = 12.dp)
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        (0..23).forEach { h ->
            TimeChip(label = "%02d".format(java.util.Locale.ROOT, h), selected = hour == h) { hour = h }
        }
    }

    GLabel(stringResource(R.string.au_minutes), top = 12.dp)
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        minutes.forEach { m ->
            TimeChip(label = "%02d".format(java.util.Locale.ROOT, m), selected = minute == m) { minute = m }
        }
    }

    KBtn(
        text = stringResource(R.string.st_done),
        onClick = { onPick(formatted) },
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        kind = BtnKind.Primary,
    )
}

@Composable
private fun TimeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(DshSpace.chipRadius)
    Box(
        modifier = Modifier
            .heightIn(min = DshSpace.touch)
            .widthIn(min = DshSpace.touch)
            .clip(shape)
            .background(if (selected) c.primaryBtn else c.low)
            .border(1.dp, if (selected) c.primaryBtn else c.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = mono(14.sp, if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = if (selected) Color.White else c.ink,
        )
    }
}

/** Лист выбора расписания (`24-4` «Повторять»). */
@Composable
internal fun AutoScheduleSheet(
    currentFreq: AutoFreq,
    currentDays: List<Int>,
    onPick: (AutoFreq, List<Int>) -> Unit,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val freqs = listOf(AutoFreq.Daily, AutoFreq.Work, AutoFreq.Week, AutoFreq.Hour)
    val labels = stringArrayResource(R.array.au_freqs).toList()
    var selectedFreq by remember(currentFreq) { mutableStateOf(currentFreq) }
    var selectedDay by remember(currentDays) { mutableIntStateOf(currentDays.firstOrNull()?.coerceIn(0, 6) ?: 0) }

    SheetTitle(stringResource(R.string.au_schedule_sheet_title))
    Gl(Modifier.selectableGroup()) {
        freqs.forEachIndexed { idx, freq ->
            row {
                Rad(labels.getOrElse(idx) { freq.name }, null, selectedFreq == freq) {
                    selectedFreq = freq
                }
            }
        }
    }
    if (selectedFreq == AutoFreq.Week) {
        val days = stringArrayResource(R.array.au_days)
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            days.forEachIndexed { i, dayLabel ->
                val on = selectedDay == i
                val bg by animateColorAsState(if (on) c.primaryBtn else c.low, DshMotion.swapSpec(reduced), label = "day")
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = DshSpace.touch)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .background(bg)
                        .selectable(on, role = Role.RadioButton) { selectedDay = i },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(dayLabel, style = small(12.5.sp, 16.sp, FontWeight.Medium), color = if (on) Color.White else c.ink)
                }
            }
        }
    }
    KBtn(
        text = stringResource(R.string.st_done),
        onClick = {
            val nextDays = when (selectedFreq) {
                AutoFreq.Work -> listOf(0, 1, 2, 3, 4)
                AutoFreq.Week -> listOf(selectedDay)
                else -> currentDays
            }
            onPick(selectedFreq, nextDays)
        },
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        kind = BtnKind.Primary,
    )
}

/** Лист выбора проекта с поиском (`63-1`). */
@Composable
internal fun AutoProjectSheet(
    projects: List<AutoProject>,
    selectedPath: String,
    onPick: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(projects, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) projects
        else projects.filter { it.name.lowercase().contains(q) || it.path.lowercase().contains(q) }
    }
    SheetTitle(stringResource(R.string.au_project))
    if (projects.size > 3) {
        FsSearch(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.au_project_search),
            modifier = Modifier.padding(bottom = 10.dp),
        )
    }
    if (filtered.isEmpty()) {
        FsEmpty(stringResource(R.string.au_project_empty))
    } else {
        Gl(Modifier.selectableGroup()) {
            filtered.forEach { pr ->
                row { Rad(pr.name, pr.path, selectedPath == pr.path) { onPick(pr.path) } }
            }
        }
    }
}

/** Лист выбора модели (`63-2`). */
@Composable
internal fun ModelPickSheet(title: String, models: List<String>, current: String, levels: List<String>, level: Int, onPick: (String, Int) -> Unit) {
    var m by remember(current) { mutableStateOf(current) }
    var r by remember(level) { mutableStateOf(level) }
    SheetTitle(title)
    if (models.isEmpty()) FsEmpty(stringResource(R.string.st_models_empty))
    else Gl(Modifier.selectableGroup()) { models.forEach { name -> row { Rad(name, null, name == m) { m = name } } } }
    if (levels.isNotEmpty()) {
        GLabel(stringResource(R.string.st_reasoning))
        Segm(levels, r, { r = it })
    }
    KBtn(stringResource(R.string.st_done), { onPick(m, r) }, Modifier.fillMaxWidth().padding(top = 16.dp), kind = BtnKind.Primary, enabled = m.isNotBlank())
}

/** Лист подробностей или ошибки запуска автоматизации (`25-3`, `25-4`). */
@Composable
internal fun AutoRunDetailSheet(
    automationName: String,
    run: AutoRun,
    now: Long,
    onOpenSession: ((String) -> Unit)?,
    onRetry: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val c = Dsh.colors
    val isError = run.status == "err"
    val (statusLabel, tagBg, tagInk) = when (run.status) {
        "ok" -> Triple(stringResource(R.string.au_run_status_ok), c.greenSoft, c.ok)
        "err" -> Triple(stringResource(R.string.au_run_status_err), c.redSoft, c.danger)
        "skip" -> Triple(stringResource(R.string.au_run_status_skip), c.amberSoft, c.warn)
        else -> Triple(stringResource(R.string.au_run_status_run), c.blueSoft, c.accent)
    }
    SheetTitle(stringResource(if (isError) R.string.au_run_error_title else R.string.au_run_detail_title))
    DshBox {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(automationName, style = Dsh.type.itemTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            DshTag(statusLabel, bg = tagBg, ink = tagInk)
        }
        Text(
            text = "${runDay(run.at, now, true)} · ${duration(run.durationMs)}",
            style = mono(12.5.sp),
            color = c.muted,
        )
    }
    Spacer(Modifier.height(10.dp))
    if (run.result.isNotBlank()) {
        DshNote(
            text = run.result,
            kind = if (isError) DshNoteKind.Danger else DshNoteKind.Neutral,
        )
    }
    val sid = run.sessionId
    if (onRetry != null && isError && sid != null && onOpenSession != null) {
        val retryLabel = stringResource(R.string.au_run_retry)
        val openSessionLabel = stringResource(R.string.au_run_open_session)
        AdaptiveButtonPair(
            firstLabel = retryLabel,
            secondLabel = openSessionLabel,
            modifier = Modifier.padding(top = 16.dp),
            spacing = 10.dp,
            first = { mod -> KBtn(retryLabel, { onRetry(); onClose() }, mod, kind = BtnKind.Primary) },
            second = { mod -> KBtn(openSessionLabel, { onOpenSession(sid); onClose() }, mod, kind = BtnKind.Surface) },
        )
    } else if (onRetry != null && isError) {
        KBtn(stringResource(R.string.au_run_retry), { onRetry(); onClose() }, Modifier.fillMaxWidth().padding(top = 16.dp), kind = BtnKind.Primary)
    } else if (sid != null && onOpenSession != null) {
        KBtn(stringResource(R.string.au_run_open_session), { onOpenSession(sid); onClose() }, Modifier.fillMaxWidth().padding(top = 16.dp), kind = BtnKind.Primary)
    } else if (!isError) {
        KBtn(stringResource(R.string.st_done), onClose, Modifier.fillMaxWidth().padding(top = 16.dp), kind = BtnKind.Primary)
    }
}

// ---------- Шаблоны и подписи ----------

internal data class Tpl(
    val icon: String,
    val tone: String,
    val name: String,
    val sub: String,
    val freq: AutoFreq,
    val time: String,
    val perm: String,
    val notify: String,
    val charge: Boolean,
    val prompt: String,
)

@Composable
internal fun templates(): List<Tpl> {
    val n = stringArrayResource(R.array.au_tpl_names)
    val s = stringArrayResource(R.array.au_tpl_subs)
    val p = stringArrayResource(R.array.au_tpl_prompts)
    return listOf(
        Tpl("msg", "b", n[0], s[0], AutoFreq.Work, "09:00", "read", "always", false, p[0]),
        Tpl("check", "g", n[1], s[1], AutoFreq.Daily, "02:00", "read", "err", true, p[1]),
        Tpl("shield", "o", n[2], s[2], AutoFreq.Week, "10:00", "read", "changes", false, p[2]),
        Tpl("flow", "", n[3], s[3], AutoFreq.Daily, "09:00", "read", "err", false, ""),
    )
}

internal fun fromTemplate(t: Tpl, index: Int, projects: List<AutoProject>, model: Pair<String, Int>) = Automation(
    id = "au" + System.currentTimeMillis(),
    name = if (index == 3) "" else t.name,
    icon = t.icon,
    tone = t.tone,
    freq = t.freq,
    time = t.time,
    days = if (t.freq == AutoFreq.Work) listOf(0, 1, 2, 3, 4) else listOf(0),
    charge = t.charge,
    perm = t.perm,
    notify = t.notify,
    project = projects.firstOrNull()?.path.orEmpty(),
    model = model.first,
    reasoning = model.second,
    prompt = t.prompt,
)

@Composable
internal fun whenText(): (Automation) -> String {
    val hour = stringResource(R.string.au_when_hour)
    val daily = stringResource(R.string.au_when_daily)
    val work = stringResource(R.string.au_when_work)
    val week = stringArrayResource(R.array.au_when_week)
    return { a ->
        when (a.freq) {
            AutoFreq.Hour -> hour
            AutoFreq.Daily -> daily.format(a.time)
            AutoFreq.Work -> work.format(a.time)
            AutoFreq.Week -> week[(a.days.firstOrNull() ?: 0).coerceIn(0, 6)].format(a.time)
        }
    }
}

@Composable
internal fun whenShort(a: Automation): String {
    val days = stringArrayResource(R.array.au_days)
    return when (a.freq) {
        AutoFreq.Hour -> stringResource(R.string.au_when_hour)
        AutoFreq.Daily -> stringResource(R.string.au_short_daily, a.time)
        AutoFreq.Work -> stringResource(R.string.au_short_work, a.time)
        AutoFreq.Week -> days[(a.days.firstOrNull() ?: 0).coerceIn(0, 6)] + " " + a.time
    }
}

@Composable
internal fun conds(a: Automation, short: Boolean): String = listOfNotNull(
    if (a.charge) stringResource(if (short) R.string.au_c_charge_s else R.string.au_c_charge) else null,
    if (a.wifi) stringResource(if (short) R.string.au_c_wifi_s else R.string.au_c_wifi) else null,
).joinToString(", ")

@Composable
internal fun nextLabel(at: Long, now: Long, short: Boolean = false): String {
    val zone = ZoneId.systemDefault()
    val d = Instant.ofEpochMilli(at).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val time = "%02d:%02d".format(d.hour, d.minute)
    val day = when (d.toLocalDate()) {
        today -> stringResource(R.string.au_today)
        today.plusDays(1) -> stringResource(R.string.au_tomorrow)
        else -> stringArrayResource(R.array.au_days)[d.dayOfWeek.value - 1].lowercase()
    }
    return stringResource(if (short) R.string.au_day_time else R.string.au_day_at, day, time)
}

@Composable
internal fun leftLabel(at: Long, now: Long): String {
    val m = ((at - now) / 60_000).coerceAtLeast(1)
    return if (m >= 60) stringResource(R.string.au_in_hm, m / 60, m % 60) else stringResource(R.string.au_in_m, m)
}

/** Круглый значок автоматизации `.circ` 2.0 (без зашитых 1.0 hex). */
@Composable
internal fun AutoIc(icon: String, tone: String, off: Boolean = false) {
    val c = Dsh.colors
    val (bg, fg) = when {
        off -> c.low to c.muted
        tone == "g" -> c.greenSoft to c.ok
        tone == "o" -> c.amberSoft to c.warn
        else -> c.blueSoft to c.accent
    }
    DshCircleBadge(
        size = 38.dp,
        bg = bg,
        ink = fg,
        modifier = Modifier.graphicsLayer { alpha = if (off) 0.65f else 1f },
    ) {
        Icon(DshGlyphs.get(icon), null, modifier = Modifier.size(18.dp))
    }
}
