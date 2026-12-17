package com.dsh

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshProgressBar
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.Spinner
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.terminal.BlockState
import com.dsh.terminal.Explain
import com.dsh.terminal.TermBlock
import com.dsh.terminal.TermModel
import com.dsh.terminal.Tone
import kotlinx.coroutines.delay
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

/** Блок `.blk`: шапка (`❯ команда · время`), вывод с переносом/прокруткой, ошибки и объяснение `22-2`. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BlockView(
    b: TermBlock,
    fontSize: Float,
    wordWrap: Boolean,
    canRetry: Boolean,
    onExplain: (TermBlock) -> Unit,
    onCopy: (TermBlock) -> Unit,
    onFix: (String) -> Unit,
    onRetry: (String) -> Unit,
    onSendToChat: ((String) -> Unit)? = null,
) {
    val c = Dsh.colors
    val bg = when (b.state) {
        BlockState.Live -> c.termPrompt.copy(alpha = 0.05f)
        BlockState.Err -> c.termErr.copy(alpha = 0.06f)
        else -> Color.Transparent
    }
    val fs = fontSize.sp
    val lh = (fontSize * 1.6f).sp
    Column(
        Modifier
            .fillMaxWidth()
            .background(bg)
            .drawBehind {
                if (b.state == BlockState.Live) drawRect(c.termPrompt, size = Size(3.dp.toPx(), size.height))
                drawRect(c.line, topLeft = Offset(0f, size.height - 1.dp.toPx()), size = Size(size.width, 1.dp.toPx()))
            }
            .padding(horizontal = 14.dp),
    ) {
        val foldStateDesc = stringResource(if (b.folded) R.string.tm_block_collapsed else R.string.tm_block_expanded)
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { stateDescription = foldStateDesc }
                .clickable(interactionSource = null, indication = null, role = Role.Button) { b.folded = !b.folded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("❯", style = mono(fs, FontWeight.Normal, lh), color = c.termPrompt)
            Text(
                text = b.cmd,
                style = mono(fs, FontWeight.Medium, lh),
                color = c.termText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            BlockMeta(b)
            if (b.folded) Icon(DshGlyphs.Chev, contentDescription = null, tint = c.termDim, modifier = Modifier.size(14.dp))
        }
        val openUrl = LocalOpenUrl.current
        val text = remember(b.version, c.isDark, openUrl) {
            styled(b, c.termText, c.termDim, c.termOk, c.termErr, c.termWarn, c.termPrompt).withLinks(c.accent, openUrl)
        }
        if (b.folded) {
            Spacer(Modifier.height(6.dp))
        } else {
            if (text.isEmpty()) {
                Spacer(Modifier.height(10.dp))
            } else {
                val outMod = if (wordWrap) {
                    Modifier.fillMaxWidth().alpha(0.90f)
                } else {
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).alpha(0.90f)
                }
                SelectionContainer(Modifier.pullUp(2.dp)) {
                    Text(
                        text = text,
                        style = mono(fs, FontWeight.Normal, lh),
                        color = c.termText,
                        softWrap = wordWrap,
                        modifier = outMod,
                    )
                }
                b.progress?.let { p ->
                    DshProgressBar(
                        progress = p / 100f,
                        height = 4.dp,
                        color = c.termPrompt,
                        trackColor = c.termText.copy(alpha = 0.10f),
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                    )
                }
            }
            if (b.state == BlockState.Err) {
                FlowRow(
                    Modifier.padding(top = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (b.explain == null && !b.hadMaskedInput) Mini(DshGlyphs.Spark, stringResource(R.string.tm_explain), ai = true) { onExplain(b) }
                    Mini(DshGlyphs.Copy, stringResource(R.string.tm_copy), iconOnly = true) { onCopy(b) }
                    if (!b.hadMaskedInput) {
                        Mini(DshGlyphs.Redo, stringResource(R.string.tm_retry), enabled = canRetry) { onRetry(b.cmd) }
                    }
                }
            }
            b.explain?.let { e ->
                TermExplainBox(b, e, onExplain = onExplain, onFix = onFix, onSendToChat = onSendToChat)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** Панель объяснения ошибки `22-2`: `DshBox` + `DshCodeBlock` команды + «Подставить» и «В чат ↗». */
@Composable
internal fun TermExplainBox(
    b: TermBlock,
    e: Explain,
    onExplain: (TermBlock) -> Unit,
    onFix: (String) -> Unit,
    onSendToChat: ((String) -> Unit)?,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val shown = remember(e) { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = shown,
        enter = fadeIn(DshMotion.swapSpec(reduced)) + slideInVertically(DshMotion.swapSpec(reduced)) { it / 8 },
    ) {
        DshBox(
            modifier = Modifier.padding(top = 10.dp),
            padding = 14.dp,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(DshGlyphs.Spark, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
                Text(
                    text = "DSH",
                    style = body(12.sp, 16.sp, FontWeight.SemiBold).copy(letterSpacing = 0.02.em),
                    color = c.accent,
                )
            }
            when {
                e.error != null -> {
                    Text(e.error.orEmpty(), style = Dsh.type.callout, color = c.danger)
                    Mini(DshGlyphs.Redo, stringResource(R.string.tm_retry)) { onExplain(b) }
                }
                e.text.isEmpty() && !e.done -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DshSpinner(c.accent, 14.dp, 2.dp)
                    Text(stringResource(R.string.tm_explain_wait), style = Dsh.type.callout, color = c.muted)
                }
                else -> Text(e.text, style = Dsh.type.callout, color = c.ink)
            }
            e.fix?.let { fix ->
                DshCodeBlock(code = fix, language = "sh")
            }
            if (e.fix != null || (onSendToChat != null && e.text.isNotBlank())) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    e.fix?.let { fix ->
                        Box(
                            modifier = Modifier
                                .heightIn(min = DshSpace.touch)
                                .clickable(role = Role.Button) { onFix(fix) },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            DshTag(text = stringResource(R.string.tm_explain_apply))
                        }
                    }
                    if (onSendToChat != null && e.text.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .heightIn(min = DshSpace.touch)
                                .clickable(role = Role.Button) {
                                    val payload = buildString {
                                        if (!b.hadMaskedInput && b.cmd.isNotBlank()) {
                                            append("```sh\n").append(b.cmd).append("\n```\n")
                                        }
                                        append(e.text)
                                        e.fix?.let { append("\n\n```sh\n").append(it).append("\n```") }
                                    }
                                    onSendToChat(payload)
                                },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            DshTag(
                                text = stringResource(R.string.tm_explain_to_chat),
                                bg = c.bg,
                                ink = c.soft,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Пустая вкладка терминала `23-2`: промт `~/cwd ❯ ▊` и быстрые команды для подстановки. */
@Composable
internal fun TermEmptyQuickRows(
    cwd: String?,
    history: List<String>,
    canType: Boolean,
    onPick: (String) -> Unit,
) {
    val c = Dsh.colors
    val starters = remember(history) {
        val recent = history.asReversed().distinct().take(3)
        if (recent.isNotEmpty()) recent else listOf("pnpm test", "git status", "ls -la")
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = cwd?.takeIf { it.isNotBlank() } ?: "~",
                style = mono(13.5.sp, FontWeight.Medium),
                color = c.termOk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("❯", style = mono(13.5.sp, FontWeight.Medium), color = c.termPrompt)
            Text("▊", style = mono(13.5.sp, FontWeight.Normal), color = c.accent)
        }
        DshSectionLabel(stringResource(R.string.tm_quick_commands))
        DshFlatRows(topRule = true, bottomRule = true) {
            starters.forEach { cmd ->
                row {
                    DshRow2(
                        title = cmd,
                        icon = DshGlyphs.Term,
                        dense = true,
                        onClick = if (canType) { { onPick(cmd) } } else null,
                    )
                }
            }
        }
    }
}

/** Состояния терминала `23-1` (Подключение), `23-3` (Нет сессии / Недоступен) и `23-4` (Завершён). */
@Composable
internal fun TermPlaceholder(status: TermStatus, onRetry: () -> Unit) {
    val c = Dsh.colors
    val headingRes = when (status) {
        TermStatus.Connecting -> R.string.tm_connecting_title
        TermStatus.NoSession -> R.string.tm_no_session_title
        else -> R.string.tm_title
    }
    val bodyRes = when (status) {
        TermStatus.Connecting -> R.string.tm_connecting
        TermStatus.Ready -> R.string.tm_empty
        TermStatus.NoSession -> R.string.tm_no_session
        TermStatus.Unavailable -> R.string.tm_unavailable
        TermStatus.Closed -> R.string.tm_closed
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(DshSpace.screenMargin),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
            if (status == TermStatus.Connecting) {
                DshSpinner(c.accent, 20.dp, 2.dp)
            } else {
                Icon(DshGlyphs.Term, contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(headingRes),
            style = Dsh.type.title,
            color = c.ink,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(bodyRes),
            style = Dsh.type.body,
            color = c.soft,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
        if (status == TermStatus.Unavailable || status == TermStatus.Closed) {
            Spacer(Modifier.height(18.dp))
            DshButton(
                text = stringResource(if (status == TermStatus.Closed) R.string.tm_reopen else R.string.tm_try_again),
                onClick = onRetry,
                kind = if (status == TermStatus.Closed) DshButtonKind.Ghost else DshButtonKind.Primary,
                icon = DshGlyphs.Redo,
                modifier = Modifier.widthIn(min = 200.dp),
            )
        }
    }
}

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

/** Кнопка `.mini`: 40dp, радиус `10dp`, `ai` — акцентная `blueSoft`. */
@Composable
internal fun Mini(
    icon: ImageVector,
    text: String,
    ai: Boolean = false,
    iconOnly: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val fg = if (ai) c.accent else c.ink
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .then(if (iconOnly) Modifier.size(48.dp) else Modifier)
            .pressScale(ia)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(if (ai) c.blueSoft else c.low)
            .clickable(ia, ripple(), enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (iconOnly) Modifier.semantics { contentDescription = text } else Modifier.padding(horizontal = 10.dp))
            .alpha(if (enabled) 1f else 0.45f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (iconOnly) Arrangement.Center else Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(14.dp))
        if (!iconOnly) Text(text, style = body(12.5.sp, 16.sp), color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Вывод с цветами `.d/.g/.r/.y/.b` и переиспользованием [AnnotatedString] неизменённых строк хвоста (`OPT-13`). */
internal fun styled(b: TermBlock, plain: Color, dim: Color, ok: Color, err: Color, warn: Color, pr: Color): AnnotatedString {
    val hidden = if (b.state == BlockState.Live) maxOf(0, b.out.lineCount - TermModel.LIVE_TAIL_LINES) else 0
    val source = if (hidden > 0) b.out.tailSnapshots(TermModel.LIVE_TAIL_LINES) else b.out.lineSnapshots()
    val themeKey = plain.value.toLong() xor (dim.value.toLong() shl 1) xor (if (b.state == BlockState.Err) 1L else 0L)
    if (b.cachedStyleThemeKey != themeKey) {
        b.cachedStyleThemeKey = themeKey
        b.styledLineCache.clear()
    }
    var lastNonEmpty = source.lastIndex
    while (lastNonEmpty >= 0 && source[lastNonEmpty].text.trimEnd().isEmpty()) {
        lastNonEmpty--
    }
    if (lastNonEmpty < 0) {
        return if (hidden > 0) buildAnnotatedString { pushStyleAndAppend(SpanStyle(color = dim), "⋯") } else AnnotatedString("")
    }
    val visibleCount = lastNonEmpty + 1
    if (b.styledLineCache.size > TermModel.LIVE_TAIL_LINES * 2) {
        val keepIds = HashSet<Long>(visibleCount * 2)
        for (i in 0 until visibleCount) keepIds.add(source[i].id)
        b.styledLineCache.keys.retainAll(keepIds)
    }
    return buildAnnotatedString {
        if (hidden > 0) pushStyleAndAppend(SpanStyle(color = dim), "⋯\n")
        for (li in 0 until visibleCount) {
            if (li > 0) append('\n')
            val snap = source[li]
            val cached = b.styledLineCache[snap.id]
            val renderedLine = if (cached != null && cached.first == snap.revision) {
                cached.second
            } else {
                renderTermLine(snap.text, snap.tones, b.state == BlockState.Err, plain, dim, ok, err, warn, pr).also {
                    b.styledLineCache[snap.id] = snap.revision to it
                }
            }
            append(renderedLine)
        }
    }
}

private fun renderTermLine(
    rawText: String,
    tones: List<Tone>,
    isErrBlock: Boolean,
    plain: Color,
    dim: Color,
    ok: Color,
    err: Color,
    warn: Color,
    pr: Color,
): AnnotatedString {
    val line = rawText.trimEnd()
    if (line.isEmpty()) return AnnotatedString("")
    if (isErrBlock && SHELL_ERR.containsMatchIn(line) && tones.all { it == Tone.Plain }) {
        return buildAnnotatedString { pushStyleAndAppend(SpanStyle(color = err), line) }
    }
    return buildAnnotatedString {
        var i = 0
        while (i < line.length) {
            val tone = tones.getOrElse(i) { Tone.Plain }
            var j = i + 1
            while (j < line.length && tones.getOrElse(j) { Tone.Plain } == tone) j++
            val color = when (tone) { Tone.Plain -> plain; Tone.Dim -> dim; Tone.Ok -> ok; Tone.Err -> err; Tone.Warn -> warn; Tone.Pr -> pr }
            if (tone == Tone.Plain) append(line.substring(i, j)) else pushStyleAndAppend(SpanStyle(color = color), line.substring(i, j))
            i = j
        }
    }
}

private val SHELL_ERR = Regex("""^-?(bash|sh|zsh|dash): """)

/** Открыть адрес из вывода (dev-сервер `localhost:5173`, ссылка на документацию); null — ссылки не нажимаются. */
val LocalOpenUrl = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

private val OUTPUT_URL = Regex("""https?://[^\s'"<>()\[\]{}`]+""")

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

internal fun Modifier.pullUp(d: Dp) = layout { m, cs ->
    val p = m.measure(cs)
    val px = d.roundToPx()
    layout(p.width, (p.height - px).coerceAtLeast(0)) { p.place(0, -px) }
}

private val CssLeading = androidx.compose.ui.text.style.LineHeightStyle(
    androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.None,
)

internal fun mono(size: TextUnit, weight: FontWeight = FontWeight.Normal, lh: TextUnit = size * 1.3f) =
    TextStyle(fontFamily = DshFonts.mono, fontWeight = weight, fontSize = size, lineHeight = lh, lineHeightStyle = CssLeading)

internal fun body(size: TextUnit, lh: TextUnit = size * 1.3f, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = DshFonts.body, fontWeight = weight, fontSize = size, lineHeight = lh, lineHeightStyle = CssLeading)
