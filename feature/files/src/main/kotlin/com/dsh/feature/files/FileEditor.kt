package com.dsh.feature.files

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.Dispatchers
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

    internal fun cachePrecomputedMatches(text: String, q: String, computed: List<Int>) {
        cachedMatchText = text
        cachedMatchQuery = q
        cachedMatches = computed
        normalizeCurrent(computed)
    }

    /** Привести [current] в допустимые границы `[0, matchesList.lastIndex]` (или `-1`, если совпадений нет). */
    internal fun normalizeCurrent(matchesList: List<Int> = matches): Int {
        val next = if (matchesList.isEmpty()) -1 else current.coerceIn(0, matchesList.lastIndex)
        if (current != next) current = next
        return next
    }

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
        else (current.coerceIn(0, m.lastIndex) + move + m.size) % m.size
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

