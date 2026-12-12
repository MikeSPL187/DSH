package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Диагностика LSP (0-based позиции протокола). */
data class LspDiagnostic(
    val startLine: Int,
    val startCharacter: Int,
    val endLine: Int,
    val endCharacter: Int,
    val severity: Int, // 1=Error, 2=Warning, 3=Info, 4=Hint
    val message: String,
    val source: String = "",
)

/** Символ из `textDocument/documentSymbol` (0-based позиции протокола). */
data class LspDocumentSymbol(
    val name: String,
    val kind: Int,
    val line: Int,
    val character: Int,
    val detail: String = "",
    val children: List<LspDocumentSymbol> = emptyList(),
)

/** Целевая позиция из `textDocument/definition` (0-based позиции протокола). */
data class LspLocation(
    val uri: String,
    val line: Int,
    val character: Int,
)

/** Транспорт ввода/вывода для [StdioLspClient] (позволяет тестировать клиент без PRoot-процесса). */
interface LspTransport : Closeable {
    val input: InputStream
    val output: OutputStream
    val isAlive: Boolean
}

internal class ProcessLspTransport(private val process: Process) : LspTransport {
    override val input: InputStream = BufferedInputStream(process.inputStream)
    override val output: OutputStream = BufferedOutputStream(process.outputStream)
    override val isAlive: Boolean get() = process.isAlive

    override fun close() {
        runCatching { output.close() }
        runCatching { input.close() }
        runCatching { process.errorStream.close() }
        if (process.isAlive) {
            process.destroy()
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
            }
        }
    }
}

/**
 * Клиент JSON-RPC 2.0 поверх stdio LSP (`Content-Length` фрейминг, лимит 4 MiB, [parseBoundedJson]).
 *
 * Потокобезопасен: исходящие сообщения сериализованы под [writeLock], ответы коррелируются по `id`,
 * уведомления `textDocument/publishDiagnostics` обновляют [diagnosticsFlow] в реальном времени.
 */
class StdioLspClient(
    private val transport: LspTransport,
    private val maxMessageBytes: Int = MAX_MESSAGE_BYTES,
    private val requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
) : Closeable {

    private data class OutgoingFrame(
        val bytes: ByteArray,
        val written: CompletableDeferred<Unit>?,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeChannel = Channel<OutgoingFrame>(capacity = Channel.UNLIMITED)
    private val initLock = Mutex()
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonElement>>()
    private val diagnosticsByUri = ConcurrentHashMap<String, List<LspDiagnostic>>()
    private val diagnosticsEpochByUri = ConcurrentHashMap<String, Int>()
    private val _diagnosticsFlow = MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())
    val diagnosticsFlow: StateFlow<Map<String, List<LspDiagnostic>>> = _diagnosticsFlow.asStateFlow()

    @Volatile
    private var initialized = false

    @Volatile
    private var closed = false

    private val writerJob = scope.launch { writeLoop() }
    private val readerJob = scope.launch { readLoop() }

    /** Выполнить LSP `initialize` / `initialized` (однократно на экземпляр). */
    suspend fun initialize(rootUri: String, workspaceName: String = "workspace") {
        initLock.withLock {
            if (initialized) return
            check(!closed) { "LSP client is closed" }
            val params = buildJsonObject {
                put("processId", JsonNull)
                put("rootUri", rootUri)
                put("workspaceFolders", buildJsonArray {
                    add(buildJsonObject {
                        put("uri", rootUri)
                        put("name", workspaceName)
                    })
                })
                put("capabilities", buildJsonObject {
                    put("general", buildJsonObject {
                        put("positionEncodings", buildJsonArray { add(JsonPrimitive("utf-16")) })
                    })
                    put("workspace", buildJsonObject {
                        put("workspaceFolders", true)
                        put("configuration", true)
                    })
                    put("textDocument", buildJsonObject {
                        put("synchronization", buildJsonObject {
                            put("dynamicRegistration", false)
                            put("didSave", true)
                        })
                        put("publishDiagnostics", buildJsonObject {
                            put("relatedInformation", false)
                        })
                        put("documentSymbol", buildJsonObject {
                            put("hierarchicalDocumentSymbolSupport", true)
                        })
                        put("definition", buildJsonObject {
                            put("linkSupport", true)
                        })
                    })
                })
            }
            request("initialize", params)
            notify("initialized", buildJsonObject {})
            initialized = true
        }
    }

    suspend fun didOpen(uri: String, languageId: String, version: Int, text: String) {
        notify("textDocument/didOpen", buildJsonObject {
            put("textDocument", buildJsonObject {
                put("uri", uri)
                put("languageId", languageId)
                put("version", version)
                put("text", text)
            })
        })
    }

    suspend fun didChange(uri: String, version: Int, text: String) {
        notify("textDocument/didChange", buildJsonObject {
            put("textDocument", buildJsonObject {
                put("uri", uri)
                put("version", version)
            })
            put("contentChanges", buildJsonArray {
                add(buildJsonObject { put("text", text) })
            })
        })
    }

    suspend fun didClose(uri: String) {
        diagnosticsByUri.remove(uri)
        diagnosticsEpochByUri.remove(uri)
        _diagnosticsFlow.value = HashMap(diagnosticsByUri)
        notify("textDocument/didClose", buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", uri) })
        })
    }

    fun diagnosticsEpoch(uri: String): Int = diagnosticsEpochByUri[uri] ?: 0

    fun currentDiagnostics(uri: String): List<LspDiagnostic> = diagnosticsByUri[uri].orEmpty()

    /** Подождать нового `publishDiagnostics` после [previousEpoch] (или вернуть текущие по таймауту). */
    suspend fun awaitDiagnosticsAfter(
        uri: String,
        previousEpoch: Int,
        timeoutMs: Long = DEFAULT_DIAGNOSTICS_WAIT_MS,
    ): List<LspDiagnostic> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !closed) {
            if ((diagnosticsEpochByUri[uri] ?: 0) > previousEpoch) {
                return diagnosticsByUri[uri].orEmpty()
            }
            delay(40L)
        }
        return diagnosticsByUri[uri].orEmpty()
    }

    suspend fun documentSymbol(uri: String): List<LspDocumentSymbol> {
        val result = request("textDocument/documentSymbol", buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", uri) })
        })
        return parseDocumentSymbols(result)
    }

    suspend fun definition(uri: String, line: Int, character: Int): List<LspLocation> {
        val result = request("textDocument/definition", buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", uri) })
            put("position", buildJsonObject {
                put("line", line.coerceAtLeast(0))
                put("character", character.coerceAtLeast(0))
            })
        })
        return parseLocations(result)
    }

    suspend fun request(method: String, params: JsonElement): JsonElement {
        check(!closed) { "LSP client is closed" }
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred
        val envelope = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        try {
            sendEnvelope(envelope)
            val result = withTimeoutOrNull(requestTimeoutMs) { deferred.await() }
                ?: throw IOException("LSP request timed out: $method")
            return result
        } catch (ce: CancellationException) {
            pending.remove(id)
            withContext(NonCancellable) {
                withTimeoutOrNull(250L) {
                    runSuspendCatching {
                        notify("$/cancelRequest", buildJsonObject { put("id", id) })
                    }
                }
            }
            throw ce
        } finally {
            pending.remove(id)
        }
    }

    suspend fun notify(method: String, params: JsonElement) {
        if (closed) return
        val envelope = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }
        sendEnvelope(envelope)
    }

    private suspend fun sendEnvelope(obj: JsonObject) {
        if (closed) throw IOException("LSP client is closed")
        val bytes = encodeFrame(obj.toString())
        val written = CompletableDeferred<Unit>()
        val sent = writeChannel.trySend(OutgoingFrame(bytes, written))
        if (sent.isFailure) {
            throw IOException("LSP client is closed")
        }
        written.await()
    }

    /**
     * Поставить ответ серверу в очередь записи без ожидания завершения write/flush,
     * чтобы [readLoop] никогда не блокировался на backpressure исходящего pipe (устраняет deadlock).
     */
    private fun enqueueEnvelopeNonBlocking(obj: JsonObject) {
        if (closed) return
        val bytes = runCatching { encodeFrame(obj.toString()) }.getOrNull() ?: return
        writeChannel.trySend(OutgoingFrame(bytes, written = null))
    }

    private suspend fun writeLoop() {
        try {
            for (frame in writeChannel) {
                if (closed) {
                    frame.written?.completeExceptionally(IOException("LSP client is closed"))
                    continue
                }
                try {
                    transport.output.write(frame.bytes)
                    transport.output.flush()
                    frame.written?.complete(Unit)
                } catch (t: Throwable) {
                    frame.written?.completeExceptionally(t)
                    if (t is CancellationException) throw t
                    failAllPending(t)
                    break
                }
            }
        } finally {
            while (true) {
                val leftover = writeChannel.tryReceive().getOrNull() ?: break
                leftover.written?.completeExceptionally(IOException("LSP client closed"))
            }
        }
    }

    private suspend fun readLoop() {
        try {
            while (scope.isActive && !closed) {
                val frame = readFrame(transport.input, maxMessageBytes) ?: break
                handleIncoming(frame)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            failAllPending(t)
        } finally {
            failAllPending(EOFException("LSP stream closed"))
        }
    }

    private fun handleIncoming(msg: JsonObject) {
        val idElem = msg["id"]
        val method = msg.str("method")
        if (method != null && idElem != null && idElem !is JsonNull) {
            // Запрос от сервера к клиенту: ставим ответ в очередь неблокирующим образом.
            val response = when (method) {
                "workspace/configuration" -> {
                    val items = (msg["params"] as? JsonObject)?.get("items") as? JsonArray
                    val nulls = buildJsonArray { repeat(items?.size ?: 0) { add(JsonNull) } }
                    buildResponse(idElem, result = nulls)
                }
                "window/workDoneProgress/create",
                "client/registerCapability",
                "client/unregisterCapability" -> buildResponse(idElem, result = JsonNull)
                "workspace/applyEdit" -> buildErrorResponse(idElem, -32601, "workspace/applyEdit is not permitted")
                else -> buildErrorResponse(idElem, -32601, "Unsupported server request: $method")
            }
            enqueueEnvelopeNonBlocking(response)
            return
        }

        if (method != null) {
            if (method == "textDocument/publishDiagnostics") {
                val params = msg["params"] as? JsonObject ?: return
                val uri = params.str("uri") ?: return
                val parsed = parseDiagnostics(params["diagnostics"])
                diagnosticsByUri[uri] = parsed
                diagnosticsEpochByUri[uri] = (diagnosticsEpochByUri[uri] ?: 0) + 1
                _diagnosticsFlow.value = HashMap(diagnosticsByUri)
            }
            return
        }

        val idInt = (idElem as? JsonPrimitive)?.content?.toIntOrNull() ?: return
        val deferred = pending.remove(idInt) ?: return
        val err = msg["error"] as? JsonObject
        if (err != null) {
            val code = (err["code"] as? JsonPrimitive)?.content ?: "error"
            val message = err.str("message") ?: "LSP error"
            deferred.completeExceptionally(IOException("LSP [$code]: $message"))
        } else {
            deferred.complete(msg["result"] ?: JsonNull)
        }
    }

    private fun failAllPending(error: Throwable) {
        for (key in pending.keys.toList()) {
            pending.remove(key)?.completeExceptionally(error)
        }
    }

    suspend fun shutdownGracefully() {
        if (closed) return
        withTimeoutOrNull(SHUTDOWN_TIMEOUT_MS) {
            runSuspendCatching {
                if (initialized) {
                    request("shutdown", JsonNull)
                    notify("exit", JsonNull)
                }
            }
        }
        close()
    }

    override fun close() {
        if (closed) return
        closed = true
        writeChannel.close()
        failAllPending(IOException("LSP client closed"))
        diagnosticsByUri.clear()
        diagnosticsEpochByUri.clear()
        _diagnosticsFlow.value = emptyMap()
        writerJob.cancel()
        readerJob.cancel()
        scope.cancel()
        runCatching { transport.close() }
    }

    companion object {
        const val MAX_MESSAGE_BYTES = 4 * 1024 * 1024
        private const val MAX_HEADER_BYTES = 8 * 1024
        private const val DEFAULT_REQUEST_TIMEOUT_MS = 15_000L
        private const val DEFAULT_DIAGNOSTICS_WAIT_MS = 650L
        private const val SHUTDOWN_TIMEOUT_MS = 1_500L

        private val json = Json { ignoreUnknownKeys = true }

        /** Закодировать JSON-полезную нагрузку в LSP-фрейм с заголовком `Content-Length`. */
        fun encodeFrame(payloadJson: String): ByteArray {
            val body = payloadJson.toByteArray(Charsets.UTF_8)
            require(body.size <= MAX_MESSAGE_BYTES) { "LSP payload exceeds ${MAX_MESSAGE_BYTES} bytes" }
            val header = "Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
            return header + body
        }

        /**
         * Прочитать один LSP-фрейм из [input] с проверкой лимита [maxMessageBytes] (по умолчанию 4 MiB)
         * и разбором через [parseBoundedJson] (глубина <= 256). Возвращает `null` при чистом EOF.
         */
        fun readFrame(input: InputStream, maxMessageBytes: Int = MAX_MESSAGE_BYTES): JsonObject? {
            val headerText = readHeaderBlock(input) ?: return null
            val contentLength = parseContentLength(headerText, maxMessageBytes)
            val bodyBytes = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(bodyBytes, offset, contentLength - offset)
                if (read < 0) throw EOFException("Unexpected EOF in LSP message body ($offset/$contentLength)")
                offset += read
            }
            val text = bodyBytes.toString(Charsets.UTF_8)
            val parsed = json.parseBoundedJson(text)
            return parsed as? JsonObject ?: throw IOException("LSP frame must be a JSON object")
        }

        internal fun parseContentLength(headerBlock: String, maxMessageBytes: Int = MAX_MESSAGE_BYTES): Int {
            var length: Int? = null
            for (rawLine in headerBlock.split('\n')) {
                val line = rawLine.trimEnd('\r').trim()
                if (line.isEmpty()) continue
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim()
                if (key.equals("Content-Length", ignoreCase = true)) {
                    val value = line.substring(colon + 1).trim().toIntOrNull()
                        ?: throw IOException("Malformed Content-Length header")
                    if (value < 0 || value > maxMessageBytes) {
                        throw IOException("LSP message Content-Length out of bounds: $value > $maxMessageBytes")
                    }
                    length = value
                }
            }
            return length ?: throw IOException("Missing Content-Length header in LSP frame")
        }

        private fun readHeaderBlock(input: InputStream): String? {
            val buf = ByteArrayOutputStream()
            var crlfState = 0
            var lfCount = 0
            while (true) {
                val b = input.read()
                if (b < 0) {
                    if (buf.size() == 0) return null
                    throw EOFException("Unexpected EOF while reading LSP headers")
                }
                if (buf.size() >= MAX_HEADER_BYTES) {
                    throw IOException("LSP header block exceeds $MAX_HEADER_BYTES bytes")
                }
                buf.write(b)
                when (b) {
                    '\r'.code -> {
                        crlfState = if (crlfState == 0 || crlfState == 2) crlfState + 1 else 1
                    }
                    '\n'.code -> {
                        lfCount++
                        crlfState = if (crlfState == 1 || crlfState == 3) crlfState + 1 else 0
                        if (crlfState == 4 || lfCount >= 2 && endsWithDoubleLf(buf)) {
                            return buf.toString(Charsets.US_ASCII.name())
                        }
                    }
                    else -> {
                        crlfState = 0
                        lfCount = 0
                    }
                }
            }
        }

        private fun endsWithDoubleLf(buf: ByteArrayOutputStream): Boolean {
            val bytes = buf.toByteArray()
            val n = bytes.size
            if (n >= 4 && bytes[n - 4] == '\r'.code.toByte() && bytes[n - 3] == '\n'.code.toByte() &&
                bytes[n - 2] == '\r'.code.toByte() && bytes[n - 1] == '\n'.code.toByte()
            ) return true
            return n >= 2 && bytes[n - 2] == '\n'.code.toByte() && bytes[n - 1] == '\n'.code.toByte()
        }

        internal fun parseDiagnostics(elem: JsonElement?): List<LspDiagnostic> {
            val arr = elem as? JsonArray ?: return emptyList()
            val out = ArrayList<LspDiagnostic>(arr.size.coerceAtMost(MAX_DIAGNOSTICS))
            for (item in arr) {
                if (out.size >= MAX_DIAGNOSTICS) break
                val obj = item as? JsonObject ?: continue
                val message = obj.str("message")?.takeIf { it.isNotBlank() } ?: continue
                val range = obj["range"] as? JsonObject ?: continue
                val start = range["start"] as? JsonObject ?: continue
                val end = range["end"] as? JsonObject ?: start
                val startLine = start.int("line")?.coerceAtLeast(0) ?: continue
                val startChar = start.int("character")?.coerceAtLeast(0) ?: 0
                val endLine = end.int("line")?.coerceAtLeast(startLine) ?: startLine
                val endChar = end.int("character")?.coerceAtLeast(0) ?: startChar
                val severity = obj.int("severity")?.coerceIn(1, 4) ?: 1
                val source = obj.str("source").orEmpty()
                out += LspDiagnostic(startLine, startChar, endLine, endChar, severity, message, source)
            }
            return out
        }

        internal fun parseDocumentSymbols(elem: JsonElement?): List<LspDocumentSymbol> {
            val arr = elem as? JsonArray ?: return emptyList()
            val out = ArrayList<LspDocumentSymbol>(arr.size.coerceAtMost(MAX_SYMBOLS))
            for (item in arr) {
                if (out.size >= MAX_SYMBOLS) break
                val obj = item as? JsonObject ?: continue
                val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: continue
                val kind = obj.int("kind") ?: 0
                val detail = obj.str("detail") ?: obj.str("containerName").orEmpty()
                val selectionRange = (obj["selectionRange"] as? JsonObject)
                    ?: (obj["range"] as? JsonObject)
                    ?: ((obj["location"] as? JsonObject)?.get("range") as? JsonObject)
                val start = selectionRange?.get("start") as? JsonObject ?: continue
                val line = start.int("line")?.coerceAtLeast(0) ?: continue
                val ch = start.int("character")?.coerceAtLeast(0) ?: 0
                val children = parseDocumentSymbols(obj["children"])
                out += LspDocumentSymbol(name, kind, line, ch, detail, children)
            }
            return out
        }

        internal fun parseLocations(elem: JsonElement?): List<LspLocation> {
            if (elem == null || elem is JsonNull) return emptyList()
            val items = when (elem) {
                is JsonArray -> elem
                is JsonObject -> listOf(elem)
                else -> return emptyList()
            }
            val out = ArrayList<LspLocation>()
            for (item in items) {
                val obj = item as? JsonObject ?: continue
                val uri = obj.str("targetUri") ?: obj.str("uri") ?: continue
                val range = (obj["targetSelectionRange"] as? JsonObject)
                    ?: (obj["targetRange"] as? JsonObject)
                    ?: (obj["range"] as? JsonObject)
                    ?: continue
                val start = range["start"] as? JsonObject ?: continue
                val line = start.int("line")?.coerceAtLeast(0) ?: continue
                val ch = start.int("character")?.coerceAtLeast(0) ?: 0
                out += LspLocation(uri, line, ch)
            }
            return out
        }

        /**
         * Проверить URI, возвращённый сервером, и свести к безопасному относительному пути внутри [projectDir].
         * Отклоняет любую попытку выхода за [projectDir] (`..`, обратные слеши, симлинки, чужие хосты/схемы).
         */
        fun resolveWorkspaceFileUri(
            projectDir: File,
            guestProjectPrefix: String,
            rawUri: String,
        ): String? {
            val parsed = runCatching { URI(rawUri.trim()) }.getOrNull() ?: return null
            if (!parsed.scheme.equals("file", ignoreCase = true)) return null
            if (!parsed.authority.isNullOrEmpty()) return null
            val rawPath = parsed.path ?: return null
            if ('\u0000' in rawPath || '\\' in rawPath) return null

            val normGuest = "/" + guestProjectPrefix.trim('/').let { if (it.isEmpty()) "" else it }
            val normHostCanonical = runCatching { projectDir.canonicalPath.replace('\\', '/').trimEnd('/') }.getOrNull()
            val normHostAbs = projectDir.absolutePath.replace('\\', '/').trimEnd('/')

            val rel = when {
                normGuest.length > 1 && rawPath.startsWith("$normGuest/") -> rawPath.removePrefix("$normGuest/")
                normHostCanonical != null && rawPath.startsWith("$normHostCanonical/") -> rawPath.removePrefix("$normHostCanonical/")
                rawPath.startsWith("$normHostAbs/") -> rawPath.removePrefix("$normHostAbs/")
                else -> return null
            }

            val resolved = WorkspacePathGuard.resolveInside(projectDir, rel, allowRoot = false) ?: return null
            if (WorkspacePathGuard.isSymlink(resolved)) return null
            val projectCanonical = runCatching { projectDir.canonicalFile.toPath() }.getOrNull() ?: return null
            val resolvedCanonical = runCatching { resolved.canonicalFile.toPath() }.getOrNull() ?: return null
            if (!resolvedCanonical.startsWith(projectCanonical) || resolvedCanonical == projectCanonical) return null
            return projectCanonical.relativize(resolvedCanonical).toString().replace('\\', '/')
        }

        /** Открыть [StdioLspClient] поверх `ProotCommandBuilder.buildExec` для указанного сервера. */
        fun openOverProot(
            layout: RuntimeLayout,
            workspaceRoot: File,
            guestCommand: String,
            args: List<String>,
        ): StdioLspClient {
            val argv = listOf(guestCommand) + args
            val exec = ProotCommandBuilder.buildExec(
                layout = layout,
                argv = argv,
                workspacePath = workspaceRoot.absolutePath,
            )
            val pb = ProcessBuilder(exec.command)
            pb.environment().putAll(exec.environment)
            pb.redirectErrorStream(false)
            pb.redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
            val proc = pb.start()
            return StdioLspClient(ProcessLspTransport(proc))
        }

        private fun buildResponse(id: JsonElement, result: JsonElement): JsonObject = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }

        private fun buildErrorResponse(id: JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("error", buildJsonObject {
                put("code", code)
                put("message", message)
            })
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.int(key: String): Int? =
            (this[key] as? JsonPrimitive)?.content?.toIntOrNull()

        private const val MAX_DIAGNOSTICS = 200
        private const val MAX_SYMBOLS = 500
    }
}
