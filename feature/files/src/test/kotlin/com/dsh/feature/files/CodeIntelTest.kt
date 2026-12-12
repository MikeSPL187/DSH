package com.dsh.feature.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CodeIntelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `FallbackOutline parses Kotlin, TypeScript, Python, Go, Rust and Cpp`() {
        val kt = FallbackOutline.parse(
            "Main.kt",
            """
            // fun ignoredComment()
            sealed interface State
            data class User(val id: String)
            suspend fun loadUser(id: String): User? = null
            """.trimIndent(),
        )
        assertEquals(listOf("State", "User", "loadUser"), kt.map { it.name })
        assertEquals(listOf("interface", "class", "function"), kt.map { it.kind })
        assertEquals(listOf(2, 3, 4), kt.map { it.line })

        val ts = FallbackOutline.parse(
            "api.ts",
            """
            export interface Config { url: string }
            export class Client { }
            export async function fetchData() {}
            export const helper = (x: number) => x + 1
            const plainValue = 42
            """.trimIndent(),
        )
        assertEquals(listOf("Config", "Client", "fetchData", "helper"), ts.map { it.name })

        val py = FallbackOutline.parse(
            "app.py",
            """
            class Service:
                async def run(self):
                    pass
            """.trimIndent(),
        )
        assertEquals(listOf("Service", "run"), py.map { it.name })

        val go = FallbackOutline.parse(
            "srv.go",
            """
            type Server struct {}
            func (s *Server) Start() error { return nil }
            """.trimIndent(),
        )
        assertEquals(listOf("Server", "Start"), go.map { it.name })
        assertEquals(listOf("struct", "function"), go.map { it.kind })

        val rs = FallbackOutline.parse(
            "lib.rs",
            """
            pub struct Engine;
            pub async fn tick() {}
            """.trimIndent(),
        )
        assertEquals(listOf("Engine", "tick"), rs.map { it.name })

        val cpp = FallbackOutline.parse(
            "calc.cpp",
            """
            struct Point { int x; };
            int add(int a, int b) {
                if (a > 0) { return a + b; }
                return b;
            }
            """.trimIndent(),
        )
        assertEquals(listOf("Point", "add"), cpp.map { it.name })
    }

    @Test
    fun `wordRangeAt detects identifier at or left of cursor`() {
        val code = "val userCount = computeTotal(items)"
        assertEquals(4 until 13, wordRangeAt(code, 6))
        assertEquals(4 until 13, wordRangeAt(code, 13))
        assertEquals(16 until 28, wordRangeAt(code, 16))
        assertNull(wordRangeAt(code, 14)) // whitespace around '='
        assertNull(wordRangeAt("", 0))
    }

    @Test
    fun `FileEditor jumpTo and jumpToAfterLoad move selection to 1-based line and col`() {
        val f = File(tmp.root, "Demo.kt").apply {
            writeText("package demo\n\nfun first() {}\nfun second(arg: Int) {}\n")
        }
        val editor = FileEditor()
        editor.reset("Demo.kt")
        editor.jumpToAfterLoad(line = 4, col = 5)
        editor.load(f, tmp.root)

        val expectedOffset = offsetForLineCol(editor.value.text, 4, 5)
        assertEquals(expectedOffset, editor.value.selection.start)
        assertEquals("second", editor.value.text.substring(expectedOffset, expectedOffset + 6))
        assertTrue(editor.jumpVersion > 0)

        editor.jumpTo(3, 5)
        val line3 = editor.value.selection.start
        assertEquals("first", editor.value.text.substring(line3, line3 + 5))
    }

    @Test
    fun `diagnosticSpansOf clamps ranges and expands zero-width spans`() {
        val text = "fun broken() {\n  missingVar\n}"
        val starts = lineStartOffsetsOf(text)
        val spans = diagnosticSpansOf(
            text = text,
            lineStarts = starts,
            diagnostics = listOf(
                EditorDiagnostic(line = 2, col = 3, endLine = 2, endCol = 3, severity = DiagnosticSeverity.ERROR, message = "Unresolved"),
            ),
        )
        assertEquals(1, spans.size)
        assertEquals("missingVar", text.substring(spans[0].start, spans[0].end))
    }
}
