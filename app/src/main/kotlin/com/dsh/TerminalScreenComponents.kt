package com.dsh

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.Spinner
import com.dsh.core.designsystem.pressScale
import com.dsh.terminal.BlockState
import com.dsh.terminal.TermBlock
import com.dsh.terminal.TermModel
import com.dsh.terminal.Tone
import kotlinx.coroutines.delay
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

/** Справа в шапке блока: ✓ время · ✗ код · крутилка и секунды. */
@Composable
internal fun BlockMeta(b: TermBlock) {
    val c = Dsh.colors
    val style = body(11.sp, 14.sp)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        when (b.state) {
            BlockState.Live -> {
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(b.id) { while (true) { delay(1000); now = System.currentTimeMillis() } }
                Spinner(c.termPrompt, 10.dp, 1.75.dp)
                Text(stringResource(R.string.tm_sec, ((now - b.startedAt) / 1000).coerceAtLeast(0).toString()), style = style, color = c.termPrompt)
            }
            BlockState.Ok -> {
                Icon(DshGlyphs.Check, null, tint = c.termOk, modifier = Modifier.size(13.dp))
                Text(duration(b.durationMs), style = style, color = c.termDim)
            }
            BlockState.Err -> {
                Icon(DshGlyphs.X, null, tint = c.termErr, modifier = Modifier.size(13.dp))
                Text(if (b.code == 130) stringResource(R.string.tm_interrupted) else stringResource(R.string.tm_code, b.code ?: 1), style = style, color = c.termDim)
            }
            BlockState.Plain -> Unit
        }
    }
}

@Composable
private fun duration(ms: Long): String {
    val s = ms / 1000.0
    if (s >= 60) return stringResource(R.string.tm_min_sec, (ms / 60000).toInt(), ((ms / 1000) % 60).toInt())
    val f = DecimalFormat(if (s < 10) "0.00" else "0.0", DecimalFormatSymbols.getInstance())
    return stringResource(R.string.tm_sec, f.format(s))
}

/** Кнопка `.mini`: 36, радиус 10, 12,5; `ai` — акцентная. */
@Composable
internal fun Mini(icon: ImageVector, text: String, ai: Boolean = false, iconOnly: Boolean = false, onClick: () -> Unit) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val fg = if (ai) c.accent else c.t1
    Row(
        // `.mini.ic` — только значок 40 × 40 (подпись — для чтения с экрана): три кнопки в строку на 360.
        Modifier.height(40.dp).then(if (iconOnly) Modifier.size(40.dp) else Modifier).pressScale(ia, 0.96f).clip(RoundedCornerShape(10.dp)).background(if (ai) c.accentSoft else c.s2)
            .clickable(ia, ripple(), role = Role.Button, onClick = onClick).then(if (iconOnly) Modifier.semantics { contentDescription = text } else Modifier.padding(horizontal = 10.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (iconOnly) Arrangement.Center else Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(14.dp))
        if (!iconOnly) Text(text, style = body(12.5.sp, 16.sp), color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Клавиша `.keys button`: 42 × ≥46, радиус 11, моно 13; залипшая — акцентом. */
@Composable
internal fun KeyCap(label: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (on) c.accent else c.s2, tween(200), label = "key")
    Box(
        Modifier.height(42.dp).widthIn(min = 46.dp).pressScale(ia, 0.9f).clip(RoundedCornerShape(11.dp)).background(bg)
            .clickable(ia, ripple(), enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 10.dp)
            .alpha(if (enabled) 1f else 0.5f),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = mono(13.sp, FontWeight.Normal), color = if (on) c.onAccent else c.t1) }
}

/** Вывод с цветами `.d/.g/.r/.y/.b`; пустые строки в конце убираются. */
internal fun styled(b: TermBlock, plain: Color, dim: Color, ok: Color, err: Color, warn: Color, pr: Color): AnnotatedString {
    // H-3: у идущей команды — хвост вывода (на `npm install` блок перестраивался целиком на каждый кусок).
    val hidden = if (b.state == BlockState.Live) maxOf(0, b.out.lineCount - TermModel.LIVE_TAIL_LINES) else 0
    val source = if (hidden > 0) b.out.tail(TermModel.LIVE_TAIL_LINES) else b.out.lines
    val lines = source.map { (t, tones) ->
        val line = t.trimEnd()
        // Сообщение самой оболочки об ошибке («bash: adb: команда не найдена») — красным, как `.r`.
        if (b.state == BlockState.Err && SHELL_ERR.containsMatchIn(line) && tones.all { it == Tone.Plain }) line to List(line.length) { Tone.Err } else line to tones
    }.dropLastWhile { it.first.isEmpty() }
    return buildAnnotatedString {
        if (hidden > 0) pushStyleAndAppend(SpanStyle(color = dim), "⋯\n")
        lines.forEachIndexed { li, (t, tones) ->
            if (li > 0) append('\n')
            var i = 0
            while (i < t.length) {
                val tone = tones.getOrElse(i) { Tone.Plain }
                var j = i + 1
                while (j < t.length && tones.getOrElse(j) { Tone.Plain } == tone) j++
                val color = when (tone) { Tone.Plain -> plain; Tone.Dim -> dim; Tone.Ok -> ok; Tone.Err -> err; Tone.Warn -> warn; Tone.Pr -> pr }
                if (tone == Tone.Plain) append(t.substring(i, j)) else pushStyleAndAppend(SpanStyle(color = color), t.substring(i, j))
                i = j
            }
        }
    }
}

private val SHELL_ERR = Regex("""^-?(bash|sh|zsh|dash): """)

/** Открыть адрес из вывода (dev-сервер `localhost:5173`, ссылка на документацию); null — ссылки не нажимаются. */
val LocalOpenUrl = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

private val OUTPUT_URL = Regex("""https?://[^\s'"<>()\[\]{}`]+""")

/**
 * Адреса в выводе — нажимаемые, подчёркнутые акцентом. Только те, что встроенный браузер вправе открыть
 * (HTTPS и открытый HTTP на localhost): остальные остаются текстом. Хвостовая пунктуация в адрес не входит.
 */
internal fun AnnotatedString.withLinks(accent: Color, open: ((String) -> Unit)?): AnnotatedString {
    if (open == null || !text.contains("://")) return this
    val found = OUTPUT_URL.findAll(text).map { m ->
        val url = m.value.trimEnd('.', ',', ';', ':', '!', '?')
        m.range.first to url
    }.filter { (_, url) -> BrowserUrls.allowed(url) }.toList()
    if (found.isEmpty()) return this
    val b = AnnotatedString.Builder(this)
    found.forEach { (start, url) ->
        b.addLink(
            androidx.compose.ui.text.LinkAnnotation.Clickable(
                tag = url,
                styles = androidx.compose.ui.text.TextLinkStyles(SpanStyle(color = accent, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)),
            ) { open(url) },
            start, start + url.length,
        )
    }
    return b.toAnnotatedString()
}

private fun AnnotatedString.Builder.pushStyleAndAppend(style: SpanStyle, text: String) {
    val start = length
    append(text)
    addStyle(style, start, length)
}

/** Поднять содержимое на [d] и укоротить на столько же (`margin-top` < 0 в прототипе). */
internal fun Modifier.pullUp(d: Dp) = layout { m, cs ->
    val p = m.measure(cs)
    val px = d.roundToPx()
    layout(p.width, (p.height - px).coerceAtLeast(0)) { p.place(0, -px) }
}

/** Межстрочный интервал как в CSS: поровну сверху и снизу каждой строки, без обрезки у первой и последней. */
private val CssLeading = androidx.compose.ui.text.style.LineHeightStyle(
    androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.None,
)

internal fun mono(size: TextUnit, weight: FontWeight = FontWeight.Normal, lh: TextUnit = size * 1.3f) =
    TextStyle(fontFamily = DshFonts.mono, fontWeight = weight, fontSize = size, lineHeight = lh, lineHeightStyle = CssLeading)

internal fun body(size: TextUnit, lh: TextUnit = size * 1.3f, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = DshFonts.body, fontWeight = weight, fontSize = size, lineHeight = lh, lineHeightStyle = CssLeading)
