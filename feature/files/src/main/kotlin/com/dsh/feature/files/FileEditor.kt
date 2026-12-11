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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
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

    fun reset(p: String) { path = p; doc = null; value = TextFieldValue(""); problem = null; saving = false; findOpen = false; pendingFind = null; seekVersion = 0; clearHistory() }

    /** Открыть из поиска по проекту: после загрузки — «Найти» с [query] и выделенным совпадением у [offset]. */
    fun findAt(query: String, offset: Int) { pendingFind = query to offset }
    private var pendingFind: Pair<String, Int>? = null

    private fun clearHistory() {
        undoStack.clear(); redoStack.clear()
        undoBytes = 0L; redoBytes = 0L
        lastEdit = 0L; lastEditPos = -1
    }

    fun load(file: File) {
        openForEdit(file)
            .onSuccess {
                doc = it; value = TextFieldValue(it.text); problem = null; clearHistory()
                pendingFind?.let { (q, at) ->
                    pendingFind = null
                    query = q; findOpen = true
                    value = value.copy(selection = TextRange(at.coerceIn(0, it.text.length)))
                    seek(0)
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
    }
}

/** Клавиши для кода (`.fe-keys`): Tab — 4 пробела. */
private val KEYS = listOf("\t", "{", "}", "(", ")", "[", "]", "<", ">", "=", ";", ":", "\"", "'", "/", "|", "&", "-", "_")

/**
 * Экран правки (`.fe-view`): моноширинное поле с переносом строк, «строка N, столбец M», ряд клавиш для кода.
 * Файл не текст или слишком большой — честное объяснение вместо поля.
 */
@Composable
internal fun EditView(file: File, editor: FileEditor) {
    val c = Dsh.colors
    LaunchedEffect(file.path) { if (editor.doc == null && editor.problem == null) withContext(Dispatchers.IO) { editor.load(file) } }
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
        val activeQuery = if (editor.findOpen) editor.query else ""
        val activeMatches = if (editor.findOpen) editor.matches else emptyList()
        val visualLook = remember(ext, c, activeQuery, activeMatches, editor.current, syntaxCache) {
            EditorLook(
                ext = ext,
                colors = c,
                query = activeQuery,
                matches = activeMatches,
                current = editor.current,
                syntaxCache = syntaxCache,
            )
        }
        val textContent = editor.value.text
        val lineStarts = remember(textContent) { lineStartOffsetsOf(textContent) }
        val cursorOffset = editor.value.selection.start.coerceIn(0, textContent.length)
        val activeLineIdx = remember(lineStarts, cursorOffset) { lineIndexForOffset(lineStarts, cursorOffset) }
        val col = cursorOffset - lineStarts.getOrElse(activeLineIdx) { 0 } + 1
        val line = activeLineIdx + 1
        val digits = remember(lineStarts.size) { lineStarts.size.toString().length.coerceAtLeast(2) }
        val gutterWidth = (digits * 8 + 16).dp
        val gutterStyle = remember(c) { TextStyle(fontFamily = DshFonts.mono, fontSize = 13.5.sp, lineHeight = 21.sp) }

        LaunchedEffect(editor.doc != null) { if (editor.doc != null) runCatching { focus.requestFocus() } }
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
                // Полоса номеров строк: рисуется только для видимой части на основе TextLayoutResult (точна при переносе строк).
                Box(
                    Modifier
                        .fillMaxHeight()
                        .width(gutterWidth)
                        .background(c.s2.copy(alpha = 0.45f))
                        .drawBehind {
                            val lr = layoutResult ?: return@drawBehind
                            val topPad = 12.dp.toPx()
                            val rightPad = 8.dp.toPx()
                            val scrollY = vScroll.value.toFloat()
                            val maxOff = lr.layoutInput.text.length
                            for (i in lineStarts.indices) {
                                val off = lineStarts[i].coerceIn(0, maxOff)
                                val visualLine = lr.getLineForOffset(off)
                                val yTop = lr.getLineTop(visualLine) + topPad - scrollY
                                val yBottom = lr.getLineBottom(visualLine) + topPad - scrollY
                                if (yBottom < 0f) continue
                                if (yTop > size.height) break
                                val num = (i + 1).toString()
                                val color = if (i == activeLineIdx) c.t1 else c.t3
                                val measured = textMeasurer.measure(num, style = gutterStyle)
                                val x = (size.width - rightPad - measured.size.width).coerceAtLeast(2.dp.toPx())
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
        Text(
            stringResource(R.string.fe_pos, line, col), style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp), color = c.t3,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 10.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val tab = stringResource(R.string.fe_tab)
            HistoryKey(com.dsh.core.designsystem.DshGlyphs.Undo, stringResource(R.string.fe_undo), editor.canUndo) { editor.undo() }
            HistoryKey(com.dsh.core.designsystem.DshGlyphs.Redo, stringResource(R.string.fe_redo), editor.canRedo) { editor.redo() }
            HistoryKey(com.dsh.core.designsystem.DshGlyphs.Search, stringResource(R.string.fe_find_open), editor.doc != null) { if (editor.findOpen) editor.findOpen = false else editor.openFind() }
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
) : androidx.compose.ui.text.input.VisualTransformation {
    override fun filter(text: androidx.compose.ui.text.AnnotatedString): androidx.compose.ui.text.input.TransformedText {
        val base = syntaxCache.getOrHighlight(text, ext, colors)
        if (query.isEmpty() || matches.isEmpty()) {
            return androidx.compose.ui.text.input.TransformedText(base, androidx.compose.ui.text.input.OffsetMapping.Identity)
        }
        val b = androidx.compose.ui.text.AnnotatedString.Builder(base)
        matches.forEachIndexed { i, at ->
            if (at >= 0 && at + query.length <= text.length) {
                b.addStyle(androidx.compose.ui.text.SpanStyle(background = if (i == current) colors.accent.copy(alpha = 0.45f) else colors.accentSoft), at, at + query.length)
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
