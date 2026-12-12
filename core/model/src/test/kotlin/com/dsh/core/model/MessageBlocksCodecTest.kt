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

    @Test
    fun `bounds block count and oversized metadata strictly under safeMax`() {
        val longMeta = "M".repeat(4_000)
        val manyBlocks = (1..1_000).map { i ->
            MessageBlock.ToolCall(
                callId = "call_${i}_$longMeta",
                name = "tool_$longMeta",
                arguments = "arg_$longMeta",
                status = "status_$longMeta",
            )
        }
        val encoded = MessageBlocksCodec.encode(manyBlocks)
        assertTrue(
            "Encoded JSON must strictly obey MAX_FIELD_BYTES",
            encoded.toByteArray(Charsets.UTF_8).size <= MessageBlocksCodec.MAX_FIELD_BYTES,
        )
        val decoded = MessageBlocksCodec.decode(encoded, MessageRole.TOOL)
        assertTrue(decoded.size <= MessageBlocksCodec.MAX_BLOCKS)

        // Adversarial JSON escape bomb (\u0000 expands 6x) with minimum safeMax = 1024 bytes:
        val bomb = listOf(
            MessageBlock.Artifact(
                path = "\u0000".repeat(2_000),
                description = "\u0000".repeat(2_000),
                mediaType = "\u0000".repeat(2_000),
            ),
            MessageBlock.ToolResult(
                callId = "\u0000".repeat(2_000),
                name = "\u0000".repeat(2_000),
                output = "\u0000".repeat(2_000),
                arguments = "\u0000".repeat(2_000),
                status = "\u0000".repeat(2_000),
            ),
        )
        val tinyEncoded = MessageBlocksCodec.encode(bomb, maxBytes = 1024)
        assertTrue(
            "Escape bomb must strictly fit in 1024 bytes, actual=${tinyEncoded.toByteArray(Charsets.UTF_8).size}",
            tinyEncoded.toByteArray(Charsets.UTF_8).size <= 1024,
        )
        // Must remain valid JSON v1 envelope:
        assertTrue(tinyEncoded.startsWith("""{"v":1,"blocks":["""))
    }

    @Test
    fun `round trips large MessageBlock Card up to 256 KiB without MAX_PATH_CHARS truncation`() {
        val sources = (1..40).map { i ->
            CitationSource(
                index = i,
                url = "https://example.com/article/$i",
                domain = "example.com",
                title = "Source title $i with enough text to exceed 1024 bytes overall",
                snippet = "Detailed snippet text ".repeat(15),
                fetchedOk = true,
            )
        }
        val cardJson = Wave6CardCodec.encodeCitations(sources)
        assertTrue(cardJson.length > MessageBlocksCodec.MAX_PATH_CHARS)
        val encoded = MessageBlocksCodec.encode(
            listOf(MessageBlock.Text("Grounded summary [1]"), MessageBlock.Card(Wave6CardCodec.CARD_CITATIONS, cardJson)),
        )
        val decoded = MessageBlocksCodec.decode(encoded, MessageRole.ASSISTANT)
        assertEquals(2, decoded.size)
        val card = decoded[1] as MessageBlock.Card
        assertEquals(Wave6CardCodec.CARD_CITATIONS, card.kind)
        assertEquals(cardJson, card.json)
        assertEquals(sources, Wave6CardCodec.decodeCitations(card.json))
        assertEquals("Grounded summary [1]", MessageBlocksCodec.visibleText(decoded))
    }
}
