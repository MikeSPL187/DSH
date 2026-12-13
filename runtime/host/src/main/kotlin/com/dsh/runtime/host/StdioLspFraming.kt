package com.dsh.runtime.host

import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/** Фрейминг JSON-RPC (`Content-Length`), парсинг LSP-структур и проверка URI файлов. */
internal object StdioLspFraming {
    const val MAX_MESSAGE_BYTES = 4 * 1024 * 1024
    private const val MAX_HEADER_BYTES = 8 * 1024
    private const val MAX_DIAGNOSTICS = 200
    private const val MAX_SYMBOLS = 500
    private val json = Json { ignoreUnknownKeys = true }

    fun encodeBody(payloadJson: String): ByteArray {
        val body = payloadJson.toByteArray(Charsets.UTF_8)
        require(body.size <= MAX_MESSAGE_BYTES) { "LSP payload exceeds $MAX_MESSAGE_BYTES bytes" }
        return body
    }

    /** Пишет заголовок и тело напрямую в поток без склейки `header + body` (AG-OPT-13). */
    fun writeFrameBody(output: OutputStream, body: ByteArray) {
        val header = "Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
        output.write(header)
        output.write(body)
    }

    fun encodeFrame(payloadJson: String): ByteArray {
        val body = encodeBody(payloadJson)
        val header = "Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
        return header + body
    }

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

    fun parseContentLength(headerBlock: String, maxMessageBytes: Int = MAX_MESSAGE_BYTES): Int {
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
                '\r'.code -> crlfState = if (crlfState == 0 || crlfState == 2) crlfState + 1 else 1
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

    fun parseDiagnostics(elem: JsonElement?): List<LspDiagnostic> {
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

    fun parseDocumentSymbols(elem: JsonElement?): List<LspDocumentSymbol> {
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

    fun parseLocations(elem: JsonElement?): List<LspLocation> {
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

    fun resolveWorkspaceFileUri(projectDir: File, guestProjectPrefix: String, rawUri: String): String? {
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

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.content?.toIntOrNull()
}
