package com.dsh.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/**
 * Результат intra-line LCS сравнения пары строк: диапазоны индексов (`IntRange`),
 * которые были удалены в [oldChanged] и добавлены в [newChanged].
 */
data class IntraLineDiff(
    val oldChanged: List<IntRange>,
    val newChanged: List<IntRange>,
)

/**
 * Общая подсветка заменённых фрагментов внутри строки diff (LCS по токенам с жёстким лимитом
 * токенов, чтобы избежать квадратичного замедления на минифицированном коде).
 *
 * Используется и в [com.dsh.feature.chat.ApprovalDiff], и в `DiffReviewScreen` / `DiffView`.
 */
object DiffHighlight {
    private const val MAX_TOKENS = 256
    private const val MAX_LINE_LEN = 2000

    private data class Token(val text: String, val start: Int, val endExclusive: Int)

    /** Вычислить изменённые диапазоны символов для пары `(oldLine, newLine)` через LCS по токенам. */
    fun compute(oldLine: String, newLine: String): IntraLineDiff {
        if (oldLine == newLine) return IntraLineDiff(emptyList(), emptyList())
        if (oldLine.isEmpty()) {
            return IntraLineDiff(emptyList(), listOf(0 until newLine.length))
        }
        if (newLine.isEmpty()) {
            return IntraLineDiff(listOf(0 until oldLine.length), emptyList())
        }
        if (oldLine.length > MAX_LINE_LEN || newLine.length > MAX_LINE_LEN) {
            return IntraLineDiff(listOf(0 until oldLine.length), listOf(0 until newLine.length))
        }

        val oldTokens = tokenize(oldLine)
        val newTokens = tokenize(newLine)
        if (oldTokens.size > MAX_TOKENS || newTokens.size > MAX_TOKENS) {
            return fallbackPrefixSuffix(oldLine, newLine)
        }

        val m = oldTokens.size
        val n = newTokens.size
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (oldTokens[i].text == newTokens[j].text) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        val matchedOld = BooleanArray(m)
        val matchedNew = BooleanArray(n)
        var i = 0
        var j = 0
        while (i < m && j < n) {
            when {
                oldTokens[i].text == newTokens[j].text -> {
                    matchedOld[i] = true
                    matchedNew[j] = true
                    i++
                    j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }

        return IntraLineDiff(
            oldChanged = collectRanges(oldTokens, matchedOld),
            newChanged = collectRanges(newTokens, matchedNew),
        )
    }

    /**
     * Попарно сопоставить смежные блоки `-` и `+` в списке строк ханка `(sign, text)` и вернуть
     * карту `index -> List<IntRange>` для intra-line подсветки.
     */
    fun pairAdjacentLines(lines: List<Pair<Char, String>>): Map<Int, List<IntRange>> {
        val result = HashMap<Int, List<IntRange>>()
        var i = 0
        while (i < lines.size) {
            if (lines[i].first != '-') {
                i++
                continue
            }
            val delStart = i
            while (i < lines.size && lines[i].first == '-') i++
            val delEnd = i
            val addStart = i
            while (i < lines.size && lines[i].first == '+') i++
            val addEnd = i
            val pairs = minOf(delEnd - delStart, addEnd - addStart)
            for (k in 0 until pairs) {
                val diff = compute(lines[delStart + k].second, lines[addStart + k].second)
                if (diff.oldChanged.isNotEmpty()) result[delStart + k] = diff.oldChanged
                if (diff.newChanged.isNotEmpty()) result[addStart + k] = diff.newChanged
            }
        }
        return result
    }

    /** Построить [AnnotatedString] с подсветкой изменённых диапазонов поверх базового цвета строки. */
    fun renderLine(
        line: String,
        changedRanges: List<IntRange>,
        baseColor: Color,
        highlightBg: Color,
        prefix: String = "",
    ): AnnotatedString = buildAnnotatedString {
        if (prefix.isNotEmpty()) {
            withStyle(SpanStyle(color = baseColor)) { append(prefix) }
        }
        if (changedRanges.isEmpty() || line.isEmpty()) {
            withStyle(SpanStyle(color = baseColor)) { append(line) }
            return@buildAnnotatedString
        }
        var cursor = 0
        val sorted = changedRanges.sortedBy { it.first }
        for (range in sorted) {
            val start = range.first.coerceIn(cursor, line.length)
            val end = (range.last + 1).coerceIn(start, line.length)
            if (start > cursor) {
                withStyle(SpanStyle(color = baseColor)) { append(line, cursor, start) }
            }
            if (end > start) {
                withStyle(SpanStyle(color = baseColor, background = highlightBg, fontWeight = FontWeight.Medium)) {
                    append(line, start, end)
                }
            }
            cursor = end
        }
        if (cursor < line.length) {
            withStyle(SpanStyle(color = baseColor)) { append(line, cursor, line.length) }
        }
    }

    private fun tokenize(line: String): List<Token> {
        val tokens = ArrayList<Token>()
        var i = 0
        while (i < line.length) {
            val start = i
            val ch = line[i]
            when {
                ch.isLetterOrDigit() || ch == '_' -> {
                    while (i < line.length && (line[i].isLetterOrDigit() || line[i] == '_')) i++
                }
                ch.isWhitespace() -> {
                    while (i < line.length && line[i].isWhitespace()) i++
                }
                else -> i++
            }
            tokens += Token(line.substring(start, i), start, i)
        }
        return tokens
    }

    private fun collectRanges(tokens: List<Token>, matched: BooleanArray): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var start = -1
        var end = -1
        for (idx in tokens.indices) {
            if (!matched[idx]) {
                if (start == -1) start = tokens[idx].start
                end = tokens[idx].endExclusive - 1
            } else if (start != -1) {
                out += start..end
                start = -1
            }
        }
        if (start != -1) out += start..end
        return out
    }

    private fun fallbackPrefixSuffix(oldLine: String, newLine: String): IntraLineDiff {
        var prefix = 0
        val minLen = minOf(oldLine.length, newLine.length)
        while (prefix < minLen && oldLine[prefix] == newLine[prefix]) prefix++
        var suffix = 0
        while (suffix < minLen - prefix && oldLine[oldLine.length - 1 - suffix] == newLine[newLine.length - 1 - suffix]) {
            suffix++
        }
        val oldEnd = oldLine.length - suffix
        val newEnd = newLine.length - suffix
        return IntraLineDiff(
            oldChanged = if (oldEnd > prefix) listOf(prefix until oldEnd) else emptyList(),
            newChanged = if (newEnd > prefix) listOf(prefix until newEnd) else emptyList(),
        )
    }
}
