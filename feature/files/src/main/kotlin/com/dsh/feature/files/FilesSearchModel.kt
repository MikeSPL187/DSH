package com.dsh.feature.files

import com.dsh.core.model.WorkspacePathGuard
import java.io.File

// ── Поиск по тексту во всём проекте ──

/**
 * Строка с найденным текстом: номер (с 1), где совпадение в тексте файла — как в правке (переводы строк `\n`) —
 * и отрезок строки для показа: без отступа, а если совпадение далеко — с «…» за [GREP_LEAD] знаков до него.
 * [start]..[end] — найденное внутри [snippet].
 */
data class TextHit(
    val line: Int,
    val offset: Int,
    val snippet: String,
    val start: Int,
    val end: Int,
    val colStart: Int = -1,
)

/** Найденное в одном файле: путь от корня, первые строки (не больше [GREP_KEEP]) и сколько всего. */
data class FileHits(val path: String, val hits: List<TextHit>, val total: Int)

/** Итог поиска: файлы с совпадениями, всего строк и упёрся ли поиск в предел [GREP_MAX_LINES]. */
data class TextSearch(val files: List<FileHits>, val lines: Int, val capped: Boolean)

/**
 * Быстрый поиск по проекту (например, системный `rg` в PRoot с поддержкой `.gitignore` и glob-фильтров).
 * Если [available] возвращает `false` или [search] вернул `null`, UI падает на локальный [searchText].
 */
interface FilesSearch {
    fun available(): Boolean
    suspend fun search(query: String, glob: String = "", maxLines: Int = GREP_MAX_LINES): TextSearch?
}

/**
 * Проверить, подходит ли относительный путь [relativePath] (через `/`) под список glob-масок [globSpec].
 * Маски разделяются запятой или пробелом; префикс `!` исключает совпадение; поддерживаются `**`, `*`, `?`.
 * Маска без `/` (например `*.kt`) проверяется и против имени файла, и против всего пути.
 */
private data class CompiledGlobSpec(
    val includes: List<Pair<Boolean, Regex>>,
    val excludes: List<Pair<Boolean, Regex>>,
)

private val globSpecCache = object : LinkedHashMap<String, CompiledGlobSpec>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CompiledGlobSpec>?): Boolean = size > 128
}

private fun compileGlobSpec(globSpec: String): CompiledGlobSpec = synchronized(globSpecCache) {
    globSpecCache.getOrPut(globSpec) {
        val tokens = globSpec.split(',', ' ', '\t', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val includes = mutableListOf<Pair<Boolean, Regex>>()
        val excludes = mutableListOf<Pair<Boolean, Regex>>()
        for (token in tokens) {
            val rawPattern = when {
                token.startsWith('!') && token.length > 1 -> token.substring(1)
                token == "!" -> continue
                else -> token
            }.replace('\\', '/').trimStart('/')
            val entry = ('/' in rawPattern) to globToRegex(rawPattern)
            if (token.startsWith('!')) excludes += entry else includes += entry
        }
        CompiledGlobSpec(includes, excludes)
    }
}

fun globMatches(relativePath: String, globSpec: String): Boolean {
    if (globSpec.isBlank()) return true
    val compiled = compileGlobSpec(globSpec)
    if (compiled.includes.isEmpty() && compiled.excludes.isEmpty()) return true
    val norm = relativePath.replace('\\', '/').trimStart('/')
    val base = norm.substringAfterLast('/')
    fun matches(entry: Pair<Boolean, Regex>): Boolean =
        if (entry.first) entry.second.matches(norm) else entry.second.matches(base) || entry.second.matches(norm)
    if (compiled.includes.isNotEmpty() && compiled.includes.none(::matches)) return false
    if (compiled.excludes.any(::matches)) return false
    return true
}

private fun globToRegex(glob: String): Regex {
    val sb = StringBuilder("^")
    var i = 0
    while (i < glob.length) {
        when (val ch = glob[i]) {
            '*' -> {
                if (i + 1 < glob.length && glob[i + 1] == '*') {
                    val hasSlash = i + 2 < glob.length && glob[i + 2] == '/'
                    if (hasSlash) {
                        sb.append("(?:.*/)?")
                        i += 3
                    } else {
                        sb.append(".*")
                        i += 2
                    }
                } else {
                    sb.append("[^/]*")
                    i++
                }
            }
            '?' -> { sb.append("[^/]"); i++ }
            '.', '+', '(', ')', '|', '^', '$', '{', '}', '[', ']', '\\' -> { sb.append('\\').append(ch); i++ }
            else -> { sb.append(ch); i++ }
        }
    }
    sb.append('$')
    return Regex(sb.toString(), RegexOption.IGNORE_CASE)
}

/** Сколько знаков строки оставить перед совпадением. */
const val GREP_LEAD = 18
/** Сколько строк файла показать до «Ещё N в этом файле» (+1 — чтобы знать, куда ведёт «Ещё»). */
const val GREP_SHOW = 5
const val GREP_KEEP = GREP_SHOW + 1
/** Больше строк не ищем — просим уточнить запрос. */
const val GREP_MAX_LINES = 1000
/** Длиннее строки (сжатый код) обрезаются после совпадения. */
private const val GREP_TAIL = 160

/** Строки [text] с [query] без учёта регистра: первые [keep] и сколько всего (не больше [limit]). */
internal fun grepText(text: String, query: String, keep: Int = GREP_KEEP, limit: Int = Int.MAX_VALUE): Pair<List<TextHit>, Int> {
    val cleanQuery = query.replace("\r", "").replace("\n", "")
    if (cleanQuery.isEmpty()) return emptyList<TextHit>() to 0
    val out = ArrayList<TextHit>()
    var total = 0
    var pos = 0
    var no = 1
    var counted = 0
    while (total < limit && pos <= text.length) {
        val k = text.indexOf(cleanQuery, pos, ignoreCase = true)
        if (k < 0) break
        for (x in counted until k) if (text[x] == '\n') no++
        counted = k
        val ls = text.lastIndexOf('\n', k - 1) + 1
        val le = text.indexOf('\n', k).let { if (it < 0) text.length else it }
        total++
        if (out.size < keep) {
            val line = text.substring(ls, le)
            val col = k - ls
            val lead = line.length - line.trimStart().length
            val from = maxOf(minOf(lead, col), col - GREP_LEAD)
            val cut = if (from > lead) "…" else ""
            val tailEnd = minOf(line.length, col + cleanQuery.length + GREP_TAIL)
            val snippet = cut + line.substring(from, tailEnd) + if (tailEnd < line.length) "…" else ""
            val s = (cut.length + col - from).coerceIn(0, snippet.length)
            val e = (s + cleanQuery.length).coerceIn(s, snippet.length)
            out += TextHit(no, k, snippet, s, e, colStart = col)
        }
        // Одна строка — одна находка: дальше ищем со следующей.
        pos = le + 1
    }
    return out to total
}

/**
 * Найти [query] в тексте файлов [files] проекта [root]: только то, что откроется в правке (строгий UTF-8 до
 * [MAX_EDIT_BYTES]), не больше [maxLines] строк. [active] = false — поиск устарел (запрос сменился), бросаем.
 */
internal fun searchText(
    root: File,
    files: List<File>,
    query: String,
    maxLines: Int = GREP_MAX_LINES,
    glob: String = "",
    walkCapped: Boolean = false,
    active: () -> Boolean = { true },
): TextSearch {
    val out = ArrayList<FileHits>()
    var lines = 0
    for (f in files) {
        if (!active() || lines >= maxLines) break
        val rel = relPath(root, f)
        if (glob.isNotBlank() && !globMatches(rel, glob)) continue
        if (f.length() > MAX_EDIT_BYTES || f.length() < query.length) continue
        val raw = runCatching { f.readBytes() }.getOrNull()?.let(::strictText) ?: continue
        val text = if ('\r' in raw) raw.replace("\r\n", "\n") else raw
        val (hits, total) = grepText(text, query, limit = maxLines - lines)
        if (total == 0) continue
        lines += total
        out += FileHits(rel, hits, total)
    }
    return TextSearch(out.sortedBy { it.path.lowercase() }, lines, lines >= maxLines || walkCapped)
}

/** Filesystem attributes captured off the UI thread for a directory listing. */
internal data class DirectoryEntry(
    val file: File,
    val relativePath: String,
    val directory: Boolean,
    val size: Long,
    val modified: Long,
)

internal fun directoryEntries(root: File, dir: File): List<DirectoryEntry> {
    val children = WorkspacePathGuard.listSafeChildren(root, dir)
        .filterTo(ArrayList()) { it.file.name != ".git" }
    children.sortWith(SAFE_CHILD_COMPARATOR)
    val rootAbs = root.absolutePath
    return children.map { stat ->
        val rel = stat.file.absolutePath.removePrefix(rootAbs).trimStart('/', '\\').replace('\\', '/')
        DirectoryEntry(stat.file, rel, stat.isDirectory, stat.size, stat.lastModifiedMillis)
    }
}

/** Лёгкий подсчёт видимых дочерних элементов папки без сортировки и `lowercase()`; `null` при ошибке доступа. */
internal fun countVisibleChildren(dir: File, root: File): Int? =
    WorkspacePathGuard.countSafeChildren(root, dir, excludeDotGit = true)
