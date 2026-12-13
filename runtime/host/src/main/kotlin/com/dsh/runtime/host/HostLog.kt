package com.dsh.runtime.host

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream

/**
 * Журнал одного запуска Host (`logs/host_<время>.log`, G-09). Каждая строка проходит [SecretScrubber] до записи на
 * диск (раньше чистился только буфер в памяти, а в файл шли ключи и токены из вывода Host), строка — не длиннее
 * [MAX_LINE] символов, файл — не больше [maxBytes]: дальше вывод не сохраняется, о чём пишется одна строка.
 */
class HostLog(private val file: File, private val maxBytes: Long = MAX_BYTES) : Closeable {
    private var written = if (file.isFile) file.length() else 0L
    private var capped = false
    private var closed = false
    private var stream: BufferedOutputStream? = null

    private fun ensureStream(): BufferedOutputStream {
        stream?.let { return it }
        file.parentFile?.mkdirs()
        return BufferedOutputStream(FileOutputStream(file, true), 4096).also { stream = it }
    }

    @Synchronized
    fun append(prefix: String, line: String) {
        if (capped || closed) return
        appendRedacted(prefix, SecretScrubber.scrub(line.take(MAX_LINE)))
    }

    /** Записать уже очищенную [SecretScrubber] строку без повторного regex-сканирования (OPT-35). */
    @Synchronized
    fun appendRedacted(prefix: String, redactedLine: String) {
        if (capped || closed) return
        runCatching {
            val trimmed = if (redactedLine.length > MAX_LINE) redactedLine.substring(0, MAX_LINE) else redactedLine
            val bytes = "$prefix $trimmed\n".toByteArray(Charsets.UTF_8)
            val out = ensureStream()
            if (written + bytes.size > maxBytes) {
                out.write(CAP_MARKER)
                out.flush()
                capped = true
                close()
                return
            }
            out.write(bytes)
            out.flush()
            written += bytes.size
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        val current = stream ?: return
        stream = null
        runCatching { current.flush() }
        runCatching { current.close() }
    }

    companion object {
        const val MAX_BYTES = 4L * 1024 * 1024
        const val MAX_LINE = 8 * 1024
        private val CAP_MARKER = "[LOG] size limit reached, further output is not saved\n".toByteArray(Charsets.UTF_8)

        /** Сколько журналов запусков хранить, включая новый. */
        const val KEEP_LOGS = 5

        /** Сколько архивов диагностики хранить, включая новый. */
        const val KEEP_DIAGNOSTICS = 2

        /**
         * Удалить старые файлы `<prefix>*<suffix>` в [dir], оставив [keep] − 1 самых новых — место для того,
         * что сейчас будет создано. Раньше журналы копились на каждый запуск без предела (гигабайты за месяцы).
         */
        fun rotate(dir: File, prefix: String, suffix: String, keep: Int) {
            val files = dir.listFiles { f -> f.isFile && f.name.startsWith(prefix) && f.name.endsWith(suffix) }.orEmpty()
            files.sortedByDescending { it.lastModified() }.drop((keep - 1).coerceAtLeast(0)).forEach { it.delete() }
        }
    }
}
