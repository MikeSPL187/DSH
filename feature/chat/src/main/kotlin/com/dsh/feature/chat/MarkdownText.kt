package com.dsh.feature.chat

import android.os.Trace
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.LocalConversationFontSize
import com.dsh.core.model.CitationSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Компактный Markdown (мобильное подмножество).
 *
 * Заголовки (#~######), маркированные и нумерованные списки, блоки кода, таблицы, цитаты,
 * GFM alerts, блоки формул TeX и кликабельные сноски `[1]`.
 */
@Composable
internal fun bodyTextStyle(): TextStyle {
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

/** Языки блоков кода, которые можно открыть в изолированном `:browser` Live Canvas. */
internal val CANVAS_LANGS = setOf("html", "htm", "svg", "mermaid", "mmd", "latex", "math", "tex", "katex")

/** Артефакт из блока ответа для показа в изолированном `:browser` Live Canvas. */
data class CanvasArtifact(val kind: String, val code: String, val title: String = "")

/** «В терминал» для блоков кода оболочки: открыть терминал с командой в поле ввода; null — терминала нет. */
val LocalRunInTerminal = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** «Открыть в Canvas» для HTML/SVG/Mermaid/TeX блоков; null — просмотр Canvas недоступен. */
val LocalOpenInCanvas = staticCompositionLocalOf<((CanvasArtifact) -> Unit)?> { null }

/** Открытие http(s)-ссылок внутри изолированного `:browser` (`BrowserActivity`); null — системный браузер. */
val LocalOpenWebUrl = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Активный поисковый запрос в чате для мягкой подсветки совпадений в сообщениях. */
val LocalSearchHighlightQuery = staticCompositionLocalOf { "" }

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
        val checked: Boolean? = null,
    ) : MarkdownBlock
    data class Code(val code: String, val lang: String = "") : MarkdownBlock
    data class Table(val rows: List<List<String>>) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class Alert(val kind: MarkdownAlertKind, val body: String) : MarkdownBlock
    data class Math(val tex: String) : MarkdownBlock
}

/** Ответ агента в Markdown: абзацы, заголовки, списки, задачи, цитаты, таблицы, блоки кода и сноски. */
@Composable
fun MarkdownMessageText(
    text: String,
    color: Color = Dsh.colors.t1,
    citations: List<CitationSource> = emptyList(),
    onCitationClick: ((CitationSource) -> Unit)? = null,
) {
    val c = Dsh.colors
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
            Trace.beginSection("DSH.Markdown.parse")
            try {
                parseMarkdownBlocks(text).also { MarkdownParseCache.put(text, it) }
            } finally {
                Trace.endSection()
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> Text(
                    text = inlineMarkdown(block.text, color, citations, onCitationClick),
                    style = ckDisplay(when (block.level) { 1 -> 21.sp; 2 -> 19.sp; 3 -> 17.sp; else -> 16.sp }),
                    color = color,
                    modifier = Modifier.padding(top = 4.dp),
                )
                is MarkdownBlock.Paragraph -> Text(
                    text = inlineMarkdown(block.text, color, citations, onCitationClick),
                    style = bodyTextStyle(),
                    color = color,
                )
                is MarkdownBlock.ListItem -> Row(
                    modifier = Modifier.fillMaxWidth().padding(start = (16 * block.depth).dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    val lh = with(LocalDensity.current) { bodyTextStyle().lineHeight.toDp() }
                    Box(Modifier.width(18.dp).height(lh), contentAlignment = Alignment.Center) {
                        if (block.checked != null) ChecklistBox(block.checked)
                        else Text(block.marker, style = bodyTextStyle(), color = c.t3)
                    }
                    Text(
                        text = inlineMarkdown(block.text, color, citations, onCitationClick),
                        style = bodyTextStyle(),
                        color = if (block.checked == true) c.t3 else color,
                        modifier = Modifier.weight(1f),
                    )
                }
                is MarkdownBlock.Code -> CodeBlock(block.code, block.lang)
                is MarkdownBlock.Table -> MarkdownTable(block.rows, color, citations, onCitationClick)
                is MarkdownBlock.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(c.s3))
                    Text(
                        text = inlineMarkdown(block.text, color, citations, onCitationClick),
                        style = bodyTextStyle(),
                        color = c.t2,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
                is MarkdownBlock.Alert -> AlertBlock(block.kind, block.body, color, citations, onCitationClick)
                is MarkdownBlock.Math -> MathBlock(block.tex)
            }
        }
    }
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
                index += 2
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
                val task = taskRegex.find(itemText)
                val checked = task?.let { it.groupValues[1].equals("x", ignoreCase = true) }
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
