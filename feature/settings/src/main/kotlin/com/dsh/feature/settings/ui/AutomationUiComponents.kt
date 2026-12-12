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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.SolidColor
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
import com.dsh.feature.settings.logic.AutoRun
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
        TimePart("%02d".format(h), (0..23).map { "%02d".format(it) }, stringResource(R.string.au_hours)) { onChange("$it:%02d".format(m)) }
        Text(":", style = body(17.sp, 22.sp, FontWeight.SemiBold), color = c.t3)
        TimePart("%02d".format(m), listOf("00", "15", "30", "45"), stringResource(R.string.au_minutes)) { onChange("%02d:$it".format(h)) }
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
