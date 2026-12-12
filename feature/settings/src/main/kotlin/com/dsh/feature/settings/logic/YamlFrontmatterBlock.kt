package com.dsh.feature.settings.logic

/** Заголовок блочного YAML-скаляра (`|`, `|-`, `|+`, `>`, `>-`, `>+`, опционально с цифрой отступа). */
internal data class YamlBlockHeader(
    val folded: Boolean,
    val chomp: Char,
    val explicitIndent: Int?,
)

private val YAML_BLOCK_HEADER_REGEX = Regex("""^([|>])([+-]?\d*|\d*[+-]?)(?:\s+#.*)?$""")

internal fun parseYamlBlockHeader(rawValue: String): YamlBlockHeader? {
    val m = YAML_BLOCK_HEADER_REGEX.matchEntire(rawValue.trim()) ?: return null
    val style = m.groupValues[1][0]
    val mods = m.groupValues[2]
    var chomp = ' '
    val digits = StringBuilder()
    for (ch in mods) {
        when (ch) {
            '-', '+' -> chomp = ch
            in '1'..'9' -> digits.append(ch)
            '0' -> return null
        }
    }
    val indent = digits.toString().toIntOrNull()
    return YamlBlockHeader(folded = style == '>', chomp = chomp, explicitIndent = indent)
}

internal fun decodeYamlBlockScalar(rawLines: List<String>, header: YamlBlockHeader): String {
    if (rawLines.isEmpty()) return ""
    val indent = header.explicitIndent ?: rawLines
        .firstOrNull { it.isNotBlank() }
        ?.let { line ->
            var n = 0
            while (n < line.length && line[n] == ' ') n++
            if (n == 0 && line.startsWith("\t")) 1 else n
        }
        ?: 0

    val stripped = rawLines.map { line ->
        if (line.isBlank()) {
            ""
        } else if (indent > 0) {
            var cut = 0
            while (cut < indent && cut < line.length && (line[cut] == ' ' || line[cut] == '\t')) cut++
            line.substring(cut)
        } else {
            line
        }
    }

    val trailingEmpty = stripped.asReversed().takeWhile { it.isEmpty() }.size
    val core = stripped.dropLast(trailingEmpty)

    val joined = if (!header.folded) {
        core.joinToString("\n")
    } else {
        foldYamlLines(core)
    }

    return when (header.chomp) {
        '-' -> joined.trimEnd('\n')
        '+' -> joined + "\n".repeat(trailingEmpty)
        else -> joined.trimEnd('\n')
    }
}

private fun foldYamlLines(lines: List<String>): String {
    if (lines.isEmpty()) return ""
    val out = StringBuilder()
    var i = 0
    while (i < lines.size) {
        val cur = lines[i]
        val curMoreIndented = cur.isNotEmpty() && (cur[0] == ' ' || cur[0] == '\t')
        if (i == 0) {
            out.append(cur)
        } else {
            val prev = lines[i - 1]
            val prevEmpty = prev.isEmpty()
            val prevMoreIndented = prev.isNotEmpty() && (prev[0] == ' ' || prev[0] == '\t')
            when {
                cur.isEmpty() -> {
                    if (prevEmpty || prevMoreIndented) out.append('\n')
                }
                prevEmpty -> {
                    out.append('\n')
                    out.append(cur)
                }
                curMoreIndented || prevMoreIndented -> {
                    out.append('\n')
                    out.append(cur)
                }
                else -> {
                    out.append(' ')
                    out.append(cur)
                }
            }
        }
        i++
    }
    return out.toString()
}

internal fun appendYamlField(sb: StringBuilder, key: String, value: String) {
    val normalized = value.replace("\r\n", "\n").replace("\r", "\n")
    if ('\n' in normalized) {
        sb.append(key).append(": |-\n")
        normalized.split('\n').forEach { line ->
            if (line.isEmpty()) sb.append('\n')
            else sb.append("  ").append(line).append('\n')
        }
    } else {
        val escaped = "\"" + normalized.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        sb.append(key).append(": ").append(escaped).append('\n')
    }
}
