package com.dsh.feature.files

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshColors
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.core.designsystem.highlightCode
import com.dsh.core.designsystem.pressScale
import java.io.File

internal val Mono = TextStyle(fontFamily = DshFonts.mono)

internal val ViewPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp)

@Composable
internal fun objects(n: Int) = pluralStringResource(R.plurals.fs_objects, n, n)

/** «3,2 КБ · вчера» без I/O в композиции. */
@Composable
internal fun formatFileMeta(sizeBytes: Long, lastModifiedMs: Long): String {
    val context = LocalContext.current
    val size = android.text.format.Formatter.formatShortFileSize(context, sizeBytes)
    return "$size · ${relativeTime(lastModifiedMs)}"
}

/** «3,2 КБ · вчера». */
@Composable
internal fun fileMeta(f: File): String = formatFileMeta(f.length(), f.lastModified())

/** «только что», «5 мин назад», «сегодня, 09:30», «вчера», «3 дня назад», «неделю назад»… */
@Composable
internal fun relativeTime(ms: Long): String {
    if (ms <= 0) return ""
    val now = System.currentTimeMillis()
    val diff = (now - ms).coerceAtLeast(0)
    val min = diff / 60_000
    val cal = java.util.Calendar.getInstance()
    val today = cal.apply {
        timeInMillis = now
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
    val days = ((today - ms) / 86_400_000 + 1).toInt()
    return when {
        min < 1 -> stringResource(R.string.fs_now)
        min < 60 -> pluralStringResource(R.plurals.fs_min_ago, min.toInt(), min.toInt())
        ms >= today -> stringResource(R.string.fs_today, java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms)))
        days <= 1 -> stringResource(R.string.fs_yesterday)
        days < 7 -> pluralStringResource(R.plurals.fs_days_ago, days, days)
        days < 14 -> stringResource(R.string.fs_week)
        days < 30 -> pluralStringResource(R.plurals.fs_weeks_ago, days / 7, days / 7)
        days < 60 -> stringResource(R.string.fs_month)
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(ms))
    }
}

/** `.iconbtn` 44 dp; невидимая кнопка держит место, как `visibility: hidden`. */
@Composable
internal fun IconBtn(icon: ImageVector, label: String, visible: Boolean = true, size: Dp = 44.dp, tint: Color = Dsh.colors.t1, onClick: () -> Unit) {
    if (!visible) {
        Box(Modifier.size(size).dshHideBehindOverlay(true))
        return
    }
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(size)
            .pressScale(interaction, 0.9f)
            .clip(CircleShape)
            .clickable(interaction, ripple(), enabled = true, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(if (size < 44.dp) 18.dp else 22.dp))
    }
}

/** `.segm.fs-tabs`: «Файлы» и «Изменения» со счётчиком, бегунок едет пружиной. */
@Composable
internal fun Tabs(tab: Int, count: Int, onTab: (Int) -> Unit) {
    val c = Dsh.colors
    BoxWithConstraints(
        Modifier.padding(top = 2.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.s2).padding(3.dp),
    ) {
        val w = maxWidth / 2
        val x by animateDpAsState(if (tab == 0) 0.dp else w, DshMotion.snappy(), label = "fs-thumb")
        Box(
            Modifier.offset(x = x).size(width = w, height = 40.dp)
                .shadow(2.dp, RoundedCornerShape(11.dp), ambientColor = Color.Black.copy(alpha = 0.12f), spotColor = Color.Black.copy(alpha = 0.12f))
                .clip(RoundedCornerShape(11.dp)).background(c.s1),
        )
        Row(Modifier.fillMaxWidth()) {
            listOf(stringResource(R.string.fs_tab_files), stringResource(R.string.fs_tab_changes)).forEachIndexed { i, label ->
                val on = i == tab
                Row(
                    Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .selectable(selected = on, role = Role.Tab) { if (!on) onTab(i) }
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        label,
                        style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal),
                        color = if (on) c.t1 else c.t2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (i == 1 && count > 0) {
                        Box(
                            Modifier.padding(start = 6.dp).heightIn(min = 20.dp).widthIn(min = 20.dp).clip(RoundedCornerShape(10.dp)).background(c.accent).padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("$count", style = TextStyle(fontFamily = DshFonts.body, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold), color = c.onAccent, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** `.fs-search`: поле 44 dp с кнопкой закрытия; очищает `\n`/`\r` на вводе. */
@Composable
internal fun SearchField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val c = Dsh.colors
    val focus = remember { FocusRequester() }
    val placeholder = stringResource(R.string.fs_search_ph)
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        Modifier.padding(top = 2.dp).fillMaxWidth().height(44.dp).clip(RoundedCornerShape(14.dp)).background(c.s2).padding(start = 12.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(DshGlyphs.Search, null, tint = c.t3, modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f)) {
            val style = TextStyle(fontFamily = DshFonts.body, fontSize = 15.sp, color = c.t1)
            if (query.isEmpty()) Text(placeholder, style = style.copy(color = c.t3), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = query,
                onValueChange = { onQuery(it.replace("\r", "").replace("\n", "")) },
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = placeholder },
            )
        }
        IconBtn(DshGlyphs.X, stringResource(R.string.fs_search_close), size = 40.dp, tint = c.t3, onClick = onClose)
    }
}

/** `.ft`: плитка типа файла 34 dp. */
@Composable
internal fun FileTile(name: String, dir: Boolean, size: Dp = 34.dp) {
    val c = Dsh.colors
    val ext = if (name.lastIndexOf('.') > 0) name.substringAfterLast('.').lowercase() else ""
    val (bg, ink) = when {
        dir -> c.accentSoft to c.accent
        ext == "kt" || ext == "kts" -> lerp(c.s1, Color(0xFF7F52FF), 0.16f) to lerp(c.t1, Color(0xFF7F52FF), 0.65f)
        ext == "toml" || ext == "xml" -> c.warnSoft to c.warn
        ext == "md" -> lerp(c.s1, Color(0xFF2F7DE1), 0.14f) to lerp(c.t1, Color(0xFF2F7DE1), 0.65f)
        ext == "sh" -> c.okSoft to c.ok
        else -> c.s2 to c.t2
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(bg), contentAlignment = Alignment.Center) {
        if (dir) {
            Icon(DshGlyphs.Folder, null, tint = ink, modifier = Modifier.size(18.dp))
        } else {
            val label = when (ext) {
                "properties" -> "PROP"
                "" -> "TXT"
                else -> ext.uppercase().take(4)
            }
            Text(label, style = Mono.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.02).em), color = ink, maxLines = 1)
        }
    }
}

/** `.gl`: группа строк на s1. */
@Composable
internal fun Group(content: @Composable ColumnScope.() -> Unit) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(18.dp)), content = content)
}

/** `.fr`: строка файла или папки. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun FileRow(
    name: String,
    meta: String,
    dir: Boolean,
    first: Boolean,
    change: GitChange?,
    onClick: () -> Unit,
    onMore: (() -> Unit)?,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    Column {
        if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 58.dp)
                .combinedClickable(role = Role.Button, onLongClick = onMore, onClick = onClick)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileTile(name, dir)
            Column(Modifier.weight(1f)) {
                Text(name, style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 19.5.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (meta.isNotEmpty()) Text(meta, style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp, lineHeight = 16.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (change != null && !dir && trailing == null) {
                val added = change.kind == ChangeKind.ADDED
                Text(
                    stringResource(if (added) R.string.fs_badge_new else R.string.fs_badge_mod),
                    style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp),
                    color = if (added) c.ok else c.warn,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (added) c.okSoft else c.warnSoft).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            trailing?.invoke()
            when {
                onMore == null -> Icon(DshGlyphs.Right, null, tint = c.t3, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                else -> IconBtn(DshGlyphs.More, stringResource(R.string.fs_more), size = 40.dp, tint = c.t3, onClick = onMore)
            }
        }
    }
}

/** `.fs-sec`: подпись раздела с числом справа. */
@Composable
internal fun Section(label: String, trailing: String? = null) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 16.dp, bottom = 8.dp)) {
        Text(label.uppercase(), style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.sp, letterSpacing = 0.06.em), color = c.t3, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.sp), color = c.t3)
    }
}

/** `.fs-empty`: пустое состояние по центру. */
@Composable
internal fun Empty(text: String, hint: String? = null, icon: ImageVector? = null, iconTint: Color = Dsh.colors.ok) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (icon != null) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.padding(bottom = 10.dp).size(32.dp))
        }
        Text(text, style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.5.sp, lineHeight = 20.sp), color = c.t3, textAlign = TextAlign.Center)
        if (hint != null) Text(hint, style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.sp, lineHeight = 17.sp), color = c.t3, textAlign = TextAlign.Center)
    }
}

/** «+n −m» цветами: нулевая сторона не пишется, ноль и ноль — пусто. */
internal fun diffStat(added: Int, deleted: Int, ok: Color, danger: Color, gap: String = " "): AnnotatedString =
    buildAnnotatedString {
        if (added > 0) withStyle(SpanStyle(color = ok)) { append("+$added") }
        if (added > 0 && deleted > 0) append(gap)
        if (deleted > 0) withStyle(SpanStyle(color = danger)) { append("−$deleted") }
    }

/** Подсветка — общая с чатом ([com.dsh.core.designsystem.highlightCode]). */
internal fun highlight(lines: List<String>, ext: String, c: DshColors): AnnotatedString =
    highlightCode(lines, ext, c)
