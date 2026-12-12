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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Генератор структуры файла (Outline) через `universal-ctags` (`/usr/bin/ctags --output-format=json --fields=+nKS`).
 *
 * Всегда работает на `Dispatchers.IO` с жёстким лимитом вывода и таймаутом.
 */
class CtagsRunner(
    private val layout: RuntimeLayout,
    private val workspaceRoot: File,
) {
    data class SymbolTag(
        val name: String,
        val kind: String,
        val line: Int,
        val scope: String = "",
        val signature: String = "",
    )

    fun available(): Boolean =
        layout.prootBinary.isFile && File(layout.rootfsDir, "usr/bin/ctags").exists()

    /**
     * Построить список символов файла [relativePath] в проекте [project].
     * Если передан [unsavedText], анализируется временная копия в `/cache/ctags-tmp/...` с тем же именем файла
     * (сохраняющим расширение для автоопределения языка `ctags`), чтобы структура отражала ещё не сохранённые правки.
     */
    suspend fun outline(
        project: String,
        relativePath: String,
        unsavedText: String? = null,
    ): List<SymbolTag> = withContext(Dispatchers.IO) {
        if (!available()) return@withContext emptyList()
        val projectDir = if (project.isBlank()) workspaceRoot else WorkspacePathGuard.resolveInside(workspaceRoot, project)
            ?: return@withContext emptyList()
        val targetFile = WorkspacePathGuard.resolveInside(projectDir, relativePath, allowRoot = false)
            ?: return@withContext emptyList()

        val tempDir = File(layout.cacheDir, "ctags-tmp")
        var tempFile: File? = null
        val guestPath = if (unsavedText != null) {
            val safeName = targetFile.name.takeIf { WorkspacePathGuard.isSafeSegment(it) } ?: "source.txt"
            val id = UUID.randomUUID().toString()
            val dir = File(tempDir, id).apply { mkdirs() }
            val created = File(dir, safeName)
            runCatching { created.writeText(unsavedText, Charsets.UTF_8) }.getOrElse {
                dir.deleteRecursively()
                return@withContext emptyList()
            }
            tempFile = dir
            "/cache/ctags-tmp/$id/$safeName"
        } else {
            if (!targetFile.isFile) return@withContext emptyList()
            val cleanRel = relativePath.replace('\\', '/').trimStart('/')
            val cleanProject = project.trim('/')
            if (cleanProject.isEmpty()) "/workspace/$cleanRel" else "/workspace/$cleanProject/$cleanRel"
        }

        val exec = ProotCommandBuilder.buildExec(
            layout = layout,
            argv = buildCtagsArgv(guestPath),
            workspacePath = workspaceRoot.absolutePath,
        )
        try {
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
                    evaluateProcessOutput(stdout = stdout, exitCode = exitCode, forcedStop = forcedStop)
                } catch (ce: CancellationException) {
                    proc.destroyForcibly()
                    throw ce
                } finally {
                    if (proc.isAlive) proc.destroyForcibly()
                }
            }.getOrElse { emptyList() }
        } finally {
            tempFile?.deleteRecursively()
        }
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
        const val CTAGS_BIN = "/usr/bin/ctags"
        private const val MAX_STDOUT_BYTES = 2 * 1024 * 1024
        private const val MAX_TAGS = 500
        private const val TIMEOUT_SECONDS = 10L
        private val json = Json { ignoreUnknownKeys = true }

        internal fun buildCtagsArgv(guestFilePath: String): List<String> = listOf(
            CTAGS_BIN,
            "--output-format=json",
            "--fields=+nKS",
            "--quiet",
            "-f",
            "-",
            "--",
            guestFilePath,
        )

        /**
         * Преобразовать вывод `ctags`: при принудительном завершении по лимиту/таймауту (`forcedStop`, SIGKILL/137)
         * возвращает уже собранные валидные символы вместо пустого списка.
         */
        internal fun evaluateProcessOutput(
            stdout: String,
            exitCode: Int?,
            forcedStop: Boolean,
        ): List<SymbolTag> {
            if (forcedStop) return parseCtagsJson(stdout)
            if (exitCode != 0) return emptyList()
            return parseCtagsJson(stdout)
        }

        /**
         * Чистый парсер NDJSON-вывода `universal-ctags --output-format=json --fields=+nKS`.
         * Использует [parseBoundedJson] (глубина <= 256).
         */
        fun parseCtagsJson(raw: String): List<SymbolTag> {
            if (raw.isBlank()) return emptyList()
            val seen = HashSet<Triple<String, Int, String>>()
            val out = ArrayList<SymbolTag>()
            for (rawLine in raw.lineSequence()) {
                if (out.size >= MAX_TAGS) break
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) continue
                val obj = runCatching { json.parseBoundedJson(trimmed) as? JsonObject }.getOrNull() ?: continue
                if (obj.str("_type") != "tag") continue
                val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: continue
                val kind = obj.str("kind")?.takeIf { it.isNotBlank() } ?: "symbol"
                val line = obj.int("line")?.coerceAtLeast(1) ?: 1
                val scope = obj.str("scope").orEmpty()
                val signature = obj.str("signature").orEmpty()
                val key = Triple(name, line, kind)
                if (seen.add(key)) {
                    out += SymbolTag(
                        name = name,
                        kind = kind,
                        line = line,
                        scope = scope,
                        signature = signature,
                    )
                }
            }
            return out.sortedBy { it.line }
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.int(key: String): Int? =
            (this[key] as? JsonPrimitive)?.content?.toIntOrNull()
    }
}
