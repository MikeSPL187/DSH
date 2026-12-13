package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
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
            val parser = StreamingRgParser(
                stripPrefix = "$guestRoot/",
                queryLength = query.length,
                maxLines = maxLines,
                perFileKeep = perFileKeep,
            )
            val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    proc.destroyForcibly()
                    runCatching { proc.inputStream.close() }
                }
            }
            try {
                coroutineScope {
                    val watchdog = launch {
                        delay(TIMEOUT_SECONDS * 1_000L)
                        timedOut.set(true)
                        proc.destroyForcibly()
                        runCatching { proc.inputStream.close() }
                    }
                    try {
                        streamRgOutput(proc, parser, MAX_STDOUT_BYTES, truncatedByLimit)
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
                when {
                    forcedStop -> parser.build(forcedCapped = true)
                    exitCode != 0 && exitCode != 1 -> null
                    else -> parser.build(forcedCapped = false)
                }
            } catch (ce: CancellationException) {
                proc.destroyForcibly()
                runCatching { proc.inputStream.close() }
                throw ce
            } finally {
                cancelHook?.dispose()
                if (proc.isAlive) proc.destroyForcibly()
            }
        }.getOrNull()
    }

    private fun resolveProjectDir(project: String): File? {
        if (project.isBlank()) return workspaceRoot
        return WorkspacePathGuard.resolveInside(workspaceRoot, project)
    }

    private fun streamRgOutput(
        proc: Process,
        parser: StreamingRgParser,
        maxBytes: Int,
        truncatedByLimit: AtomicBoolean,
    ) {
        var bytesApprox = 0L
        runCatching {
            BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8), 16 * 1024).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    bytesApprox += line.length.toLong() + 1L
                    if (bytesApprox > maxBytes) {
                        truncatedByLimit.set(true)
                        proc.destroyForcibly()
                        break
                    }
                    if (parser.feedLine(line)) {
                        truncatedByLimit.set(true)
                        proc.destroyForcibly()
                        break
                    }
                }
            }
        }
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
         * Потоковый NDJSON-парсер вывода `rg --json`: возвращает `true` из [feedLine], как только достигнут
         * глобальный лимит [maxLines], чтобы немедленно остановить подпроцесс без буферизации 8 MiB (AG-OPT-11).
         */
        internal class StreamingRgParser(
            private val stripPrefix: String = "",
            private val queryLength: Int = 1,
            private val maxLines: Int = DEFAULT_MAX_LINES,
            private val perFileKeep: Int = DEFAULT_PER_FILE_KEEP,
        ) {
            private val grouped = linkedMapOf<String, MutableList<MatchHit>>()
            private val totals = linkedMapOf<String, Int>()
            private val normPrefix = stripPrefix.trimStart('/').let { if (it.isEmpty()) "" else "$it/".replace("//", "/") }
            private var totalLines = 0
            private var capped = false

            /** Возвращает `true`, если глобальный лимит [maxLines] достигнут и дальнейшее чтение не нужно. */
            fun feedLine(rawLine: String): Boolean {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) return false
                val obj = runCatching { json.parseBoundedJson(trimmed) as? JsonObject }.getOrNull() ?: return false
                if (obj.str("type") != "match") return false
                val data = obj["data"] as? JsonObject ?: return false
                val rawPath = (data["path"] as? JsonObject)?.str("text") ?: return false
                val relPath = normalizePath(rawPath, stripPrefix, normPrefix)
                if (relPath.isEmpty()) return false

                if (totalLines >= maxLines) {
                    capped = true
                    return true
                }

                val lineNumber = data.int("line_number") ?: return false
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
                if (totalLines >= maxLines) {
                    capped = true
                    return true
                }
                return false
            }

            fun build(forcedCapped: Boolean): ResultSet {
                val files = grouped.entries
                    .sortedBy { it.key.lowercase() }
                    .map { (path, hits) -> FileMatch(path = path, hits = hits, total = totals[path] ?: hits.size) }
                return ResultSet(files = files, lines = totalLines, capped = forcedCapped || capped || totalLines >= maxLines)
            }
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
            val parser = StreamingRgParser(
                stripPrefix = stripPrefix,
                queryLength = queryLength,
                maxLines = maxLines,
                perFileKeep = perFileKeep,
            )
            for (rawLine in raw.lineSequence()) {
                if (parser.feedLine(rawLine)) break
            }
            return parser.build(forcedCapped = false)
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
