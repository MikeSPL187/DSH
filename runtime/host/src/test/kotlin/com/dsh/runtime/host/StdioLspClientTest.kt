package com.dsh.runtime.host

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files

class StdioLspClientTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `encodeFrame and readFrame handle multi-byte UTF-8 and enforce bounds`() {
        val payload = """{"jsonrpc":"2.0","method":"test","params":{"text":"Привет 🚀"}}"""
        val framed = StdioLspClient.encodeFrame(payload)
        val parsed = StdioLspClient.readFrame(ByteArrayInputStream(framed))
        assertNotNull(parsed)
        assertEquals("test", (parsed!!["method"] as JsonPrimitive).content)

        // Заголовок > 4 MiB должен отклоняться.
        val oversized = "Content-Length: ${StdioLspClient.MAX_MESSAGE_BYTES + 1}\r\n\r\n{}"
        val errOversized = runCatching { StdioLspClient.readFrame(ByteArrayInputStream(oversized.toByteArray())) }
        assertTrue(errOversized.isFailure)

        // Отсутствие Content-Length должно отклоняться.
        val missingHeader = "Content-Type: application/json\r\n\r\n{}"
        assertTrue(runCatching { StdioLspClient.readFrame(ByteArrayInputStream(missingHeader.toByteArray())) }.isFailure)

        // JSON глубже 256 уровней отклоняется через parseBoundedJson.
        val deep = "[".repeat(300) + "0" + "]".repeat(300)
        val deepFrame = StdioLspClient.encodeFrame("""{"jsonrpc":"2.0","result":$deep}""")
        assertTrue(runCatching { StdioLspClient.readFrame(ByteArrayInputStream(deepFrame)) }.isFailure)
    }

    @Test
    fun `full JSON-RPC lifecycle handles initialize, diagnostics, symbols and definition`() = runBlocking {
        val clientToServerOut = PipedOutputStream()
        val serverIn = PipedInputStream(clientToServerOut, 64 * 1024)
        val serverToClientOut = PipedOutputStream()
        val clientIn = PipedInputStream(serverToClientOut, 64 * 1024)

        val transport = object : LspTransport {
            override val input: InputStream = clientIn
            override val output: OutputStream = clientToServerOut
            override val isAlive: Boolean = true
            override fun close() {
                runCatching { clientToServerOut.close() }
                runCatching { clientIn.close() }
            }
        }

        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val serverJob = serverScope.launch {
            while (true) {
                val msg = runCatching { StdioLspClient.readFrame(serverIn) }.getOrNull() ?: break
                val method = (msg["method"] as? JsonPrimitive)?.content
                val id = msg["id"]
                when (method) {
                    "initialize" -> {
                        val resp = buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put("result", buildJsonObject {
                                put("capabilities", buildJsonObject {
                                    put("documentSymbolProvider", true)
                                    put("definitionProvider", true)
                                })
                            })
                        }
                        serverToClientOut.write(StdioLspClient.encodeFrame(resp.toString()))
                        serverToClientOut.flush()
                    }
                    "textDocument/didOpen" -> {
                        val uri = ((msg["params"] as JsonObject)["textDocument"] as JsonObject)["uri"]!!
                        val diagNotif = buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("method", "textDocument/publishDiagnostics")
                            put("params", buildJsonObject {
                                put("uri", uri)
                                put("diagnostics", buildJsonArray {
                                    add(buildJsonObject {
                                        put("severity", 1)
                                        put("source", "ts")
                                        put("message", "Cannot find name 'foo'")
                                        put("range", buildJsonObject {
                                            put("start", buildJsonObject { put("line", 2); put("character", 4) })
                                            put("end", buildJsonObject { put("line", 2); put("character", 7) })
                                        })
                                    })
                                })
                            })
                        }
                        serverToClientOut.write(StdioLspClient.encodeFrame(diagNotif.toString()))
                        serverToClientOut.flush()
                    }
                    "textDocument/documentSymbol" -> {
                        val resp = buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put("result", buildJsonArray {
                                add(buildJsonObject {
                                    put("name", "Greeter")
                                    put("kind", 5)
                                    put("range", buildJsonObject {
                                        put("start", buildJsonObject { put("line", 0); put("character", 0) })
                                        put("end", buildJsonObject { put("line", 5); put("character", 1) })
                                    })
                                    put("selectionRange", buildJsonObject {
                                        put("start", buildJsonObject { put("line", 0); put("character", 6) })
                                        put("end", buildJsonObject { put("line", 0); put("character", 13) })
                                    })
                                    put("children", buildJsonArray {
                                        add(buildJsonObject {
                                            put("name", "hello")
                                            put("kind", 6)
                                            put("selectionRange", buildJsonObject {
                                                put("start", buildJsonObject { put("line", 1); put("character", 8) })
                                                put("end", buildJsonObject { put("line", 1); put("character", 13) })
                                            })
                                        })
                                    })
                                })
                            })
                        }
                        serverToClientOut.write(StdioLspClient.encodeFrame(resp.toString()))
                        serverToClientOut.flush()
                    }
                    "textDocument/definition" -> {
                        val resp = buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put("result", buildJsonArray {
                                add(buildJsonObject {
                                    put("targetUri", "file:///workspace/demo/src/Helper.ts")
                                    put("targetSelectionRange", buildJsonObject {
                                        put("start", buildJsonObject { put("line", 9); put("character", 2) })
                                        put("end", buildJsonObject { put("line", 9); put("character", 5) })
                                    })
                                })
                            })
                        }
                        serverToClientOut.write(StdioLspClient.encodeFrame(resp.toString()))
                        serverToClientOut.flush()
                    }
                    "shutdown" -> {
                        val resp = buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put("result", JsonNull)
                        }
                        serverToClientOut.write(StdioLspClient.encodeFrame(resp.toString()))
                        serverToClientOut.flush()
                        break
                    }
                }
            }
        }

        val client = StdioLspClient(transport)
        try {
            client.initialize("file:///workspace/demo", "demo")
            val docUri = "file:///workspace/demo/src/App.ts"
            val epoch0 = client.diagnosticsEpoch(docUri)
            client.didOpen(docUri, "typescript", 1, "class Greeter {}\n")
            val diags = client.awaitDiagnosticsAfter(docUri, epoch0, timeoutMs = 1500)
            assertEquals(1, diags.size)
            assertEquals("Cannot find name 'foo'", diags[0].message)
            assertEquals(2, diags[0].startLine)
            assertEquals(4, diags[0].startCharacter)

            val symbols = client.documentSymbol(docUri)
            assertEquals(1, symbols.size)
            assertEquals("Greeter", symbols[0].name)
            assertEquals("hello", symbols[0].children.single().name)

            val defs = client.definition(docUri, 2, 4)
            assertEquals(1, defs.size)
            assertEquals("file:///workspace/demo/src/Helper.ts", defs[0].uri)
            assertEquals(9, defs[0].line)

            // didClose must clear both currentDiagnostics and diagnosticsFlow for the URI.
            client.didClose(docUri)
            assertTrue(client.currentDiagnostics(docUri).isEmpty())
            assertTrue(client.diagnosticsFlow.value[docUri].isNullOrEmpty())

            client.shutdownGracefully()
        } finally {
            client.close()
            serverJob.cancel()
            serverScope.cancel()
            runCatching { serverToClientOut.close() }
            runCatching { serverIn.close() }
        }
    }

    @Test
    fun `resolveWorkspaceFileUri enforces WorkspacePathGuard containment`() {
        val project = File(tmp.root, "workspace/demo").apply { mkdirs() }
        val inside = File(project, "src/Main.kt").apply { parentFile?.mkdirs(); writeText("fun main() {}") }
        val outside = File(tmp.root, "secret.txt").apply { writeText("secret") }
        val sym = File(project, "src/link.kt").toPath()
        Files.createSymbolicLink(sym, outside.toPath())

        assertEquals(
            "src/Main.kt",
            StdioLspClient.resolveWorkspaceFileUri(project, "/workspace/demo", "file:///workspace/demo/src/Main.kt"),
        )
        assertEquals(
            "src/Main.kt",
            StdioLspClient.resolveWorkspaceFileUri(project, "/workspace/demo", inside.toURI().toString()),
        )
        // Обход через .., внешние файлы, чужие схемы и симлинки отклоняются.
        assertNull(StdioLspClient.resolveWorkspaceFileUri(project, "/workspace/demo", "file:///workspace/demo/src/../../secret.txt"))
        assertNull(StdioLspClient.resolveWorkspaceFileUri(project, "/workspace/demo", "file:///etc/passwd"))
        assertNull(StdioLspClient.resolveWorkspaceFileUri(project, "/workspace/demo", "file://evil.example/workspace/demo/src/Main.kt"))
        assertNull(StdioLspClient.resolveWorkspaceFileUri(project, "/workspace/demo", "http://127.0.0.1/src/Main.kt"))
        assertNull(StdioLspClient.resolveWorkspaceFileUri(project, "/workspace/demo", "file:///workspace/demo/src/link.kt"))
    }
}
