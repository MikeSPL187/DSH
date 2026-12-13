package com.dsh.feature.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.dsh.core.model.CitationSource

/** Совпадение сноски вида `[1]` или `[1, 2]` в тексте ответа. */
internal data class CitationTokenMatch(
    val start: Int,
    val endExclusive: Int,
    val indices: List<Int>,
)

private val citationBracketRegex = Regex("""\[(\d{1,2}(?:\s*,\s*\d{1,2})*)\]""")
private val markdownExcludedRegex = Regex(
    """```[\s\S]*?(?:```|$)|~~~[\s\S]*?(?:~~~|$)|\$\$[\s\S]*?\$\$|`[^`\n]+`|\[[^\]]+\]\((?:[^()\s]|\([^()\s]*\))+\)|https?://(?:[^\s<>"'`\[\]()]|\([^\s<>()]*\)|\[[^\s<>\[\]]*\])+""",
)

/**
 * Находит токены сносок `[1]` / `[1, 2]` в чистом фрагменте текста (уже без кода и ссылок).
 * Игнорирует конструкции вида `[1](url)` и номера вне допустимого диапазона `1..99`.
 */
internal fun findCitationTokensInPlainText(
    text: String,
    validIndices: Set<Int>? = null,
): List<CitationTokenMatch> {
    if (text.isEmpty() || !text.contains('[')) return emptyList()
    val out = ArrayList<CitationTokenMatch>()
    for (m in citationBracketRegex.findAll(text)) {
        val afterIdx = m.range.last + 1
        if (afterIdx < text.length && text[afterIdx] == '(') continue
        val beforeIdx = m.range.first - 1
        if (beforeIdx >= 0 && text[beforeIdx] == '\\') continue
        val nums = m.groupValues[1]
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..99 && (validIndices == null || it in validIndices) }
            .distinct()
        if (nums.isNotEmpty()) {
            out += CitationTokenMatch(
                start = m.range.first,
                endExclusive = m.range.last + 1,
                indices = nums,
            )
        }
    }
    return out
}

/**
 * Находит сноски `[1]` / `[1, 2]` в произвольном Markdown, строго игнорируя fenced code blocks,
 * inline code, блоки `$$...$$`, ссылки `[text](url)` и сырые URL.
 */
internal fun findCitationTokensInMarkdown(
    markdown: String,
    validIndices: Set<Int>? = null,
): List<CitationTokenMatch> {
    if (markdown.isEmpty() || !markdown.contains('[')) return emptyList()
    val out = ArrayList<CitationTokenMatch>()
    var cursor = 0
    for (excluded in markdownExcludedRegex.findAll(markdown)) {
        if (excluded.range.first > cursor) {
            val slice = markdown.substring(cursor, excluded.range.first)
            for (hit in findCitationTokensInPlainText(slice, validIndices)) {
                out += hit.copy(
                    start = cursor + hit.start,
                    endExclusive = cursor + hit.endExclusive,
                )
            }
        }
        cursor = excluded.range.last + 1
    }
    if (cursor < markdown.length) {
        val tail = markdown.substring(cursor)
        for (hit in findCitationTokensInPlainText(tail, validIndices)) {
            out += hit.copy(
                start = cursor + hit.start,
                endExclusive = cursor + hit.endExclusive,
            )
        }
    }
    return out
}

/**
 * Добавляет фрагмент текста в [AnnotatedString.Builder], превращая распознанные сноски `[1]` / `[1, 2]`
 * в кликабельные пилюли, если заданы источники [citationMap] или обработчик [onCitationClick].
 */
internal fun AnnotatedString.Builder.appendTextWithCitations(
    text: String,
    citationMap: Map<Int, CitationSource>,
    citationInk: Color,
    accentSoft: Color,
    baseStyle: SpanStyle? = null,
    onCitationClick: ((CitationSource) -> Unit)? = null,
    highlightQuery: String = "",
    highlightBg: Color = accentSoft,
) {
    val valid = citationMap.keys.takeIf { it.isNotEmpty() }
    if (valid == null) {
        appendHighlightedSegment(text, highlightQuery, highlightBg, baseStyle)
        return
    }
    val matches = findCitationTokensInPlainText(text, valid)
    if (matches.isEmpty()) {
        appendHighlightedSegment(text, highlightQuery, highlightBg, baseStyle)
        return
    }
    var pos = 0
    for (hit in matches) {
        if (hit.start > pos) {
            val plain = text.substring(pos, hit.start)
            appendHighlightedSegment(plain, highlightQuery, highlightBg, baseStyle)
        }
        hit.indices.forEachIndexed { i, num ->
            if (i > 0) append(" ")
            val src = citationMap[num] ?: return@forEachIndexed
            val badgeStyle = SpanStyle(
                color = citationInk,
                background = accentSoft,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
            )
            if (onCitationClick != null) {
                withLink(
                    LinkAnnotation.Clickable(
                        tag = "citation:$num",
                        styles = TextLinkStyles(badgeStyle),
                        linkInteractionListener = { onCitationClick(src) },
                    ),
                ) { append("[$num]") }
            } else {
                withStyle(badgeStyle) { append("[$num]") }
            }
        }
        pos = hit.endExclusive
    }
    if (pos < text.length) {
        val tail = text.substring(pos)
        appendHighlightedSegment(tail, highlightQuery, highlightBg, baseStyle)
    }
}

private fun AnnotatedString.Builder.appendHighlightedSegment(
    text: String,
    query: String,
    highlightBg: Color,
    baseStyle: SpanStyle?,
) {
    val needle = query.trim()
    if (needle.isEmpty() || text.isEmpty()) {
        if (baseStyle != null) withStyle(baseStyle) { append(text) } else append(text)
        return
    }
    val highlightStyle = (baseStyle ?: SpanStyle()).merge(
        SpanStyle(background = highlightBg, fontWeight = FontWeight.SemiBold),
    )
    var cursor = 0
    while (cursor < text.length) {
        val idx = text.indexOf(needle, startIndex = cursor, ignoreCase = true)
        if (idx < 0) {
            val rest = text.substring(cursor)
            if (baseStyle != null) withStyle(baseStyle) { append(rest) } else append(rest)
            break
        }
        if (idx > cursor) {
            val before = text.substring(cursor, idx)
            if (baseStyle != null) withStyle(baseStyle) { append(before) } else append(before)
        }
        withStyle(highlightStyle) { append(text.substring(idx, idx + needle.length)) }
        cursor = idx + needle.length
    }
}

/** Накладывает мягкую подсветку совпадений поиска [query] поверх готового [AnnotatedString]. */
internal fun highlightAnnotatedString(
    source: AnnotatedString,
    query: String,
    highlightBg: Color,
): AnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty() || source.text.isEmpty()) return source
    val raw = source.text
    var idx = raw.indexOf(needle, startIndex = 0, ignoreCase = true)
    if (idx < 0) return source
    val builder = AnnotatedString.Builder(source)
    val style = SpanStyle(background = highlightBg, fontWeight = FontWeight.SemiBold)
    while (idx >= 0) {
        builder.addStyle(style, idx, idx + needle.length)
        idx = raw.indexOf(needle, startIndex = idx + needle.length, ignoreCase = true)
    }
    return builder.toAnnotatedString()
}
