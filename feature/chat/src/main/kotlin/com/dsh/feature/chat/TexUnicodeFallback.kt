package com.dsh.feature.chat

/**
 * Чистый Kotlin-конвертер TeX-выражений в читаемый Unicode для встроенного показа в чате
 * (греческие буквы, математические операторы, дроби, корни, надстрочные и подстрочные индексы).
 *
 * Простые ASCII-фрагменты без TeX-конструкций (например `$a * b * c$`) не трансформируются
 * функцией [hasTexConstructs], чтобы не ломать существующие ожидания inline-парсера.
 */
object TexUnicodeFallback {

    private val commandRegex = Regex("""\\([A-Za-z]+)""")
    private val multiHorizontalSpaceRegex = Regex("""[ \t]{2,}""")

    private val greekAndSymbols: Map<String, String> = mapOf(
        // Строчные греческие
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "omicron" to "ο", "pi" to "π", "varpi" to "ϖ", "rho" to "ρ",
        "varrho" to "ϱ", "sigma" to "σ", "varsigma" to "ς", "tau" to "τ",
        "upsilon" to "υ", "phi" to "φ", "varphi" to "ϕ", "chi" to "χ",
        "psi" to "ψ", "omega" to "ω",
        // Заглавные греческие
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
        "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        // Операторы и отношения
        "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±", "mp" to "∓",
        "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥",
        "ne" to "≠", "neq" to "≠", "approx" to "≈", "equiv" to "≡",
        "sim" to "∼", "simeq" to "≃", "cong" to "≅", "propto" to "∝",
        "ll" to "≪", "gg" to "≫",
        // Калькулюс, суммы, множества, логика
        "infty" to "∞", "partial" to "∂", "nabla" to "∇",
        "sum" to "∑", "prod" to "∏", "int" to "∫", "iint" to "∬", "iiint" to "∭", "oint" to "∮",
        "in" to "∈", "notin" to "∉", "ni" to "∋",
        "subset" to "⊂", "subseteq" to "⊆", "supset" to "⊃", "supseteq" to "⊇",
        "cup" to "∪", "cap" to "∩", "setminus" to "∖",
        "emptyset" to "∅", "varnothing" to "∅",
        "forall" to "∀", "exists" to "∃", "nexists" to "∄",
        "neg" to "¬", "lnot" to "¬", "land" to "∧", "wedge" to "∧", "lor" to "∨", "vee" to "∨",
        "oplus" to "⊕", "otimes" to "⊗", "circ" to "∘", "bullet" to "•", "star" to "⋆",
        // Стрелки
        "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "leftrightarrow" to "↔",
        "Rightarrow" to "⇒", "Leftarrow" to "⇐", "Leftrightarrow" to "⇔", "iff" to "⇔",
        "implies" to "⇒", "mapsto" to "↦", "uparrow" to "↑", "downarrow" to "↓",
        // Прочие символы
        "dots" to "…", "ldots" to "…", "cdots" to "⋯", "vdots" to "⋮", "ddots" to "⋱",
        "degree" to "°", "angle" to "∠", "perp" to "⊥", "parallel" to "∥",
        "therefore" to "∴", "because" to "∵", "hbar" to "ℏ", "ell" to "ℓ",
        "Re" to "ℜ", "Im" to "ℑ", "aleph" to "ℵ", "prime" to "′",
        "quad" to "  ", "qquad" to "    ",
    )

    private val blackboard: Map<Char, String> = mapOf(
        'N' to "ℕ", 'Z' to "ℤ", 'Q' to "ℚ", 'R' to "ℝ", 'C' to "ℂ", 'H' to "ℍ", 'P' to "ℙ", 'E' to "𝔼",
    )

    private val superscripts: Map<Char, Char> = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ', 'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ',
        'e' to 'ᵉ', 'f' to 'ᶠ', 'g' to 'ᵍ', 'h' to 'ʰ', 'j' to 'ʲ', 'k' to 'ᵏ',
        'l' to 'ˡ', 'm' to 'ᵐ', 'o' to 'ᵒ', 'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ',
        't' to 'ᵗ', 'u' to 'ᵘ', 'v' to 'ᵛ', 'w' to 'ʷ', 'x' to 'ˣ', 'y' to 'ʸ', 'z' to 'ᶻ',
    )

    private val subscripts: Map<Char, Char> = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
        'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ',
        's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
    )

    private val stripCommands = setOf("left", "right", "big", "Big", "bigg", "Bigg", "displaystyle", "textstyle", "limits")
    private val unwrapCommands = setOf("text", "textrm", "mathrm", "mathbf", "mathit", "mathsf", "mathtt", "operatorname", "mathcal")

    /** Убрать внешние разделители `$...$`, `$$...$$`, `\(...\)`, `\[...\]`. */
    fun stripDelimiters(raw: String): String {
        val s = raw.trim()
        return when {
            s.startsWith("$$") && s.endsWith("$$") && s.length >= 4 -> s.substring(2, s.length - 2).trim()
            s.startsWith("\\[") && s.endsWith("\\]") && s.length >= 4 -> s.substring(2, s.length - 2).trim()
            s.startsWith("\\(") && s.endsWith("\\)") && s.length >= 4 -> s.substring(2, s.length - 2).trim()
            s.startsWith("$") && s.endsWith("$") && s.length >= 2 -> s.substring(1, s.length - 1).trim()
            else -> s
        }
    }

    /** Есть ли в строке реальные TeX-конструкции (`\cmd`, степени `^`, индексы `_`, группы `{...}`). */
    fun hasTexConstructs(inner: String): Boolean {
        if (inner.contains('^') || inner.contains('_') || inner.contains('{')) return true
        return commandRegex.containsMatchIn(inner)
    }

    /** Преобразовать TeX-выражение (с разделителями или без) в читаемый Unicode, сохраняя переносы строк `\n`. */
    fun render(tex: String): String {
        val inner = stripDelimiters(tex)
        if (inner.isEmpty()) return ""
        return renderSegment(inner, depth = 0)
            .replace("\r\n", "\n")
            .split('\n')
            .joinToString("\n") { line -> line.replace(multiHorizontalSpaceRegex, " ").trim() }
            .trim()
    }

    private fun renderSegment(input: String, depth: Int): String {
        if (depth > 16) return input
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when (ch) {
                '\\' -> {
                    if (i + 1 >= input.length) {
                        out.append('\\')
                        i++
                        continue
                    }
                    val next = input[i + 1]
                    if (!next.isLetter()) {
                        when (next) {
                            '{', '}', '%', '$', '&', '#', '_' -> out.append(next)
                            ',', ';', ':', ' ' -> out.append(' ')
                            '!' -> Unit // negative thin space
                            '\\' -> out.append('\n')
                            else -> out.append(next)
                        }
                        i += 2
                        continue
                    }
                    var end = i + 1
                    while (end < input.length && input[end].isLetter()) end++
                    val cmd = input.substring(i + 1, end)
                    i = end
                    when {
                        cmd == "frac" || cmd == "dfrac" || cmd == "tfrac" -> {
                            val (num, afterNum) = readGroup(input, i)
                            val (den, afterDen) = readGroup(input, afterNum)
                            i = afterDen
                            val rNum = renderSegment(num, depth + 1)
                            val rDen = renderSegment(den, depth + 1)
                            val numWrap = if (needsParens(rNum)) "($rNum)" else rNum
                            val denWrap = if (needsParens(rDen)) "($rDen)" else rDen
                            out.append(numWrap).append('/').append(denWrap)
                        }
                        cmd == "sqrt" -> {
                            var cursor = skipSpaces(input, i)
                            var degree: String? = null
                            if (cursor < input.length && input[cursor] == '[') {
                                val close = input.indexOf(']', cursor + 1)
                                if (close > cursor) {
                                    degree = renderSegment(input.substring(cursor + 1, close), depth + 1)
                                    cursor = close + 1
                                }
                            }
                            val (rad, afterRad) = readGroup(input, cursor)
                            i = afterRad
                            val rRad = renderSegment(rad, depth + 1)
                            val prefix = when (degree) {
                                null -> "√"
                                "3" -> "∛"
                                "4" -> "∜"
                                else -> "${toSuperscript(degree)}√"
                            }
                            out.append(prefix)
                            if (rRad.length == 1) out.append(rRad) else out.append('(').append(rRad).append(')')
                        }
                        cmd == "mathbb" -> {
                            val (arg, after) = readGroup(input, i)
                            i = after
                            val rendered = arg.map { blackboard[it] ?: it.toString() }.joinToString("")
                            out.append(rendered)
                        }
                        cmd in unwrapCommands -> {
                            val (arg, after) = readGroup(input, i)
                            i = after
                            out.append(if (cmd == "text" || cmd == "textrm") arg else renderSegment(arg, depth + 1))
                        }
                        cmd in stripCommands -> Unit
                        else -> {
                            val sym = greekAndSymbols[cmd]
                            if (sym != null) {
                                out.append(sym)
                            } else {
                                out.append(cmd)
                            }
                        }
                    }
                }
                '^' -> {
                    val (arg, after) = readGroup(input, i + 1)
                    i = after
                    val rArg = renderSegment(arg, depth + 1)
                    out.append(toSuperscript(rArg))
                }
                '_' -> {
                    val (arg, after) = readGroup(input, i + 1)
                    i = after
                    val rArg = renderSegment(arg, depth + 1)
                    out.append(toSubscript(rArg))
                }
                '{', '}' -> {
                    // Убираем служебные группирующие скобки.
                    i++
                }
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun skipSpaces(s: String, start: Int): Int {
        var i = start
        while (i < s.length && s[i] == ' ') i++
        return i
    }

    private fun readGroup(s: String, start: Int): Pair<String, Int> {
        val pos = skipSpaces(s, start)
        if (pos >= s.length) return "" to pos
        if (s[pos] != '{') {
            if (s[pos] == '\\') {
                var end = pos + 1
                while (end < s.length && s[end].isLetter()) end++
                if (end == pos + 1 && end < s.length) end++
                return s.substring(pos, end) to end
            }
            return s[pos].toString() to (pos + 1)
        }
        var depth = 0
        var i = pos
        while (i < s.length) {
            when (s[i]) {
                '\\' -> i += 2
                '{' -> {
                    depth++
                    i++
                }
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return s.substring(pos + 1, i) to (i + 1)
                    }
                    i++
                }
                else -> i++
            }
        }
        return s.substring(pos + 1) to s.length
    }

    private fun needsParens(expr: String): Boolean {
        val t = expr.trim()
        if (t.length <= 1) return false
        return t.any { it == ' ' || it == '+' || it == '-' || it == '/' || it == '×' || it == '·' }
    }

    private fun toSuperscript(text: String): String {
        if (text.isEmpty()) return ""
        val mapped = StringBuilder(text.length)
        for (ch in text) {
            val sup = superscripts[ch] ?: return if (text.length == 1) "^$text" else "^($text)"
            mapped.append(sup)
        }
        return mapped.toString()
    }

    private fun toSubscript(text: String): String {
        if (text.isEmpty()) return ""
        val mapped = StringBuilder(text.length)
        for (ch in text) {
            val sub = subscripts[ch] ?: return if (text.length == 1) "_$text" else "_($text)"
            mapped.append(sub)
        }
        return mapped.toString()
    }
}
