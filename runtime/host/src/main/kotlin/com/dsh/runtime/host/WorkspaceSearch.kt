package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Поиск по тексту в проекте через системный ripgrep (`/usr/bin/rg`) внутри rootfs.
 *
 * Учитывает `.gitignore` и пользовательские glob-фильтры (`*.kt`, `!build/`).
 * Вся работа с подпроцессом идёт на `Dispatchers.IO`, с жёстким лимитом stdout и таймаутом.
 */
class WorkspaceSearch(
    private val layout: RuntimeLayout,
    private val workspaceRoot: File,
) {
    data class MatchHit(
        val line: Int,
        val offset: Int,
        val snippet: String,
        val start: Int,
        val end: Int,
    )

    data class FileMatch(
        val path: String,
        val hits: List<MatchHit>,
        val total: Int,
    )

    data class ResultSet(
        val files: List<FileMatch>,
        val lines: Int,
        val capped: Boolean,
    )

    /** Доступен ли системный `rg` внутри установленного rootfs. */
    fun available(): Boolean =
        layout.prootBinary.isFile && File(layout.rootfsDir, "usr/bin/rg").exists()

    /**
     * Выполнить поиск [query] в проекте [project] с опциональными glob-масками [globSpec].
     * Возвращает `null`, если `rg` недоступен, путь некорректен или процесс завершился ошибкой (exit > 1).
     */
    suspend fun search(
        project: String,
        query: String,
        globSpec: String = "",
        maxLines: Int = DEFAULT_MAX_LINES,
        perFileKeep: Int = DEFAULT_PER_FILE_KEEP,
    ): ResultSet? = withContext(Dispatchers.IO) {
        if (!available() || query.isBlank()) return@withContext null
        val projectDir = resolveProjectDir(project) ?: return@withContext null
        if (!projectDir.isDirectory) return@withContext null
        val cleanProject = project.trim('/')
        val guestRoot = if (cleanProject.isEmpty()) "/workspace" else "/workspace/$cleanProject"
        val argv = buildRgArgv(guestRoot, query, globSpec, maxLines)
        val exec = ProotCommandBuilder.buildExec(
            layout = layout,
            argv = argv,
            workspacePath = workspaceRoot.absolutePath,
        )
        runSuspendCatching {
            val pb = ProcessBuilder(exec.command)
            pb.environment().putAll(exec.environment)
            pb.redirectErrorStream(false)
            pb.redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
            val proc = pb.start()
            val timedOut = AtomicBoolean(false)
            val truncatedByLimit = AtomicBoolean(false)
            try {
                val stdout = coroutineScope {
                    val watchdog = launch {
                        delay(TIMEOUT_SECONDS * 1_000L)
                        timedOut.set(true)
                        proc.destroyForcibly()
                    }
                    try {
                        readBoundedStdout(proc, MAX_STDOUT_BYTES, truncatedByLimit)
                    } finally {
                        watchdog.cancel()
                    }
                }
                val finished = proc.waitFor(if (timedOut.get() || truncatedByLimit.get()) 1L else TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (!finished) {
                    timedOut.set(true)
                    proc.destroyForcibly()
                    proc.waitFor(500L, TimeUnit.MILLISECONDS)
                }
                val exitCode = if (!proc.isAlive) runCatching { proc.exitValue() }.getOrNull() else null
                val forcedStop = timedOut.get() || truncatedByLimit.get() || exitCode == 137 || exitCode == 143
                evaluateProcessOutput(
                    stdout = stdout,
                    exitCode = exitCode,
                    forcedStop = forcedStop,
                    stripPrefix = "$guestRoot/",
                    queryLength = query.length,
                    maxLines = maxLines,
                    perFileKeep = perFileKeep,
                )
            } catch (ce: CancellationException) {
                proc.destroyForcibly()
                throw ce
            } finally {
                if (proc.isAlive) proc.destroyForcibly()
            }
        }.getOrNull()
    }

    private fun resolveProjectDir(project: String): File? {
        if (project.isBlank()) return workspaceRoot
        return WorkspacePathGuard.resolveInside(workspaceRoot, project)
    }

    private fun readBoundedStdout(proc: Process, maxBytes: Int, truncatedByLimit: AtomicBoolean): String {
        val out = ByteArrayOutputStream()
        proc.inputStream.use { input ->
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                val take = minOf(n, maxBytes - total)
                if (take > 0) {
                    out.write(buf, 0, take)
                    total += take
                }
                if (total >= maxBytes) {
                    truncatedByLimit.set(true)
                    proc.destroyForcibly()
                    break
                }
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val RG_BIN = "/usr/bin/rg"
        const val DEFAULT_MAX_LINES = 1000
        const val DEFAULT_PER_FILE_KEEP = 6
        private const val GREP_LEAD = 18
        private const val GREP_TAIL = 160
        private const val MAX_STDOUT_BYTES = 8 * 1024 * 1024
        private const val TIMEOUT_SECONDS = 15L

        private val json = Json { ignoreUnknownKeys = true }

        /** Собрать безопасный argv для `rg --json` без инъекции флагов. */
        internal fun buildRgArgv(
            guestRoot: String,
            query: String,
            globSpec: String,
            maxLines: Int = DEFAULT_MAX_LINES,
        ): List<String> {
            val args = mutableListOf(
                RG_BIN,
                "--no-config",
                "--json",
                "--ignore-case",
                "--fixed-strings",
                "--no-messages",
                "--max-filesize",
                "1M",
                "--max-count",
                maxLines.coerceAtLeast(1).toString(),
            )
            parseGlobs(globSpec).forEach { pattern ->
                // Регистронезависимая маска `--iglob`, синхронно с fallback globMatches (DSH-114).
                args.add("--iglob=$pattern")
            }
            args.add("--")
            args.add(query)
            args.add(guestRoot)
            return args
        }

        /** Разбить строку glob-масок (через запятую или пробел), отбросив пустые и содержащие NUL. */
        internal fun parseGlobs(globSpec: String): List<String> =
            globSpec.split(',', ' ', '\t', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() && '\u0000' !in it }

        /**
         * Преобразовать вывод подпроцесса `rg` в [ResultSet].
         * При принудительном завершении по лимиту байт/таймауту (`forcedStop`, SIGKILL/137)
         * возвращает уже собранные совпадения с `capped = true` вместо `null`.
         */
        internal fun evaluateProcessOutput(
            stdout: String,
            exitCode: Int?,
            forcedStop: Boolean,
            stripPrefix: String = "",
            queryLength: Int = 1,
            maxLines: Int = DEFAULT_MAX_LINES,
            perFileKeep: Int = DEFAULT_PER_FILE_KEEP,
        ): ResultSet? {
            if (forcedStop) {
                return parseRgJsonOutput(
                    raw = stdout,
                    stripPrefix = stripPrefix,
                    queryLength = queryLength,
                    maxLines = maxLines,
                    perFileKeep = perFileKeep,
                ).copy(capped = true)
            }
            // rg: 0 = найдено, 1 = нет совпадений, >=2 = ошибка аргументов/доступа.
            if (exitCode != 0 && exitCode != 1) return null
            return parseRgJsonOutput(
                raw = stdout,
                stripPrefix = stripPrefix,
                queryLength = queryLength,
                maxLines = maxLines,
                perFileKeep = perFileKeep,
            )
        }

        /**
         * Чистый парсер NDJSON-вывода `rg --json` (проверяется юнит-тестами без PRoot).
         * Использует [parseBoundedJson] (глубина <= 256).
         */
        fun parseRgJsonOutput(
            raw: String,
            stripPrefix: String = "",
            queryLength: Int = 1,
            maxLines: Int = DEFAULT_MAX_LINES,
            perFileKeep: Int = DEFAULT_PER_FILE_KEEP,
        ): ResultSet {
            if (raw.isBlank()) return ResultSet(emptyList(), 0, capped = false)
            val grouped = linkedMapOf<String, MutableList<MatchHit>>()
            val totals = linkedMapOf<String, Int>()
            var totalLines = 0
            var capped = false
            val normPrefix = stripPrefix.trimStart('/').let { if (it.isEmpty()) "" else "$it/".replace("//", "/") }

            for (rawLine in raw.lineSequence()) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) continue
                val obj = runCatching { json.parseBoundedJson(trimmed) as? JsonObject }.getOrNull() ?: continue
                if (obj.str("type") != "match") continue
                val data = obj["data"] as? JsonObject ?: continue
                val rawPath = (data["path"] as? JsonObject)?.str("text") ?: continue
                val relPath = normalizePath(rawPath, stripPrefix, normPrefix)
                if (relPath.isEmpty()) continue

                if (totalLines >= maxLines) {
                    capped = true
                    break
                }

                val lineNumber = data.int("line_number") ?: continue
                val absoluteOffset = data.int("absolute_offset") ?: 0
                val lineText = ((data["lines"] as? JsonObject)?.str("text") ?: "").trimEnd('\r', '\n')
                val submatches = data["submatches"] as? JsonArray
                val firstSub = submatches?.firstOrNull() as? JsonObject
                val byteStart = firstSub?.int("start") ?: 0
                val byteEnd = firstSub?.int("end") ?: (byteStart + queryLength.coerceAtLeast(1))

                val colStart = utf8ByteOffsetToCharIndex(lineText, byteStart)
                val colEnd = utf8ByteOffsetToCharIndex(lineText, byteEnd).coerceAtLeast(colStart)
                val matchLen = (colEnd - colStart).coerceAtLeast(1).coerceAtMost((lineText.length - colStart).coerceAtLeast(0))

                totalLines++
                totals[relPath] = (totals[relPath] ?: 0) + 1
                val bucket = grouped.getOrPut(relPath) { ArrayList() }
                if (bucket.size < perFileKeep) {
                    val (snippet, s, e) = buildSnippet(lineText, colStart, matchLen)
                    val offset = (absoluteOffset + colStart).coerceAtLeast(0)
                    bucket += MatchHit(line = lineNumber, offset = offset, snippet = snippet, start = s, end = e)
                }
            }

            val files = grouped.entries
                .sortedBy { it.key.lowercase() }
                .map { (path, hits) -> FileMatch(path = path, hits = hits, total = totals[path] ?: hits.size) }
            return ResultSet(files = files, lines = totalLines, capped = capped || totalLines >= maxLines)
        }

        private fun normalizePath(rawPath: String, stripPrefix: String, normPrefix: String): String {
            var p = rawPath.replace('\\', '/')
            if (stripPrefix.isNotEmpty() && p.startsWith(stripPrefix)) {
                p = p.removePrefix(stripPrefix)
            } else if (normPrefix.isNotEmpty() && p.trimStart('/').startsWith(normPrefix)) {
                p = p.trimStart('/').removePrefix(normPrefix)
            }
            return p.removePrefix("./").trimStart('/')
        }

        /** Перевести байтовое смещение UTF-8 (из ripgrep) в индекс UTF-16 `String`. */
        internal fun utf8ByteOffsetToCharIndex(text: String, byteOffset: Int): Int {
            if (byteOffset <= 0 || text.isEmpty()) return 0
            var bytes = 0
            var i = 0
            while (i < text.length && bytes < byteOffset) {
                val cp = Character.codePointAt(text, i)
                bytes += when {
                    cp <= 0x7F -> 1
                    cp <= 0x7FF -> 2
                    cp <= 0xFFFF -> 3
                    else -> 4
                }
                i += Character.charCount(cp)
            }
            return i.coerceIn(0, text.length)
        }

        private fun buildSnippet(line: String, col: Int, matchLen: Int): Triple<String, Int, Int> {
            val safeCol = col.coerceIn(0, line.length)
            val safeEnd = (safeCol + matchLen).coerceIn(safeCol, line.length)
            val lead = line.length - line.trimStart().length
            val from = maxOf(minOf(lead, safeCol), safeCol - GREP_LEAD).coerceIn(0, line.length)
            val cut = if (from > lead) "…" else ""
            val tailEnd = minOf(line.length, safeEnd + GREP_TAIL)
            val snippet = cut + line.substring(from, tailEnd) + if (tailEnd < line.length) "…" else ""
            val s = (cut.length + safeCol - from).coerceIn(0, snippet.length)
            val e = (s + (safeEnd - safeCol)).coerceIn(s, snippet.length)
            return Triple(snippet, s, e)
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.int(key: String): Int? =
            (this[key] as? JsonPrimitive)?.content?.toIntOrNull()
    }
}
