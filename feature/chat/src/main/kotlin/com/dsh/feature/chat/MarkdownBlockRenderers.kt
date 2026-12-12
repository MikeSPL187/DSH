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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.LocalCodeFontSize
import com.dsh.core.designsystem.codeLangExt
import com.dsh.core.designsystem.highlightCode
import com.dsh.core.model.CitationSource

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
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(c.s1).border(1.dp, c.line, shape)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 14.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("math", style = ckMono(12.sp, 16.sp), color = c.t3, maxLines = 1, modifier = Modifier.weight(1f))
            if (openInCanvas != null) {
                Row(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) {
                            openInCanvas(CanvasArtifact(kind = "latex", code = tex, title = "LaTeX"))
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(DshGlyphs.Eye, null, tint = c.accent, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.markdown_open_canvas), style = ckBody(13.sp, 16.sp, FontWeight.Medium), color = c.accent)
                }
            }
            ChatIconBtn(DshGlyphs.Copy, stringResource(R.string.markdown_copy), tint = c.t2, iconSize = 18.dp) {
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
                color = c.t1,
                softWrap = false,
            )
        }
    }
}

/**
 * Блок кода `.code`: фон терминала, номера строк, моноширинный с межстрочным 1,7;
 * строки «+»/«−» диффа подсвечены; копирование — кнопкой в углу.
 */
@Composable
internal fun CodeBlock(code: String, lang: String = "") {
    val c = Dsh.colors
    val ctx = LocalContext.current
    val size = LocalCodeFontSize.current - 0.5f
    val allLines = remember(code) { code.lines() }
    val lines = remember(allLines) { allLines.take(MAX_CODE_LINES).map { if (it.length > MAX_CODE_LINE) it.take(MAX_CODE_LINE) + "…" else it } }
    val diff = remember(code) { lines.count { it.startsWith("+") || it.startsWith("-") } >= lines.size / 2 && lines.any { it.startsWith("@@") || it.startsWith("+") } }
    val painted = remember(lines, lang, diff, c) {
        if (lang.isEmpty() || diff || code.length > 50_000) null
        else lines.map { highlightCode(listOf(it), codeLangExt(lang), c) }
    }
    val shape = RoundedCornerShape(16.dp)
    val runInTerminal = LocalRunInTerminal.current
    val openInCanvas = LocalOpenInCanvas.current
    val normalizedLang = lang.trim().lowercase()
    val copied = stringResource(R.string.markdown_copied)
    Column(Modifier.fillMaxWidth().clip(shape).background(c.termBg).border(1.dp, c.line, shape)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(lang.ifEmpty { stringResource(R.string.markdown_code) }, style = ckMono(12.sp, 16.sp), color = c.t3, maxLines = 1, modifier = Modifier.weight(1f))
            if (openInCanvas != null && normalizedLang in CANVAS_LANGS) {
                Row(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) {
                            openInCanvas(CanvasArtifact(kind = normalizedLang, code = code, title = lang.ifBlank { "Canvas" }))
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(DshGlyphs.Eye, null, tint = c.accent, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.markdown_open_canvas), style = ckBody(13.sp, 16.sp, FontWeight.Medium), color = c.accent)
                }
            }
            if (runInTerminal != null && normalizedLang in SHELL_LANGS) {
                Row(
                    Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { runInTerminal(code) }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(DshGlyphs.Term, null, tint = c.t2, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.markdown_to_terminal), style = ckBody(13.sp, 16.sp, FontWeight.Medium), color = c.t2)
                }
            }
            ChatIconBtn(DshGlyphs.Copy, stringResource(R.string.markdown_copy), tint = c.t2, iconSize = 18.dp) {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("code", code))
                Toast.makeText(ctx, copied, Toast.LENGTH_SHORT).show()
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Column(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            lines.forEachIndexed { i, line ->
                val (bg, fg) = when {
                    diff && line.startsWith("+") -> c.okSoft to c.ok
                    diff && line.startsWith("-") -> c.dangerSoft to c.danger
                    diff && line.startsWith("@@") -> Color.Transparent to c.t3
                    else -> Color.Transparent to c.termText
                }
                Row(Modifier.background(bg).padding(end = 14.dp)) {
                    Text(
                        (i + 1).toString(), style = ckMono(size.sp, (size * 1.7f).sp), color = c.t3.copy(alpha = 0.8f),
                        textAlign = TextAlign.End, modifier = Modifier.width(38.dp).padding(end = 12.dp),
                    )
                    if (painted != null && fg == c.termText) Text(painted[i], style = ckMono(size.sp, (size * 1.7f).sp), color = fg, softWrap = false)
                    else Text(line, style = ckMono(size.sp, (size * 1.7f).sp), color = fg, softWrap = false)
                }
            }
            if (allLines.size > lines.size) Text(
                stringResource(R.string.markdown_code_more, lines.size, allLines.size),
                style = ckBody(12.5.sp, 16.sp), color = c.t3,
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
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(14.dp)),
    ) {
        val cardWidth = maxWidth
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val headStyle = ckBody(13.5.sp, 18.sp, FontWeight.SemiBold)
            val cellStyle = ckBody(13.5.sp, 18.sp, FontWeight.Normal)
            val columns = rows.maxOfOrNull { it.size } ?: 0
            val widths = remember(rows, density, c.accent, c.t3, c.codeBg) {
                List(columns) { col ->
                    val px = rows.mapIndexed { index, cells ->
                        val cell = cells.getOrNull(col) ?: return@mapIndexed 0
                        measurer.measure(inlineMarkdownOf(cell, c.accent, c.t3, c.codeBg), if (index == 0) headStyle else cellStyle, softWrap = false).size.width
                    }.maxOrNull() ?: 0
                    with(density) { px.toDp() }.coerceIn(64.dp, 220.dp) + 1.dp
                }
            }
            Column(Modifier.widthIn(min = cardWidth).width(IntrinsicSize.Max)) {
                rows.forEachIndexed { index, cells ->
                    Row(
                        Modifier.fillMaxWidth().then(if (index == 0) Modifier.background(c.s2) else Modifier)
                            .drawBehind { if (index > 0) drawRect(c.line, size = Size(size.width, 1.dp.toPx())) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        cells.forEachIndexed { col, cell ->
                            Text(
                                inlineMarkdown(cell, textColor, citations, onCitationClick),
                                style = if (index == 0) headStyle else cellStyle,
                                color = if (index == 0) c.t2 else textColor,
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
        Modifier.size(16.dp).clip(shape).background(if (checked) c.accent else Color.Transparent).border(1.5.dp, if (checked) c.accent else c.t3, shape),
        contentAlignment = Alignment.Center,
    ) { if (checked) Icon(DshGlyphs.Check, null, tint = c.onAccent, modifier = Modifier.size(11.dp)) }
}
