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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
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
        val body: ByteArray,
        val written: CompletableDeferred<Unit>?,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeChannel = Channel<OutgoingFrame>(capacity = Channel.UNLIMITED)
    private val initLock = Mutex()
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonElement>>()
    private val diagnosticsByUri = ConcurrentHashMap<String, List<LspDiagnostic>>()
    private val diagnosticsEpochByUri = ConcurrentHashMap<String, Int>()
    private val diagnosticsVersionByUri = ConcurrentHashMap<String, Int>()
    private val docVersionByUri = ConcurrentHashMap<String, Int>()
    private val _diagnosticsFlow = MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())
    val diagnosticsFlow: StateFlow<Map<String, List<LspDiagnostic>>> = _diagnosticsFlow.asStateFlow()
    private val _diagnosticsSignal = MutableStateFlow(0)

    @Volatile
    private var initialized = false

    @Volatile
    private var closed = false

    /** true, если клиент закрыт или транспорт уже завершился (DSH-118). */
    val isClosed: Boolean get() = closed || !transport.isAlive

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
        docVersionByUri[uri] = version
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
        docVersionByUri[uri] = version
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
        diagnosticsVersionByUri.remove(uri)
        docVersionByUri.remove(uri)
        _diagnosticsFlow.value = HashMap(diagnosticsByUri)
        notify("textDocument/didClose", buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", uri) })
        })
    }

    fun diagnosticsEpoch(uri: String): Int = diagnosticsEpochByUri[uri] ?: 0

    fun currentDiagnostics(uri: String): List<LspDiagnostic> = diagnosticsByUri[uri].orEmpty()

    /** true, если для [uri] уже получены диагностики новее [sentAtEpoch] и не старше [expectedVersion] (DSH-116). */
    fun hasFreshDiagnostics(uri: String, sentAtEpoch: Int, expectedVersion: Int): Boolean {
        val epoch = diagnosticsEpochByUri[uri] ?: 0
        if (epoch <= sentAtEpoch) return false
        val diagVer = diagnosticsVersionByUri[uri]
        return diagVer == null || diagVer >= expectedVersion
    }

    /**
     * Подождать нового `publishDiagnostics` после [previousEpoch], сверяя `params["version"]`
     * с [expectedVersion], чтобы диагностики старой версии не принимались за актуальные (DSH-116).
     */
    suspend fun awaitDiagnosticsAfter(
        uri: String,
        previousEpoch: Int,
        timeoutMs: Long = DEFAULT_DIAGNOSTICS_WAIT_MS,
        expectedVersion: Int? = null,
    ): List<LspDiagnostic> {
        val targetVersion = expectedVersion ?: docVersionByUri[uri]
        fun isReady(): Boolean {
            val epoch = diagnosticsEpochByUri[uri] ?: 0
            val diagVer = diagnosticsVersionByUri[uri]
            val versionOk = targetVersion == null || diagVer == null || diagVer >= targetVersion
            return epoch > previousEpoch && versionOk
        }
        if (!closed && !isReady()) {
            // Реактивное ожидание прихода publishDiagnostics вместо polling-цикла delay(40L) (AG-OPT-13).
            withTimeoutOrNull(timeoutMs.coerceAtLeast(0L)) {
                _diagnosticsSignal.first { closed || isReady() }
            }
        }
        if (isReady()) {
            return diagnosticsByUri[uri].orEmpty()
        }
        val epoch = diagnosticsEpochByUri[uri] ?: 0
        val diagVer = diagnosticsVersionByUri[uri]
        if ((targetVersion != null && diagVer != null && diagVer < targetVersion) ||
            (epoch <= previousEpoch && targetVersion != null)
        ) {
            return emptyList()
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
        val body = StdioLspFraming.encodeBody(obj.toString())
        val written = CompletableDeferred<Unit>()
        val sent = writeChannel.trySend(OutgoingFrame(body, written))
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
        val body = runCatching { StdioLspFraming.encodeBody(obj.toString()) }.getOrNull() ?: return
        writeChannel.trySend(OutgoingFrame(body, written = null))
    }

    private suspend fun writeLoop() {
        try {
            for (frame in writeChannel) {
                if (closed) {
                    frame.written?.completeExceptionally(IOException("LSP client is closed"))
                    continue
                }
                try {
                    StdioLspFraming.writeFrameBody(transport.output, frame.body)
                    transport.output.flush()
                    frame.written?.complete(Unit)
                } catch (t: Throwable) {
                    frame.written?.completeExceptionally(t)
                    if (t is CancellationException) throw t
                    failAllPending(t)
                    // Переводим клиент в closed при обрыве исходящего потока (DSH-118).
                    close()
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
            // При EOF/обрыве потока переводим клиент в closed, чтобы новые запросы не зависали до таймаута (DSH-118).
            failAllPending(EOFException("LSP stream closed"))
            close()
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
                val version = params.int("version")
                val knownDocVersion = docVersionByUri[uri]
                val lastDiagVersion = diagnosticsVersionByUri[uri]
                // Игнорируем диагностики для устаревшей или внеочередной версии документа (DSH-116).
                if (version != null &&
                    ((knownDocVersion != null && version < knownDocVersion) ||
                        (lastDiagVersion != null && version < lastDiagVersion))
                ) {
                    return
                }
                val parsed = parseDiagnostics(params["diagnostics"])
                diagnosticsByUri[uri] = parsed
                if (version != null) diagnosticsVersionByUri[uri] = version else diagnosticsVersionByUri.remove(uri)
                diagnosticsEpochByUri[uri] = (diagnosticsEpochByUri[uri] ?: 0) + 1
                _diagnosticsFlow.value = HashMap(diagnosticsByUri)
                _diagnosticsSignal.update { it + 1 }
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
        diagnosticsVersionByUri.clear()
        docVersionByUri.clear()
        _diagnosticsFlow.value = emptyMap()
        _diagnosticsSignal.update { it + 1 }
        writerJob.cancel()
        readerJob.cancel()
        scope.cancel()
        runCatching { transport.close() }
    }

    companion object {
        const val MAX_MESSAGE_BYTES = StdioLspFraming.MAX_MESSAGE_BYTES
        private const val DEFAULT_REQUEST_TIMEOUT_MS = 15_000L
        private const val DEFAULT_DIAGNOSTICS_WAIT_MS = 650L
        private const val SHUTDOWN_TIMEOUT_MS = 1_500L

        fun encodeFrame(payloadJson: String): ByteArray = StdioLspFraming.encodeFrame(payloadJson)

        fun readFrame(input: InputStream, maxMessageBytes: Int = MAX_MESSAGE_BYTES): JsonObject? =
            StdioLspFraming.readFrame(input, maxMessageBytes)

        internal fun parseContentLength(headerBlock: String, maxMessageBytes: Int = MAX_MESSAGE_BYTES): Int =
            StdioLspFraming.parseContentLength(headerBlock, maxMessageBytes)

        internal fun parseDiagnostics(elem: JsonElement?): List<LspDiagnostic> =
            StdioLspFraming.parseDiagnostics(elem)

        internal fun parseDocumentSymbols(elem: JsonElement?): List<LspDocumentSymbol> =
            StdioLspFraming.parseDocumentSymbols(elem)

        internal fun parseLocations(elem: JsonElement?): List<LspLocation> =
            StdioLspFraming.parseLocations(elem)

        fun resolveWorkspaceFileUri(projectDir: File, guestProjectPrefix: String, rawUri: String): String? =
            StdioLspFraming.resolveWorkspaceFileUri(projectDir, guestProjectPrefix, rawUri)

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
    }
}
