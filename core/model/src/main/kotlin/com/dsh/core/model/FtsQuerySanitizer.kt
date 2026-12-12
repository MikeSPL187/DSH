package com.dsh.core.model

/**
 * Очищает пользовательский ввод перед передачей в SQLite FTS4 `MATCH`,
 * исключая синтаксические ошибки от операторов `"`, `*`, `-`, `+`, `^`, `:`, `NEAR`, `AND`, `OR`, `NOT`.
 */
object FtsQuerySanitizer {
    private const val MAX_INPUT_CHARS = 256
    private const val MAX_TOKENS = 16
    private val FTS_KEYWORDS = setOf("NEAR", "AND", "OR", "NOT")

    /**
     * Преобразовать сырой запрос в безопасное FTS4 выражение `"tok1"* "tok2"*`
     * или вернуть `null`, если полезных токенов не осталось.
     */
    fun sanitize(raw: String): String? {
        val bounded = raw.trim().take(MAX_INPUT_CHARS)
        if (bounded.isEmpty()) return null

        val tokens = ArrayList<String>(8)
        val current = StringBuilder()

        fun flushToken() {
            if (current.isEmpty()) return
            val tok = current.toString()
            current.setLength(0)
            if (tok !in FTS_KEYWORDS) {
                tokens.add("\"$tok\"*")
            }
        }

        for (ch in bounded) {
            if (Character.isLetterOrDigit(ch) || ch == '_') {
                current.append(ch)
            } else {
                flushToken()
                if (tokens.size >= MAX_TOKENS) break
            }
        }
        if (tokens.size < MAX_TOKENS) {
            flushToken()
        }

        return if (tokens.isEmpty()) null else tokens.joinToString(" ")
    }
}
