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
    var docGeneration by mutableIntStateOf(0)
        private set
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
        docGeneration++
        path = p; doc = null; value = TextFieldValue(""); problem = null; saving = false
        findOpen = false; pendingFind = null; pendingFindLine = null; pendingJump = null; seekVersion = 0; jumpVersion = 0
        diagnostics = emptyList(); clearHistory()
    }

    /** Закрыть документ при выходе из редактора, чтобы отбросить любые запоздалые IO-ответы (DSH-102). */
    fun close() {
        docGeneration++
        path = null; doc = null; value = TextFieldValue(""); problem = null; saving = false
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
        if (doc != null || value.text.isNotEmpty()) {
            pendingFindLine = null
            this.query = query; findOpen = true
            val at = resolveLineMatchOffset(value.text, line, colStart, query, snippet, snippetStart)
            value = value.copy(selection = TextRange(at.coerceIn(0, value.text.length)))
            seek(0)
        } else {
            pendingFindLine = PendingLineFind(query, line, colStart, snippet, snippetStart)
        }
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

    /** Загрузить файл с диска на Dispatchers.IO и применить состояние только для актуального `(path, docGeneration)` (DSH-102). */
    suspend fun loadAsync(
        file: File,
        root: File,
        expectedPath: String? = path,
        expectedGeneration: Int = docGeneration,
    ): Boolean {
        val loaded = withContext(Dispatchers.IO) { openForEdit(file, root) }
        return withContext(Dispatchers.Main) {
            if (path != expectedPath || docGeneration != expectedGeneration || doc != null || problem != null) {
                return@withContext false
            }
            applyLoaded(loaded)
            true
        }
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

    /** Новое значение поля: при сохранении ввод блокируется (DSH-103), при смене текста — шаг истории. */
    fun change(next: TextFieldValue, now: Long = System.currentTimeMillis()) {
        if (saving) return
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
        if (saving || undoStack.isEmpty()) return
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
        if (saving || redoStack.isEmpty()) return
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
        if (saving) return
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
        if (saving) return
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
        if (saving) return 0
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
    isActiveEntry: Boolean = true,
    codeIntel: FilesCodeIntel? = null,
    onOpenDiagnostics: () -> Unit = {},
    onOpenOutline: () -> Unit = {},
    onGoToDefinition: (line: Int, col: Int) -> Unit = { _, _ -> },
    definitionBusy: Boolean = false,
) {
    val c = Dsh.colors
    LaunchedEffect(file.path, relativePath, editor.docGeneration, isActiveEntry) {
        if (!isActiveEntry) return@LaunchedEffect
        if (editor.path != relativePath) {
            editor.reset(relativePath)
        }
        val gen = editor.docGeneration
        if (editor.doc == null && editor.problem == null) {
            editor.loadAsync(file, root, expectedPath = relativePath, expectedGeneration = gen)
        }
    }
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

        LaunchedEffect(editor.doc != null, isActiveEntry) { if (isActiveEntry && editor.doc != null) runCatching { focus.requestFocus() } }
        LaunchedEffect(file.path, textContent, editor.doc != null, codeIntel, lspActiveForFile, isActiveEntry) {
            if (!isActiveEntry) return@LaunchedEffect
            val gen = editor.docGeneration
            if (codeIntel == null || editor.doc == null || !lspActiveForFile) {
                if (editor.path == relativePath && editor.docGeneration == gen) editor.diagnostics = emptyList()
                return@LaunchedEffect
            }
            delay(700L)
            val result = runSuspendCatching {
                withContext(Dispatchers.IO) { codeIntel.diagnostics(relativePath, textContent) }
            }.getOrElse { emptyList() }
            if (editor.path == relativePath && editor.docGeneration == gen) editor.diagnostics = result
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
                        enabled = editor.doc != null && !editor.saving,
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
            HistoryKey(DshGlyphs.Undo, stringResource(R.string.fe_undo), editor.canUndo && !editor.saving) { editor.undo() }
            HistoryKey(DshGlyphs.Redo, stringResource(R.string.fe_redo), editor.canRedo && !editor.saving) { editor.redo() }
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
                        .clickable(enabled = editor.doc != null && !editor.saving, role = Role.Button) { editor.insert(if (k == "\t") "    " else k) }
                        .semantics { if (k == "\t") contentDescription = tab }.padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(if (k == "\t") "⇥" else k, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 14.sp), color = c.t1) }
            }
        }
    }
}

