package com.dsh.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageBlocksCodecTest {
    @Test
    fun `round trips all typed MessageBlock variants`() {
        val blocks = listOf(
            MessageBlock.Thinking("internal plan"),
            MessageBlock.Text("final answer"),
            MessageBlock.ToolCall("c1", "bash", """{"command":"ls"}""", "running"),
            MessageBlock.ToolResult("c1", "bash", "file.txt", isError = false, arguments = """{"command":"ls"}"""),
            MessageBlock.Artifact("out/report.md", "Summary", "text/markdown"),
        )
        val encoded = MessageBlocksCodec.encode(blocks)
        assertTrue(encoded.startsWith("{"))
        assertFalse(encoded.contains('\u0001'))
        assertFalse(encoded.contains('\u0002'))
        val decoded = MessageBlocksCodec.decode(encoded, MessageRole.ASSISTANT)
        assertEquals(blocks, decoded)
        assertEquals("final answer", MessageBlocksCodec.visibleText(decoded))
        assertEquals("internal plan", MessageBlocksCodec.thinkingText(decoded))
    }

    @Test
    fun `truncates oversized fields before serialization and keeps valid json below 512 KiB`() {
        val huge = "A".repeat(1_200_000)
        val blocks = listOf(
            MessageBlock.Thinking(huge),
            MessageBlock.Text(huge),
            MessageBlock.ToolResult("c2", "read_file", huge, isError = false, arguments = """{"path":"big.log"}"""),
        )
        val encoded = MessageBlocksCodec.encode(blocks)
        assertTrue("Encoded JSON must stay strictly under 512 KiB", encoded.toByteArray(Charsets.UTF_8).size < 512 * 1024)
        val decoded = MessageBlocksCodec.decode(encoded, MessageRole.ASSISTANT)
        assertEquals(3, decoded.size)
        val tr = decoded[2] as MessageBlock.ToolResult
        assertEquals("""{"path":"big.log"}""", tr.arguments)
    }

    @Test
    fun `decodes legacy u0001 reasoning and u0002 tool records without data loss`() {
        val legacyAssistant = MessageBlocksCodec.decode("secret thought\u0001public reply", MessageRole.ASSISTANT)
        assertEquals(
            listOf(MessageBlock.Thinking("secret thought"), MessageBlock.Text("public reply")),
            legacyAssistant,
        )
        assertEquals("public reply", MessageBlocksCodec.visibleText(legacyAssistant))

        val legacyTool = MessageBlocksCodec.decode("\u0002TOOL\u0002call1\u0002edit\u0002error\u0002boom\u0002{\"file\":\"a.kt\"}", MessageRole.TOOL)
        val tr = legacyTool.single() as MessageBlock.ToolResult
        assertEquals("call1", tr.callId)
        assertEquals("edit", tr.name)
        assertTrue(tr.isError)
        assertEquals("boom", tr.output)
        assertEquals("{\"file\":\"a.kt\"}", tr.arguments)
    }

    @Test
    fun `visibleTextFromRaw never exposes thinking content`() {
        val encoded = MessageBlocksCodec.encode(
            listOf(MessageBlock.Thinking("private chain of thought"), MessageBlock.Text("Clean preview")),
        )
        assertEquals("Clean preview", MessageBlocksCodec.visibleTextFromRaw(encoded, MessageRole.ASSISTANT))
        assertEquals("Clean preview", MessageBlocksCodec.visibleTextFromRaw("private\u0001Clean preview", MessageRole.ASSISTANT))
    }

    @Test
    fun `plain json with blocks key but without strict v1 envelope stays literal text`() {
        val raw = """{"blocks":[]}"""
        val decoded = MessageBlocksCodec.decode(raw, MessageRole.USER)
        assertEquals(listOf(MessageBlock.Text(raw)), decoded)
        assertEquals(raw, MessageBlocksCodec.visibleTextFromRaw(raw, MessageRole.USER))

        val extraKeys = """{"v":1,"blocks":[],"extra":true}"""
        assertEquals(listOf(MessageBlock.Text(extraKeys)), MessageBlocksCodec.decode(extraKeys, MessageRole.ASSISTANT))
    }
}
