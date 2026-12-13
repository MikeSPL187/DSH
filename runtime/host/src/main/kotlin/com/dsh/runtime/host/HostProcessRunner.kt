package com.dsh.runtime.host

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream

/**
 * Жизненный цикл дочернего процесса DSH под proot/bxroot.
 *
 * Здесь же правило «состояние не врёт»: DSH может тихо выйти посреди запуска (частая причина —
 * ошибка загрузки плагина, см. `startup failed: N required plugins did
 * not activate` в `.captures/latest-host.log`); раньше `waitFor()` никто не ждал, RuntimePhase навсегда оставался STARTING,
 * порт и токен не читались никогда. Теперь есть сторож выхода и кольцевой буфер последнего вывода: как только процесс вышел,
 * в [RuntimeStatus] пишутся ERROR, код выхода и последние строки (без секретов).
 */
class HostProcessRunner(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO)
) {
    /** Защищает [process], [logLines], [stopping] и смену состояния. */
    private val lock = Any()

    @Volatile
    private var process: Process? = null
    @Volatile
    private var activeLog: HostLog? = null
    private var stdoutJob: Job? = null
    private var stderrJob: Job? = null
    private var watchdogJob: Job? = null

    /** Последний вывод (без секретов) — при ошибке сразу показывается интерфейсу. */
    private val logLines = ArrayDeque<String>()

    /** true во время [terminate] по инициативе приложения: сторож выхода не считает это сбоем. */
    private var stopping = false

    private val _statusFlow = MutableStateFlow(
        RuntimeStatus(phase = RuntimePhase.STOPPED)
    )
    val statusFlow: StateFlow<RuntimeStatus> = _statusFlow.asStateFlow()

    /** Проекция статуса для UI: пропускает обновления только `updatedAtMillis`/`logTail` без смены значимых полей (OPT-35). */
    val uiStatusFlow: Flow<RuntimeStatus> = _statusFlow.distinctUntilChanged { a, b ->
        a.phase == b.phase &&
            a.port == b.port &&
            a.token == b.token &&
            a.lastError == b.lastError &&
            a.exitCode == b.exitCode &&
            a.stopReason == b.stopReason
    }

    @Synchronized
    fun isRunning(): Boolean {
        return process?.isAlive == true
    }

    suspend fun launchProcess(
        command: List<String>,
        workingDir: File,
        log: HostLog? = null,
        environment: Map<String, String> = emptyMap(),
        onEndpointFound: ((ProcessOutputParser.ParsedEndpoint) -> Unit)? = null
    ): Result<Process> = withContext(Dispatchers.IO) {
        if (isRunning()) {
            return@withContext Result.failure(IllegalStateException("Host process is already running"))
        }

        // Новый запуск: убрать вывод, код выхода и метку «остановлено вручную» прошлого раза.
        synchronized(lock) {
            logLines.clear()
            stopping = false
            process = null
            _statusFlow.value = RuntimeStatus(
                phase = RuntimePhase.STARTING,
                logTail = emptyList(),
                updatedAtMillis = System.currentTimeMillis()
            )
        }

        try {
            val pb = ProcessBuilder(command)
                .directory(workingDir)
                .redirectErrorStream(false)
            pb.environment().putAll(environment)

            val proc = pb.start()
            // Это не та же критическая секция, что сброс выше: за это время stop() мог уже пройти
            // (stopping=true, process ещё null). Тогда только что запущенный процесс надо убить
            // самим, иначе останется бесхозный proot при состоянии STOPPED.
            val aborted = synchronized(lock) {
                if (stopping || _statusFlow.value.phase != RuntimePhase.STARTING) {
                    true
                } else {
                    process = proc
                    activeLog = log
                    false
                }
            }
            if (aborted) {
                runCatching { proc.destroyForcibly() }
                return@withContext Result.failure(IllegalStateException(HostStrings.get(R.string.rt_start_cancelled, "Startup was stopped")))
            }

            val pid = try {
                proc.javaClass.getDeclaredMethod("getPid").invoke(proc) as? Long
            } catch (_: Exception) {
                null
            }

            // stdout — разбор порта и токена (ограниченная длина строки <= 64 КБ защищает от OOM).
            val outJob = scope.launch(Dispatchers.IO) {
                runCatching {
                    readBoundedLines(proc.inputStream, MAX_LINE_BYTES) { current ->
                        val endpoint = ProcessOutputParser.parseLine(current)
                        // Один вызов SecretScrubber на строку для кольцевого буфера и файла журнала (OPT-35).
                        val redacted = redact(current)
                        appendLogLineRedacted(redacted)
                        log?.appendRedacted("[STDOUT]", redacted)
                        if (endpoint != null) {
                            publishStatus { status ->
                                // Порт принимается, только пока запуск идёт и остановки не было: остаточный вывод после
                                // terminate() не может вернуть STOPPED в STARTING (сторож уже закончил,
                                // интерфейс застрял бы на запуске); URL после markReady
                                // так же не может понизить RUNNING до STARTING.
                                if (status.phase == RuntimePhase.STARTING && !stopping) {
                                    status.copy(
                                        phase = RuntimePhase.STARTING,
                                        port = endpoint.port,
                                        token = endpoint.token,
                                        pid = pid
                                    )
                                } else {
                                    status
                                }
                            }
                            onEndpointFound?.invoke(endpoint)
                        }
                    }
                }
            }
            stdoutJob = outJob

            // stderr — только в журнал (текст ошибки сторож берёт из кольцевого буфера).
            val errJob = scope.launch(Dispatchers.IO) {
                runCatching {
                    readBoundedLines(proc.errorStream, MAX_LINE_BYTES) { current ->
                        val redacted = redact(current)
                        appendLogLineRedacted(redacted)
                        log?.appendRedacted("[STDERR]", redacted)
                    }
                }
            }
            stderrJob = errJob

            startExitWatchdog(proc, outJob, errJob, log)

            Result.success(proc)
        } catch (e: Exception) {
            publishStatus {
                it.copy(
                    phase = RuntimePhase.ERROR,
                    lastError = e.message ?: HostStrings.get(R.string.rt_cannot_start, "Could not start the Host process")
                )
            }
            Result.failure(e)
        }
    }

    /**
     * Дождаться выхода процесса и записать в состояние «последний вывод + код выхода».
     *
     * Обязательно отдельный корутин: при сбое запуска DSH [terminate] никто не вызовет, и без этого пути
     * интерфейс вечно показывал бы STARTING.
     */
    private fun startExitWatchdog(proc: Process, outJob: Job, errJob: Job, log: HostLog?) {
        val job = scope.launch(Dispatchers.IO) {
            val exitCode = runCatching { proc.waitFor() }.getOrNull() ?: return@launch
            // Выход процесса не значит, что каналы прочитаны: даём корутинам чтения дочитать последние строки —
            // только тогда «последняя строка» в ошибке может быть настоящей причиной (ERR_MODULE_NOT_FOUND и т. п.).
            withTimeoutOrNull(STREAM_DRAIN_TIMEOUT_MS) {
                outJob.join()
                errJob.join()
            }
            log?.close()
            onProcessExited(proc, exitCode)
        }
        synchronized(lock) {
            watchdogJob = job
        }
    }

    private fun onProcessExited(proc: Process, exitCode: Int) {
        synchronized(lock) {
            // Остановка вручную или за это время уже новый процесс — это не сбой.
            if (stopping || process !== proc) return
            val current = _statusFlow.value
            if (current.phase != RuntimePhase.STARTING && current.phase != RuntimePhase.RUNNING) {
                return
            }
            val tail = logLines.toList()
            val detail = lastMeaningfulLine(tail) ?: HostStrings.get(R.string.rt_no_output, "no output")
            val message = if (current.phase == RuntimePhase.STARTING && current.port == null) {
                HostStrings.get(R.string.rt_host_exited_code, "The Host process exited (exit=%1\$d): %2\$s", exitCode, detail)
            } else {
                HostStrings.get(R.string.rt_host_crashed_code, "The Host process exited unexpectedly (exit=%1\$d): %2\$s", exitCode, detail)
            }
            process = null
            _statusFlow.value = current.copy(
                phase = RuntimePhase.ERROR,
                lastError = redact(message),
                exitCode = exitCode,
                logTail = tail,
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    fun markReady() {
        publishStatus { current ->
            if (current.phase == RuntimePhase.STARTING) {
                current.copy(phase = RuntimePhase.RUNNING)
            } else {
                current
            }
        }
    }

    /** После установки rootfs перевести в STOPPED (можно запускать). */
    fun markInstalled() {
        synchronized(lock) {
            logLines.clear()
            process = null
            stopping = false
            _statusFlow.value = RuntimeStatus(
                phase = RuntimePhase.STOPPED,
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    /**
     * Перевести состояние в ERROR извне (например, таймаут ожидания порта при запуске).
     *
     * Хвост последнего вывода сохраняется: ошибка показывается в настройках, по ней пользователь поймёт причину.
     */
    fun markError(message: String) {
        publishStatus { current ->
            current.copy(
                phase = RuntimePhase.ERROR,
                lastError = redact(message)
            )
        }
    }

    suspend fun terminate(reason: HostStopReason = HostStopReason.USER): Result<Unit> {
        val proc = synchronized(lock) {
            stopping = true
            process
        }

        return try {
            withContext(Dispatchers.IO) {
                // v4.0 §4.4: SIGTERM -> 5s -> SIGKILL
                if (proc != null && proc.isAlive) {
                    proc.destroy()
                    var waitedMs = 0L
                    while (proc.isAlive && waitedMs < 5000L) {
                        kotlinx.coroutines.delay(200L)
                        waitedMs += 200L
                    }
                }
            }
            Result.success(Unit)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            // Гарантированное завершение процесса, сброс stopping/process и публикация STOPPED даже при отмене на входе (DSH-067).
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                if (proc != null && proc.isAlive) {
                    runCatching { proc.destroyForcibly() }
                    runCatching { proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) }
                }
                cancelJobs()
                val logToClose = synchronized(lock) {
                    val l = activeLog
                    activeLog = null
                    if (process === proc) process = null
                    stopping = false
                    _statusFlow.value = RuntimeStatus(
                        phase = RuntimePhase.STOPPED,
                        stopReason = reason,
                        logTail = logLines.toList(),
                        updatedAtMillis = System.currentTimeMillis(),
                    )
                    l
                }
                logToClose?.close()
            }
        }
    }

    private fun cancelJobs() {
        synchronized(lock) {
            watchdogJob?.cancel()
            stdoutJob?.cancel()
            stderrJob?.cancel()
            watchdogJob = null
            stdoutJob = null
            stderrJob = null
        }
    }

    private fun appendLogLineRedacted(redacted: String) {
        synchronized(lock) {
            logLines.addLast(redacted)
            while (logLines.size > MAX_LOG_LINES) {
                logLines.removeFirst()
            }
        }
    }

    /** Прочитать-изменить-записать состояние, всегда добавляя хвост вывода и время обновления. */
    private fun publishStatus(transform: (RuntimeStatus) -> RuntimeStatus) {
        synchronized(lock) {
            _statusFlow.value = transform(_statusFlow.value).copy(
                logTail = logLines.toList(),
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    private fun lastMeaningfulLine(lines: List<String>): String? {
        for (line in lines.asReversed()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            // Строки стека («at ...») пропускаются: они говорят, где упало, а не почему.
            if (trimmed.startsWith("at ")) continue
            return trimmed.take(MAX_ERROR_LINE_CHARS)
        }
        return lines.lastOrNull { it.isNotBlank() }?.trim()?.take(MAX_ERROR_LINE_CHARS)
    }

    private fun redact(text: String): String = SecretScrubber.scrub(text)

    internal companion object {
        /** Строк в кольцевом буфере: хватает найти причину сбоя запуска и не раздуть поток состояния. */
        const val MAX_LOG_LINES = 120

        /** Максимальный размер одной строки из stdout/stderr Host (64 КБ): защищает от OOM при выводе без `\n`. */
        const val MAX_LINE_BYTES = 64 * 1024

        /** Наибольшая длина «последней строки» в тексте ошибки, чтобы весь стек не попал в интерфейс. */
        const val MAX_ERROR_LINE_CHARS = 320

        /** Сколько ждать дочитывания stdout/stderr после выхода процесса. */
        const val STREAM_DRAIN_TIMEOUT_MS = 2_000L

        /**
         * Построчное чтение потока с жёстким лимитом [maxLineBytes] на строку.
         * Байты сверх лимита до следующего `\n` отбрасываются без аллокации в памяти.
         */
        internal fun readBoundedLines(
            input: InputStream,
            maxLineBytes: Int = MAX_LINE_BYTES,
            onLine: (String) -> Unit,
        ) {
            require(maxLineBytes > 0) { "maxLineBytes must be positive" }
            val chunk = ByteArray(8 * 1024)
            val lineBuf = ByteArray(maxLineBytes)
            var lineLen = 0
            var truncated = false
            input.use { stream ->
                while (true) {
                    val read = stream.read(chunk)
                    if (read == -1) break
                    for (i in 0 until read) {
                        val b = chunk[i]
                        if (b == '\n'.code.toByte()) {
                            val effectiveLen = if (lineLen > 0 && lineBuf[lineLen - 1] == '\r'.code.toByte()) {
                                lineLen - 1
                            } else {
                                lineLen
                            }
                            val text = String(lineBuf, 0, effectiveLen, Charsets.UTF_8)
                            onLine(if (truncated) "$text… [truncated]" else text)
                            lineLen = 0
                            truncated = false
                        } else if (lineLen < maxLineBytes) {
                            lineBuf[lineLen++] = b
                        } else {
                            truncated = true
                        }
                    }
                }
                if (lineLen > 0 || truncated) {
                    val effectiveLen = if (lineLen > 0 && lineBuf[lineLen - 1] == '\r'.code.toByte()) {
                        lineLen - 1
                    } else {
                        lineLen
                    }
                    val text = String(lineBuf, 0, effectiveLen, Charsets.UTF_8)
                    onLine(if (truncated) "$text… [truncated]" else text)
                }
            }
        }
    }
}
