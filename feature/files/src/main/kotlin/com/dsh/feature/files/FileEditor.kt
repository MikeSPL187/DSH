package com.dsh.feature.files

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** Правка файла: что открыто, текст в поле и сохранённая версия; «не сохранено» — когда они разошлись. */
@Stable
internal class FileEditor {
    var path by mutableStateOf<String?>(null)
    var doc by mutableStateOf<EditDoc?>(null)
    var value by mutableStateOf(TextFieldValue(""))
    var problem by mutableStateOf<EditProblem?>(null)
    var saving by mutableStateOf(false)
    var diagnostics by mutableStateOf<List<EditorDiagnostic>>(emptyList())
    var jumpVersion by mutableIntStateOf(0)
        private set
    val dirty: Boolean get() = doc != null && value.text != doc?.text

    // История: шаг — слово у курсора (пауза [STEP_MS], пробел перед точкой правки или прыжок курсора);
    // ограничена и числом шагов [MAX_HISTORY], и бюджетом памяти [MAX_UNDO_BYTES] (8 МБ).
    private val undoStack = androidx.compose.runtime.mutableStateListOf<TextFieldValue>()
    private val redoStack = androidx.compose.runtime.mutableStateListOf<TextFieldValue>()
    private var undoBytes = 0L
    private var redoBytes = 0L
    private var lastEdit = 0L
    private var lastEditPos = -1
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    internal val historyBytes: Long get() = undoBytes + redoBytes
    internal val undoCount: Int get() = undoStack.size

    fun reset(p: String) {
        path = p; doc = null; value = TextFieldValue(""); problem = null; saving = false
        findOpen = false; pendingFind = null; pendingFindLine = null; pendingJump = null; seekVersion = 0; jumpVersion = 0
        diagnostics = emptyList(); clearHistory()
    }

    /** Открыть из поиска по проекту: после загрузки — «Найти» с [query] и выделенным совпадением у [offset]. */
    fun findAt(query: String, offset: Int) {
        pendingFindLine = null
        pendingFind = query to offset
    }

    /**
     * Открыть из поиска по проекту по 1-based номеру строки [line] и (опционально) 0-based UTF-16 [colStart].
     * Корректно работает для Unicode-файлов, где байтовый `absolute_offset` из ripgrep отличается от UTF-16 индекса.
     */
    fun findAtLine(query: String, line: Int, colStart: Int = -1, snippet: String = "", snippetStart: Int = 0) {
        pendingFind = null
        pendingFindLine = PendingLineFind(query, line, colStart, snippet, snippetStart)
    }

    private data class PendingLineFind(
        val query: String,
        val line: Int,
        val colStart: Int,
        val snippet: String,
        val snippetStart: Int,
    )

    private var pendingFind: Pair<String, Int>? = null
    private var pendingFindLine: PendingLineFind? = null
    private var pendingJump: Pair<Int, Int>? = null

    /** Запланировать переход к `(line, col)` сразу после загрузки файла. */
    fun jumpToAfterLoad(line: Int, col: Int = 1) {
        pendingJump = line to col
    }

    /** Перейти курсором и прокруткой к 1-based `(line, col)`. */
    fun jumpTo(line: Int, col: Int = 1) {
        val offset = offsetForLineCol(value.text, line, col)
        value = value.copy(selection = TextRange(offset))
        jumpVersion++
    }

    private fun clearHistory() {
        undoStack.clear(); redoStack.clear()
        undoBytes = 0L; redoBytes = 0L
        lastEdit = 0L; lastEditPos = -1
    }

    fun load(file: File, root: File) {
        applyLoaded(openForEdit(file, root))
    }

    /** Загрузить файл с диска на Dispatchers.IO и применить состояние строго на Dispatchers.Main. */
    suspend fun loadAsync(file: File, root: File) {
        val loaded = withContext(Dispatchers.IO) { openForEdit(file, root) }
        withContext(Dispatchers.Main) { applyLoaded(loaded) }
    }

    private fun applyLoaded(result: Result<EditDoc>) {
        result
            .onSuccess {
                doc = it; value = TextFieldValue(it.text); problem = null; clearHistory()
                pendingFind?.let { (q, at) ->
                    pendingFind = null
                    query = q; findOpen = true
                    value = value.copy(selection = TextRange(at.coerceIn(0, it.text.length)))
                    seek(0)
                }
                pendingFindLine?.let { target ->
                    pendingFindLine = null
                    query = target.query; findOpen = true
                    val at = resolveLineMatchOffset(
                        text = it.text,
                        line = target.line,
                        colStart = target.colStart,
                        query = target.query,
                        snippet = target.snippet,
                        snippetStart = target.snippetStart,
                    )
                    value = value.copy(selection = TextRange(at.coerceIn(0, it.text.length)))
                    seek(0)
                }
                pendingJump?.let { (ln, cl) ->
                    pendingJump = null
                    jumpTo(ln, cl)
                }
            }
            .onFailure { problem = (it as? EditException)?.problem ?: EditProblem.UNREADABLE }
    }

    /** Новое значение поля: при смене текста — шаг истории (только движение курсора историю не трогает). */
    fun change(next: TextFieldValue, now: Long = System.currentTimeMillis()) {
        val prev = value
        if (next.text != prev.text) snapshot(prev, next, force = false, now = now)
        value = next
    }

    private fun snapshot(prev: TextFieldValue, next: TextFieldValue?, force: Boolean, now: Long) {
        val editPos = if (next != null) commonPrefixLen(prev.text, next.text) else -1
        val boundaryBeforeEdit = next != null && editPos > 0 &&
            prev.text[editPos - 1].isWhitespace() &&
            !(next.text.length > prev.text.length && editPos < next.text.length && next.text[editPos].isWhitespace())
        val jumped = next != null && lastEditPos >= 0 && kotlin.math.abs(editPos - lastEditPos) > 1
        if (force || undoStack.isEmpty() || now - lastEdit > STEP_MS || boundaryBeforeEdit || jumped) {
            undoStack.add(prev)
            undoBytes += snapshotBytes(prev)
            trimUndo()
        }
        redoStack.clear()
        redoBytes = 0L
        lastEdit = now
        lastEditPos = if (next != null) editPos + (next.text.length - prev.text.length).coerceAtLeast(0) else -1
    }

    private fun trimUndo() {
        while ((undoBytes + redoBytes > MAX_UNDO_BYTES || undoStack.size > MAX_HISTORY) && undoStack.size > 1) {
            undoBytes -= snapshotBytes(undoStack.removeAt(0))
        }
    }

    private fun trimRedo() {
        while ((undoBytes + redoBytes > MAX_UNDO_BYTES || redoStack.size > MAX_HISTORY) && redoStack.size > 1) {
            redoBytes -= snapshotBytes(redoStack.removeAt(0))
        }
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.add(value)
        redoBytes += snapshotBytes(value)
        val restored = undoStack.removeAt(undoStack.lastIndex)
        undoBytes -= snapshotBytes(restored)
        trimRedo()
        value = restored
        lastEdit = 0L
        lastEditPos = -1
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.add(value)
        undoBytes += snapshotBytes(value)
        val restored = redoStack.removeAt(redoStack.lastIndex)
        redoBytes -= snapshotBytes(restored)
        trimUndo()
        value = restored
        lastEdit = 0L
        lastEditPos = -1
    }

    /** Вставить [text] вместо выделения (отдельный шаг истории), курсор — после вставки. */
    fun insert(text: String) {
        val v = value
        val s = minOf(v.selection.start, v.selection.end)
        val e = maxOf(v.selection.start, v.selection.end)
        val next = TextFieldValue(v.text.substring(0, s) + text + v.text.substring(e), TextRange(s + text.length))
        snapshot(v, next, force = true, now = System.currentTimeMillis())
        value = next
    }

    // ── Найти и заменить ──
    var findOpen by mutableStateOf(false)
    var query by mutableStateOf("")
    var replacement by mutableStateOf("")
    /** Номер текущего совпадения; −1 — нет. */
    var current by mutableStateOf(-1)
    /** Счётчик переходов к совпадению: заставляет экран прокрутить редактор к выделенному месту. */
    var seekVersion by mutableIntStateOf(0)
        private set

    private var cachedMatchText: String? = null
    private var cachedMatchQuery: String? = null
    private var cachedMatches: List<Int> = emptyList()
    internal var matchComputations: Int = 0
        private set

    val matches: List<Int>
        get() {
            val text = value.text
            val q = query
            if ((text === cachedMatchText || text == cachedMatchText) && (q === cachedMatchQuery || q == cachedMatchQuery)) {
                return cachedMatches
            }
            matchComputations++
            return findAll(text, q).also {
                cachedMatchText = text
                cachedMatchQuery = q
                cachedMatches = it
            }
        }

    /** Открыть поиск: выделенное слово (в одну строку) становится запросом. */
    fun openFind() {
        val v = value
        val sel = v.text.substring(minOf(v.selection.start, v.selection.end), maxOf(v.selection.start, v.selection.end))
        if (sel.isNotEmpty() && '\n' !in sel) query = sel
        findOpen = true
        seek(0)
    }

    /** К совпадению: [move] = 0 — первое от курсора, ±1 — следующее/предыдущее по кругу; выделяет его. */
    fun seek(move: Int) {
        val m = matches
        if (m.isEmpty()) { current = -1; return }
        current = if (move == 0) m.indexOfFirst { it >= minOf(value.selection.start, value.selection.end) }.let { if (it < 0) 0 else it }
        else ((if (current < 0) 0 else current) + move + m.size) % m.size
        val at = m[current]
        value = value.copy(selection = TextRange(at, at + query.length))
        seekVersion++
    }

    fun replaceCurrent() {
        val m = matches
        if (m.isEmpty()) return
        val at = m[current.coerceIn(0, m.lastIndex)]
        val t = value.text
        val next = TextFieldValue(t.substring(0, at) + replacement + t.substring(at + query.length), TextRange(at + replacement.length))
        snapshot(value, next, force = true, now = System.currentTimeMillis())
        value = next
        seek(0)
    }

    /** Заменить все (один шаг отмены); возвращает число замен. */
    fun replaceEverything(): Int {
        val (text, n) = replaceAll(value.text, query, replacement)
        if (n == 0) return 0
        val next = TextFieldValue(text, TextRange(minOf(value.selection.start, text.length)))
        snapshot(value, next, force = true, now = System.currentTimeMillis())
        value = next
        current = -1
        return n
    }

    internal companion object {
        const val STEP_MS = 800L
        const val MAX_HISTORY = 200
        const val MAX_UNDO_BYTES = 8L * 1024L * 1024L

        private fun snapshotBytes(v: TextFieldValue): Long = v.text.length.toLong() * 2L + 64L

        internal fun commonPrefixLen(a: String, b: String): Int {
            val limit = minOf(a.length, b.length)
            var i = 0
            while (i < limit && a[i] == b[i]) i++
            return i
        }

        /**
         * Вычислить UTF-16 смещение совпадения в [text] по 1-based [line] и (если известен) 0-based [colStart].
         * Если [colStart] < 0 (например, из `rg` без отдельного поля колонки), ищет [query] в пределах указанной строки.
         */
        internal fun resolveLineMatchOffset(
            text: String,
            line: Int,
            colStart: Int = -1,
            query: String = "",
            snippet: String = "",
            snippetStart: Int = 0,
        ): Int {
            if (text.isEmpty()) return 0
            val targetLine = line.coerceAtLeast(1)
            var currentLine = 1
            var lineStart = 0
            var i = 0
            while (i < text.length && currentLine < targetLine) {
                if (text[i] == '\n') {
                    currentLine++
                    lineStart = i + 1
                }
                i++
            }
            val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
            if (colStart >= 0) {
                return (lineStart + colStart).coerceIn(lineStart, lineEnd)
            }
            if (query.isNotEmpty()) {
                val lineText = text.substring(lineStart, lineEnd)
                val hits = findAll(lineText, query)
                if (hits.size == 1) return lineStart + hits[0]
                if (hits.size > 1) {
                    val leadContext = snippet.substring(0, snippetStart.coerceIn(0, snippet.length)).removePrefix("…")
                    val matched = if (leadContext.isNotEmpty()) {
                        hits.firstOrNull { h ->
                            val start = (h - leadContext.length).coerceAtLeast(0)
                            lineText.substring(start, h) == leadContext
                        }
                    } else null
                    return lineStart + (matched ?: hits[0])
                }
            }
            return lineStart.coerceIn(0, text.length)
        }
    }
}

/** Клавиши для кода (`.fe-keys`): Tab — 4 пробела. */
private val KEYS = listOf("\t", "{", "}", "(", ")", "[", "]", "<", ">", "=", ";", ":", "\"", "'", "/", "|", "&", "-", "_")

/**
 * Экран правки (`.fe-view`): моноширинное поле с переносом строк, «строка N, столбец M», ряд клавиш для кода.
 * Файл не текст или слишком большой — честное объяснение вместо поля.
 */
@Composable
internal fun EditView(
    file: File,
    root: File,
    editor: FileEditor,
    relativePath: String = file.name,
    codeIntel: FilesCodeIntel? = null,
    onOpenDiagnostics: () -> Unit = {},
    onOpenOutline: () -> Unit = {},
    onGoToDefinition: (line: Int, col: Int) -> Unit = { _, _ -> },
    definitionBusy: Boolean = false,
) {
    val c = Dsh.colors
    LaunchedEffect(file.path) { if (editor.doc == null && editor.problem == null) editor.loadAsync(file, root) }
    Column(Modifier.fillMaxSize().background(c.bg).imePadding().padding(start = 16.dp, end = 16.dp, top = 4.dp)) {
        val problem = editor.problem
        if (problem != null) {
            Text(
                stringResource(
                    when (problem) {
                        EditProblem.TOO_BIG -> R.string.fe_too_big
                        EditProblem.NOT_TEXT -> R.string.fe_not_text
                        EditProblem.UNREADABLE -> R.string.fe_unreadable
                    },
                ),
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.5.sp, lineHeight = 21.sp), color = c.t2,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 24.dp),
            )
            return@Column
        }
        if (editor.findOpen) FindBar(editor)
        var focused by remember { mutableStateOf(false) }
        val edge by animateColorAsState(if (focused) c.accent else c.line, tween(250), label = "fe-edge")
        val shape = RoundedCornerShape(16.dp)
        val label = stringResource(R.string.fe_area)
        // Правку открывают, чтобы печатать: курсор — сразу в поле (как в прототипе).
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        val vScroll = rememberScrollState()
        val syntaxCache = remember { SyntaxHighlightCache() }
        val textMeasurer = rememberTextMeasurer(cacheSize = 128)
        var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
        var viewportHeightPx by remember { mutableIntStateOf(0) }
        val ext = remember(file.path) { file.extension.lowercase() }
        val textContent = editor.value.text
        val lineStarts = remember(textContent) { lineStartOffsetsOf(textContent) }
        val diagnosticSpans = remember(textContent, lineStarts, editor.diagnostics) {
            diagnosticSpansOf(textContent, lineStarts, editor.diagnostics)
        }
        val diagByLine = remember(editor.diagnostics) {
            editor.diagnostics
                .groupBy { (it.line - 1).coerceAtLeast(0) }
                .mapValues { (_, list) -> list.minBy { it.severity.ordinal }.severity }
        }
        val activeQuery = if (editor.findOpen) editor.query else ""
        val activeMatches = if (editor.findOpen) editor.matches else emptyList()
        val visualLook = remember(ext, c, activeQuery, activeMatches, editor.current, syntaxCache, diagnosticSpans) {
            EditorLook(
                ext = ext,
                colors = c,
                query = activeQuery,
                matches = activeMatches,
                current = editor.current,
                syntaxCache = syntaxCache,
                diagnostics = diagnosticSpans,
            )
        }
        val cursorOffset = editor.value.selection.start.coerceIn(0, textContent.length)
        val activeLineIdx = remember(lineStarts, cursorOffset) { lineIndexForOffset(lineStarts, cursorOffset) }
        val col = cursorOffset - lineStarts.getOrElse(activeLineIdx) { 0 } + 1
        val line = activeLineIdx + 1
        val digits = remember(lineStarts.size) { lineStarts.size.toString().length.coerceAtLeast(2) }
        val gutterWidth = (digits * 8 + 20).dp
        val gutterStyle = remember(c) { TextStyle(fontFamily = DshFonts.mono, fontSize = 13.5.sp, lineHeight = 21.sp) }
        val hasWordAtCursor = remember(textContent, cursorOffset) { wordRangeAt(textContent, cursorOffset) != null }
        val lspActiveForFile by produceState(false, codeIntel, relativePath) {
            value = if (codeIntel == null) false
            else withContext(Dispatchers.IO) { codeIntel.supportsDiagnostics(relativePath) }
        }

        LaunchedEffect(editor.doc != null) { if (editor.doc != null) runCatching { focus.requestFocus() } }
        LaunchedEffect(file.path, textContent, editor.doc != null, codeIntel, lspActiveForFile) {
            if (codeIntel == null || editor.doc == null || !lspActiveForFile) {
                editor.diagnostics = emptyList()
                return@LaunchedEffect
            }
            delay(700L)
            val result = runSuspendCatching {
                withContext(Dispatchers.IO) { codeIntel.diagnostics(relativePath, textContent) }
            }.getOrElse { emptyList() }
            editor.diagnostics = result
        }
        LaunchedEffect(editor.seekVersion, layoutResult != null) {
            if (editor.seekVersion <= 0 || !editor.findOpen) return@LaunchedEffect
            val lr = layoutResult ?: return@LaunchedEffect
            val m = editor.matches
            val idx = editor.current
            val layoutLen = lr.layoutInput.text.length
            if (idx !in m.indices || layoutLen == 0) return@LaunchedEffect
            val offset = m[idx].coerceIn(0, layoutLen - 1)
            val box = lr.getBoundingBox(offset)
            val target = (box.top - viewportHeightPx * 0.35f).toInt().coerceIn(0, vScroll.maxValue)
            vScroll.animateScrollTo(target)
        }
        LaunchedEffect(editor.jumpVersion, layoutResult != null) {
            if (editor.jumpVersion <= 0) return@LaunchedEffect
            val lr = layoutResult ?: return@LaunchedEffect
            val layoutLen = lr.layoutInput.text.length
            if (layoutLen == 0) return@LaunchedEffect
            val offset = editor.value.selection.start.coerceIn(0, layoutLen - 1)
            val box = lr.getBoundingBox(offset)
            val target = (box.top - viewportHeightPx * 0.35f).toInt().coerceIn(0, vScroll.maxValue)
            vScroll.animateScrollTo(target)
        }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(shape)
                .background(c.s1)
                .border(1.5.dp, edge, shape)
                .onSizeChanged { viewportHeightPx = it.height },
        ) {
            Row(Modifier.fillMaxSize()) {
                // Полоса номеров строк и маркеров диагностик LSP (только видимые строки).
                Box(
                    Modifier
                        .fillMaxHeight()
                        .width(gutterWidth)
                        .background(c.s2.copy(alpha = 0.45f))
                        .drawBehind {
                            val lr = layoutResult ?: return@drawBehind
                            val topPad = 12.dp.toPx()
                            val rightPad = 7.dp.toPx()
                            val dotRadius = 2.75.dp.toPx()
                            val dotX = 5.5.dp.toPx()
                            val scrollY = vScroll.value.toFloat()
                            val maxOff = lr.layoutInput.text.length
                            for (i in lineStarts.indices) {
                                val off = lineStarts[i].coerceIn(0, maxOff)
                                val visualLine = lr.getLineForOffset(off)
                                val yTop = lr.getLineTop(visualLine) + topPad - scrollY
                                val yBottom = lr.getLineBottom(visualLine) + topPad - scrollY
                                if (yBottom < 0f) continue
                                if (yTop > size.height) break
                                diagByLine[i]?.let { sev ->
                                    val dotColor = when (sev) {
                                        DiagnosticSeverity.ERROR -> c.danger
                                        DiagnosticSeverity.WARNING -> c.warn
                                        DiagnosticSeverity.INFO, DiagnosticSeverity.HINT -> c.accent
                                    }
                                    drawCircle(dotColor, radius = dotRadius, center = Offset(dotX, (yTop + yBottom) / 2f))
                                }
                                val num = (i + 1).toString()
                                val color = if (i == activeLineIdx) c.t1 else c.t3
                                val measured = textMeasurer.measure(num, style = gutterStyle)
                                val x = (size.width - rightPad - measured.size.width).coerceAtLeast(dotX + dotRadius + 2.dp.toPx())
                                drawText(measured, color = color, topLeft = Offset(x, yTop))
                            }
                        },
                )
                Box(Modifier.fillMaxHeight().width(1.dp).background(c.line))
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(vScroll)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    BasicTextField(
                        editor.value, { editor.change(it) },
                        textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.5.sp, lineHeight = 21.sp, color = c.t1),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                        enabled = editor.doc != null,
                        onTextLayout = { layoutResult = it },
                        visualTransformation = visualLook,
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label },
                        decorationBox = { inner ->
                            Box {
                                if (editor.doc != null && editor.value.text.isEmpty()) {
                                    Text(stringResource(R.string.fe_empty), style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.5.sp, lineHeight = 21.sp), color = c.t3)
                                }
                                inner()
                            }
                        },
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.fe_pos, line, col),
                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp),
                color = c.t3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (editor.diagnostics.isNotEmpty() || lspActiveForFile) {
                DiagnosticsBadge(editor.diagnostics, onClick = onOpenDiagnostics)
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val tab = stringResource(R.string.fe_tab)
            HistoryKey(DshGlyphs.Undo, stringResource(R.string.fe_undo), editor.canUndo) { editor.undo() }
            HistoryKey(DshGlyphs.Redo, stringResource(R.string.fe_redo), editor.canRedo) { editor.redo() }
            HistoryKey(DshGlyphs.Search, stringResource(R.string.fe_find_open), editor.doc != null) { if (editor.findOpen) editor.findOpen = false else editor.openFind() }
            ToolChip(DshGlyphs.Tasks, stringResource(R.string.fe_outline), enabled = editor.doc != null, onClick = onOpenOutline)
            if (codeIntel != null) {
                ToolChip(
                    DshGlyphs.Arrow,
                    stringResource(R.string.fe_definition),
                    enabled = editor.doc != null && hasWordAtCursor && !definitionBusy,
                    busy = definitionBusy,
                    onClick = { onGoToDefinition(line, col) },
                )
            }
            KEYS.forEach { k ->
                Box(
                    Modifier.height(40.dp).widthIn(min = 40.dp).clip(RoundedCornerShape(11.dp)).background(c.s2)
                        .clickable(enabled = editor.doc != null, role = Role.Button) { editor.insert(if (k == "\t") "    " else k) }
                        .semantics { if (k == "\t") contentDescription = tab }.padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(if (k == "\t") "⇥" else k, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 14.sp), color = c.t1) }
            }
        }
    }
}

/** Больше — без подсветки синтаксиса в правке. */
private const val HIGHLIGHT_MAX = 50_000

/** Смещения начала каждой логической строки в [text] (минимум `[0]`). */
internal fun lineStartOffsetsOf(text: String): IntArray {
    var lines = 1
    for (i in text.indices) if (text[i] == '\n') lines++
    val out = IntArray(lines)
    var idx = 1
    for (i in text.indices) {
        if (text[i] == '\n') out[idx++] = i + 1
    }
    return out
}

/** Номер логической строки (0-based) для смещения [offset] по массиву [starts]. */
internal fun lineIndexForOffset(starts: IntArray, offset: Int): Int {
    if (starts.isEmpty()) return 0
    var lo = 0
    var hi = starts.lastIndex
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (starts[mid] <= offset) lo = mid else hi = mid - 1
    }
    return lo
}

/**
 * Одноэлементный кэш подсветки синтаксиса редактора: пересчитывается только при изменении текста,
 * расширения или палитры, но не при движении курсора, смене совпадения поиска или скролле.
 */
internal class SyntaxHighlightCache {
    private var cachedText: String? = null
    private var cachedExt: String? = null
    private var cachedColors: com.dsh.core.designsystem.DshColors? = null
    private var cachedResult: androidx.compose.ui.text.AnnotatedString? = null
    internal var computeCount: Int = 0
        private set

    fun getOrHighlight(
        text: androidx.compose.ui.text.AnnotatedString,
        ext: String,
        colors: com.dsh.core.designsystem.DshColors,
    ): androidx.compose.ui.text.AnnotatedString {
        val raw = text.text
        val hit = cachedResult
        if (hit != null && (raw === cachedText || raw == cachedText) && ext == cachedExt && colors == cachedColors) {
            return hit
        }
        computeCount++
        val highlighted = if (raw.length <= HIGHLIGHT_MAX) {
            highlight(raw.split('\n'), ext, colors).takeIf { it.length == raw.length } ?: text
        } else {
            text
        }
        cachedText = raw
        cachedExt = ext
        cachedColors = colors
        cachedResult = highlighted
        return highlighted
    }
}

/**
 * Вид текста в правке: кэшированная подсветка синтаксиса ([highlight] просмотра — текст тот же, меняются только цвета) и
 * совпадения поиска — все мягким акцентом, текущее плотнее. Смещения не меняются.
 */
internal data class EditorLook(
    val ext: String,
    val colors: com.dsh.core.designsystem.DshColors,
    val query: String,
    val matches: List<Int>,
    val current: Int,
    val syntaxCache: SyntaxHighlightCache = SyntaxHighlightCache(),
    val diagnostics: List<DiagnosticSpan> = emptyList(),
) : androidx.compose.ui.text.input.VisualTransformation {
    override fun filter(text: androidx.compose.ui.text.AnnotatedString): androidx.compose.ui.text.input.TransformedText {
        val base = syntaxCache.getOrHighlight(text, ext, colors)
        if ((query.isEmpty() || matches.isEmpty()) && diagnostics.isEmpty()) {
            return androidx.compose.ui.text.input.TransformedText(base, androidx.compose.ui.text.input.OffsetMapping.Identity)
        }
        val b = androidx.compose.ui.text.AnnotatedString.Builder(base)
        diagnostics.forEach { span ->
            val s = span.start.coerceIn(0, text.length)
            val e = span.end.coerceIn(s, text.length)
            if (e > s) {
                val bg = when (span.severity) {
                    DiagnosticSeverity.ERROR -> colors.dangerSoft
                    DiagnosticSeverity.WARNING -> colors.warnSoft
                    DiagnosticSeverity.INFO, DiagnosticSeverity.HINT -> colors.accentSoft.copy(alpha = 0.45f)
                }
                b.addStyle(
                    androidx.compose.ui.text.SpanStyle(
                        background = bg,
                        textDecoration = TextDecoration.Underline,
                    ),
                    s,
                    e,
                )
            }
        }
        if (query.isNotEmpty()) {
            matches.forEachIndexed { i, at ->
                if (at >= 0 && at + query.length <= text.length) {
                    b.addStyle(androidx.compose.ui.text.SpanStyle(background = if (i == current) colors.accent.copy(alpha = 0.45f) else colors.accentSoft), at, at + query.length)
                }
            }
        }
        return androidx.compose.ui.text.input.TransformedText(b.toAnnotatedString(), androidx.compose.ui.text.input.OffsetMapping.Identity)
    }
}

/** `.fe-find`: «Найти» (N из M, ↑ ↓, ✕) и «Заменить на» («Заменить», «Все»). */
@Composable
private fun FindBar(editor: FileEditor) {
    val c = Dsh.colors
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val m = editor.matches
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FindField(editor.query, { editor.query = it; editor.seek(0) }, stringResource(R.string.fe_find), Modifier.weight(1f))
            Text(
                when {
                    editor.query.isEmpty() -> ""
                    m.isEmpty() -> stringResource(R.string.fe_find_none)
                    else -> stringResource(R.string.fe_find_n, editor.current + 1, m.size)
                },
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp), color = if (editor.query.isNotEmpty() && m.isEmpty()) c.danger else c.t3,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.widthIn(min = 44.dp),
            )
            FindIcon(com.dsh.core.designsystem.DshGlyphs.Up, stringResource(R.string.fe_find_prev), m.isNotEmpty()) { editor.seek(-1) }
            FindIcon(com.dsh.core.designsystem.DshGlyphs.Up, stringResource(R.string.fe_find_next), m.isNotEmpty(), rotate = 180f) { editor.seek(1) }
            FindIcon(com.dsh.core.designsystem.DshGlyphs.get("x"), stringResource(R.string.fe_find_close), true) { editor.findOpen = false }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FindField(editor.replacement, { editor.replacement = it }, stringResource(R.string.fe_replace_with), Modifier.weight(1f))
            KBtn(stringResource(R.string.fe_replace), { editor.replaceCurrent() }, kind = BtnKind.Ghost, height = 40.dp, radius = 12.dp, fontSize = 13.5.sp, horizontal = 12.dp, enabled = m.isNotEmpty())
            KBtn(
                stringResource(R.string.fe_replace_all), {
                    val n = editor.replaceEverything()
                    if (n > 0) android.widget.Toast.makeText(ctx, ctx.getString(R.string.fe_replaced, n), android.widget.Toast.LENGTH_SHORT).show()
                },
                kind = BtnKind.Ghost, height = 40.dp, radius = 12.dp, fontSize = 13.5.sp, horizontal = 12.dp, enabled = m.isNotEmpty(),
            )
        }
    }
}

@Composable
private fun FindField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier) {
    val c = Dsh.colors
    var focused by androidx.compose.runtime.remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier.height(40.dp).clip(shape).background(c.s1).border(1.5.dp, if (focused) c.accent else c.line, shape).padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val style = TextStyle(fontFamily = DshFonts.mono, fontSize = 14.sp, color = c.t1)
        if (value.isEmpty()) Text(placeholder, style = style.copy(fontFamily = DshFonts.body, color = c.t3), maxLines = 1)
        BasicTextField(
            value, onChange, singleLine = true, textStyle = style, cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = placeholder },
        )
    }
}

@Composable
private fun FindIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, rotate: Float = 0f, onClick: () -> Unit) {
    val c = Dsh.colors
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Icon(
            icon, null, tint = if (enabled) c.t1 else c.t3.copy(alpha = 0.55f),
            modifier = Modifier.size(18.dp).then(if (rotate != 0f) Modifier.rotate(rotate) else Modifier),
        )
    }
}

/** ↶ / ↷ в ряду клавиш: недоступная — бледная. */
@Composable
private fun HistoryKey(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    Box(
        Modifier.height(40.dp).widthIn(min = 40.dp).clip(RoundedCornerShape(11.dp)).background(c.s2)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label }.padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { androidx.compose.material3.Icon(icon, null, tint = if (enabled) c.t1 else c.t3.copy(alpha = 0.55f), modifier = Modifier.size(18.dp)) }
}

/** Лист «Выйти без сохранения?» (`#sheet-discard`): «Не сохранять» / «Сохранить». */
@Composable
internal fun ColumnScope.EditDiscardSheet(onDrop: () -> Unit, onKeep: () -> Unit) {
    DshSheetTitle(stringResource(R.string.fe_discard_title))
    Text(
        stringResource(R.string.fe_discard_hint), style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, lineHeight = 20.3.sp), color = Dsh.colors.t2,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 16.dp),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KBtn(stringResource(R.string.fe_drop), onDrop, Modifier.weight(1f), kind = BtnKind.Ghost, height = 52.dp, radius = 16.dp, fontSize = 16.sp, horizontal = 10.dp)
        KBtn(stringResource(R.string.fe_save), onKeep, Modifier.weight(1.35f), kind = BtnKind.Primary, height = 52.dp, radius = 16.dp, fontSize = 16.sp)
    }
}

/** Лист «Файл изменился» (`#sheet-feconflict`): «Открыть новый» / «Перезаписать». */
@Composable
internal fun ColumnScope.EditConflictSheet(onReload: () -> Unit, onOverwrite: () -> Unit) {
    DshSheetTitle(stringResource(R.string.fe_conflict_title))
    Text(
        stringResource(R.string.fe_conflict_hint), style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, lineHeight = 20.3.sp), color = Dsh.colors.t2,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 16.dp),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KBtn(stringResource(R.string.fe_reload), onReload, Modifier.weight(1f), kind = BtnKind.Ghost, height = 52.dp, radius = 16.dp, fontSize = 16.sp, horizontal = 10.dp)
        KBtn(stringResource(R.string.fe_overwrite), onOverwrite, Modifier.weight(1.35f), kind = BtnKind.Primary, height = 52.dp, radius = 16.dp, fontSize = 16.sp)
    }
}

/** Кликабельный бейдж диагностик LSP в строке состояния редактора (`>= 40dp` touch target). */
@Composable
fun DiagnosticsBadge(diagnostics: List<EditorDiagnostic>, onClick: () -> Unit) {
    val c = Dsh.colors
    val errors = diagnostics.count { it.severity == DiagnosticSeverity.ERROR }
    val warnings = diagnostics.count { it.severity == DiagnosticSeverity.WARNING }
    val bg = when {
        errors > 0 -> c.dangerSoft
        warnings > 0 -> c.warnSoft
        else -> c.s2
    }
    val ink = when {
        errors > 0 -> c.danger
        warnings > 0 -> c.warn
        else -> c.t2
    }
    val text = if (diagnostics.isEmpty()) {
        stringResource(R.string.fe_diag_none)
    } else {
        stringResource(R.string.fe_diag_summary, errors, warnings)
    }
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = text }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(if (diagnostics.isEmpty()) DshGlyphs.Check else DshGlyphs.Alert, null, tint = ink, modifier = Modifier.size(14.dp))
        Text(text, style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 12.sp), color = ink, maxLines = 1)
    }
}

@Composable
private fun ToolChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val ink = if (enabled) c.t1 else c.t3.copy(alpha = 0.55f)
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .widthIn(min = 40.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(c.s2)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (busy) DshSpinner(color = c.accent, size = 14.dp, stroke = 2.dp)
        else Icon(icon, null, tint = ink, modifier = Modifier.size(16.dp))
        Text(label, style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 12.5.sp), color = ink, maxLines = 1)
    }
}

/** Лист диагностик LSP: строка, уровень и сообщение; нажатие переводит курсор к проблеме. */
@Composable
fun ColumnScope.DiagnosticsSheet(
    diagnostics: List<EditorDiagnostic>,
    onJump: (EditorDiagnostic) -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.fe_diag_title))
    if (diagnostics.isEmpty()) {
        Text(
            stringResource(R.string.fe_diag_none),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.5.sp),
            color = c.t3,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
        )
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.s2),
    ) {
        diagnostics.forEachIndexed { idx, d ->
            if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            val ink = when (d.severity) {
                DiagnosticSeverity.ERROR -> c.danger
                DiagnosticSeverity.WARNING -> c.warn
                DiagnosticSeverity.INFO, DiagnosticSeverity.HINT -> c.accent
            }
            val sevText = stringResource(
                when (d.severity) {
                    DiagnosticSeverity.ERROR -> R.string.fe_diag_err
                    DiagnosticSeverity.WARNING -> R.string.fe_diag_warn
                    DiagnosticSeverity.INFO, DiagnosticSeverity.HINT -> R.string.fe_diag_info
                },
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable(role = Role.Button) { onJump(d) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(ink))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${d.line}:${d.col}",
                            style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 12.sp),
                            color = ink,
                        )
                        Text(
                            listOfNotNull(sevText, d.source.takeIf { it.isNotBlank() }).joinToString(" · "),
                            style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.sp),
                            color = c.t3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        d.message,
                        style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, lineHeight = 19.sp),
                        color = c.t1,
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
}

/** Лист структуры файла (`Outline`): символы от LSP, `ctags` или regex-fallback. */
@Composable
fun ColumnScope.OutlineSheet(
    symbols: List<OutlineSymbol>,
    loading: Boolean,
    onJump: (OutlineSymbol) -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.fe_outline))
    if (loading) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DshSpinner(color = c.accent, size = 18.dp, stroke = 2.dp)
            Text(stringResource(R.string.fe_outline_loading), style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.5.sp), color = c.t2)
        }
        return
    }
    val flat = remember(symbols) { flattenOutline(symbols) }
    if (flat.isEmpty()) {
        Text(
            stringResource(R.string.fe_outline_empty),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.5.sp),
            color = c.t3,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
        )
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.s2),
    ) {
        flat.forEachIndexed { idx, (depth, sym) ->
            if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { onJump(sym) }
                    .padding(start = (14 + depth * 12).dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    sym.kind.take(4).uppercase(),
                    style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.SemiBold, fontSize = 10.5.sp),
                    color = c.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(c.accentSoft)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        sym.name,
                        style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 13.5.sp),
                        color = c.t1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (sym.detail.isNotBlank()) {
                        Text(
                            sym.detail,
                            style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.sp),
                            color = c.t3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    ":${sym.line}",
                    style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp),
                    color = c.t3,
                )
            }
        }
    }
    Spacer(Modifier.height(6.dp))
}

/** Лист выбора цели для «Перейти к определению», когда вариантов несколько. */
@Composable
fun ColumnScope.DefinitionsSheet(
    targets: List<DefinitionTarget>,
    onJump: (DefinitionTarget) -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.fe_def_title))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.s2),
    ) {
        targets.forEachIndexed { idx, target ->
            if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable(role = Role.Button) { onJump(target) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "${target.relativePath}:${target.line}:${target.col}",
                        style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp),
                        color = c.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (target.preview.isNotBlank()) {
                        Text(
                            target.preview,
                            style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp),
                            color = c.t2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(DshGlyphs.Right, null, tint = c.t3, modifier = Modifier.size(16.dp))
            }
        }
    }
    Spacer(Modifier.height(6.dp))
}
