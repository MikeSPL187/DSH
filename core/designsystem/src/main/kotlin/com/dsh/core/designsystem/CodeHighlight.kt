package com.dsh.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle

/** Язык блока кода (после ```) → расширение для [highlightCode]. */
fun codeLangExt(lang: String): String = when (lang.lowercase()) {
    "bash", "shell", "zsh", "console" -> "sh"
    "kotlin" -> "kt"
    "markdown" -> "md"
    "python", "py" -> "py"
    else -> lang.lowercase()
}

private val CODE_TOKEN_REGEX = Regex(
    "(\"[^\"]*\"|'[^']*')" +
        "|\\b(package|import|class|object|interface|override|fun|val|var|set|if|else|then|fi|for|while|return|echo|mkdir|tar|true|false|null|def|from|const|let|function|export|async|await|type)\\b" +
        "|^(\\[[\\w.-]+\\])",
)
private val CODE_COMMENT_REGEX = Regex("^\\s*(#|//)")

/**
 * Подсветка кода на светлом или тёмном фоне из текущей темы [c].
 */
fun highlightCode(lines: List<String>, ext: String, c: DshColors): AnnotatedString =
    highlightCodeWithColors(lines, ext, commentColor = c.muted, keywordColor = c.accent, stringColor = c.ok)

/**
 * Подсветка кода для фиксированно-тёмного блока `.code` (`#161925`) Дизайн-системы 2.0:
 * `em #97BAFF` (ключевые слова), `u #87D9B8` (строки), `small #98A1B5` (комментарии).
 */
fun highlightCodeDark(lines: List<String>, ext: String, c: DshColors = DshDark): AnnotatedString =
    highlightCodeWithColors(lines, ext, commentColor = c.codeMuted, keywordColor = c.codeKeyword, stringColor = c.codeString)

private fun highlightCodeWithColors(
    lines: List<String>,
    ext: String,
    commentColor: Color,
    keywordColor: Color,
    stringColor: Color,
): AnnotatedString = buildAnnotatedString {
    lines.forEachIndexed { i, line ->
        if (i > 0) append("\n")
        val comment = CODE_COMMENT_REGEX.containsMatchIn(line) && !(ext == "md" && line.startsWith("#"))
        when {
            comment -> withStyle(SpanStyle(color = commentColor, fontStyle = FontStyle.Italic)) { append(line) }
            ext == "md" && line.startsWith("#") -> withStyle(SpanStyle(color = keywordColor)) { append(line) }
            else -> {
                var last = 0
                for (m in CODE_TOKEN_REGEX.findAll(line)) {
                    append(line.substring(last, m.range.first))
                    val color = if (m.groups[1] != null) stringColor else keywordColor
                    withStyle(SpanStyle(color = color)) { append(m.value) }
                    last = m.range.last + 1
                }
                append(line.substring(last))
            }
        }
    }
}
