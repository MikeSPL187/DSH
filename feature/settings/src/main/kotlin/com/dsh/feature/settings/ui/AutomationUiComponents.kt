package com.dsh.feature.settings.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.*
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
internal fun HistoryRow(r: AutoRun, now: Long, onClick: () -> Unit) {
    val c = Dsh.colors
    val (ic, tone) = when (r.status) { "ok" -> DshGlyphs.Check to Tone.Ok; "err" -> DshGlyphs.X to Tone.Red; "skip" -> DshGlyphs.Redo to Tone.Warn; else -> DshGlyphs.Clock to Tone.Plain }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).rowClick(enabled = r.sessionId != null, onClick = onClick).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Gic(ic, tone)
        Column(Modifier.weight(1f)) {
            Text(if (r.status == "run") stringResource(R.string.au_now) else runDay(r.at, now, true), style = body(14.5.sp, 19.sp), color = c.t1)
            Text(r.result, style = small(), color = if (r.status == "err") c.danger else c.t3, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(if (r.status == "run") "…" else duration(r.durationMs), style = small(12.5.sp, 16.sp), color = c.t3)
    }
}

/** Поле `.au-name` / `.au-prompt`: рамка 1,5, при фокусе — акцент и мягкое кольцо. */
@Composable
internal fun Input(value: String, onChange: (String) -> Unit, placeholder: String, single: Boolean, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    val border by animateColorAsState(if (focused) c.accent else c.line, tween(150), label = "in")
    val shape = RoundedCornerShape(16.dp)
    val style = if (single) display(19.sp, 24.sp) else body(15.sp, 22.5.sp)
    Box(
        modifier.fillMaxWidth()
            .then(if (focused) Modifier.border(4.dp, c.accentSoft, RoundedCornerShape(19.dp)).padding(0.dp) else Modifier)
            .clip(shape).background(c.s1).border(1.5.dp, border, shape)
            .heightIn(min = if (single) 52.dp else 104.dp)
            .padding(horizontal = 14.dp, vertical = if (single) 0.dp else 12.dp),
        contentAlignment = if (single) Alignment.CenterStart else Alignment.TopStart,
    ) {
        if (value.isEmpty()) Text(placeholder, style = style, color = c.t3)
        BasicTextField(
            value, onChange, singleLine = single, textStyle = style.copy(color = c.t1), cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = placeholder },
        )
    }
}

/** Время `.au-tp`: часы и минуты (шаг 15) — нажатие открывает список. */
@Composable
internal fun TimePill(time: String, onChange: (String) -> Unit) {
    val c = Dsh.colors
    val h = time.take(2).toIntOrNull() ?: 9
    val m = time.takeLast(2).toIntOrNull() ?: 0
    Row(Modifier.height(44.dp).clip(RoundedCornerShape(12.dp)).background(c.s2).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        TimePart("%02d".format(java.util.Locale.ROOT, h), (0..23).map { "%02d".format(java.util.Locale.ROOT, it) }, stringResource(R.string.au_hours)) { onChange("$it:%02d".format(java.util.Locale.ROOT, m)) }
        Text(":", style = body(17.sp, 22.sp, FontWeight.SemiBold), color = c.t3)
        TimePart("%02d".format(java.util.Locale.ROOT, m), listOf("00", "15", "30", "45"), stringResource(R.string.au_minutes)) { onChange("%02d:$it".format(java.util.Locale.ROOT, h)) }
    }
}

@Composable
private fun TimePart(value: String, options: List<String>, description: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.height(40.dp).widthIn(min = 40.dp).clip(RoundedCornerShape(9.dp)).rowClick { open = true }.semantics { contentDescription = "$description $value" }.padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) { Text(value, style = body(17.sp, 22.sp, FontWeight.SemiBold), color = Dsh.colors.t1) }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 280.dp).background(Dsh.colors.s1)) {
            options.forEach { o ->
                DropdownMenuItem(
                    text = { Text(o, style = body(16.sp, 20.sp, if (o == value) FontWeight.SemiBold else FontWeight.Normal), color = if (o == value) Dsh.colors.accent else Dsh.colors.t1) },
                    onClick = { open = false; onPick(o) },
                )
            }
        }
    }
}

/** Лист выбора модели (как «Модель по умолчанию» в «Настройках»). */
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
    KBtn(stringResource(R.string.st_done), { onPick(m, r) }, Modifier.fillMaxWidth().padding(top = 16.dp), kind = BtnKind.Primary, height = 50.dp, radius = 16.dp, enabled = m.isNotBlank())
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
    id = "au" + System.currentTimeMillis(), name = if (index == 3) "" else t.name, icon = t.icon, tone = t.tone, freq = t.freq, time = t.time,
    days = if (t.freq == AutoFreq.Work) listOf(0, 1, 2, 3, 4) else listOf(0), charge = t.charge, perm = t.perm, notify = t.notify,
    project = projects.firstOrNull()?.path.orEmpty(), model = model.first, reasoning = model.second, prompt = t.prompt,
)

/** «Каждый день в 03:00», «По будням в 08:45», «По понедельникам в 09:00», «Каждый час». */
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

/** «завтра в 03:00», «пн в 08:45», «сегодня в 15:00». */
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

@Composable
internal fun AutoIc(icon: String, tone: String, off: Boolean = false) {
    val c = Dsh.colors
    val blue = Color(0xFF2F7DE1)
    val (bg, fg) = when (tone) {
        "g" -> c.okSoft.compositeOver(c.s1) to c.ok
        "o" -> c.warnSoft.compositeOver(c.s1) to c.warn
        "b" -> mix(blue, 0.14f, c.s1) to mix(blue, 0.65f, c.t1)
        else -> c.accentSoft.compositeOver(c.s1) to c.accent
    }
    val gray = { x: Color -> val l = 0.2126f * x.red + 0.7152f * x.green + 0.0722f * x.blue; Color(l, l, l, x.alpha) }
    Box(
        Modifier.size(40.dp).graphicsLayer { alpha = if (off) 0.55f else 1f }.clip(RoundedCornerShape(12.dp)).background(if (off) gray(bg) else bg),
        contentAlignment = Alignment.Center,
    ) { Icon(DshGlyphs.get(icon), null, tint = if (off) gray(fg) else fg, modifier = Modifier.size(18.dp)) }
}
