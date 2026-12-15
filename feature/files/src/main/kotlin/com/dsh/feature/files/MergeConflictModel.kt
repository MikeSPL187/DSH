package com.dsh.feature.files

/** Выбор разрешения для одного конфликтного блока (hunk) в экране `58-3`. */
enum class ConflictChoice {
    CURRENT,
    INCOMING,
    BOTH_CURRENT_FIRST,
    BOTH_INCOMING_FIRST,
    MANUAL,
}

/** Один разобранный блок конфликта слияния (2-way или diff3 с базовой секцией `|||||||`). */
data class ConflictHunk(
    val id: Int,
    val startLine: Int,
    val endLine: Int,
    val currentLabel: String,
    val incomingLabel: String,
    val baseLabel: String?,
    val currentLines: List<String>,
    val baseLines: List<String>?,
    val incomingLines: List<String>,
)

/** Сегмент файла с конфликтами: обычный текст либо конфликтный блок. */
sealed interface ConflictSegment {
    data class Plain(val lines: List<String>) : ConflictSegment
    data class Hunk(val hunk: ConflictHunk) : ConflictSegment
}

/** Результат разбора файла с маркерами конфликта Git без потери строк и переводов строки. */
data class ParsedConflictFile(
    val segments: List<ConflictSegment>,
    val crlf: Boolean,
    val trailingNewline: Boolean,
    val malformed: Boolean = false,
) {
    val hunks: List<ConflictHunk>
        get() = segments.mapNotNull { (it as? ConflictSegment.Hunk)?.hunk }
}

private enum class ParseState { OUTSIDE, CURRENT, BASE, INCOMING }

private fun isStartMarker(line: String): Boolean = line.startsWith("<<<<<<<")
private fun isBaseMarker(line: String): Boolean = line.startsWith("|||||||")
private fun isSepMarker(line: String): Boolean = line == "======="
private fun isEndMarker(line: String): Boolean = line.startsWith(">>>>>>>")

/**
 * Разобрать файл на сегменты [ConflictSegment.Plain] и [ConflictSegment.Hunk].
 *
 * При повреждённых, вложенных или незакрытых маркерах выставляет `malformed = true`
 * и сохраняет все незакрытые строки дословно в [ConflictSegment.Plain], не теряя текст пользователя.
 */
fun parseMergeConflicts(rawText: String): ParsedConflictFile {
    val crlf = "\r\n" in rawText
    val normalized = if (crlf) rawText.replace("\r\n", "\n") else rawText
    val trailingNewline = normalized.endsWith('\n')
    if (normalized.isEmpty()) {
        return ParsedConflictFile(emptyList(), crlf = false, trailingNewline = false, malformed = false)
    }
    val body = if (trailingNewline) normalized.dropLast(1) else normalized
    val lines = body.split('\n')

    val segments = mutableListOf<ConflictSegment>()
    val plainBuf = mutableListOf<String>()
    var state = ParseState.OUTSIDE
    var malformed = false
    var nextId = 0

    var hunkStartLine = 0
    var currentLabel = "HEAD"
    var baseLabel: String? = null
    val currentLines = mutableListOf<String>()
    var baseLines: MutableList<String>? = null
    val incomingLines = mutableListOf<String>()
    val rawHunkLines = mutableListOf<String>()

    fun flushPlain() {
        if (plainBuf.isNotEmpty()) {
            segments += ConflictSegment.Plain(plainBuf.toList())
            plainBuf.clear()
        }
    }

    fun abortOpenHunkToPlain() {
        if (rawHunkLines.isNotEmpty()) {
            plainBuf.addAll(rawHunkLines)
            rawHunkLines.clear()
        }
        currentLines.clear()
        baseLines = null
        incomingLines.clear()
        baseLabel = null
        state = ParseState.OUTSIDE
    }

    for (idx in lines.indices) {
        val line = lines[idx]
        val lineNumber = idx + 1
        when (state) {
            ParseState.OUTSIDE -> when {
                isStartMarker(line) -> {
                    flushPlain()
                    state = ParseState.CURRENT
                    hunkStartLine = lineNumber
                    currentLabel = line.substring(7).trim().ifEmpty { "HEAD" }
                    baseLabel = null
                    currentLines.clear()
                    baseLines = null
                    incomingLines.clear()
                    rawHunkLines.clear()
                    rawHunkLines += line
                }
                isBaseMarker(line) || isSepMarker(line) || isEndMarker(line) -> {
                    malformed = true
                    plainBuf += line
                }
                else -> plainBuf += line
            }

            ParseState.CURRENT -> when {
                isStartMarker(line) -> {
                    malformed = true
                    abortOpenHunkToPlain()
                    plainBuf += line
                }
                isBaseMarker(line) -> {
                    rawHunkLines += line
                    baseLabel = line.substring(7).trim().ifEmpty { "base" }
                    baseLines = mutableListOf()
                    state = ParseState.BASE
                }
                isSepMarker(line) -> {
                    rawHunkLines += line
                    state = ParseState.INCOMING
                }
                isEndMarker(line) -> {
                    malformed = true
                    rawHunkLines += line
                    abortOpenHunkToPlain()
                }
                else -> {
                    rawHunkLines += line
                    currentLines += line
                }
            }

            ParseState.BASE -> when {
                isStartMarker(line) || isBaseMarker(line) || isEndMarker(line) -> {
                    malformed = true
                    rawHunkLines += line
                    abortOpenHunkToPlain()
                }
                isSepMarker(line) -> {
                    rawHunkLines += line
                    state = ParseState.INCOMING
                }
                else -> {
                    rawHunkLines += line
                    baseLines?.add(line)
                }
            }

            ParseState.INCOMING -> when {
                isStartMarker(line) || isSepMarker(line) || isBaseMarker(line) -> {
                    malformed = true
                    rawHunkLines += line
                    abortOpenHunkToPlain()
                }
                isEndMarker(line) -> {
                    val incomingLabel = line.substring(7).trim().ifEmpty { "incoming" }
                    segments += ConflictSegment.Hunk(
                        ConflictHunk(
                            id = nextId++,
                            startLine = hunkStartLine,
                            endLine = lineNumber,
                            currentLabel = currentLabel,
                            incomingLabel = incomingLabel,
                            baseLabel = baseLabel,
                            currentLines = currentLines.toList(),
                            baseLines = baseLines?.toList(),
                            incomingLines = incomingLines.toList(),
                        ),
                    )
                    currentLines.clear()
                    baseLines = null
                    incomingLines.clear()
                    rawHunkLines.clear()
                    baseLabel = null
                    state = ParseState.OUTSIDE
                }
                else -> {
                    rawHunkLines += line
                    incomingLines += line
                }
            }
        }
    }

    if (state != ParseState.OUTSIDE) {
        malformed = true
        abortOpenHunkToPlain()
    }
    flushPlain()

    return ParsedConflictFile(
        segments = segments,
        crlf = crlf,
        trailingNewline = trailingNewline,
        malformed = malformed,
    )
}

/** Вычислить итоговые строки для одного конфликтного блока по выбранной стратегии. */
fun resolveHunkLines(
    hunk: ConflictHunk,
    choice: ConflictChoice,
    manualText: String? = null,
): List<String> = when (choice) {
    ConflictChoice.CURRENT -> hunk.currentLines
    ConflictChoice.INCOMING -> hunk.incomingLines
    ConflictChoice.BOTH_CURRENT_FIRST -> hunk.currentLines + hunk.incomingLines
    ConflictChoice.BOTH_INCOMING_FIRST -> hunk.incomingLines + hunk.currentLines
    ConflictChoice.MANUAL -> {
        val raw = manualText.orEmpty()
        if (raw.isEmpty()) emptyList() else raw.replace("\r\n", "\n").split('\n')
    }
}

/** Собрать итоговый текст файла после применения решений ко всем блокам (сохраняя `crlf` и завершающий перевод строки). */
fun applyConflictResolutions(
    parsed: ParsedConflictFile,
    choices: Map<Int, ConflictChoice>,
    manualTexts: Map<Int, String> = emptyMap(),
): String {
    val outLines = mutableListOf<String>()
    for (seg in parsed.segments) {
        when (seg) {
            is ConflictSegment.Plain -> outLines.addAll(seg.lines)
            is ConflictSegment.Hunk -> {
                val choice = choices[seg.hunk.id] ?: ConflictChoice.CURRENT
                outLines.addAll(resolveHunkLines(seg.hunk, choice, manualTexts[seg.hunk.id]))
            }
        }
    }
    if (outLines.isEmpty()) {
        return if (parsed.trailingNewline) (if (parsed.crlf) "\r\n" else "\n") else ""
    }
    val sep = if (parsed.crlf) "\r\n" else "\n"
    val joined = outLines.joinToString(sep)
    return if (parsed.trailingNewline) joined + sep else joined
}

/** Проверить, остались ли в тексте неразрешённые маркеры конфликта Git. */
fun hasConflictMarkers(text: String): Boolean {
    if (text.isEmpty()) return false
    return text.replace("\r\n", "\n").lineSequence().any { line ->
        isStartMarker(line) || isBaseMarker(line) || isSepMarker(line) || isEndMarker(line)
    }
}
