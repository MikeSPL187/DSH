package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Единый движок Code Intelligence рабочей папки: LSP (диагностики, символы, переход к определению)
 * + `universal-ctags` (Outline fallback).
 */
class WorkspaceCodeIntel(
    private val layout: RuntimeLayout,
    private val workspaceRoot: File,
    private val project: String,
) : Closeable {

    data class Diagnostic(
        val line: Int,
        val col: Int,
        val endLine: Int,
        val endCol: Int,
        val severity: Int, // 1=Error, 2=Warning, 3=Info, 4=Hint
        val message: String,
        val source: String = "",
    )

    data class SymbolItem(
        val name: String,
        val kind: String,
        val line: Int,
        val col: Int = 1,
        val detail: String = "",
        val children: List<SymbolItem> = emptyList(),
    )

    data class DefinitionLocation(
        val relativePath: String,
        val line: Int,
        val col: Int,
        val preview: String = "",
    )

    /** Изолированное состояние открытых документов и версий для каждого LSP-сервера (DSH-148, AG-OPT-13). */
    private class ServerDocState {
        val docVersions = ConcurrentHashMap<String, AtomicInteger>()
        val openedDocs = ConcurrentHashMap.newKeySet<String>()
        val lastSyncedText = ConcurrentHashMap<String, String>()
        val lastSentAtEpoch = ConcurrentHashMap<String, Int>()
    }

    private data class DocSyncResult(
        val sentAtEpoch: Int,
        val version: Int,
        val sent: Boolean,
    )

    private data class PreparedDoc(
        val serverId: String,
        val client: StdioLspClient,
        val uri: String,
        val guestPrefix: String,
    )

    private val lspServers = LspServers(layout)
    private val ctagsRunner = CtagsRunner(layout, workspaceRoot)
    private val clientMutex = Mutex()
    private val docSyncMutex = Mutex()
    private val clients = ConcurrentHashMap<String, StdioLspClient>()
    @Volatile private var closed = false
    private val serverDocs = ConcurrentHashMap<String, ServerDocState>()

    fun supportsLsp(relativePath: String): Boolean {
        if (!layout.prootBinary.isFile) return false
        return lspServers.serverForPath(relativePath) != null
    }

    suspend fun diagnostics(relativePath: String, text: String): List<Diagnostic> = withContext(Dispatchers.IO) {
        val session = prepareDocument(relativePath, text) ?: return@withContext emptyList()
        runSuspendCatching {
            val sync = syncOpenOrChange(session.serverId, session.client, session.uri, relativePath, text)
            val list = if (!sync.sent && session.client.hasFreshDiagnostics(session.uri, sync.sentAtEpoch, sync.version)) {
                session.client.currentDiagnostics(session.uri)
            } else {
                session.client.awaitDiagnosticsAfter(session.uri, sync.sentAtEpoch, expectedVersion = sync.version)
            }
            val mapped = list.map { d ->
                Diagnostic(
                    line = d.startLine + 1,
                    col = d.startCharacter + 1,
                    endLine = d.endLine + 1,
                    endCol = d.endCharacter + 1,
                    severity = d.severity,
                    message = d.message,
                    source = d.source,
                )
            }
            WorkspaceDiagnosticsTracker.recordFileDiagnostics(project, relativePath, mapped)
            mapped
        }.onFailure { err ->
            if (err !is CancellationException) invalidateClient(relativePath)
        }.getOrElse { emptyList() }
    }

    suspend fun outline(relativePath: String, text: String): List<SymbolItem> = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir() ?: return@withContext emptyList()
        if (WorkspacePathGuard.resolveInside(projectDir, relativePath, allowRoot = false) == null) {
            return@withContext emptyList()
        }

        // 1. Сначала пробуем активный LSP (documentSymbol).
        val session = prepareDocument(relativePath, text)
        if (session != null) {
            val lspSymbols = runSuspendCatching {
                syncOpenOrChange(session.serverId, session.client, session.uri, relativePath, text)
                session.client.documentSymbol(session.uri).map(::mapLspSymbol)
            }.onFailure { err ->
                if (err !is CancellationException) invalidateClient(relativePath)
            }.getOrNull()
            if (!lspSymbols.isNullOrEmpty()) return@withContext lspSymbols
        }

        // 2. Fallback: universal-ctags.
        ctagsRunner.outline(project, relativePath, text).map { tag ->
            val detail = listOf(tag.scope, tag.signature).filter { it.isNotBlank() }.joinToString(" · ")
            SymbolItem(
                name = tag.name,
                kind = tag.kind,
                line = tag.line,
                col = 1,
                detail = detail,
            )
        }
    }

    suspend fun definition(
        relativePath: String,
        text: String,
        line: Int,
        col: Int,
    ): List<DefinitionLocation> = withContext(Dispatchers.IO) {
        val projectDir = resolveProjectDir() ?: return@withContext emptyList()
        val session = prepareDocument(relativePath, text) ?: return@withContext emptyList()
        runSuspendCatching {
            syncOpenOrChange(session.serverId, session.client, session.uri, relativePath, text)
            val rawLocations = session.client.definition(session.uri, (line - 1).coerceAtLeast(0), (col - 1).coerceAtLeast(0))
            val out = ArrayList<DefinitionLocation>(rawLocations.size)
            val seen = HashSet<Triple<String, Int, Int>>()
            for (loc in rawLocations) {
                val validatedRel = StdioLspClient.resolveWorkspaceFileUri(projectDir, session.guestPrefix, loc.uri) ?: continue
                val targetLine = loc.line + 1
                val targetCol = loc.character + 1
                if (!seen.add(Triple(validatedRel, targetLine, targetCol))) continue
                val preview = readLinePreview(projectDir, validatedRel, targetLine)
                out += DefinitionLocation(
                    relativePath = validatedRel,
                    line = targetLine,
                    col = targetCol,
                    preview = preview,
                )
            }
            out
        }.onFailure { err ->
            if (err !is CancellationException) invalidateClient(relativePath)
        }.getOrElse { emptyList() }
    }

    suspend fun closeDocument(relativePath: String) {
        val guestPrefix = guestProjectPrefix()
        val cleanRel = relativePath.replace('\\', '/').trimStart('/')
        val uri = fileUriForGuestPath("$guestPrefix/$cleanRel")
        val server = lspServers.serverForPath(relativePath) ?: return
        docSyncMutex.withLock {
            val state = serverDocs[server.id] ?: return@withLock
            if (!state.openedDocs.remove(uri)) return@withLock
            state.docVersions.remove(uri)
            state.lastSyncedText.remove(uri)
            state.lastSentAtEpoch.remove(uri)
            val client = synchronized(clients) { clients[server.id] } ?: return@withLock
            runSuspendCatching { client.didClose(uri) }
            Unit
        }
    }

    override fun close() {
        val snapshot = synchronized(clients) {
            closed = true
            val copy = clients.values.toList()
            clients.clear()
            copy
        }
        serverDocs.clear()
        snapshot.forEach { runCatching { it.close() } }
    }

    private suspend fun syncOpenOrChange(
        serverId: String,
        client: StdioLspClient,
        uri: String,
        relativePath: String,
        text: String,
    ): DocSyncResult = docSyncMutex.withLock {
        val state = serverDocs.computeIfAbsent(serverId) { ServerDocState() }
        if (uri in state.openedDocs && state.lastSyncedText[uri] == text) {
            val existingVersion = state.docVersions[uri]?.get() ?: 1
            val sentAtEpoch = state.lastSentAtEpoch[uri] ?: 0
            return@withLock DocSyncResult(sentAtEpoch, existingVersion, sent = false)
        }
        val sentAtEpoch = client.diagnosticsEpoch(uri)
        val version = state.docVersions.getOrPut(uri) { AtomicInteger(0) }.incrementAndGet()
        if (state.openedDocs.add(uri)) {
            val lang = lspServers.serverForPath(relativePath)?.let {
                it.extensionToLanguage[LspServers.finalExtension(relativePath)]
            } ?: "plaintext"
            client.didOpen(uri, lang, version, text)
        } else {
            client.didChange(uri, version, text)
        }
        state.lastSyncedText[uri] = text
        state.lastSentAtEpoch[uri] = sentAtEpoch
        DocSyncResult(sentAtEpoch, version, sent = true)
    }

    private suspend fun prepareDocument(relativePath: String, text: String): PreparedDoc? {
        if (!layout.prootBinary.isFile) return null
        if (text.length > MAX_DOC_CHARS) return null
        val projectDir = resolveProjectDir() ?: return null
        if (WorkspacePathGuard.resolveInside(projectDir, relativePath, allowRoot = false) == null) return null
        val server = lspServers.serverForPath(relativePath) ?: return null
        val guestCommand = lspServers.resolveGuestCommand(server.command) ?: return null
        val guestPrefix = guestProjectPrefix()
        val cleanRel = relativePath.replace('\\', '/').trimStart('/')
        val uri = fileUriForGuestPath("$guestPrefix/$cleanRel")
        val client = getOrStartClient(server, guestCommand, fileUriForGuestPath(guestPrefix)) ?: return null
        return PreparedDoc(server.id, client, uri, guestPrefix)
    }

    private suspend fun getOrStartClient(
        server: LspServers.Server,
        guestCommand: String,
        rootUri: String,
    ): StdioLspClient? = clientMutex.withLock {
        if (closed) return@withLock null
        val existing = synchronized(clients) { clients[server.id] }
        if (existing != null) {
            if (!existing.isClosed) return@withLock existing
            // Закрывшийся клиент немедленно удаляется из пула и пересоздаётся (DSH-118).
            synchronized(clients) { clients.remove(server.id, existing) }
            docSyncMutex.withLock { serverDocs.remove(server.id) }
            runCatching { existing.close() }
        }
        val created = runSuspendCatching {
            val client = StdioLspClient.openOverProot(
                layout = layout,
                workspaceRoot = workspaceRoot,
                guestCommand = guestCommand,
                args = server.args,
            )
            try {
                client.initialize(rootUri, project.ifBlank { "workspace" })
                client
            } catch (t: Throwable) {
                client.close()
                throw t
            }
        }.getOrNull() ?: return@withLock null
        val accepted = synchronized(clients) {
            if (closed) {
                false
            } else {
                clients[server.id] = created
                true
            }
        }
        if (!accepted) {
            runCatching { created.close() }
            return@withLock null
        }
        created
    }

    private suspend fun invalidateClient(relativePath: String) {
        val server = lspServers.serverForPath(relativePath) ?: return
        clientMutex.withLock {
            val removed = synchronized(clients) { clients.remove(server.id) }
            // Сбрасываем состояние документов ТОЛЬКО упавшего сервера (DSH-148).
            docSyncMutex.withLock {
                serverDocs.remove(server.id)
            }
            removed?.close()
        }
    }

    private fun resolveProjectDir(): File? {
        if (project.isBlank()) return workspaceRoot
        return WorkspacePathGuard.resolveInside(workspaceRoot, project)
    }

    private fun guestProjectPrefix(): String {
        val clean = project.trim('/')
        return if (clean.isEmpty()) "/workspace" else "/workspace/$clean"
    }

    private fun fileUriForGuestPath(guestPath: String): String =
        runCatching { URI("file", "", guestPath, null).toASCIIString() }
            .getOrElse { "file://$guestPath" }

    private fun mapLspSymbol(sym: LspDocumentSymbol): SymbolItem = SymbolItem(
        name = sym.name,
        kind = symbolKindLabel(sym.kind),
        line = sym.line + 1,
        col = sym.character + 1,
        detail = sym.detail,
        children = sym.children.map(::mapLspSymbol),
    )

    private fun readLinePreview(projectDir: File, relativePath: String, lineOneBased: Int): String {
        val file = WorkspacePathGuard.resolveInside(projectDir, relativePath, allowRoot = false) ?: return ""
        if (!file.isFile || file.length() > MAX_PREVIEW_FILE_BYTES) return ""
        return runCatching {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                var idx = 1
                while (true) {
                    val line = reader.readLine() ?: return@use ""
                    if (idx == lineOneBased) return@use line.trim().take(160)
                    idx++
                }
                ""
            }
        }.getOrDefault("")
    }

    companion object {
        private const val MAX_DOC_CHARS = 1_000_000
        private const val MAX_PREVIEW_FILE_BYTES = 1L shl 20

        internal fun symbolKindLabel(kind: Int): String = when (kind) {
            2 -> "module"
            3 -> "namespace"
            4 -> "package"
            5 -> "class"
            6 -> "method"
            7 -> "property"
            8 -> "field"
            9 -> "constructor"
            10 -> "enum"
            11 -> "interface"
            12 -> "function"
            13 -> "variable"
            14 -> "constant"
            22 -> "enumMember"
            23 -> "struct"
            else -> "symbol"
        }
    }
}
