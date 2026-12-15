package com.dsh.feature.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.LocalCodeFontSize
import com.dsh.core.designsystem.codeLangExt
import com.dsh.core.designsystem.highlightCodeDark
import com.dsh.core.model.CitationSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Языки блоков кода, которые можно подставить в терминал. */
private val SHELL_LANGS = setOf("bash", "sh", "shell", "zsh", "console")

private const val MAX_CODE_LINES = 400
private const val MAX_CODE_LINE = 2000

private data class AlertStyle(
    val accent: Color,
    val softBg: Color,
    val icon: ImageVector,
    val labelRes: Int,
)

@Composable
internal fun AlertBlock(
    kind: MarkdownAlertKind,
    body: String,
    textColor: Color,
    citations: List<CitationSource> = emptyList(),
    onCitationClick: ((CitationSource) -> Unit)? = null,
) {
    val c = Dsh.colors
    val (accent, softBg, icon, labelRes) = when (kind) {
        MarkdownAlertKind.NOTE -> AlertStyle(c.accent, c.accentSoft, DshGlyphs.Info, R.string.md_alert_note)
        MarkdownAlertKind.TIP -> AlertStyle(c.ok, c.okSoft, DshGlyphs.Spark, R.string.md_alert_tip)
        MarkdownAlertKind.IMPORTANT -> AlertStyle(c.accent, c.accentSoft, DshGlyphs.Bolt, R.string.md_alert_important)
        MarkdownAlertKind.WARNING -> AlertStyle(c.warn, c.warnSoft, DshGlyphs.Alert, R.string.md_alert_warning)
        MarkdownAlertKind.CAUTION -> AlertStyle(c.danger, c.dangerSoft, DshGlyphs.Shield, R.string.md_alert_caution)
    }
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(softBg.copy(alpha = 0.55f))
            .border(1.dp, accent.copy(alpha = 0.28f), shape),
    ) {
        Box(Modifier.width(3.5.dp).fillMaxHeight().background(accent))
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(labelRes),
                    style = ckBody(13.5.sp, 18.sp, FontWeight.SemiBold),
                    color = accent,
                )
            }
            if (body.isNotBlank()) {
                Text(
                    text = inlineMarkdown(body, textColor, citations, onCitationClick),
                    style = bodyTextStyle(),
                    color = textColor,
                )
            }
        }
    }
}

@Composable
internal fun MathBlock(tex: String) {
    val c = Dsh.colors
    val ctx = LocalContext.current
    val openInCanvas = LocalOpenInCanvas.current
    val rendered = remember(tex) { TexUnicodeFallback.render(tex) }
    val copied = stringResource(R.string.markdown_copied)
    val mathLabel = stringResource(R.string.markdown_math)
    val shape = RoundedCornerShape(15.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(c.low).border(1.dp, c.line, shape)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 14.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                mathLabel,
                style = ckMono(12.sp, 16.sp),
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (openInCanvas != null) {
                Row(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) {
                            openInCanvas(CanvasArtifact(kind = "latex", code = tex, title = mathLabel))
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(DshGlyphs.Eye, null, tint = c.accent, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.markdown_open_canvas), style = ckBody(13.sp, 16.sp, FontWeight.Medium), color = c.accent)
                }
            }
            ChatIconBtn(DshGlyphs.Copy, stringResource(R.string.markdown_copy), tint = c.soft, iconSize = 18.dp) {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("math", tex))
                Toast.makeText(ctx, copied, Toast.LENGTH_SHORT).show()
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = rendered.ifBlank { tex },
                style = ckMono(15.sp, 24.sp),
                color = c.ink,
                softWrap = false,
            )
        }
    }
}

private data class ScannedCode(
    val lines: List<String>,
    val totalLines: Int,
    val isDiff: Boolean,
    val lineNumbersText: String,
    val plainBodyText: String,
)

/** Однопроходное сканирование первых [MAX_CODE_LINES] строк и общего счётчика без `code.lines()` (`OPT-20`). */
private fun scanCodeLines(code: String): ScannedCode {
    val lines = ArrayList<String>(minOf(MAX_CODE_LINES, 64))
    var totalLines = 0
    var diffMarked = 0
    var hasHunkOrPlus = false
    var pos = 0
    val len = code.length
    while (true) {
        val nl = code.indexOf('\n', pos)
        val end = if (nl < 0) len else nl
        val lineEnd = if (end > pos && code[end - 1] == '\r') end - 1 else end
        totalLines++
        if (lines.size < MAX_CODE_LINES) {
            val rawLen = lineEnd - pos
            val clipped = if (rawLen > MAX_CODE_LINE) {
                code.substring(pos, pos + MAX_CODE_LINE) + "…"
            } else {
                code.substring(pos, lineEnd)
            }
            lines += clipped
            if (clipped.startsWith("+") || clipped.startsWith("-")) diffMarked++
            if (clipped.startsWith("@@") || clipped.startsWith("+")) hasHunkOrPlus = true
        }
        if (nl < 0) break
        pos = nl + 1
    }
    val isDiff = lines.isNotEmpty() && diffMarked >= lines.size / 2 && hasHunkOrPlus
    val nums = StringBuilder(lines.size * 4)
    val body = StringBuilder(minOf(code.length, 64 * 1024))
    for (i in lines.indices) {
        if (i > 0) {
            nums.append('\n')
            body.append('\n')
        }
        nums.append(i + 1)
        body.append(lines[i])
    }
    return ScannedCode(
        lines = lines,
        totalLines = totalLines,
        isDiff = isDiff,
        lineNumbersText = nums.toString(),
        plainBodyText = body.toString(),
    )
}

/**
 * Блок кода `.code`: 2-узловой рендер (колонка номеров + единый [AnnotatedString]),
 * однократный вызов [highlightCode] (на `Dispatchers.Default` при >2 KiB) и фоновая отрисовка `+`/`-` диффа (`OPT-20`, `AG-OPT-02`).
 */
@Composable
internal fun CodeBlock(code: String, lang: String = "") {
    val c = Dsh.colors
    val ctx = LocalContext.current
    val size = LocalCodeFontSize.current - 0.5f
    val monoStyle = remember(size) { ckMono(size.sp, (size * 1.7f).sp) }
    val scanned = remember(code) { scanCodeLines(code) }
    val diff = scanned.isDiff
    val diffAnnotated = remember(scanned, diff, c) {
        if (!diff) null
        else buildAnnotatedString {
            scanned.lines.forEachIndexed { idx, line ->
                if (idx > 0) append('\n')
                val start = length
                append(line)
                val fg = when {
                    line.startsWith("+") -> c.codeString
                    line.startsWith("-") -> c.codeDanger
                    line.startsWith("@@") -> c.codeMuted
                    else -> c.codeInk
                }
                if (fg != c.codeInk) {
                    addStyle(SpanStyle(color = fg), start, length)
                }
            }
        }
    }
    val syncPainted = remember(scanned, lang, diff, c) {
        if (diff || lang.isEmpty() || code.length > 2048) null
        else highlightCodeDark(scanned.lines, codeLangExt(lang), c)
    }
    val asyncPainted by produceState<AnnotatedString?>(syncPainted, scanned, lang, diff, c) {
        if (diff || lang.isEmpty() || code.length <= 2048 || code.length > 50_000) {
            value = syncPainted
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            highlightCodeDark(scanned.lines, codeLangExt(lang), c)
        }
    }
    val bodyAnnotated = diffAnnotated ?: asyncPainted
    var codeLayout by remember(scanned) { mutableStateOf<TextLayoutResult?>(null) }
    val shape = RoundedCornerShape(15.dp)
    val runInTerminal = LocalRunInTerminal.current
    val openInCanvas = LocalOpenInCanvas.current
    val normalizedLang = lang.trim().lowercase()
    val copied = stringResource(R.string.markdown_copied)
    val canvasLabel = stringResource(R.string.markdown_open_canvas)
    Column(Modifier.fillMaxWidth().clip(shape).background(c.codeBlockBg)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                lang.ifEmpty { stringResource(R.string.markdown_code) },
                style = ckMono(12.sp, 16.sp),
                color = c.codeMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (openInCanvas != null && normalizedLang in CANVAS_LANGS) {
                Row(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) {
                            openInCanvas(CanvasArtifact(kind = normalizedLang, code = code, title = lang.ifBlank { canvasLabel }))
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(DshGlyphs.Eye, null, tint = c.codeKeyword, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.markdown_open_canvas), style = ckBody(13.sp, 16.sp, FontWeight.Medium), color = c.codeKeyword)
                }
            }
            if (runInTerminal != null && normalizedLang in SHELL_LANGS) {
                Row(
                    Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { runInTerminal(code) }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(DshGlyphs.Term, null, tint = c.codeInk, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.markdown_to_terminal), style = ckBody(13.sp, 16.sp, FontWeight.Medium), color = c.codeInk)
                }
            }
            ChatIconBtn(DshGlyphs.Copy, stringResource(R.string.markdown_copy), tint = c.codeMuted, iconSize = 18.dp) {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("code", code))
                Toast.makeText(ctx, copied, Toast.LENGTH_SHORT).show()
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.08f)))
        Column(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            Row(
                Modifier
                    .drawBehind {
                        if (!diff) return@drawBehind
                        val layout = codeLayout ?: return@drawBehind
                        val lineCount = minOf(scanned.lines.size, layout.lineCount)
                        for (i in 0 until lineCount) {
                            val line = scanned.lines[i]
                            val bg = when {
                                line.startsWith("+") -> c.codeString.copy(alpha = 0.14f)
                                line.startsWith("-") -> c.codeDanger.copy(alpha = 0.14f)
                                else -> Color.Transparent
                            }
                            if (bg != Color.Transparent) {
                                val top = layout.getLineTop(i)
                                val bottom = layout.getLineBottom(i)
                                drawRect(bg, topLeft = Offset(0f, top), size = Size(this.size.width, bottom - top))
                            }
                        }
                    }
                    .padding(end = 14.dp),
            ) {
                Text(
                    text = scanned.lineNumbersText,
                    style = monoStyle,
                    color = c.codeMuted.copy(alpha = 0.78f),
                    textAlign = TextAlign.End,
                    softWrap = false,
                    modifier = Modifier.widthIn(min = 38.dp).padding(start = 10.dp, end = 12.dp),
                )
                if (bodyAnnotated != null) {
                    Text(
                        text = bodyAnnotated,
                        style = monoStyle,
                        color = c.codeInk,
                        softWrap = false,
                        onTextLayout = { codeLayout = it },
                    )
                } else {
                    Text(
                        text = scanned.plainBodyText,
                        style = monoStyle,
                        color = c.codeInk,
                        softWrap = false,
                        onTextLayout = { codeLayout = it },
                    )
                }
            }
            if (scanned.totalLines > scanned.lines.size) Text(
                stringResource(R.string.markdown_code_more, scanned.lines.size, scanned.totalLines),
                style = ckBody(12.5.sp, 16.sp), color = c.codeMuted,
                modifier = Modifier.padding(start = 50.dp, top = 6.dp, end = 14.dp),
            )
        }
    }
}

@Composable
internal fun MarkdownTable(
    rows: List<List<String>>,
    textColor: Color,
    citations: List<CitationSource> = emptyList(),
    onCitationClick: ((CitationSource) -> Unit)? = null,
) {
    val c = Dsh.colors
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(14.dp)),
    ) {
        val cardWidth = maxWidth
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val headStyle = ckBody(13.5.sp, 18.sp, FontWeight.SemiBold)
            val cellStyle = ckBody(13.5.sp, 18.sp, FontWeight.Normal)
            val columns = rows.maxOfOrNull { it.size } ?: 0
            val widths = remember(rows, density, c.accent, c.muted, c.codeBg) {
                List(columns) { col ->
                    val px = rows.mapIndexed { index, cells ->
                        val cell = cells.getOrNull(col) ?: return@mapIndexed 0
                        measurer.measure(inlineMarkdownOf(cell, c.accent, c.muted, c.codeBg), if (index == 0) headStyle else cellStyle, softWrap = false).size.width
                    }.maxOrNull() ?: 0
                    with(density) { px.toDp() }.coerceIn(64.dp, 220.dp) + 1.dp
                }
            }
            Column(Modifier.widthIn(min = cardWidth).width(IntrinsicSize.Max)) {
                rows.forEachIndexed { index, cells ->
                    Row(
                        Modifier.fillMaxWidth().then(if (index == 0) Modifier.background(c.low) else Modifier)
                            .drawBehind { if (index > 0) drawRect(c.line, size = Size(size.width, 1.dp.toPx())) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        cells.forEachIndexed { col, cell ->
                            Text(
                                inlineMarkdown(cell, textColor, citations, onCitationClick),
                                style = if (index == 0) headStyle else cellStyle,
                                color = if (index == 0) c.soft else textColor,
                                modifier = Modifier.width(widths.getOrElse(col) { 64.dp }),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Отметка задачи `- [x]`: квадрат 16 dp, отмечено — акцентом. */
@Composable
internal fun ChecklistBox(checked: Boolean) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(5.dp)
    Box(
        Modifier.size(16.dp).clip(shape).background(if (checked) c.accent else Color.Transparent).border(1.5.dp, if (checked) c.accent else c.muted, shape),
        contentAlignment = Alignment.Center,
    ) { if (checked) Icon(DshGlyphs.Check, null, tint = c.onAccent, modifier = Modifier.size(11.dp)) }
}
