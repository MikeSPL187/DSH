package com.dsh.feature.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import com.dsh.core.designsystem.LocalConversationFontSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Компактный Markdown (мобильное подмножество).
 *
 * Заголовки (#~######), маркированные и нумерованные списки, блоки кода, таблицы, цитаты; внутри строки —
 * жирный, курсив, код и текст ссылок. Без сторонних библиотек, HTML и вложенных списков: этого
 * хватает для типичных ответов, и `##` или `|` не показываются как обычные символы.
 */
/** Текст ответа `.msg-ai`: Golos Text, межстрочный 1,6; размер — из темы Host (по умолчанию 16). */
@Composable
private fun bodyTextStyle(): TextStyle {
    val size = LocalConversationFontSize.current.toFloat()
    return ckBody(size.sp, (size * 1.6f).sp)
}

/** Потокобезопасный LRU-кэш разбора блоков Markdown (работает и в чистых JVM-тестах без Robolectric). */
internal object MarkdownParseCache {
    private const val MAX_ENTRIES = 128
    private const val MAX_CACHED_TEXT_CHARS = 65_536
    private val lock = Any()
    private val map = object : LinkedHashMap<String, List<MarkdownBlock>>(MAX_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MarkdownBlock>>?): Boolean =
            size > MAX_ENTRIES
    }

    fun get(text: String): List<MarkdownBlock>? {
        if (text.length > MAX_CACHED_TEXT_CHARS) return null
        return synchronized(lock) { map[text] }
    }

    fun put(text: String, blocks: List<MarkdownBlock>) {
        if (text.length > MAX_CACHED_TEXT_CHARS) return
        synchronized(lock) { map[text] = blocks }
    }

    fun clear() = synchronized(lock) { map.clear() }
}

/** Ответ агента в Markdown: абзацы, заголовки, списки, задачи, цитаты, таблицы и блоки кода. */
@Composable
fun MarkdownMessageText(text: String, color: Color = com.dsh.core.designsystem.Dsh.colors.t1) {
    val c = com.dsh.core.designsystem.Dsh.colors
    val initialBlocks = remember(text) {
        MarkdownParseCache.get(text) ?: if (text.length <= 2048) {
            parseMarkdownBlocks(text).also { MarkdownParseCache.put(text, it) }
        } else {
            null
        }
    }
    val blocks by produceState(initialValue = initialBlocks ?: emptyList(), text) {
        if (initialBlocks != null) {
            value = initialBlocks
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            android.os.Trace.beginSection("DSH.Markdown.parse")
            try {
                parseMarkdownBlocks(text).also { MarkdownParseCache.put(text, it) }
            } finally {
                android.os.Trace.endSection()
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> Text(
                    text = inlineMarkdown(block.text, color),
                    style = ckDisplay(when (block.level) { 1 -> 21.sp; 2 -> 19.sp; 3 -> 17.sp; else -> 16.sp }),
                    color = color,
                    modifier = Modifier.padding(top = 4.dp),
                )
                is MarkdownBlock.Paragraph -> Text(inlineMarkdown(block.text, color), style = bodyTextStyle(), color = color)
                is MarkdownBlock.ListItem -> Row(
                    modifier = Modifier.fillMaxWidth().padding(start = (16 * block.depth).dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    val lh = with(androidx.compose.ui.platform.LocalDensity.current) { bodyTextStyle().lineHeight.toDp() }
                    Box(Modifier.width(18.dp).height(lh), contentAlignment = Alignment.Center) {
                        if (block.checked != null) ChecklistBox(block.checked)
                        else Text(block.marker, style = bodyTextStyle(), color = c.t3)
                    }
                    Text(inlineMarkdown(block.text, color), style = bodyTextStyle(), color = if (block.checked == true) c.t3 else color, modifier = Modifier.weight(1f))
                }
                is MarkdownBlock.Code -> CodeBlock(block.code, block.lang)
                is MarkdownBlock.Table -> androidx.compose.foundation.layout.BoxWithConstraints(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(14.dp)),
                ) {
                    val cardWidth = maxWidth
                    Box(Modifier.horizontalScroll(rememberScrollState())) {
                        // Общая ширина столбца — по самой широкой ячейке (64–220 dp): раньше каждая строка мерилась
                        // сама, столбцы съезжали, а фон заголовка и разделители обрывались раньше края таблицы.
                        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                        val density = androidx.compose.ui.platform.LocalDensity.current
                        val headStyle = ckBody(13.5.sp, 18.sp, FontWeight.SemiBold)
                        val cellStyle = ckBody(13.5.sp, 18.sp, FontWeight.Normal)
                        val columns = block.rows.maxOfOrNull { it.size } ?: 0
                        val widths = remember(block.rows, density, c.accent, c.t3, c.codeBg) {
                            List(columns) { col ->
                                val px = block.rows.mapIndexed { index, cells ->
                                    val cell = cells.getOrNull(col) ?: return@mapIndexed 0
                                    measurer.measure(inlineMarkdownOf(cell, c.accent, c.t3, c.codeBg), if (index == 0) headStyle else cellStyle, softWrap = false).size.width
                                }.maxOrNull() ?: 0
                                with(density) { px.toDp() }.coerceIn(64.dp, 220.dp) + 1.dp
                            }
                        }
                        Column(Modifier.widthIn(min = cardWidth).width(androidx.compose.foundation.layout.IntrinsicSize.Max)) {
                            block.rows.forEachIndexed { index, cells ->
                                Row(
                                    Modifier.fillMaxWidth().then(if (index == 0) Modifier.background(c.s2) else Modifier)
                                        .drawBehind { if (index > 0) drawRect(c.line, size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx())) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    cells.forEachIndexed { col, cell ->
                                        Text(
                                            inlineMarkdown(cell, color), style = if (index == 0) headStyle else cellStyle,
                                            color = if (index == 0) c.t2 else color, modifier = Modifier.width(widths.getOrElse(col) { 64.dp }),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                is MarkdownBlock.Quote -> Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(c.s3))
                    Text(inlineMarkdown(block.text, color), style = bodyTextStyle(), color = c.t2, modifier = Modifier.padding(start = 12.dp))
                }
                is MarkdownBlock.Alert -> AlertBlock(block.kind, block.body, color)
                is MarkdownBlock.Math -> MathBlock(block.tex)
            }
        }
    }
}

@Composable
private fun AlertBlock(kind: MarkdownAlertKind, body: String, textColor: Color) {
    val c = com.dsh.core.designsystem.Dsh.colors
    val (accent, softBg, icon, labelRes) = when (kind) {
        MarkdownAlertKind.NOTE -> AlertStyle(c.accent, c.accentSoft, com.dsh.core.designsystem.DshGlyphs.Info, R.string.md_alert_note)
        MarkdownAlertKind.TIP -> AlertStyle(c.ok, c.okSoft, com.dsh.core.designsystem.DshGlyphs.Spark, R.string.md_alert_tip)
        MarkdownAlertKind.IMPORTANT -> AlertStyle(c.accent, c.accentSoft, com.dsh.core.designsystem.DshGlyphs.Bolt, R.string.md_alert_important)
        MarkdownAlertKind.WARNING -> AlertStyle(c.warn, c.warnSoft, com.dsh.core.designsystem.DshGlyphs.Alert, R.string.md_alert_warning)
        MarkdownAlertKind.CAUTION -> AlertStyle(c.danger, c.dangerSoft, com.dsh.core.designsystem.DshGlyphs.Shield, R.string.md_alert_caution)
    }
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .height(androidx.compose.foundation.layout.IntrinsicSize.Min)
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
                androidx.compose.material3.Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(labelRes),
                    style = ckBody(13.5.sp, 18.sp, FontWeight.SemiBold),
                    color = accent,
                )
            }
            if (body.isNotBlank()) {
                Text(
                    text = inlineMarkdown(body, textColor),
                    style = bodyTextStyle(),
                    color = textColor,
                )
            }
        }
    }
}

private data class AlertStyle(
    val accent: Color,
    val softBg: Color,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val labelRes: Int,
)

@Composable
private fun MathBlock(tex: String) {
    val c = com.dsh.core.designsystem.Dsh.colors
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
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                            openInCanvas(CanvasArtifact(kind = "latex", code = tex, title = "LaTeX"))
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    androidx.compose.material3.Icon(com.dsh.core.designsystem.DshGlyphs.Eye, null, tint = c.accent, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.markdown_open_canvas), style = ckBody(13.sp, 16.sp, FontWeight.Medium), color = c.accent)
                }
            }
            ChatIconBtn(com.dsh.core.designsystem.DshGlyphs.Copy, stringResource(R.string.markdown_copy), tint = c.t2, iconSize = 18.dp) {
                (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("math", tex))
                android.widget.Toast.makeText(ctx, copied, android.widget.Toast.LENGTH_SHORT).show()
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
private fun CodeBlock(code: String, lang: String = "") {
    val c = com.dsh.core.designsystem.Dsh.colors
    val ctx = LocalContext.current
    val size = com.dsh.core.designsystem.LocalCodeFontSize.current - 0.5f
    // Пределы как в «Файлах» (G-16): строка до MAX_CODE_LINE символов, не больше MAX_CODE_LINES строк —
    // минифицированный JS в ответе не рисуется текстом шире предела Compose. «Копировать» берёт блок целиком.
    val allLines = remember(code) { code.lines() }
    val lines = remember(allLines) { allLines.take(MAX_CODE_LINES).map { if (it.length > MAX_CODE_LINE) it.take(MAX_CODE_LINE) + "…" else it } }
    val diff = remember(code) { lines.count { it.startsWith("+") || it.startsWith("-") } >= lines.size / 2 && lines.any { it.startsWith("@@") || it.startsWith("+") } }
    // Подсветка как в «Файлах» — у блоков с языком (не у диффа и не у огромных блоков).
    val painted = remember(lines, lang, diff, c) {
        if (lang.isEmpty() || diff || code.length > 50_000) null
        else lines.map { com.dsh.core.designsystem.highlightCode(listOf(it), com.dsh.core.designsystem.codeLangExt(lang), c) }
    }
    val shape = RoundedCornerShape(16.dp)
    val runInTerminal = LocalRunInTerminal.current
    val openInCanvas = LocalOpenInCanvas.current
    val normalizedLang = lang.trim().lowercase()
    val copied = stringResource(R.string.markdown_copied)
    Column(Modifier.fillMaxWidth().clip(shape).background(c.termBg).border(1.dp, c.line, shape)) {
        // `.mc-head`: язык, «В терминал» (команды оболочки), «Canvas» (HTML/SVG/Mermaid/TeX), «Копировать».
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(lang.ifEmpty { stringResource(R.string.markdown_code) }, style = ckMono(12.sp, 16.sp), color = c.t3, maxLines = 1, modifier = Modifier.weight(1f))
            if (openInCanvas != null && normalizedLang in CANVAS_LANGS) {
                Row(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                            openInCanvas(CanvasArtifact(kind = normalizedLang, code = code, title = lang.ifBlank { "Canvas" }))
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    androidx.compose.material3.Icon(com.dsh.core.designsystem.DshGlyphs.Eye, null, tint = c.accent, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.markdown_open_canvas), style = ckBody(13.sp, 16.sp, FontWeight.Medium), color = c.accent)
                }
            }
            if (runInTerminal != null && normalizedLang in SHELL_LANGS) {
                Row(
                    Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).clickable(role = androidx.compose.ui.semantics.Role.Button) { runInTerminal(code) }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    androidx.compose.material3.Icon(com.dsh.core.designsystem.DshGlyphs.Term, null, tint = c.t2, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.markdown_to_terminal), style = ckBody(13.sp, 16.sp, androidx.compose.ui.text.font.FontWeight.Medium), color = c.t2)
                }
            }
            ChatIconBtn(com.dsh.core.designsystem.DshGlyphs.Copy, stringResource(R.string.markdown_copy), tint = c.t2, iconSize = 18.dp) {
                (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("code", code))
                android.widget.Toast.makeText(ctx, copied, android.widget.Toast.LENGTH_SHORT).show()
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
                        textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(38.dp).padding(end = 12.dp),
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

/** Языки блоков кода, которые можно подставить в терминал. */
private val SHELL_LANGS = setOf("bash", "sh", "shell", "zsh", "console")

/** Языки блоков кода, которые можно открыть в изолированном `:browser` Live Canvas. */
internal val CANVAS_LANGS = setOf("html", "htm", "svg", "mermaid", "mmd", "latex", "math", "tex", "katex")

/** Артефакт из блока ответа для показа в изолированном `:browser` Live Canvas. */
data class CanvasArtifact(val kind: String, val code: String, val title: String = "")

/** «В терминал» для блоков кода оболочки: открыть терминал с командой в поле ввода; null — терминала нет. */
val LocalRunInTerminal = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/** «Открыть в Canvas» для HTML/SVG/Mermaid/TeX блоков; null — просмотр Canvas недоступен. */
val LocalOpenInCanvas = androidx.compose.runtime.staticCompositionLocalOf<((CanvasArtifact) -> Unit)?> { null }

private const val MAX_CODE_LINES = 400
private const val MAX_CODE_LINE = 2000

/** Типы GFM Alerts (`> [!NOTE]`, `> [!TIP]`, `> [!IMPORTANT]`, `> [!WARNING]`, `> [!CAUTION]`). */
internal enum class MarkdownAlertKind {
    NOTE,
    TIP,
    IMPORTANT,
    WARNING,
    CAUTION,
}

/** Поддерживаемые блоки Markdown. */
internal sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class ListItem(
        val marker: String,
        val text: String,
        val depth: Int = 0,
        /** Отметка пункта задачи; null — обычный пункт списка. */
        val checked: Boolean? = null,
    ) : MarkdownBlock
    data class Code(val code: String, val lang: String = "") : MarkdownBlock
    data class Table(val rows: List<List<String>>) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class Alert(val kind: MarkdownAlertKind, val body: String) : MarkdownBlock
    data class Math(val tex: String) : MarkdownBlock
}

/** Отметка задачи `- [x]`: квадрат 16 dp, отмечено — акцентом. */
@Composable
private fun ChecklistBox(checked: Boolean) {
    val c = com.dsh.core.designsystem.Dsh.colors
    val shape = RoundedCornerShape(5.dp)
    Box(
        Modifier.size(16.dp).clip(shape).background(if (checked) c.accent else Color.Transparent).border(1.5.dp, if (checked) c.accent else c.t3, shape),
        contentAlignment = Alignment.Center,
    ) { if (checked) androidx.compose.material3.Icon(com.dsh.core.designsystem.DshGlyphs.Check, null, tint = c.onAccent, modifier = Modifier.size(11.dp)) }
}

private val headingRegex = Regex("^(#{1,6})\\s+(.*)$")
private val listRegex = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$")
private val taskRegex = Regex("^\\[([ xX])]\\s+(.*)$")
private val tableSeparatorRegex = Regex("^\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)+\\|?$")
private val singleColTableSeparatorRegex = Regex("^\\|\\s*:?-{2,}:?\\s*\\|$")
private val fenceOpenRegex = Regex("^\\s*(`{3,}|~{3,})(.*)$")
private val gfmAlertRegex = Regex("^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\\s*(.*)$", RegexOption.IGNORE_CASE)

private fun isTableSeparator(line: String): Boolean {
    val t = line.trim()
    return tableSeparatorRegex.matches(t) || singleColTableSeparatorRegex.matches(t)
}

/** Разделить строку таблицы GFM по неэкранированным `|`, сохраняя `\|` внутри ячейки. */
internal fun splitTableCells(line: String): List<String> {
    var s = line.trim()
    if (s.startsWith("|")) s = s.substring(1)
    if (s.endsWith("|") && !s.endsWith("\\|")) s = s.dropLast(1)
    val cells = mutableListOf<String>()
    val cur = StringBuilder()
    var i = 0
    while (i < s.length) {
        if (s[i] == '\\' && i + 1 < s.length && s[i + 1] == '|') {
            cur.append('|')
            i += 2
        } else if (s[i] == '|') {
            cells += cur.toString().trim()
            cur.setLength(0)
            i += 1
        } else {
            cur.append(s[i])
            i += 1
        }
    }
    cells += cur.toString().trim()
    return cells
}

private fun isTableHeaderCandidate(line: String, nextLine: String): Boolean {
    val t = line.trim()
    if (!t.contains('|')) return false
    return isTableSeparator(nextLine)
}

/** Разбить Markdown на блоки; незнакомое — абзацем, чтобы текст не пропал. */
internal fun parseMarkdownBlocks(text: String): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val lines = text.replace("\r\n", "\n").split("\n")
    var index = 0
    val paragraph = StringBuilder()
    fun flushParagraph() {
        val value = paragraph.toString().trim()
        if (value.isNotEmpty()) {
            blocks += MarkdownBlock.Paragraph(value)
        }
        paragraph.setLength(0)
    }
    while (index < lines.size) {
        val line = lines[index]
        val trimmed = line.trim()
        val fence = fenceOpenRegex.find(line)
        when {
            fence != null -> {
                flushParagraph()
                val marker = fence.groupValues[1]
                val fenceChar = marker[0]
                val fenceLen = marker.length
                val info = fence.groupValues[2].trim().substringBefore(' ').lowercase()
                val code = StringBuilder()
                index += 1
                while (index < lines.size) {
                    val candidate = lines[index].trim()
                    val isClosing = candidate.length >= fenceLen && candidate.all { it == fenceChar }
                    if (isClosing) break
                    code.appendLine(lines[index])
                    index += 1
                }
                blocks += MarkdownBlock.Code(code.toString().trimEnd(), info)
            }
            headingRegex.matches(trimmed) -> {
                flushParagraph()
                val match = headingRegex.find(trimmed)!!
                blocks += MarkdownBlock.Heading(
                    level = match.groupValues[1].length,
                    text = match.groupValues[2].trim(),
                )
            }
            trimmed == "$$" || (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length > 4) -> {
                flushParagraph()
                if (trimmed.length > 4 && trimmed.startsWith("$$") && trimmed.endsWith("$$")) {
                    blocks += MarkdownBlock.Math(trimmed.substring(2, trimmed.length - 2).trim())
                } else {
                    val math = StringBuilder()
                    index += 1
                    while (index < lines.size && lines[index].trim() != "$$") {
                        math.appendLine(lines[index])
                        index += 1
                    }
                    blocks += MarkdownBlock.Math(math.toString().trim())
                }
            }
            trimmed.startsWith(">") -> {
                flushParagraph()
                val quoteLines = mutableListOf<String>()
                while (index < lines.size && lines[index].trim().startsWith(">")) {
                    quoteLines += lines[index].trim().removePrefix(">").trimStart()
                    index += 1
                }
                val alertMatch = quoteLines.firstOrNull()?.trim()?.let { gfmAlertRegex.matchEntire(it) }
                if (alertMatch != null) {
                    val kind = MarkdownAlertKind.valueOf(alertMatch.groupValues[1].uppercase())
                    val firstRest = alertMatch.groupValues[2].trim()
                    val tail = quoteLines.drop(1).joinToString("\n").trim()
                    val body = listOf(firstRest, tail).filter { it.isNotEmpty() }.joinToString("\n")
                    blocks += MarkdownBlock.Alert(kind = kind, body = body)
                } else {
                    blocks += MarkdownBlock.Quote(quoteLines.joinToString("\n").trim())
                }
                continue
            }
            index + 1 < lines.size && isTableHeaderCandidate(line, lines[index + 1]) -> {
                flushParagraph()
                val rawRows = mutableListOf<List<String>>()
                rawRows += splitTableCells(line)
                index += 2 // пропускаем строку-разделитель
                while (index < lines.size) {
                    val rowLine = lines[index].trim()
                    if (rowLine.isEmpty() || !rowLine.contains('|')) break
                    if (!isTableSeparator(rowLine)) {
                        rawRows += splitTableCells(rowLine)
                    }
                    index += 1
                }
                val maxCols = rawRows.maxOfOrNull { it.size } ?: 0
                val normalized = rawRows.map { row ->
                    if (row.size >= maxCols) row else row + List(maxCols - row.size) { "" }
                }
                blocks += MarkdownBlock.Table(normalized)
                continue
            }
            listRegex.matches(line) -> {
                flushParagraph()
                val match = listRegex.find(line)!!
                val indent = match.groupValues[1].length
                val depth = (indent / 2).coerceIn(0, 3)
                val rawMarker = match.groupValues[2]
                var itemText = match.groupValues[3].trim()
                // Список задач: - [ ] / - [x]
                val task = taskRegex.find(itemText)
                val checked = task?.let {
                    it.groupValues[1].equals("x", ignoreCase = true)
                }
                val marker = if (rawMarker.first().isDigit()) rawMarker else "•"
                if (task != null) itemText = task.groupValues[2].trim()
                blocks += MarkdownBlock.ListItem(
                    marker = marker,
                    text = itemText,
                    depth = depth,
                    checked = checked,
                )
            }
            trimmed.isEmpty() -> flushParagraph()
            else -> {
                if (paragraph.isNotEmpty()) paragraph.append('\n')
                paragraph.append(trimmed)
            }
        }
        index += 1
    }
    flushParagraph()
    return blocks
}

/**
 * Один проход по строке (G-16): раньше на каждый фрагмент — 4 поиска по остатку строки (O(n²)), без `remember`,
 * и при потоке ответа весь текст разбирался заново на каждый токен. При совпадении в одной позиции приоритет —
 * жирный, код, ссылка, курсив (как раньше).
 */
private val inlineRegex = Regex(
    "(\\$\\$[^$]*\\$\\$|\\\\\\([^\\n]*?\\\\\\)|\\\\\\[[^\\n]*?\\\\\\]|(?<![\\\\$A-Za-z0-9_])\\$(?!\\s)(?:[^$\\n]*[^$\\n\\s\\\\]|[^$\\n\\s\\\\])\\$(?![A-Za-z0-9_\\\\]))" +
        "|\\*\\*([^*]+)\\*\\*" +
        "|`([^`]+)`" +
        "|\\[([^\\]]+)]\\(((?:[^()\\s]|\\([^()\\s]*\\))+)\\)" +
        "|(?<!\\*)\\*([^*]+)\\*(?!\\*)" +
        "|(https?://[^\\s<>\"'`\\]\\(\\)]+(?:\\([^\\s<>\"'`\\(\\)]*\\)[^\\s<>\"'`\\]\\(\\)]*)*)",
)

private val currencyProsePrefixRegex = Regex("""^\d+(?:[.,]\d+)?(?:\s+[A-Za-zА-Яа-яЁё]|/[A-Za-z])""")
private val envVarPrefixRegex = Regex("""^[A-Z_][A-Z0-9_]{1,}(?:[\s/]|$)""")

internal fun isLikelyInlineDollarMath(inner: String): Boolean {
    if (inner.isBlank()) return false
    if (currencyProsePrefixRegex.containsMatchIn(inner)) return false
    if (envVarPrefixRegex.containsMatchIn(inner)) return false
    return true
}

private fun trimTrailingUrlPunctuation(raw: String): Pair<String, String> {
    var end = raw.length
    while (end > 0 && raw[end - 1] in charArrayOf('.', ',', ';', ':', '!', '?')) {
        end--
    }
    return raw.substring(0, end) to raw.substring(end)
}

/** Строчные стили: жирный, код, ссылка, курсив. Разбор запоминается по тексту и цветам. */
@Composable
private fun inlineMarkdown(source: String, color: Color): AnnotatedString {
    val c = com.dsh.core.designsystem.Dsh.colors
    val ctx = LocalContext.current
    return remember(source, c.accent, c.t3, c.codeBg) {
        inlineMarkdownOf(source, c.accent, c.t3, c.codeBg) { url -> openHttpLink(ctx, url) }
    }
}

/**
 * Разбор строчной разметки. Ссылка `[текст](url)` и автоссылка `https://…` (G-31) нажимаются, только если это http(s);
 * другие схемы (`javascript:`, `intent:`, `file:`) — просто текст.
 */
internal fun inlineMarkdownOf(
    source: String,
    accent: Color,
    muted: Color,
    codeBg: Color,
    onLink: (String) -> Unit = {},
): AnnotatedString = buildAnnotatedString {
    var last = 0
    for (m in inlineRegex.findAll(source)) {
        append(source, last, m.range.first)
        val g = m.groups
        when {
            g[1] != null -> {
                val rawMath = g[1]!!.value
                val isDisplay = rawMath.startsWith("$$") || rawMath.startsWith("\\[")
                val isSingleDollar = rawMath.startsWith("$") && !rawMath.startsWith("$$")
                val inner = TexUnicodeFallback.stripDelimiters(rawMath)
                val validInline = !isSingleDollar || isLikelyInlineDollarMath(inner)
                if (isDisplay || (validInline && TexUnicodeFallback.hasTexConstructs(inner))) {
                    withStyle(
                        SpanStyle(
                            fontFamily = com.dsh.core.designsystem.DshFonts.mono,
                            fontSize = 13.5.sp,
                            background = codeBg,
                        ),
                    ) { append("\u2009" + TexUnicodeFallback.render(inner) + "\u2009") }
                } else {
                    append(rawMath)
                }
            }
            g[2] != null -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(g[2]!!.value) }
            // `.msg-ai code`: моноширинный 13,5 на фоне кода.
            g[3] != null -> withStyle(
                SpanStyle(fontFamily = com.dsh.core.designsystem.DshFonts.mono, fontSize = 13.5.sp, background = codeBg),
            ) { append("\u2009" + g[3]!!.value + "\u2009") }
            g[4] != null -> {
                val label = g[4]!!.value
                val url = g[5]!!.value
                val host = webLinkHost(url)
                if (host == null) {
                    withStyle(SpanStyle(color = accent)) { append(label) }
                } else {
                    withLink(
                        androidx.compose.ui.text.LinkAnnotation.Clickable(
                            tag = url,
                            styles = androidx.compose.ui.text.TextLinkStyles(SpanStyle(color = accent)),
                            linkInteractionListener = { onLink(url) },
                        ),
                    ) { append(label) }
                    if (!label.contains(host, ignoreCase = true)) withStyle(SpanStyle(color = muted)) { append(" ($host)") }
                }
            }
            g[6] != null -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[6]!!.value) }
            g[7] != null -> {
                val (cleanUrl, trailing) = trimTrailingUrlPunctuation(g[7]!!.value)
                val host = webLinkHost(cleanUrl)
                if (host == null) {
                    append(g[7]!!.value)
                } else {
                    withLink(
                        androidx.compose.ui.text.LinkAnnotation.Clickable(
                            tag = cleanUrl,
                            styles = androidx.compose.ui.text.TextLinkStyles(SpanStyle(color = accent)),
                            linkInteractionListener = { onLink(cleanUrl) },
                        ),
                    ) { append(cleanUrl) }
                    append(trailing)
                }
            }
        }
        last = m.range.last + 1
    }
    append(source, last, source.length)
}

/** Домен http(s)-ссылки; другая схема или битый адрес — null (ссылка не нажимается). */
internal fun webLinkHost(url: String): String? = runCatching {
    val uri = java.net.URI(url)
    uri.host?.takeIf { uri.scheme?.lowercase() in setOf("http", "https") && it.isNotBlank() }?.removePrefix("www.")
}.getOrNull()

private fun openHttpLink(context: android.content.Context, url: String) {
    if (webLinkHost(url) == null) return
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
