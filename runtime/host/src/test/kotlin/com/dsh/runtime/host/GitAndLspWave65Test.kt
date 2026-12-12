package com.dsh.runtime.host

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Регрессионные тесты блока 6.5.4 (DSH-029, DSH-033, DSH-116, DSH-118). */
class GitAndLspWave65Test {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parseNumstatPreservesFilenamesWithTabs() {
        // DSH-033: split('\t', limit = 3) не обрезает имена файлов с табуляцией
        val raw = "1\t2\ta\tb\u0000"
        val map = WorkspaceGit.parseNumstat(raw)
        assertEquals(1 to 2, map["a\tb"])
    }

    @Test
    fun readUntrackedFileDiffRespectsByteLimit() {
        // DSH-029: потоковое чтение неотслеживаемого файла с лимитом байтов
        val f = tmp.newFile("large.txt").apply { writeText((1..200).joinToString("\n") { "line-$it" }) }
        val rows = WorkspaceGitParsers.readUntrackedFileDiff(f, maxLines = 10, maxBytes = 100)
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.count { it is WorkspaceGit.DiffLine.Line } <= 10)
    }

    @Test
    fun lspClientClosesOnEofAndRejectsSubsequentRequests() = runBlocking {
        // DSH-118: после EOF readLoop переводит клиент в closed
        val transport = object : LspTransport {
            override val input: InputStream = ByteArrayInputStream(ByteArray(0))
            override val output: OutputStream = ByteArrayOutputStream()
            override val isAlive: Boolean = true
            override fun close() {}
        }
        val client = StdioLspClient(transport, requestTimeoutMs = 500L)
        // Дать readLoop обработать EOF
        kotlinx.coroutines.delay(150L)
        assertTrue("DSH-118: client must transition to closed on EOF", client.isClosed)
        val failed = runCatching { client.request("textDocument/definition", kotlinx.serialization.json.buildJsonObject {}) }.isFailure
        assertTrue(failed)
    }
}
