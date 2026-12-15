package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshColors
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn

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
    private var cachedColors: DshColors? = null
    private var cachedResult: AnnotatedString? = null
    internal var computeCount: Int = 0
        private set

    fun getOrHighlight(
        text: AnnotatedString,
        ext: String,
        colors: DshColors,
    ): AnnotatedString {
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
 * Вид текста в правке: кэшированная подсветка синтаксиса и совпадения поиска. Смещения не меняются.
 */
internal data class EditorLook(
    val ext: String,
    val colors: DshColors,
    val query: String,
    val matches: List<Int>,
    val current: Int,
    val syntaxCache: SyntaxHighlightCache = SyntaxHighlightCache(),
    val diagnostics: List<DiagnosticSpan> = emptyList(),
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val base = syntaxCache.getOrHighlight(text, ext, colors)
        if ((query.isEmpty() || matches.isEmpty()) && diagnostics.isEmpty()) {
            return TransformedText(base, OffsetMapping.Identity)
        }
        val b = AnnotatedString.Builder(base)
        diagnostics.forEach { span ->
            val s = span.start.coerceIn(0, text.length)
            val e = span.end.coerceIn(s, text.length)
            if (e > s) {
                val bg = when (span.severity) {
                    DiagnosticSeverity.ERROR -> colors.redSoft
                    DiagnosticSeverity.WARNING -> colors.amberSoft
                    DiagnosticSeverity.INFO, DiagnosticSeverity.HINT -> colors.blueSoft.copy(alpha = 0.6f)
                }
                b.addStyle(SpanStyle(background = bg, textDecoration = TextDecoration.Underline), s, e)
            }
        }
        if (query.isNotEmpty()) {
            matches.forEachIndexed { i, at ->
                if (at >= 0 && at + query.length <= text.length) {
                    b.addStyle(
                        SpanStyle(background = if (i == current) colors.accent.copy(alpha = 0.45f) else colors.blueSoft),
                        at,
                        at + query.length,
                    )
                }
            }
        }
        return TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
    }
}

/** Панель «Найти и заменить» (`15-3`) в Дизайн-системе 2.0 (`low`, `13dp` радиус). */
@Composable
internal fun FindBar(editor: FileEditor, matches: List<Int> = editor.matches) {
    val c = Dsh.colors
    val ctx = LocalContext.current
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
                style = Dsh.type.footnote,
                color = if (editor.query.isNotEmpty() && m.isEmpty()) c.danger else c.muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 44.dp),
            )
            FindIcon(DshGlyphs.Up, stringResource(R.string.fe_find_prev), m.isNotEmpty()) { editor.seek(-1) }
            FindIcon(DshGlyphs.Up, stringResource(R.string.fe_find_next), m.isNotEmpty(), rotate = 180f) { editor.seek(1) }
            FindIcon(DshGlyphs.X, stringResource(R.string.fe_find_close), true) { editor.findOpen = false }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FindField(editor.replacement, { editor.replacement = it }, stringResource(R.string.fe_replace_with), Modifier.weight(1f))
            KBtn(
                stringResource(R.string.fe_replace),
                { editor.replaceCurrent() },
                kind = BtnKind.Ghost,
                height = 40.dp,
                radius = DshSpace.inputRadius,
                fontSize = 13.5.sp,
                horizontal = 12.dp,
                enabled = m.isNotEmpty() && !editor.saving,
            )
            KBtn(
                stringResource(R.string.fe_replace_all),
                {
                    val n = editor.replaceEverything()
                    if (n > 0) android.widget.Toast.makeText(ctx, ctx.getString(R.string.fe_replaced, n), android.widget.Toast.LENGTH_SHORT).show()
                },
                kind = BtnKind.Ghost,
                height = 40.dp,
                radius = DshSpace.inputRadius,
                fontSize = 13.5.sp,
                horizontal = 12.dp,
                enabled = m.isNotEmpty() && !editor.saving,
            )
        }
    }
}

@Composable
private fun FindField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier) {
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Box(
        modifier
            .height(40.dp)
            .clip(shape)
            .background(c.low)
            .border(if (focused) 1.5.dp else 1.dp, if (focused) c.accent else c.line, shape)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val style = TextStyle(fontFamily = DshFonts.mono, fontSize = 14.sp, color = c.ink)
        if (value.isEmpty()) Text(placeholder, style = Dsh.type.callout, color = c.muted, maxLines = 1)
        BasicTextField(
            value,
            onChange,
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = placeholder },
        )
    }
}

@Composable
private fun FindIcon(icon: ImageVector, label: String, enabled: Boolean, rotate: Float = 0f, onClick: () -> Unit) {
    val c = Dsh.colors
    Box(
        Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            null,
            tint = if (enabled) c.ink else c.muted.copy(alpha = 0.55f),
            modifier = Modifier.size(18.dp).then(if (rotate != 0f) Modifier.rotate(rotate) else Modifier),
        )
    }
}

/** ↶ / ↷ / Поиск в ряду клавиш редактора (Дизайн-система 2.0). */
@Composable
internal fun HistoryKey(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    Box(
        Modifier
            .height(40.dp)
            .widthIn(min = 40.dp)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(c.low)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = if (enabled) c.ink else c.muted.copy(alpha = 0.55f), modifier = Modifier.size(18.dp))
    }
}

/** Кликабельный бейдж диагностик LSP в строке состояния редактора (`>= 40dp` touch target). */
@Composable
fun DiagnosticsBadge(diagnostics: List<EditorDiagnostic>, onClick: () -> Unit) {
    val c = Dsh.colors
    val errors = diagnostics.count { it.severity == DiagnosticSeverity.ERROR }
    val warnings = diagnostics.count { it.severity == DiagnosticSeverity.WARNING }
    val bg = when {
        errors > 0 -> c.redSoft
        warnings > 0 -> c.amberSoft
        else -> c.low
    }
    val ink = when {
        errors > 0 -> c.danger
        warnings > 0 -> c.warn
        else -> c.soft
    }
    val text = if (diagnostics.isEmpty()) {
        stringResource(R.string.fe_diag_none)
    } else {
        stringResource(R.string.fe_diag_summary, errors, warnings)
    }
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(bg)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = text }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(if (diagnostics.isEmpty()) DshGlyphs.Check else DshGlyphs.Alert, null, tint = ink, modifier = Modifier.size(14.dp))
        Text(text, style = Dsh.type.caption.copy(fontWeight = FontWeight.Medium), color = ink, maxLines = 1)
    }
}

@Composable
internal fun ToolChip(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val ink = if (enabled) c.ink else c.muted.copy(alpha = 0.55f)
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .widthIn(min = 40.dp)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(c.low)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (busy) DshSpinner(color = c.accent, size = 14.dp, stroke = 2.dp)
        else Icon(icon, null, tint = ink, modifier = Modifier.size(16.dp))
        Text(label, style = Dsh.type.footnote.copy(fontWeight = FontWeight.Medium), color = ink, maxLines = 1)
    }
}
