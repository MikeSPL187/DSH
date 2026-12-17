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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshDivider
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.LocalCodeFontSize
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** Клавиши для кода (`.fe-keys`): Tab — 4 пробела. */
private val EDITOR_KEYS = listOf("\t", "{", "}", "(", ")", "[", "]", "<", ">", "=", ";", ":", "\"", "'", "/", "|", "&", "-", "_")
private const val ASYNC_MATCH_THRESHOLD_CHARS = 16_384

/**
 * Экран правки (`.fe-view`): моноширинное поле с переносом строк, «строка N, столбец M», ряд клавиш для кода.
 * Поиск совпадений для крупных файлов (`> 16 KiB`) выполняется на `Dispatchers.Default` с проверкой ревизии (`OPT-24`).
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
    val codeSp = LocalCodeFontSize.current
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
    Column(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(start = 16.dp, end = 16.dp, top = 4.dp),
    ) {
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
                style = Dsh.type.body, color = c.soft,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 24.dp),
            )
            return@Column
        }
        val textContent = editor.value.text
        val activeQuery = if (editor.findOpen) editor.query else ""
        val activeMatches by produceState<List<Int>>(
            initialValue = if (editor.findOpen && activeQuery.isNotEmpty() && textContent.length <= ASYNC_MATCH_THRESHOLD_CHARS) {
                editor.matches
            } else {
                emptyList()
            },
            key1 = editor.findOpen,
            key2 = activeQuery,
            key3 = textContent,
        ) {
            if (!editor.findOpen || activeQuery.isEmpty()) {
                value = emptyList()
                return@produceState
            }
            if (textContent.length <= ASYNC_MATCH_THRESHOLD_CHARS) {
                value = editor.matches
                return@produceState
            }
            val revGen = editor.docGeneration
            val computed = withContext(Dispatchers.Default) { findAll(textContent, activeQuery) }
            if (editor.docGeneration == revGen && editor.value.text == textContent && editor.query == activeQuery) {
                editor.cachePrecomputedMatches(textContent, activeQuery, computed)
                value = computed
            }
        }
        if (editor.findOpen) FindBar(editor, matches = activeMatches)
        var focused by remember { mutableStateOf(false) }
        val edge by animateColorAsState(if (focused) c.accent else c.line, tween(250), label = "fe-edge")
        val shape = RoundedCornerShape(16.dp)
        val label = stringResource(R.string.fe_area)
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        val vScroll = rememberScrollState()
        val syntaxCache = remember { SyntaxHighlightCache() }
        val textMeasurer = rememberTextMeasurer(cacheSize = 128)
        var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
        var viewportHeightPx by remember { mutableIntStateOf(0) }
        val ext = remember(file.path) { file.extension.lowercase() }
        val lineStarts = remember(textContent) { lineStartOffsetsOf(textContent) }
        val diagnosticSpans = remember(textContent, lineStarts, editor.diagnostics) {
            diagnosticSpansOf(textContent, lineStarts, editor.diagnostics)
        }
        val diagByLine = remember(editor.diagnostics) {
            editor.diagnostics
                .groupBy { (it.line - 1).coerceAtLeast(0) }
                .mapValues { (_, list) -> list.minBy { it.severity.ordinal }.severity }
        }
        val safeCurrent = if (activeMatches.isEmpty()) -1 else editor.current.coerceIn(0, activeMatches.lastIndex)
        val visualLook = remember(ext, c, activeQuery, activeMatches, safeCurrent, syntaxCache, diagnosticSpans) {
            EditorLook(
                ext = ext,
                colors = c,
                query = activeQuery,
                matches = activeMatches,
                current = safeCurrent,
                syntaxCache = syntaxCache,
                diagnostics = diagnosticSpans,
            )
        }
        val cursorOffset = editor.value.selection.start.coerceIn(0, textContent.length)
        val activeLineIdx = remember(lineStarts, cursorOffset) { lineIndexForOffset(lineStarts, cursorOffset) }
        val col = cursorOffset - lineStarts.getOrElse(activeLineIdx) { 0 } + 1
        val line = activeLineIdx + 1
        val digits = remember(lineStarts.size) { lineStarts.size.toString().length.coerceAtLeast(2) }
        val gutterStyle = remember(c, codeSp) { TextStyle(fontFamily = DshFonts.mono, fontSize = codeSp.sp, lineHeight = (codeSp * 1.56f).sp) }
        val editorStyle = remember(c, codeSp) { TextStyle(fontFamily = DshFonts.mono, fontSize = codeSp.sp, lineHeight = (codeSp * 1.56f).sp, color = c.ink) }
        val density = LocalDensity.current
        val gutterWidth = remember(digits, gutterStyle, density) {
            with(density) {
                textMeasurer.measure("9".repeat(digits), style = gutterStyle).size.width.toDp()
            } + 20.dp
        }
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
                .background(c.bg)
                .border(1.5.dp, edge, shape)
                .onSizeChanged { viewportHeightPx = it.height },
        ) {
            Row(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .width(gutterWidth)
                        .clipToBounds()
                        .background(c.low)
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
                                val color = if (i == activeLineIdx) c.ink else c.muted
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
                        textStyle = editorStyle,
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                        enabled = editor.doc != null && !editor.saving,
                        onTextLayout = { layoutResult = it },
                        visualTransformation = visualLook,
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label },
                        decorationBox = { inner ->
                            Box {
                                if (editor.doc != null && editor.value.text.isEmpty()) {
                                    Text(stringResource(R.string.fe_empty), style = gutterStyle, color = c.muted)
                                }
                                inner()
                            }
                        },
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.fe_pos, line, col),
                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp),
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (editor.diagnostics.isNotEmpty() || lspActiveForFile) {
                DiagnosticsBadge(editor.diagnostics, onClick = onOpenDiagnostics)
            }
        }
        DshDivider()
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
            EDITOR_KEYS.forEach { k ->
                Box(
                    Modifier.height(40.dp).widthIn(min = 40.dp).clip(RoundedCornerShape(DshSpace.chipRadius)).background(c.low)
                        .clickable(enabled = editor.doc != null && !editor.saving, role = Role.Button) { editor.insert(if (k == "\t") "    " else k) }
                        .semantics { if (k == "\t") contentDescription = tab }.padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(if (k == "\t") "⇥" else k, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 14.sp), color = c.ink) }
            }
        }
    }
}
