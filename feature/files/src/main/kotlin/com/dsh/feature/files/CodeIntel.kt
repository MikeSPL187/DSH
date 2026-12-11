package com.dsh.feature.files

/** Уровень диагностического сообщения LSP / анализатора. */
enum class DiagnosticSeverity { ERROR, WARNING, INFO, HINT }

/** Диагностика редактора (1-based координаты строки и столбца). */
data class EditorDiagnostic(
    val line: Int,
    val col: Int,
    val endLine: Int = line,
    val endCol: Int = col,
    val severity: DiagnosticSeverity,
    val message: String,
    val source: String = "",
)

/** Символ структуры файла (Outline) с 1-based позицией. */
data class OutlineSymbol(
    val name: String,
    val kind: String,
    val line: Int,
    val col: Int = 1,
    val detail: String = "",
    val children: List<OutlineSymbol> = emptyList(),
)

/** Целевая позиция для «Перейти к определению» (1-based). */
data class DefinitionTarget(
    val relativePath: String,
    val line: Int,
    val col: Int = 1,
    val preview: String = "",
)

/** Контракт Code Intelligence для экрана «Файлы» и редактора. */
interface FilesCodeIntel {
    fun supportsDiagnostics(relativePath: String): Boolean
    suspend fun diagnostics(relativePath: String, text: String): List<EditorDiagnostic>
    suspend fun outline(relativePath: String, text: String): List<OutlineSymbol>
    suspend fun definition(relativePath: String, text: String, line: Int, col: Int): List<DefinitionTarget>
    suspend fun closeDocument(relativePath: String) {}
}

/** Диапазон диагностической подсветки в тексте редактора. */
internal data class DiagnosticSpan(
    val start: Int,
    val end: Int,
    val severity: DiagnosticSeverity,
)

/** Перевести 1-based `(line, col)` в смещение `[0..text.length]`. */
internal fun offsetForLineCol(text: String, lineOneBased: Int, colOneBased: Int): Int {
    if (text.isEmpty()) return 0
    val starts = lineStartOffsetsOf(text)
    val lineIdx = (lineOneBased - 1).coerceIn(0, starts.lastIndex)
    val lineStart = starts[lineIdx]
    val nextStart = if (lineIdx + 1 < starts.size) (starts[lineIdx + 1] - 1).coerceAtLeast(lineStart) else text.length
    val colOff = (colOneBased - 1).coerceAtLeast(0)
    return (lineStart + colOff).coerceIn(lineStart, nextStart)
}

/**
 * Найти диапазон идентификатора (`[A-Za-z0-9_$]`) под курсором [offset]
 * (или непосредственно слева от курсора, если он стоит в конце слова).
 */
fun wordRangeAt(text: String, offset: Int): IntRange? {
    if (text.isEmpty()) return null
    val clamped = offset.coerceIn(0, text.length)
    val anchor = when {
        clamped < text.length && isIdentChar(text[clamped]) -> clamped
        clamped > 0 && isIdentChar(text[clamped - 1]) -> clamped - 1
        else -> return null
    }
    var start = anchor
    while (start > 0 && isIdentChar(text[start - 1])) start--
    var end = anchor + 1
    while (end < text.length && isIdentChar(text[end])) end++
    return start until end
}

private fun isIdentChar(ch: Char): Boolean =
    ch.isLetterOrDigit() || ch == '_' || ch == '$'

/** Построить валидные текстовые спаны из 1-based диагностик для `EditorLook`. */
internal fun diagnosticSpansOf(
    text: String,
    lineStarts: IntArray,
    diagnostics: List<EditorDiagnostic>,
): List<DiagnosticSpan> {
    if (text.isEmpty() || diagnostics.isEmpty() || lineStarts.isEmpty()) return emptyList()
    val out = ArrayList<DiagnosticSpan>(diagnostics.size)
    for (d in diagnostics) {
        val startLineIdx = (d.line - 1).coerceIn(0, lineStarts.lastIndex)
        val startLineBegin = lineStarts[startLineIdx]
        val startLineEnd = if (startLineIdx + 1 < lineStarts.size) (lineStarts[startLineIdx + 1] - 1).coerceAtLeast(startLineBegin) else text.length
        val start = (startLineBegin + (d.col - 1).coerceAtLeast(0)).coerceIn(startLineBegin, startLineEnd)

        val endLineIdx = (d.endLine - 1).coerceIn(startLineIdx, lineStarts.lastIndex)
        val endLineBegin = lineStarts[endLineIdx]
        val endLineEnd = if (endLineIdx + 1 < lineStarts.size) (lineStarts[endLineIdx + 1] - 1).coerceAtLeast(endLineBegin) else text.length
        var end = (endLineBegin + (d.endCol - 1).coerceAtLeast(0)).coerceIn(start, endLineEnd)
        if (end <= start) {
            val word = wordRangeAt(text, start)
            end = word?.let { it.last + 1 }?.coerceIn(start, text.length) ?: (start + 1).coerceAtMost(text.length)
        }
        if (end > start) {
            out += DiagnosticSpan(start, end, d.severity)
        }
    }
    return out
}

/** Развернуть дерево символов Outline в плоский список `(глубина, символ)` для показа в листе. */
internal fun flattenOutline(symbols: List<OutlineSymbol>, depth: Int = 0): List<Pair<Int, OutlineSymbol>> {
    val out = ArrayList<Pair<Int, OutlineSymbol>>(symbols.size)
    for (sym in symbols) {
        out += depth to sym
        if (sym.children.isNotEmpty()) {
            out += flattenOutline(sym.children, (depth + 1).coerceAtMost(5))
        }
    }
    return out
}

/**
 * Чистый regex-парсер Outline для популярных языков (Kotlin, TS/JS, Python, Go, Rust, C/C++),
 * используемый как быстрый fallback, когда в rootfs недоступны ни LSP-сервер, ни `ctags`.
 */
object FallbackOutline {
    private const val MAX_LINE_LEN = 512
    private const val MAX_TEXT_CHARS = 500_000
    private const val MAX_SYMBOLS = 400

    private val KOTLIN_RE = Regex("""^\s*(?:(?:public|private|internal|protected|open|abstract|sealed|data|value|enum|annotation|inner|override|suspend|inline|operator|infix|tailrec|external)\s+)*(class|interface|object|fun|val|var|typealias)\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val TS_JS_RE = Regex("""^\s*(?:export\s+(?:default\s+)?)?(?:declare\s+)?(?:abstract\s+|async\s+)?(class|interface|type|enum|function|const|let|var)\s+([A-Za-z_$][A-Za-z0-9_$]*)""")
    private val PY_RE = Regex("""^\s*(?:async\s+)?(class|def)\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val GO_RE = Regex("""^\s*(?:(func)\s+(?:\([^)]*\)\s*)?([A-Za-z_][A-Za-z0-9_]*)|(type)\s+([A-Za-z_][A-Za-z0-9_]*)\s+(struct|interface|func|[A-Za-z_\[]))""")
    private val RUST_RE = Regex("""^\s*(?:pub(?:\([^)]*\))?\s+)?(?:async\s+|unsafe\s+|const\s+)?(fn|struct|enum|trait|impl|mod|type)\s+(?:<[^>]*>\s*)?([A-Za-z_][A-Za-z0-9_]*)""")
    private val C_CPP_STRUCT_RE = Regex("""^\s*(?:typedef\s+)?(class|struct|enum|namespace|union)\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val C_CPP_FUNC_RE = Regex("""^\s*(?:[A-Za-z_][A-Za-z0-9_:*&<>\s]{1,60}\s+)([A-Za-z_][A-Za-z0-9_:~]*)\s*\([^;{}]*\)\s*(?:const\s*)?(?:override\s*)?(?:\{|$)""")
    private val C_KEYWORDS = setOf("if", "for", "while", "switch", "catch", "else", "return", "sizeof", "alignof")

    fun parse(path: String, text: String): List<OutlineSymbol> {
        if (text.isBlank() || text.length > MAX_TEXT_CHARS) return emptyList()
        val ext = path.substringAfterLast('.', "").lowercase()
        val out = ArrayList<OutlineSymbol>()
        var lineNo = 0
        for (raw in text.lineSequence()) {
            lineNo++
            if (out.size >= MAX_SYMBOLS) break
            if (raw.length > MAX_LINE_LEN) continue
            val trimmed = raw.trimStart()
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("#") || trimmed.startsWith("*")) continue

            val sym = when (ext) {
                "kt", "kts" -> matchSimple(KOTLIN_RE, raw, lineNo)
                "ts", "tsx", "mts", "cts", "js", "jsx", "mjs", "cjs" -> matchTsJs(raw, lineNo)
                "py", "pyi" -> matchSimple(PY_RE, raw, lineNo)
                "go" -> matchGo(raw, lineNo)
                "rs" -> matchSimple(RUST_RE, raw, lineNo)
                "c", "h", "cc", "cpp", "cxx", "hpp" -> matchCCpp(raw, lineNo)
                else -> null
            }
            if (sym != null) out += sym
        }
        return out
    }

    private fun matchSimple(regex: Regex, line: String, lineNo: Int): OutlineSymbol? {
        val m = regex.find(line) ?: return null
        val kindRaw = m.groupValues[1]
        val name = m.groupValues[2]
        val col = m.groups[2]?.range?.first?.plus(1) ?: 1
        return OutlineSymbol(
            name = name,
            kind = normalizeKind(kindRaw),
            line = lineNo,
            col = col,
        )
    }

    private fun matchTsJs(line: String, lineNo: Int): OutlineSymbol? {
        val m = TS_JS_RE.find(line) ?: return null
        val kindRaw = m.groupValues[1]
        val name = m.groupValues[2]
        if (kindRaw in setOf("const", "let", "var") && "=>" !in line && "function" !in line && "class" !in line) {
            return null
        }
        val col = m.groups[2]?.range?.first?.plus(1) ?: 1
        return OutlineSymbol(
            name = name,
            kind = if (kindRaw in setOf("const", "let", "var")) "function" else normalizeKind(kindRaw),
            line = lineNo,
            col = col,
        )
    }

    private fun matchGo(line: String, lineNo: Int): OutlineSymbol? {
        val m = GO_RE.find(line) ?: return null
        return if (m.groupValues[1] == "func") {
            val name = m.groupValues[2]
            val col = m.groups[2]?.range?.first?.plus(1) ?: 1
            OutlineSymbol(name = name, kind = "function", line = lineNo, col = col)
        } else {
            val name = m.groupValues[4]
            val typeKind = m.groupValues[5]
            val col = m.groups[4]?.range?.first?.plus(1) ?: 1
            val kind = when (typeKind) {
                "struct" -> "struct"
                "interface" -> "interface"
                else -> "type"
            }
            OutlineSymbol(name = name, kind = kind, line = lineNo, col = col)
        }
    }

    private fun matchCCpp(line: String, lineNo: Int): OutlineSymbol? {
        C_CPP_STRUCT_RE.find(line)?.let { m ->
            val name = m.groupValues[2]
            val col = m.groups[2]?.range?.first?.plus(1) ?: 1
            return OutlineSymbol(name = name, kind = normalizeKind(m.groupValues[1]), line = lineNo, col = col)
        }
        val fm = C_CPP_FUNC_RE.find(line) ?: return null
        val name = fm.groupValues[1]
        if (name in C_KEYWORDS) return null
        val col = fm.groups[1]?.range?.first?.plus(1) ?: 1
        return OutlineSymbol(name = name, kind = "function", line = lineNo, col = col)
    }

    private fun normalizeKind(raw: String): String = when (raw) {
        "fun", "def", "fn", "function" -> "function"
        "val", "var" -> "property"
        "typealias" -> "type"
        "impl", "mod" -> "module"
        else -> raw
    }
}
