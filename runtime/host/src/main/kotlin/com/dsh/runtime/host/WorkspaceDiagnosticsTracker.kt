package com.dsh.runtime.host

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

/**
 * Потокобезопасный реестр активных ошибок LSP (`severity == 1`, `ERROR`) по текущей рабочей папке.
 *
 * Пополняется из [WorkspaceCodeIntel.diagnostics] при редактировании/открытии файлов и используется
 * для автоподмешивания диагностик агенту (при включённом `lspAutoFeedErrors`), без повторной отправки
 * одного и того же набора ошибок благодаря SHA-256 [Snapshot.fingerprint].
 */
object WorkspaceDiagnosticsTracker {
    const val SEVERITY_ERROR = 1
    const val MAX_PROMPT_CHARS = 4_000
    const val MAX_ERRORS_PER_FILE = 40
    const val MAX_TRACKED_FILES = 64

    data class ErrorItem(
        val relativePath: String,
        val line: Int,
        val col: Int,
        val message: String,
        val source: String = "",
    )

    data class Snapshot(
        val project: String = "",
        val files: Map<String, List<ErrorItem>> = emptyMap(),
        val totalErrors: Int = 0,
        val fingerprint: String = "",
        val updatedAtMs: Long = 0L,
    ) {
        val isEmpty: Boolean get() = totalErrors == 0

        fun formatAgentPrompt(maxChars: Int = MAX_PROMPT_CHARS): String =
            WorkspaceDiagnosticsTracker.formatAgentPrompt(this, maxChars)
    }

    private val lock = Any()
    private val _snapshotFlow = MutableStateFlow(Snapshot())
    val snapshotFlow: StateFlow<Snapshot> = _snapshotFlow.asStateFlow()

    val current: Snapshot get() = _snapshotFlow.value

    fun clear() = synchronized(lock) {
        _snapshotFlow.value = Snapshot()
    }

    fun clearProjectIfDifferent(project: String) = synchronized(lock) {
        val clean = project.trim()
        if (_snapshotFlow.value.project != clean) {
            _snapshotFlow.value = Snapshot(project = clean, updatedAtMs = System.currentTimeMillis())
        }
    }

    fun recordFileDiagnostics(
        project: String,
        relativePath: String,
        diagnostics: List<WorkspaceCodeIntel.Diagnostic>,
    ) {
        val cleanProject = project.trim()
        val cleanPath = relativePath.replace('\\', '/').trimStart('/')
        if (cleanPath.isEmpty()) return

        val errors = diagnostics
            .asSequence()
            .filter { it.severity == SEVERITY_ERROR && it.message.isNotBlank() }
            .take(MAX_ERRORS_PER_FILE)
            .map { d ->
                ErrorItem(
                    relativePath = cleanPath,
                    line = d.line.coerceAtLeast(1),
                    col = d.col.coerceAtLeast(1),
                    message = SecretScrubber.scrub(d.message.trim().replace('\r', ' ').replace('\n', ' ')),
                    source = d.source.trim().take(32),
                )
            }
            .toList()

        synchronized(lock) {
            val prev = _snapshotFlow.value
            val mutable = LinkedHashMap<String, List<ErrorItem>>()
            if (prev.project == cleanProject) {
                mutable.putAll(prev.files)
            }
            if (errors.isEmpty()) {
                mutable.remove(cleanPath)
            } else {
                mutable.remove(cleanPath)
                mutable[cleanPath] = errors
                while (mutable.size > MAX_TRACKED_FILES) {
                    val oldestKey = mutable.keys.firstOrNull() ?: break
                    mutable.remove(oldestKey)
                }
            }
            val sorted = mutable.toSortedMap()
            val total = sorted.values.sumOf { it.size }
            val fp = if (total == 0) "" else computeFingerprint(cleanProject, sorted)
            _snapshotFlow.value = Snapshot(
                project = cleanProject,
                files = sorted,
                totalErrors = total,
                fingerprint = fp,
                updatedAtMs = System.currentTimeMillis(),
            )
        }
    }

    fun formatAgentPrompt(
        snapshot: Snapshot = _snapshotFlow.value,
        maxChars: Int = MAX_PROMPT_CHARS,
    ): String {
        val cap = maxChars.coerceIn(128, MAX_PROMPT_CHARS)
        if (snapshot.totalErrors <= 0 || snapshot.files.isEmpty()) return ""
        val raw = buildString {
            append("[LSP Workspace Diagnostics — ")
            append(snapshot.totalErrors)
            append(" error(s)")
            if (snapshot.project.isNotBlank()) {
                append(" in ").append(snapshot.project)
            }
            append("]\n")
            for ((path, items) in snapshot.files) {
                for (err in items) {
                    append("- ")
                    append(path)
                    append(':').append(err.line)
                    append(':').append(err.col)
                    if (err.source.isNotBlank()) {
                        append(" [").append(err.source).append(']')
                    }
                    append(": ")
                    append(err.message)
                    append('\n')
                }
            }
        }.trimEnd()

        val scrubbed = SecretScrubber.scrub(raw)
        if (scrubbed.length <= cap) return scrubbed
        val suffix = "\n…(truncated)"
        val sliceLen = (cap - suffix.length).coerceAtLeast(0)
        return scrubbed.take(sliceLen).trimEnd() + suffix
    }

    private fun computeFingerprint(
        project: String,
        files: Map<String, List<ErrorItem>>,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(project.toByteArray(Charsets.UTF_8))
        digest.update(0)
        for ((path, items) in files) {
            for (err in items) {
                val line = "$path:${err.line}:${err.col}:${err.source}:${err.message}\n"
                digest.update(line.toByteArray(Charsets.UTF_8))
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
