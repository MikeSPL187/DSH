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
import androidx.compose.ui.platform.LocalDensity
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
import com.dsh.core.designsystem.DshDialogButton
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
internal fun FindBar(editor: FileEditor, matches: List<Int> = editor.matches) {
    val c = Dsh.colors
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val m = matches
    LaunchedEffect(m, editor.findOpen) {
        if (editor.findOpen) editor.normalizeCurrent(m)
    }
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FindField(
                editor.query,
                {
                    editor.query = it
                    editor.current = 0
                },
                stringResource(R.string.fe_find),
                Modifier.weight(1f),
            )
            val shownIdx = if (m.isEmpty()) 0 else editor.current.coerceIn(0, m.lastIndex) + 1
            Text(
                when {
                    editor.query.isEmpty() -> ""
                    m.isEmpty() -> stringResource(R.string.fe_find_none)
                    else -> stringResource(R.string.fe_find_n, shownIdx, m.size)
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
            KBtn(stringResource(R.string.fe_replace), { editor.replaceCurrent() }, kind = BtnKind.Ghost, height = 40.dp, radius = 12.dp, fontSize = 13.5.sp, horizontal = 12.dp, enabled = m.isNotEmpty() && !editor.saving)
            KBtn(
                stringResource(R.string.fe_replace_all), {
                    val n = editor.replaceEverything()
                    if (n > 0) android.widget.Toast.makeText(ctx, ctx.getString(R.string.fe_replaced, n), android.widget.Toast.LENGTH_SHORT).show()
                },
                kind = BtnKind.Ghost, height = 40.dp, radius = 12.dp, fontSize = 13.5.sp, horizontal = 12.dp, enabled = m.isNotEmpty() && !editor.saving,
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
internal fun HistoryKey(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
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
    SheetActionButtons(
        secondaryLabel = stringResource(R.string.fe_drop),
        onSecondary = onDrop,
        primaryLabel = stringResource(R.string.fe_save),
        onPrimary = onKeep,
    )
}

/** Лист «Файл изменился» (`#sheet-feconflict`): «Открыть новый» / «Перезаписать». */
@Composable
internal fun ColumnScope.EditConflictSheet(onReload: () -> Unit, onOverwrite: () -> Unit) {
    DshSheetTitle(stringResource(R.string.fe_conflict_title))
    Text(
        stringResource(R.string.fe_conflict_hint), style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, lineHeight = 20.3.sp), color = Dsh.colors.t2,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 16.dp),
    )
    SheetActionButtons(
        secondaryLabel = stringResource(R.string.fe_reload),
        onSecondary = onReload,
        primaryLabel = stringResource(R.string.fe_overwrite),
        onPrimary = onOverwrite,
    )
}

@Composable
private fun SheetActionButtons(
    secondaryLabel: String,
    onSecondary: () -> Unit,
    primaryLabel: String,
    onPrimary: () -> Unit,
) {
    if (LocalDensity.current.fontScale >= 1.2f) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DshDialogButton(primaryLabel, primary = true, enabled = true, onClick = onPrimary, modifier = Modifier.fillMaxWidth())
            DshDialogButton(secondaryLabel, primary = false, enabled = true, onClick = onSecondary, modifier = Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DshDialogButton(secondaryLabel, primary = false, enabled = true, onClick = onSecondary, modifier = Modifier.weight(1f))
            DshDialogButton(primaryLabel, primary = true, enabled = true, onClick = onPrimary, modifier = Modifier.weight(1f))
        }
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
internal fun ToolChip(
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
