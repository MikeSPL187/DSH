package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CtagsRunnerTest {

    @Test
    fun `buildCtagsArgv uses json output, fields nKS and -- guard`() {
        val argv = CtagsRunner.buildCtagsArgv("/workspace/app/--weird.kt")
        assertEquals("/usr/bin/ctags", argv[0])
        assertTrue("--output-format=json" in argv)
        assertTrue("--fields=+nKS" in argv)
        assertEquals("--", argv[argv.size - 2])
        assertEquals("/workspace/app/--weird.kt", argv.last())
    }

    @Test
    fun `parseCtagsJson parses tags, skips ptags, deduplicates and sorts by line`() {
        val raw = """
            {"_type": "ptag", "name": "JSON_OUTPUT_VERSION", "path": "0.0"}
            {"_type": "tag", "name": "build", "path": "/workspace/a.kt", "line": 24, "kind": "method", "scope": "Builder", "signature": "(name: String)"}
            {"_type": "tag", "name": "Builder", "path": "/workspace/a.kt", "line": 4, "kind": "class"}
            {"_type": "tag", "name": "Builder", "path": "/workspace/a.kt", "line": 4, "kind": "class"}
            not-valid-json
            {"_type": "tag", "name": "deep", "line": 1, "kind": "val", "extra": ${"[".repeat(300)}0${"]".repeat(300)}}
        """.trimIndent()

        val tags = CtagsRunner.parseCtagsJson(raw)
        assertEquals(2, tags.size)
        assertEquals("Builder", tags[0].name)
        assertEquals("class", tags[0].kind)
        assertEquals(4, tags[0].line)

        assertEquals("build", tags[1].name)
        assertEquals("method", tags[1].kind)
        assertEquals(24, tags[1].line)
        assertEquals("Builder", tags[1].scope)
        assertEquals("(name: String)", tags[1].signature)
    }

    @Test
    fun `evaluateProcessOutput preserves collected tags on forced termination exit 137`() {
        val partial = """
            {"_type": "tag", "name": "Alpha", "path": "/workspace/a.kt", "line": 2, "kind": "class"}
            {"_type": "tag", "name": "Truncated
        """.trimIndent()
        val tags = CtagsRunner.evaluateProcessOutput(stdout = partial, exitCode = 137, forcedStop = true)
        assertEquals(1, tags.size)
        assertEquals("Alpha", tags.single().name)
        assertTrue(CtagsRunner.evaluateProcessOutput(stdout = partial, exitCode = 2, forcedStop = false).isEmpty())
    }
}
