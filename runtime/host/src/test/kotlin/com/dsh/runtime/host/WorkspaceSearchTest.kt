package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceSearchTest {
    @Test
    fun `parseRgJsonOutput parses matches, utf8 offsets, snippets, and caps`() {
        val ndjson = listOf(
            """{"type":"begin","data":{"path":{"text":"/workspace/demo/src/App.kt"}}}""",
            """{"type":"match","data":{"path":{"text":"/workspace/demo/src/App.kt"},"lines":{"text":"    val greeting = \"Привет room!\"\n"},"line_number":12,"absolute_offset":100,"submatches":[{"match":{"text":"room"},"start":33,"end":37}]}}""",
            """{"type":"match","data":{"path":{"text":"/workspace/demo/src/App.kt"},"lines":{"text":"val room2 = true\n"},"line_number":20,"absolute_offset":210,"submatches":[{"match":{"text":"room"},"start":4,"end":8}]}}""",
            """{"type":"match","data":{"path":{"text":"/workspace/demo/a/First.kt"},"lines":{"text":"room()\n"},"line_number":1,"absolute_offset":0,"submatches":[{"match":{"text":"room"},"start":0,"end":4}]}}""",
            """{"type":"summary","data":{"elapsed_total":{"human":"0.001s"}}}""",
        ).joinToString("\n")

        val res = WorkspaceSearch.parseRgJsonOutput(
            raw = ndjson,
            stripPrefix = "/workspace/demo/",
            queryLength = 4,
            maxLines = 100,
            perFileKeep = 6,
        )
        assertFalse(res.capped)
        assertEquals(3, res.lines)
        assertEquals(listOf("a/First.kt", "src/App.kt"), res.files.map { it.path })

        val app = res.files[1]
        assertEquals(2, app.total)
        val firstHit = app.hits[0]
        assertEquals(12, firstHit.line)
        assertEquals("room", firstHit.snippet.substring(firstHit.start, firstHit.end))

        val capped = WorkspaceSearch.parseRgJsonOutput(
            raw = ndjson,
            stripPrefix = "/workspace/demo/",
            queryLength = 4,
            maxLines = 2,
            perFileKeep = 6,
        )
        assertTrue(capped.capped)
        assertEquals(2, capped.lines)
    }

    @Test
    fun `parseRgJsonOutput skips malformed or overly nested lines without throwing`() {
        val deep = "{\"type\":\"match\",\"data\":" + "[".repeat(300) + "]".repeat(300) + "}"
        val raw = listOf(
            "not json at all",
            deep,
            """{"type":"match","data":{"path":{"text":"ok.kt"},"lines":{"text":"hello\n"},"line_number":3,"absolute_offset":10,"submatches":[{"start":0,"end":5}]}}""",
        ).joinToString("\n")

        val res = WorkspaceSearch.parseRgJsonOutput(raw = raw, queryLength = 5)
        assertEquals(1, res.lines)
        assertEquals(listOf("ok.kt"), res.files.map { it.path })
    }

    @Test
    fun `buildRgArgv isolates query and glob patterns safely`() {
        val argv = WorkspaceSearch.buildRgArgv(
            guestRoot = "/workspace/app",
            query = "-e --exec",
            globSpec = "*.kt, !**/build/**   src/*.kts",
            maxLines = 50,
        )
        assertEquals("/usr/bin/rg", argv.first())
        assertTrue(argv.contains("--iglob=*.kt"))
        assertTrue(argv.contains("--iglob=!**/build/**"))
        assertTrue(argv.contains("--iglob=src/*.kts"))
        val sepIdx = argv.indexOf("--")
        assertTrue(sepIdx > 0)
        assertEquals("-e --exec", argv[sepIdx + 1])
        assertEquals("/workspace/app", argv[sepIdx + 2])
    }

    @Test
    fun `RootfsManifest archiveSizeForAbi prefers ABI specific size and falls back cleanly`() {
        val manifest = RootfsManifest(
            archiveSizeBytes = 300_000_000L,
            archiveSizeBytesByAbi = mapOf(
                "x86_64" to 280_000_000L,
                "arm64-v8a" to 295_000_000L,
            ),
        )
        assertEquals(295_000_000L, manifest.archiveSizeForAbi("arm64-v8a"))
        assertEquals(280_000_000L, manifest.archiveSizeForAbi("x86_64"))
        assertEquals(300_000_000L, manifest.archiveSizeForAbi("armeabi-v7a"))
        assertEquals(300_000_000L, manifest.archiveSizeForAbi(null))
    }

    @Test
    fun `evaluateProcessOutput returns collected results with capped true on forced kill exit 137`() {
        val partial = listOf(
            """{"type":"match","data":{"path":{"text":"/workspace/demo/src/App.kt"},"lines":{"text":"hit()\n"},"line_number":5,"absolute_offset":10,"submatches":[{"start":0,"end":3}]}}""",
            """{"type":"match","data":{"path":{"text":"/workspace/demo/src/Truncated""",
        ).joinToString("\n")
        val forced = WorkspaceSearch.evaluateProcessOutput(
            stdout = partial,
            exitCode = 137,
            forcedStop = true,
            stripPrefix = "/workspace/demo/",
            queryLength = 3,
        )
        assertTrue(forced != null)
        assertTrue(forced!!.capped)
        assertEquals(1, forced.lines)
        assertEquals(listOf("src/App.kt"), forced.files.map { it.path })

        // Real error (exit 2 without forcedStop) still returns null.
        assertEquals(null, WorkspaceSearch.evaluateProcessOutput(stdout = partial, exitCode = 2, forcedStop = false))
    }
}
